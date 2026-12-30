package com.mominc.lbf

import android.app.Activity
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import com.pedro.encoder.input.sources.video.VideoSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.EnumSet
import kotlin.math.max
import kotlin.math.min

/**
 * Optional ARCore-owned rear camera (decision D1). Only constructed behind PerspectiveFlags.enabled; the OFF path never loads this file.
 *
 * Own thread + EGL context: session.update() (BLOCKING) -> draw ARCore's OES camera texture into the window surface of
 * RootEncoder's SurfaceTexture, depth in ALPHA (decision D2), FrameMeta to [FrameMetaBox].
 *
 * Framing: Camera2 buffers reach RootEncoder already in natural (portrait) orientation through the SurfaceTexture transform;
 * our window-surface buffers carry no rotation, so we render the UPRIGHT PORTRAIT picture ourselves. ARCore does the
 * rotate + centre-crop (setDisplayGeometry(ROTATION_0, portrait w, h)); RootEncoder then applies the same camera rotation it
 * applies to Camera2 (0 in portrait). Same orientation config as Camera2Source (VideoSource default).
 *
 * Depth: ARCore AUTOMATIC full depth is already temporally smoothed by ARCore, so there is NO extra temporal filter here
 * (only a spatial 3x3 depth-similarity-weighted upsample in the blit shader).
 */
class ArCoreSource(
  private val context: Context,
  /** Called once, from the source thread, after everything is released. The activity posts the swap to Camera2Source. */
  private val onFailed: (String) -> Unit,
) : VideoSource() {

  @Volatile var status = ArStatus("idle", false, false, 0f, 0f, "")
    private set
  @Volatile private var running = false
  @Volatile private var thread: Thread? = null

  @Volatile private var displayTurn = Surface.ROTATION_0

  override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean {
    // GenericStream prepares a fresh owner on a profile change. Physical surface
    // rotation alone does not rotate a forced-portrait recording.
    displayTurn = FrameMath.arDisplayTurn(if (rotation == 270) 270 else FrameMath.PORTRAIT_ENCODER_DEGREES)
    return width > 0 && height > 0
  }

  @Synchronized override fun start(surfaceTexture: SurfaceTexture) {
    this.surfaceTexture = surfaceTexture
    if (running) return
    check(thread?.isAlive != true) { "The previous AR session is still releasing" }
    val w = min(width, height); val h = max(width, height) // portrait picture
    surfaceTexture.setDefaultBufferSize(w, h)
    running = true
    status = ArStatus("starting", false, false, 0f, 0f, "")
    thread = Thread({ loop(surfaceTexture, w, h) }, "lbf-arcore").also { it.start() }
  }

  override fun stop() { running = false }

  /** Called on the activity's release worker. A timeout cannot prove camera ownership. */
  internal fun stopAndAwait() {
    stop()
    val old = thread ?: return
    check(old !== Thread.currentThread())
    old.join()
    if (thread === old) thread = null
  }

  override fun release() = stop()
  override fun isRunning() = running

  // ------------------------------------------------------------------ render/AR thread

  private fun loop(st: SurfaceTexture, w: Int, h: Int) {
    var egl: Egl? = null
    var session: Session? = null
    var fail: String? = null
    var camTex = 0
    var prog = 0
    val depthTex = IntArray(1)
    try {
      egl = Egl(st)
      val t = IntArray(1); GLES20.glGenTextures(1, t, 0); camTex = t[0]
      GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
      GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
      GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
      GLES20.glGenTextures(1, depthTex, 0)
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex[0])
      // NEAREST: the two bytes of a uint16 must never be interpolated; the shader does its own depth-aware filtering.
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
      prog = compile(VERT, BLIT_FRAG)
      val aPos = GLES20.glGetAttribLocation(prog, "aPos"); val aUv = GLES20.glGetAttribLocation(prog, "aUv")
      val uCam = GLES20.glGetUniformLocation(prog, "uCam"); val uDepth = GLES20.glGetUniformLocation(prog, "uDepth")
      val uDSize = GLES20.glGetUniformLocation(prog, "uDSize"); val uOn = GLES20.glGetUniformLocation(prog, "uDepthOn")

      val s = Session(context).also { session = it }
      val cfgs = configure(s, max(w, h))
      s.setCameraTextureName(camTex)
      var appliedTurn = displayTurn
      s.setDisplayGeometry(appliedTurn, w, h)
      FrameMetaBox.reset()
      s.resume()
      status = ArStatus("running ${cfgs}", false, false, 0f, 0f, "")

      val ndc = floatBuf(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
      val uv = floatBuf(FloatArray(8))
      val inPts = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f); val outPts = FloatArray(6) // 3 points x (x,y): principal, +x step, +y step
      var uvReady = false
      var depthBuf: ByteBuffer? = null
      var dW = 0; var dH = 0
      val observations = DepthEvidence()
      var wasTracking = false
      var sinceNs = System.nanoTime(); var frames = 0; var fps = 0f
      val mtx = FloatArray(16)

      while (running) {
        if (displayTurn != appliedTurn) {
          appliedTurn = displayTurn
          s.setDisplayGeometry(appliedTurn, w, h)
          uvReady = false
          observations.reset()
          FrameMetaBox.reset()
        }
        val frame: Frame = s.update() // BLOCKING: paced by the camera
        val ts = frame.timestamp
        val cam = frame.camera
        val tracking = cam.trackingState == TrackingState.TRACKING
        if (wasTracking && !tracking) {
          observations.reset()
          FrameMetaBox.reset()
        }
        wasTracking = tracking
        if (uvReady && frame.hasDisplayGeometryChanged()) {
          uvReady = false
          observations.reset()
          FrameMetaBox.reset()
        }
        if (!uvReady) {
          frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, ndc, Coordinates2d.TEXTURE_NORMALIZED, uv)
          uvReady = true
        }

        // ---- depth: acquire, upload, always close the Image.
        var uploaded: Long? = null
        try {
          frame.acquireDepthImage16Bits().use { img ->
            val p = img.planes[0]
            val iw = img.width; val ih = img.height
            var b = depthBuf
            if (b == null || iw != dW || ih != dH) {
              b = ByteBuffer.allocateDirect(iw * ih * 2).order(ByteOrder.nativeOrder()); depthBuf = b
              GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex[0])
              GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
              GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, iw, ih, 0, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, null)
              dW = iw; dH = ih
            }
            DepthPlane.pack(p.buffer, iw, ih, p.rowStride, p.pixelStride, b)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex[0])
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, iw, ih, GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, b)
            // ARCore's depth image carries the camera frame's timestamp; if a build reports 0 it is the current frame's own depth.
            uploaded = img.timestamp
          }
        } catch (_: NotYetAvailableException) {
          // normal during start-up / low motion: keep the last upload, the staleness rule below decides if it is still usable
        }
        val ageMs = observations.age(ts, uploaded, tracking)
        val depthOn = !DepthStaleness.isStale(ageMs)

        // ---- draw into RootEncoder's SurfaceTexture (alpha = depth code; 255 = none)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glDisable(GLES20.GL_BLEND); GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glColorMask(true, true, true, true)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex); GLES20.glUniform1i(uCam, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTex[0]); GLES20.glUniform1i(uDepth, 1)
        GLES20.glUniform2f(uDSize, max(dW, 1).toFloat(), max(dH, 1).toFloat())
        GLES20.glUniform1f(uOn, if (depthOn) 1f else 0f)
        ndc.position(0); uv.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, ndc); GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uv); GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)

        // ---- per-frame metadata in MiniatureFilter's output space
        val ti = cam.textureIntrinsics
        val f = ti.focalLength; val c = ti.principalPoint
        inPts[0] = c[0]; inPts[1] = c[1]; inPts[2] = c[0] + 1f; inPts[3] = c[1]; inPts[4] = c[0]; inPts[5] = c[1] + 1f
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_TEXELS, inPts, Coordinates2d.VIEW, outPts)
        val k = ArFraming.intrinsicsInOutput(f[0], f[1], outPts[0], outPts[1], outPts[2], outPts[3], outPts[4], outPts[5], h.toFloat())
        cam.displayOrientedPose.toMatrix(mtx, 0)
        val meta = FrameMeta(
          timestampNs = ts, sessionEpoch = FrameMetaBox.epoch, outW = w, outH = h,
          fx = k[0], fy = k[1], cx = k[2], cy = k[3],
          cameraToWorld = mtx.copyOf(), upWorld = floatArrayOf(0f, 1f, 0f),
          tracking = tracking, depthLive = depthOn, depthAgeMs = if (ageMs.isNaN()) 9999f else ageMs,
          depthTimestampNs = if (depthOn) observations.imageNs else 0L,
        )
        egl.present(meta)
        if (FrameMetaBox.epoch == meta.sessionEpoch) FrameMetaBox.latest = meta

        frames++
        val now = System.nanoTime()
        if (now - sinceNs >= 1_000_000_000L) { fps = frames * 1e9f / (now - sinceNs); frames = 0; sinceNs = now }
        status = ArStatus(if (tracking) "tracking" else "searching", tracking, depthOn, if (ageMs.isNaN()) -1f else ageMs, fps, if (dW > 0) "${dW}x$dH" else "")
      }
    } catch (t: Throwable) {
      if (running) fail = "${t.javaClass.simpleName}${t.message?.let { ": $it" } ?: ""}"
    } finally {
      runCatching { session?.pause() }
      runCatching { session?.close() }
      FrameMetaBox.reset()
      runCatching { if (prog != 0) GLES20.glDeleteProgram(prog) }
      runCatching { GLES20.glDeleteTextures(1, intArrayOf(camTex), 0); GLES20.glDeleteTextures(1, depthTex, 0) }
      runCatching { egl?.release() }
      running = false
      status = ArStatus(if (fail != null) "failed" else "stopped", false, false, 0f, 0f, "")
    }
    if (fail != null) onFailed(fail)
  }

  /** Back camera, 30 fps config whose texture is closest to the encoder, BLOCKING updates, automatic depth. Returns a short description. */
  private fun configure(s: Session, targetLong: Int): String {
    val filter = CameraConfigFilter(s).setFacingDirection(CameraConfig.FacingDirection.BACK).setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
    val all = s.getSupportedCameraConfigs(filter)
    val pick = ArConfigPick.index(IntArray(all.size) { max(all[it].textureSize.width, all[it].textureSize.height) }, targetLong)
    var desc = "default config"
    if (pick >= 0) { s.cameraConfig = all[pick]; desc = "cam ${all[pick].textureSize.width}x${all[pick].textureSize.height}@${all[pick].fpsRange.upper}" }
    if (!s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) throw IllegalStateException("depth not supported on this phone")
    s.configure(
      Config(s).setUpdateMode(Config.UpdateMode.BLOCKING).setFocusMode(Config.FocusMode.AUTO)
        .setPlaneFindingMode(Config.PlaneFindingMode.DISABLED).setLightEstimationMode(Config.LightEstimationMode.DISABLED)
        .setDepthMode(Config.DepthMode.AUTOMATIC),
    )
    return desc
  }

  // ------------------------------------------------------------------ EGL / GL helpers

  private class Egl(st: SurfaceTexture) {
    private val dpy: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private val window = Surface(st)

    init {
      val v = IntArray(2)
      check(EGL14.eglInitialize(dpy, v, 0, v, 1)) { "eglInitialize" }
      val attr = intArrayOf(
        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
      )
      val cfgs = arrayOfNulls<EGLConfig>(16); val n = IntArray(1)
      check(EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, cfgs.size, n, 0) && n[0] > 0) { "no RGBA8888 EGL config" }
      // The buffer MUST keep an 8-bit alpha: it carries the depth code. Insist on exactly 8.
      val cfg = (0 until n[0]).map { cfgs[it]!! }.firstOrNull { c ->
        val a = IntArray(1); EGL14.eglGetConfigAttrib(dpy, c, EGL14.EGL_ALPHA_SIZE, a, 0); a[0] == 8
      } ?: error("no 8-bit-alpha EGL config")
      ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
      check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
      surf = EGL14.eglCreateWindowSurface(dpy, cfg, window, intArrayOf(EGL14.EGL_NONE), 0)
      check(surf != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
      check(EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) { "eglMakeCurrent" }
    }

    fun present(meta: FrameMeta) {
      val stamped = EGLExt.eglPresentationTimeANDROID(dpy, surf, meta.timestampNs)
      val join = FrameMetaBox.verifyFrames
      if (join) FrameMetaBox.frames.prepare(meta, System.nanoTime(), stamped)
      var swapped = false
      try {
        swapped = EGL14.eglSwapBuffers(dpy, surf)
        check(swapped) { "eglSwapBuffers (surface lost)" }
      } finally {
        if (!swapped && join) FrameMetaBox.frames.failed(meta)
      }
    }

    fun release() {
      EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
      if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
      if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
      window.release()
      // Deliberately no eglTerminate: the default display is shared with RootEncoder's GL thread.
    }
  }

  private fun floatBuf(a: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also { it.put(a); it.position(0) }

  private fun compile(vs: String, fs: String): Int {
    fun sh(type: Int, src: String): Int {
      val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
      val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
      check(ok[0] != 0) { "shader: ${GLES20.glGetShaderInfoLog(s)}" }
      return s
    }
    val p = GLES20.glCreateProgram()
    GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fs))
    GLES20.glLinkProgram(p)
    val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
    check(ok[0] != 0) { "link: ${GLES20.glGetProgramInfoLog(p)}" }
    return p
  }

  companion object {
    /** Twin of DepthCodec.encode (checked by a unit test): metres -> code/255, 1.0 (code 255) when invalid. */
    const val ENCODE_GLSL = """
float lbfCode(float z) {
  if (z < 0.25 || z > 8.0) return 1.0;
  float t = (1.0 / z - 0.125) / (4.0 - 0.125);
  return (1.0 + floor(clamp(t, 0.0, 1.0) * 253.0 + 0.5)) / 255.0;
}
"""

    const val VERT = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vT;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); vT = aUv; }
"""

    /**
     * Camera RGB + depth in alpha. Depth texture = uint16 mm as LUMINANCE_ALPHA (r = low byte, a = high byte), NEAREST.
     * 3x3 depth-similarity-weighted bilinear upsample (edge-aware: taps far from the reference depth get ~0 weight, so
     * no smoothing across big jumps). Reference = the valid tap with the highest spatial weight. A pixel is valid only when
     * >= 50% of its bilinear footprint has depth (nearest-texel semantics: holes are never filled).
     */
    const val BLIT_FRAG = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES uCam;
uniform sampler2D uDepth;
uniform vec2 uDSize;
uniform float uDepthOn;
varying vec2 vT;
$ENCODE_GLSL
float mmAt(vec2 q) {
  vec4 t = texture2D(uDepth, (q + 0.5) / uDSize);
  return (floor(t.a * 255.0 + 0.5) * 256.0 + floor(t.r * 255.0 + 0.5)) * 0.001;
}
float depthMeters(vec2 uv) {
  vec2 p = uv * uDSize - 0.5;
  vec2 c = floor(p + 0.5);
  float zr = 0.0; float best = 0.0; float vm = 0.0;
  for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
    vec2 q = c + vec2(float(i), float(j));
    vec2 d = abs(q - p);
    float w = max(0.0, 1.0 - d.x) * max(0.0, 1.0 - d.y);
    float z = mmAt(q);
    if (z > 0.0) { vm += w; if (w > best) { best = w; zr = z; } }
  }
  if (vm < 0.5) return 0.0; // less than half of the bilinear footprint has depth: stays invalid (no hole filling)
  float tol = 0.05 * zr + 0.03;
  float sw = 0.0; float sz = 0.0;
  for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
    vec2 q = c + vec2(float(i), float(j));
    vec2 d = abs(q - p);
    float z = mmAt(q);
    float r = (z - zr) / tol;
    float w = max(0.0, 1.0 - d.x) * max(0.0, 1.0 - d.y) * (z > 0.0 ? 1.0 / (1.0 + r * r * r * r) : 0.0);
    sw += w; sz += w * z;
  }
  return sw > 0.0 ? sz / sw : 0.0;
}
void main() {
  vec3 rgb = texture2D(uCam, vT).rgb;
  float a = 1.0;
  if (uDepthOn > 0.5) a = lbfCode(depthMeters(vT));
  gl_FragColor = vec4(rgb, a);
}
"""
  }
}

/** Snapshot for the Diag line. Plain data so the activity can read it without touching ARCore classes. */
data class ArStatus(val state: String, val tracking: Boolean, val depthLive: Boolean, val depthAgeMs: Float, val fps: Float, val depthSize: String)

/**
 * The activity's only door to ARCore: availability + depth-support probe (toggle tap, or start-up when the pref is already on),
 * and the factory for the source. Nothing in the OFF path calls into this object, so no ARCore class is touched.
 */
object ArCoreGate {
  data class Check(val ok: Boolean, val reason: String)

  fun create(ctx: Context, onFailed: (String) -> Unit): VideoSource = ArCoreSource(ctx, onFailed)
  fun stopAndAwait(src: VideoSource) { (src as? ArCoreSource)?.stopAndAwait() }
  fun status(src: VideoSource): ArStatus? = (src as? ArCoreSource)?.status

  fun check(activity: Activity, userTap: Boolean): Check {
    try {
      val apk = ArCoreApk.getInstance()
      var av = apk.checkAvailability(activity)
      if (av.isTransient) return Check(false, "ARCore availability still being checked, try again")
      if (!av.isSupported) return Check(false, "ARCore not supported on this phone (${av.name})")
      if (av != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
        if (!userTap) return Check(false, "ARCore (Google Play Services for AR) is not installed")
        // The only place the install flow may start: the user's own tap.
        return when (apk.requestInstall(activity, true)) {
          ArCoreApk.InstallStatus.INSTALLED -> probe(activity)
          else -> Check(false, "ARCore install requested: finish it, then switch Perspective on again")
        }
      }
      return probe(activity)
    } catch (e: Exception) {
      return Check(false, "ARCore unavailable: ${e.javaClass.simpleName}")
    }
  }

  private fun probe(ctx: Context): Check {
    var s: Session? = null
    return try {
      s = Session(ctx)
      if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) Check(true, "ready") else Check(false, "Depth not supported on this phone")
    } catch (e: Exception) {
      Check(false, "ARCore session failed: ${e.javaClass.simpleName}")
    } finally {
      runCatching { s?.close() }
    }
  }
}

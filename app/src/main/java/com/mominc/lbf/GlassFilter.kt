package com.mominc.lbf

import android.content.Context
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.os.SystemClock
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * STAGE 1.5 of the output chain (plan v2 §3, §9.5): `MiniatureFilter (held pose) -> GlassFilter -> FinishFilter (grain)`.
 * Runs on RootEncoder's GL thread on EVERY output tick, so zoom/defocus keep moving at output cadence while stage 1 holds the pose.
 *
 * SceneComposer: scene coordinates are fixed (live rectangle of linear size `sceneScale` centred at [SceneGeometry]); the viewport
 * zooms (`z = scale / sceneScale`) so the live camera interior is ALWAYS the current accepted pose and the surround sits around it.
 * The surround bitmap has a transparent hole, so no frozen reference pixel can ghost through the live area.
 * GlassPass: mild centre-preserving refraction (never samples outside the picture), strong frosted blur from cached downsampled
 * separable levels driven by `defocus`, frost lift, edge shading + vignette, small rounded aperture. The Coach frame/UI is never drawn here.
 *
 * Readiness acks (GL thread -> coordinator): [uploadedRev] after the surround texture is uploaded, [compositeRev] after a trial composite
 * with it succeeded, [failedRev] if either failed. Assets for any revision other than the coordinator's current one are dropped.
 */
class GlassFilter : BaseFilterRender() {

  /** Set once by the runtime; read on the GL thread. Null = fully frosted, no scene. */
  @Volatile var coordinator: ViewfinderCoordinator? = null
  /** Normal-camera bypass: pass-through, no zoom/glass/blur. */
  @Volatile var bypass = false
  /** Receives a tiny RGBA-derived luma grid ~8 Hz for background stability (GL thread). */
  @Volatile var onSample: ((ByteArray, Int, Int) -> Unit)? = null
  /** AR hold pose (set by the runtime); drives depth parallax and the out-of-zone blur. */
  @Volatile var pose: PoseTracker? = null
  /** Depth effect strength 0..1 (Settings > Scene). 0 = flat plate. */
  @Volatile var depth = 0.6f

  @Volatile var uploadedRev = -1L; private set
  @Volatile var compositeRev = -1L; private set
  @Volatile var failedRev = -1L; private set
  /** Frames produced since the last (re)init; 0 = compositor not up yet (host shows the opaque frosted placeholder). */
  @Volatile var frames = 0L; private set

  private val pending = AtomicReference<SceneAsset?>(null)
  /** Offer a prepared surround (any thread). Uploaded on the GL thread on the next tick if its revision is still current. */
  /**
   * One-shot grab of the sharp PRE-glass camera frame (what [previousTexId] holds), top-down opaque ARGB at [RW]x[RH], delivered on the GL thread
   * at the next draw. Never the glass-distorted/blurred output (plan 9.4). If a newer request replaces this one, or the GL context is lost
   * or bypass is on, the callback is simply not called: callers keep their own timeout.
   */
  fun captureReference(cb: (IntArray?, Int, Int) -> Unit) { refReq.set(cb) }
  fun offerScene(a: SceneAsset) { pending.getAndSet(a)?.bitmap?.recycle() }

  private class Prog(val id: Int) {
    val aPos = glGetAttribLocation(id, "aPosition")
    val aTex = glGetAttribLocation(id, "aTextureCoord")
    private val cache = HashMap<String, Int>()
    fun u(name: String) = cache.getOrPut(name) { glGetUniformLocation(id, name) }
  }

  private lateinit var compose: Prog
  private lateinit var blur: Prog
  private lateinit var fin: Prog
  private lateinit var copy: Prog
  private lateinit var down: Prog

  private val levels = 4
  private val lvW = IntArray(levels); private val lvH = IntArray(levels)
  private val tf = Array(levels) { IntArray(1) }; private val tr = Array(levels) { IntArray(1) }; private val tt = Array(levels) { IntArray(1) }
  private val oF = Array(levels) { IntArray(1) }; private val oR = Array(levels) { IntArray(1) }; private val ot = Array(levels) { IntArray(1) }
  private val cf = IntArray(1); private val cr = IntArray(1); private val ct = IntArray(1)      // composed scene, full size
  private val sf = IntArray(1); private val sr = IntArray(1); private val st = IntArray(1)      // stability sample grid
  private val sampleBuf = ByteBuffer.allocateDirect(SW * SH * 4).order(ByteOrder.nativeOrder())
  private val rf = IntArray(1); private val rr = IntArray(1); private val rt = IntArray(1)      // sharp reference grab (RW x RH)
  private val refBuf = ByteBuffer.allocateDirect(RW * RH * 4).order(ByteOrder.nativeOrder())
  private val refReq = AtomicReference<((IntArray?, Int, Int) -> Unit)?>(null)

  private var sceneTex = 0
  private var sceneRev = -1L
  private var sceneScale = 0.60f
  private var lastDrawNs = 0L
  private var lastSampleNs = 0L

  init {
    val quad = floatArrayOf(-1f, -1f, 0f, 0f, 0f, 1f, -1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f, 1f, 1f)
    squareVertex = ByteBuffer.allocateDirect(quad.size * FLOAT_SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    squareVertex.put(quad).position(0)
  }

  override fun initGlFilter(context: Context) {
    compose = Prog(GlUtil.createProgram(VERT, COMPOSE_FRAG))
    blur = Prog(GlUtil.createProgram(VERT, BLUR_FRAG))
    fin = Prog(GlUtil.createProgram(VERT, FINAL_FRAG))
    copy = Prog(GlUtil.createProgram(VERT, COPY_FRAG))
    down = Prog(GlUtil.createProgram(VERT, DOWN_FRAG))
    var w = width; var h = height
    initFBO(w, h, cf, cr, ct)
    for (i in 0 until levels) {
      w = max(1, w / 2); h = max(1, h / 2); lvW[i] = w; lvH[i] = h
      initFBO(w, h, tf[i], tr[i], tt[i]); initFBO(w, h, oF[i], oR[i], ot[i])
    }
    initFBO(SW, SH, sf, sr, st)
    initFBO(RW, RH, rf, rr, rt)
    // new GL context / surface: any old texture handle is invalid, readiness must be re-earned
    sceneTex = 0; sceneRev = -1; uploadedRev = -1; compositeRev = -1; failedRev = -1; frames = 0
  }

  override fun drawFilter() {}
  override fun disableResources() {}

  override fun draw() {
    val nowNs = System.nanoTime()
    // RootEncoder draws the chain twice per camera frame (encoder + preview); the output FBO already holds the result.
    if (lastDrawNs != 0L && nowNs - lastDrawNs < 4_000_000L) return
    lastDrawNs = nowNs
    val out = getRenderHandler().fboId[0]
    if (bypass) {
      pass(copy, out, width, height) { bindTex(copy, "uTex", 0, previousTexId) }
      glBindFramebuffer(GL_FRAMEBUFFER, 0); frames++; return
    }
    val co = coordinator
    val snap = co?.snap
    val nowMs = SystemClock.elapsedRealtime()

    // --- surround texture: upload only for the current revision; drop stale/unused ones
    var trial = false
    pending.getAndSet(null)?.let { a ->
      if (snap != null && a.revision == snap.rev) { trial = uploadScene(a) } else a.bitmap.recycle()
    }
    if (snap != null && sceneTex != 0 && sceneRev != snap.rev && snap.state == VState.SCANNING) dropScene()

    // --- optics for this output tick (monotonic time; independent of the held pose)
    var o = if (snap != null) RevealMath.sample(snap, nowMs) else Optics(1f, 1f)
    val sceneOk = sceneTex != 0 && snap != null && (sceneRev == snap.rev || snap.state == VState.REACQUIRING)
    if (!sceneOk) o = Optics(1f, 1f)     // never expose a missing or stale surround; stay frosted
    // AR hold zone: sharp inside safeDeg of the locked pose, blurs out completely by limitDeg (coordinator rescans past it)
    val held = sceneOk && (snap?.state == VState.REVEALING || snap?.state == VState.FOCUSED)
    val pz = if (held) pose else null
    if (pz != null && co != null) o = Optics(o.scale, maxOf(o.defocus, RevealMath.smoothstep(co.cfg.safeDeg, co.cfg.limitDeg, pz.tilt)))
    // spatial-scene parallax: aim offset as a fraction of the safe zone, near-surround shifts most, the live hole never moves
    val safe = co?.cfg?.safeDeg ?: 15f
    parX = if (pz != null) (pz.yaw / safe).coerceIn(-1.5f, 1.5f) * PARALLAX * depth else 0f
    parY = if (pz != null) (pz.pitch / safe).coerceIn(-1.5f, 1.5f) * PARALLAX * depth else 0f

    if (trial) {
      // trial composite: the full scene visible, through the real shader path, before any reveal may start
      while (glGetError() != GL_NO_ERROR) { }
      composePass(1f / sceneScale, true)
      if (glGetError() == GL_NO_ERROR) compositeRev = sceneRev else failedRev = sceneRev
    }
    composePass(o.scale, sceneOk)

    // --- frosted blur from cached downsampled levels (skipped when sharp)
    val f = if (o.defocus < 0.003f) 0f else o.defocus * levels
    if (f > 0f) {
      var src = ct[0]
      for (i in 0 until levels) {
        val w = lvW[i]; val h = lvH[i]
        pass(blur, tf[i][0], w, h) { bindTex(blur, "uTex", 0, src); glUniform2f(blur.u("uDir"), STEP / w, 0f) }
        pass(blur, oF[i][0], w, h) { bindTex(blur, "uTex", 0, tt[i][0]); glUniform2f(blur.u("uDir"), 0f, STEP / h) }
        src = ot[i][0]
      }
    }
    pass(fin, out, width, height) {
      val p = fin
      bindTex(p, "s0", 0, ct[0])
      for (i in 0 until levels) bindTex(p, "s${i + 1}", i + 1, ot[i][0])
      glUniform1f(p.u("uF"), f)
      glUniform1f(p.u("uD"), o.defocus)
      glUniform1f(p.u("uAspect"), width.toFloat() / height)
    }
    glActiveTexture(GL_TEXTURE0)

    // --- ~8 Hz background sample for stability (GL thread, 24x42 grid)
    val sink = onSample
    if (sink != null && nowNs - lastSampleNs > 125_000_000L) {
      lastSampleNs = nowNs
      pass(down, sf[0], SW, SH) { bindTex(down, "uTex", 0, previousTexId); glUniform2f(down.u("uCell"), 1f / SW, 1f / SH) }
      sampleBuf.clear()
      glReadPixels(0, 0, SW, SH, GL_RGBA, GL_UNSIGNED_BYTE, sampleBuf)
      val luma = ByteArray(SW * SH)
      for (i in 0 until SW * SH) {
        val r = sampleBuf.get(i * 4).toInt() and 255; val g = sampleBuf.get(i * 4 + 1).toInt() and 255; val b = sampleBuf.get(i * 4 + 2).toInt() and 255
        luma[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
      }
      sink(luma, SW, SH)
    }
    refReq.getAndSet(null)?.let { cb ->
      pass(down, rf[0], RW, RH) { bindTex(down, "uTex", 0, previousTexId); glUniform2f(down.u("uCell"), 1f / RW, 1f / RH) }
      refBuf.clear()
      glReadPixels(0, 0, RW, RH, GL_RGBA, GL_UNSIGNED_BYTE, refBuf)
      // GL rows are bottom-up (texture v=0 is the image bottom, see the 1-v flip in COMPOSE_FRAG): flip to top-down.
      val px = IntArray(RW * RH)
      for (y in 0 until RH) for (x in 0 until RW) {
        val i = ((RH - 1 - y) * RW + x) * 4
        px[y * RW + x] = (0xFF shl 24) or ((refBuf.get(i).toInt() and 255) shl 16) or ((refBuf.get(i + 1).toInt() and 255) shl 8) or (refBuf.get(i + 2).toInt() and 255)
      }
      cb(px, RW, RH)
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    frames++
  }

  /** @return true if the texture is uploaded (a trial composite should follow). */
  private fun uploadScene(a: SceneAsset): Boolean {
    while (glGetError() != GL_NO_ERROR) { }
    if (sceneTex == 0) { val t = IntArray(1); glGenTextures(1, t, 0); sceneTex = t[0] }
    glActiveTexture(GL_TEXTURE0)
    glBindTexture(GL_TEXTURE_2D, sceneTex)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    GLUtils.texImage2D(GL_TEXTURE_2D, 0, a.bitmap, 0)
    val ok = glGetError() == GL_NO_ERROR
    sceneRev = a.revision; sceneScale = a.finalScale
    a.bitmap.recycle()
    if (ok) uploadedRev = a.revision else failedRev = a.revision
    return ok
  }

  private var parX = 0f
  private var parY = 0f

  private fun dropScene() {
    if (sceneTex != 0) { glDeleteTextures(1, intArrayOf(sceneTex), 0); sceneTex = 0 }
    sceneRev = -1
  }

  /** Scene + live composite with refraction, into the full-size [cf] FBO. */
  private fun composePass(scale: Float, hasScene: Boolean) {
    val s = if (hasScene) sceneScale else 0.60f
    val z = scale / s
    val zStart = 1f / s
    val k = ((z - 1f) / (zStart - 1f)).coerceIn(0f, 1f)
    val cy = SceneGeometry.centerY(s)
    val aspect = width.toFloat() / height
    pass(compose, cf[0], width, height) {
      val p = compose
      bindTex(p, "uLive", 0, previousTexId)
      if (hasScene) bindTex(p, "uScene", 1, sceneTex)
      glUniform2f(p.u("uC"), SceneGeometry.CX, cy)
      glUniform2f(p.u("uCz"), 0.5f, cy + (0.5f - cy) * k)
      glUniform1f(p.u("uS"), s)
      glUniform1f(p.u("uZ"), z)
      glUniform1f(p.u("uAspect"), aspect)
      glUniform1f(p.u("uK"), GLASS_K)
      glUniform1f(p.u("uR2Max"), 0.25f * aspect * aspect + 0.25f)
      glUniform1f(p.u("uHas"), if (hasScene) 1f else 0f)
      glUniform2f(p.u("uPar"), parX, -parY)          // scene coords are top-down: aiming up pulls the near surround down
    }
  }

  private inline fun pass(prog: Prog, fbo: Int, w: Int, h: Int, uniforms: () -> Unit) {
    glBindFramebuffer(GL_FRAMEBUFFER, fbo)
    glViewport(0, 0, w, h)
    glUseProgram(prog.id)
    squareVertex.position(SQUARE_VERTEX_DATA_POS_OFFSET)
    glVertexAttribPointer(prog.aPos, 3, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(prog.aPos)
    squareVertex.position(SQUARE_VERTEX_DATA_UV_OFFSET)
    glVertexAttribPointer(prog.aTex, 2, GL_FLOAT, false, SQUARE_VERTEX_DATA_STRIDE_BYTES, squareVertex)
    glEnableVertexAttribArray(prog.aTex)
    uniforms()
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    glDisableVertexAttribArray(prog.aPos)
    glDisableVertexAttribArray(prog.aTex)
  }

  private fun bindTex(prog: Prog, name: String, unit: Int, tex: Int) {
    glActiveTexture(GL_TEXTURE0 + unit)
    glBindTexture(GL_TEXTURE_2D, tex)
    glUniform1i(prog.u(name), unit)
  }

  override fun release() {
    if (::compose.isInitialized) { for (p in listOf(compose, blur, fin, copy, down)) glDeleteProgram(p.id) }
    for (i in 0 until levels) {
      glDeleteFramebuffers(1, tf[i], 0); glDeleteRenderbuffers(1, tr[i], 0); glDeleteTextures(1, tt[i], 0)
      glDeleteFramebuffers(1, oF[i], 0); glDeleteRenderbuffers(1, oR[i], 0); glDeleteTextures(1, ot[i], 0)
    }
    glDeleteFramebuffers(1, cf, 0); glDeleteRenderbuffers(1, cr, 0); glDeleteTextures(1, ct, 0)
    glDeleteFramebuffers(1, sf, 0); glDeleteRenderbuffers(1, sr, 0); glDeleteTextures(1, st, 0)
    glDeleteFramebuffers(1, rf, 0); glDeleteRenderbuffers(1, rr, 0); glDeleteTextures(1, rt, 0)
    dropScene()
    pending.getAndSet(null)?.bitmap?.recycle()
  }

  companion object {
    private const val STEP = 2f
    private const val SW = 24
    private const val SH = 42
    /** Sharp reference grab size for local generation (9:16, same aspect as the plate). */
    const val RW = 288
    const val RH = 512
    /** Refraction strength: 0.10 -> ~3% centre magnification, edge samples never leave the picture. */
    private const val GLASS_K = 0.10f
    /** Max near-surround shift in scene units at the edge of the safe zone (depth = 1). Sign/feel is a device-tuning knob. */
    private const val PARALLAX = 0.05f

    private const val VERT = """
attribute vec4 aPosition;
attribute vec2 aTextureCoord;
varying vec2 v;
void main() { gl_Position = aPosition; v = aTextureCoord; }
"""
    private const val COPY_FRAG = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 v;
void main() { gl_FragColor = texture2D(uTex, v); }
"""
    // 4x4 box of bilinear taps over each output cell: a clean 24x42 downscale for the stability sampler.
    private const val DOWN_FRAG = """
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uCell;
varying vec2 v;
void main() {
  vec3 s = vec3(0.0);
  for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) {
    vec2 o = (vec2(float(i), float(j)) + 0.5) / 4.0 - 0.5;
    s += texture2D(uTex, v + o * uCell).rgb;
  }
  gl_FragColor = vec4(s / 16.0, 1.0);
}
"""
    private const val BLUR_FRAG = """
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uDir;
varying vec2 v;
void main() {
  vec4 c = texture2D(uTex, v) * 0.2270270270;
  vec2 o1 = uDir * 1.3846153846;
  vec2 o2 = uDir * 3.2307692308;
  c += (texture2D(uTex, v + o1) + texture2D(uTex, v - o1)) * 0.3162162162;
  c += (texture2D(uTex, v + o2) + texture2D(uTex, v - o2)) * 0.0702702703;
  gl_FragColor = c;
}
"""
    // Top-down coordinates (y = 0 at top). FBO textures are sampled with y flipped; the surround bitmap is already top-down.
    private const val COMPOSE_FRAG = """
precision highp float;
uniform sampler2D uLive; uniform sampler2D uScene;
uniform vec2 uC; uniform vec2 uCz;
uniform float uS, uZ, uAspect, uK, uR2Max, uHas;
uniform vec2 uPar;
varying vec2 v;
void main() {
  vec2 o = vec2(v.x, 1.0 - v.y);
  vec2 d = o - 0.5;
  vec2 da = d * vec2(uAspect, 1.0);
  float f = 1.0 + uK * (dot(da, da) - uR2Max);      // <= 1 everywhere: pulls samples inward, never out of the picture
  vec2 op = 0.5 + d * f;
  vec2 q = uC + (op - uCz) / uZ;                     // scene coordinates
  vec2 ls = (q - uC) / uS + 0.5;                     // live-camera uv (top-down)
  float inl = step(0.0, ls.x) * step(ls.x, 1.0) * step(0.0, ls.y) * step(ls.y, 1.0);
  vec2 lc = clamp(ls, 0.0, 1.0);
  vec3 live = texture2D(uLive, vec2(lc.x, 1.0 - lc.y)).rgb;
  // Depth: the live hole is the focus plane; surround gets nearer the further it is from the hole (box walls/floor reach toward you).
  vec2 hd = max(abs(q - uC) - vec2(uS * 0.5), 0.0);
  float near = smoothstep(0.0, 0.40, length(hd * vec2(uAspect, 1.0)));
  vec2 qs = q + (uPar + (uC - q) * 2.0 * length(uPar)) * near;      // shift by depth + matching overscan so edges never smear in
  vec4 sur = uHas > 0.5 ? texture2D(uScene, clamp(qs, 0.0, 1.0)) : vec4(0.0);
  vec3 col = sur.rgb + (live * inl + vec3(0.04) * (1.0 - inl)) * (1.0 - sur.a);   // surround is premultiplied, hole is transparent
  gl_FragColor = vec4(col, 1.0);
}
"""
    // Defocus: blend cached blur levels by f (0 = sharp .. 4 = deepest), frost lift, glass edge shading, vignette, rounded aperture.
    private const val FINAL_FRAG = """
precision highp float;
uniform sampler2D s0; uniform sampler2D s1; uniform sampler2D s2; uniform sampler2D s3; uniform sampler2D s4;
uniform float uF, uD, uAspect;
varying vec2 v;
void main() {
  vec3 c;
  if (uF < 1.0) c = mix(texture2D(s0, v).rgb, texture2D(s1, v).rgb, uF);
  else if (uF < 2.0) c = mix(texture2D(s1, v).rgb, texture2D(s2, v).rgb, uF - 1.0);
  else if (uF < 3.0) c = mix(texture2D(s2, v).rgb, texture2D(s3, v).rgb, uF - 2.0);
  else c = mix(texture2D(s3, v).rgb, texture2D(s4, v).rgb, uF - 3.0);
  c = mix(c, vec3(0.88, 0.90, 0.93), 0.14 * uD);                 // frosted-glass lift
  vec2 o = vec2(v.x, 1.0 - v.y);
  vec2 dm = vec2(min(o.x, 1.0 - o.x), min(o.y, 1.0 - o.y) / uAspect);   // distance to nearest edge, in width units
  float edge = min(dm.x, dm.y);
  c *= 1.0 - 0.26 * (1.0 - smoothstep(0.0, 0.040, edge));          // glass thickness at the rim
  vec2 da = (o - 0.5) * vec2(uAspect, 1.0);
  c *= 1.0 - 0.14 * smoothstep(0.30, 0.62, length(da));            // gentle vignette
  vec2 hs = vec2(0.5, 0.5 / uAspect);
  vec2 pp = abs((o - 0.5) * vec2(1.0, 1.0 / uAspect)) - (hs - 0.010);
  float sd = length(max(pp, 0.0)) - 0.010;                          // rounded rect, radius ~1% of width
  c *= 1.0 - smoothstep(-0.0015, 0.0015, sd);
  gl_FragColor = vec4(c, 1.0);
}
"""
  }
}

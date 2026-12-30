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

  // ---- photo-frame mode (live-tunable, no rescan) ----
  /** Frame id the runtime wants drawn (null = procedural/no frame). Set on the main thread; textures follow on the GL thread. */
  @Volatile var frameWanted: String? = null
  @Volatile var frameOuterBlur = 0.75f
  @Volatile var frameEdgeBlur = 0.2f
  /** Recolour: hue degrees -180..180, saturation multiplier 0..2, lightness -0.5..0.5, strength 0..1. */
  @Volatile var hue = 0f
  @Volatile var sat = 1f
  @Volatile var light = 0f
  @Volatile var tintStrength = 1f
  /** Parallax strength 0..1.5. */
  @Volatile var moveStrength = 1f
  /** Miniature depth layers (independent zoom + shape-aware wall/shadow/edge blur). false = previous rigid frame+camera zoom. */
  @Volatile var depthOn = true
  @Volatile var dp = DepthParams()
  /** Debug: false = never use the blurred frame. */
  @Volatile var frameBlurOn = true
  /** Re-lock the AR pose to where the phone points now (calibration). */
  fun recenter() { pose?.lock() }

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
  private val recolorReq = AtomicReference<Triple<String, android.graphics.Bitmap, android.graphics.Bitmap>?>(null)
  /** Live material-colour swap of the resident frame textures (any thread; applied on the next GL tick; ignored if [id] is not resident). */
  fun swapFrame(id: String, frame: android.graphics.Bitmap, blur: android.graphics.Bitmap) { recolorReq.set(Triple(id, frame, blur)) }
  fun offerScene(a: SceneAsset) { pending.getAndSet(a)?.release() }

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

  // A FrameSet is immutable while cached. Read only its transparent aperture
  // and optional wall distance. Neither the camera nor the rendered image is read back.
  private data class FrameCoverage(
    val fs: FrameSet,
    val rimX: Float, val rimY: Float, val rimZoom: Float,
    val shiftX: Float, val shiftY: Float,
    val wallX: Float, val wallY: Float, val wallZoom: Float,
    val wallShiftX: Float, val wallShiftY: Float, val wallDepth: Float,
  ) : FrameMapping.Aperture {
    override fun contains(u: Float, v: Float): Boolean {
      val l = fs.layout
      val x = FrameMath.overlayUv(u, (l.u0+l.u1)/2, l.u1-l.u0, rimX, rimZoom, shiftX)
      val y = FrameMath.overlayUv(v, .5f, 1f/FrameMath.OVERSCAN, rimY, rimZoom, shiftY)
      if (x !in 0f..1f || y !in 0f..1f || fs.frame.isRecycled) return false
      val alpha = fs.frame.getPixel((x*(fs.frame.width-1)).toInt(), (y*(fs.frame.height-1)).toInt()) ushr 24
      if (alpha > 24) return false
      val sdf = fs.sdf
      if (sdf != null && wallDepth > 0f) {
        val wx = FrameMath.overlayUv(u, (l.u0+l.u1)/2, l.u1-l.u0, wallX, wallZoom, wallShiftX)
        val wy = FrameMath.overlayUv(v, .5f, 1f/FrameMath.OVERSCAN, wallY, wallZoom, wallShiftY)
        if (wx !in 0f..1f || wy !in 0f..1f || sdf.isRecycled) return false
        val red = (sdf.getPixel((wx*(sdf.width-1)).toInt(), (wy*(sdf.height-1)).toInt()) ushr 16) and 255
        val short = minOf(2f*l.rx, 2f*l.ry*l.h/l.w)
        if ((red/255f-.5f)*2f*DepthMath.SDF_RANGE <= short*wallDepth) return false
      }
      return true
    }
  }

  private var activeFrame: FrameSet? = null
  private var currentMapping: FrameMapping? = null
  private var mappedBand: FloatArray? = null
  @Volatile internal var guideFrame: ((FrameMapping, FloatArray?) -> Unit)? = null
  @Volatile internal var heldBand: (() -> FloatArray?)? = null
  private fun publishMapping(mapping: FrameMapping) {
    val params = heldBand?.invoke()
    if (mapping == currentMapping && mappedBand === params) return
    currentMapping = mapping
    mappedBand = params
    guideFrame?.invoke(mapping, params)
  }

  private var heldCenterY = .5f
  private var heldZoom = 1f
  private var sceneTex = 0
  // photo frame textures (sharp, blurred, mask) cached by id; a rescan of the same id never touches them
  private val frameTex = IntArray(4)      // sharp, blurred, mask, sdf (0 = none)
  private var frameId: String? = null
  private var frameLayout: FrameLayout? = null
  private var zM = 1f; private var zCx = 0.5f; private var zCy = 0.5f
  private var sceneIsFrame = false
  private var depthUnits = false           // needs 9 fragment texture units (8 + sdf)
  private val camSh = floatArrayOf(0f, 0f)
  private var wZ = 1f; private var wCx = 0.5f; private var wCy = 0.5f; private var wShX = 0f; private var wShY = 0f; private var wReveal = 1f
  private var shiftX = 0f
  private var shiftY = 0f
  private var lastFrameNs = 0L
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
    depthUnits = IntArray(1).also { glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, it, 0) }[0] >= 9
    // new GL context / surface: any old texture handle is invalid, readiness must be re-earned
    sceneTex = 0; sceneRev = -1; uploadedRev = -1; compositeRev = -1; failedRev = -1; frames = 0
    frameTex.fill(0); frameId = null; frameLayout = null; sceneIsFrame = false; shiftX = 0f; shiftY = 0f; lastFrameNs = 0L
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
      glBindFramebuffer(GL_FRAMEBUFFER, 0)
      publishMapping(FrameMapping(width,height))
      frames++
      return
    }
    val co = coordinator
    val snap = co?.snap
    val nowMs = SystemClock.elapsedRealtime()

    // --- surround texture: upload only for the current revision; drop stale/unused ones
    var trial = false
    pending.getAndSet(null)?.let { a ->
      if (snap != null && a.revision == snap.rev) { trial = uploadScene(a) } else a.release()
    }
    recolorReq.getAndSet(null)?.let { (id, f, b) ->
      if (id == frameId && frameTex[0] != 0) { glDeleteTextures(2, frameTex, 0); frameTex[0] = uploadTex(f); frameTex[1] = uploadTex(b) }
    }
    if (frameTex[0] != 0 && frameWanted == null) dropFrame()      // style switched to a procedural one
    val frameMode = frameWanted != null
    val sceneLive = if (sceneIsFrame) frameTex[0] != 0 && sceneRev != -1L else sceneTex != 0
    if (snap != null && sceneLive && sceneRev != snap.rev && snap.state == VState.SCANNING) dropScene()

    // --- optics for this output tick (monotonic time; independent of the held pose)
    var o = if (snap != null) RevealMath.sample(snap, nowMs) else Optics(1f, 1f)
    val sceneOk = sceneLive && snap != null && (sceneRev == snap.rev || snap.state == VState.REACQUIRING)
    if (!sceneOk) o = Optics(1f, 1f)     // never expose a missing or stale surround; stay frosted
    val fl = frameLayout
    val depthMode = depthOn && depthUnits && frameMode && fl != null && frameTex[3] != 0
    val depthMs = if (!sceneOk || snap == null) 0f else if (snap.state == VState.REVEALING) (nowMs - snap.t.revealStartMs).toFloat() else 1e6f
    if (depthMode && sceneOk && snap?.state == VState.REVEALING) o = Optics(o.scale, DepthMath.value(dp.blur, depthMs) / DepthMath.BLUR_START_PX)   // 34 px -> 0, independent of the camera zoom
    // AR hold zone: sharp inside safeDeg of the locked pose, blurs out completely by limitDeg (coordinator rescans past it)
    val held = sceneOk && (snap?.state == VState.REVEALING || snap?.state == VState.FOCUSED)
    val pz = if (held) pose else null
    if (pz != null && co != null) o = Optics(o.scale, maxOf(o.defocus, RevealMath.smoothstep(co.cfg.safeDeg, co.cfg.limitDeg, pz.tilt)))
    // spatial-scene parallax: aim offset as a fraction of the safe zone, near-surround shifts most, the live hole never moves
    val safe = co?.cfg?.safeDeg ?: 15f
    parX = if (pz != null) (pz.yaw / safe).coerceIn(-1.5f, 1.5f) * PARALLAX * depth else 0f
    parY = if (pz != null) (pz.pitch / safe).coerceIn(-1.5f, 1.5f) * PARALLAX * depth else 0f

    val fScale = co?.cfg?.scale ?: 0.60f
    // frame parallax: pose offset as a fraction of the safe zone -> soft-clamped shift inside the frame's reserve, smoothed on this thread
    if (frameMode && fl != null) {
      val dt = if (lastFrameNs == 0L) 0f else ((nowNs - lastFrameNs) / 1e9f).coerceAtMost(0.1f)
      lastFrameNs = nowNs
      val vw = fl.u1 - fl.u0; val vh = 1f / FrameMath.OVERSCAN
      val tx = if (pz != null) FrameMath.shift((pz.yaw / safe).coerceIn(-1.5f, 1.5f), FrameMath.reserve((fl.u0 + fl.u1) / 2, vw), moveStrength, FrameMath.SIGN_X) else 0f
      val ty = if (pz != null) FrameMath.shift((pz.pitch / safe).coerceIn(-1.5f, 1.5f), FrameMath.reserve(0.5f, vh), moveStrength, FrameMath.SIGN_Y) else 0f
      val tau = if (depthMode) DepthMath.PARALLAX_TAU else PARALLAX_TAU
      shiftX = FrameMath.smooth(shiftX, tx, dt, tau); shiftY = FrameMath.smooth(shiftY, ty, dt, tau)
    }
    // frame zoom-out: photo + frame pull back together from the aperture centre (see FrameMath.revealZoom)
    zM = 1f; zCx = 0.5f; zCy = 0.5f
    if (frameMode && fl != null) {
      val fvx = fl.u1 - fl.u0; val fvy = 1f / FrameMath.OVERSCAN
      val ms = FrameMath.revealZoomStart(fl.rx, fl.ry, fvx, fvy)
      zM = FrameMath.revealZoom(o.scale, fScale, ms)
      zCx = FrameMath.zoomCentre(zM, ms, 0.5f + (fl.cx - (fl.u0 + fl.u1) / 2) / fvx)
      zCy = FrameMath.zoomCentre(zM, ms, 0.5f + (fl.cy - 0.5f) / fvy)
    }
    var camZ = zM; var camCx = zCx; var camCy = zCy
    camSh[0] = 0f; camSh[1] = 0f
    if (depthMode && fl != null) {
      // Layers zoom independently about the aperture centre (output space); at the end every layer is its neutral crop.
      val fvx = fl.u1 - fl.u0; val fvy = 1f / FrameMath.OVERSCAN
      val ax = 0.5f + (fl.cx - (fl.u0 + fl.u1) / 2) / fvx; val ay = 0.5f + (fl.cy - 0.5f) / fvy
      val apW = 2f * fl.rx / fvx
      val capW = DepthMath.PARALLAX_CAP * minOf(2f * fl.rx, 2f * fl.ry * fl.h / fl.w)
      zM = DepthMath.value(dp.rim, depthMs); zCx = DepthMath.anchorCentre(zM, ax); zCy = DepthMath.anchorCentre(zM, ay)
      wZ = DepthMath.value(dp.wall, depthMs); wCx = DepthMath.anchorCentre(wZ, ax); wCy = DepthMath.anchorCentre(wZ, ay)
      wReveal = DepthMath.revealMul(DepthMath.progress(dp.wall, depthMs))
      wShX = DepthMath.wallShift(shiftX, capW); wShY = DepthMath.wallShift(shiftY, capW * fl.w / fl.h)
      val tr = DepthMath.camTravel(apW)
      camZ = DepthMath.cameraCover(tr) * DepthMath.value(dp.cam, depthMs)
      camCx = DepthMath.anchorCentre(camZ, ax); camCy = DepthMath.anchorCentre(camZ, ay)
      camSh[0] = DepthMath.camShift(-shiftX / fvx, tr); camSh[1] = DepthMath.camShift(-shiftY / fvy, tr)
    }
    if (trial) {
      // trial composite: the full scene visible, through the real shader path, before any reveal may start
      while (glGetError() != GL_NO_ERROR) { }
      val cs = camSh.copyOf(); camSh.fill(0f)
      if (frameMode) composePass(fScale, true, fScale, 1f, 0.5f, 0.5f) else composePass(1f / sceneScale, true)
      cs.copyInto(camSh)
      if (glGetError() == GL_NO_ERROR) compositeRev = sceneRev else failedRev = sceneRev
    }
    if (frameMode) composePass(o.scale, sceneOk, fScale, camZ, camCx, camCy) else composePass(o.scale, sceneOk)

    // --- frosted blur from cached downsampled levels (skipped when sharp)
    val f = if (o.defocus < 0.003f) 0f else o.defocus * levels
    if (f > 0f || depthMode) {      // depth keeps a persistent camera edge blur, so the levels are always needed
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
      val drawFrame = frameMode && fl != null && frameTex[0] != 0
      glUniform1f(p.u("uFr"), if (drawFrame) 1f else 0f)
      if (drawFrame) {
        bindTex(p, "fS", 5, frameTex[0]); bindTex(p, "fB", 6, frameTex[1]); bindTex(p, "fM", 7, frameTex[2])
        glUniform2f(p.u("uFc"), (fl.u0 + fl.u1) / 2, 0.5f)
        glUniform2f(p.u("uFv"), fl.u1 - fl.u0, 1f / FrameMath.OVERSCAN)
        glUniform2f(p.u("uFsh"), shiftX, shiftY)
        glUniform2f(p.u("uZc"), zCx, zCy)
        glUniform1f(p.u("uZ"), zM)
        glUniform4f(p.u("uAp"), fl.cx, fl.cy, fl.rx, fl.ry)
        val on = if (frameBlurOn) 1f else 0f
        glUniform2f(p.u("uBl"), frameOuterBlur.coerceIn(0f, 1f) * on, frameEdgeBlur.coerceIn(0f, 1f) * on)
        val st = tintStrength.coerceIn(0f, 1f)
        val tintOn = st > 0f && (hue != 0f || sat != 1f || light != 0f)
        glUniform4f(p.u("uTint"), Math.toRadians(hue.toDouble()).toFloat(), sat.coerceIn(0f, 2f), light.coerceIn(-0.5f, 0.5f), if (tintOn) st else 0f)
        glUniform1f(p.u("uDp"), if (depthMode) 1f else 0f)
        if (depthMode) {
          val d = dp; val ps = minOf(width, height) / 720f
          val apShort = minOf(2f * fl.rx, 2f * fl.ry * fl.h / fl.w)
          val capW = DepthMath.PARALLAX_CAP * apShort
          bindTex(p, "fD", 8, frameTex[3])
          glUniform1f(p.u("uWz"), wZ); glUniform2f(p.u("uWc"), wCx, wCy); glUniform2f(p.u("uWsh"), wShX, wShY)
          glUniform4f(p.u("uDa"), d.wallDepth, 0.5f * d.edgeBlurPx * ps, d.edgeFall, capW / apShort + 0.02f)
          glUniform4f(p.u("uDb"), d.contact, d.contactFall, d.vignette, d.vignetteFall)
          glUniform4f(p.u("uDc"), apShort, fl.w.toFloat() / fl.h, wReveal, DepthMath.rimBlend(d.rimDefocusPx, fl.u1 - fl.u0) * on)
        }
      }
    }
    glActiveTexture(GL_TEXTURE0)

    if (guideFrame != null) {
      val opening = if (frameMode) activeFrame?.let {
        FrameCoverage(it, zCx,zCy,zM,shiftX,shiftY,wCx,wCy,wZ,wShX,wShY,if (depthMode) dp.wallDepth else 0f)
      } else null
      publishMapping(if (frameMode) {
        FrameMapping(width,height,camCx-camSh[0],heldCenterY-camSh[1],heldZoom,GLASS_K,opening)
      } else FrameMapping.surround(width,height,heldZoom,heldCenterY,GLASS_K))
    }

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

  private fun uploadTex(b: android.graphics.Bitmap): Int {
    val t = IntArray(1); glGenTextures(1, t, 0)
    glActiveTexture(GL_TEXTURE0)
    glBindTexture(GL_TEXTURE_2D, t[0])
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0)       // premultiplied bitmaps upload premultiplied
    return t[0]
  }

  /** Frame: same id = already resident, just ack. Different id = upload the new trio, then swap atomically (old stays drawn until then). */
  private fun uploadFrame(a: SceneAsset, fs: FrameSet): Boolean {
    while (glGetError() != GL_NO_ERROR) { }
    if (frameId != fs.id || frameTex[0] == 0) {
      val nt = IntArray(4)
      nt[0] = uploadTex(fs.frame); nt[1] = uploadTex(fs.blur); nt[2] = uploadTex(fs.mask); nt[3] = fs.sdf?.let { uploadTex(it) } ?: 0
      if (glGetError() != GL_NO_ERROR) { glDeleteTextures(4, nt, 0); failedRev = a.revision; return false }
      if (frameTex[0] != 0) glDeleteTextures(4, frameTex, 0)
      nt.copyInto(frameTex); frameId = fs.id; frameLayout = fs.layout
      activeFrame = fs
    }
    if (sceneTex != 0) { glDeleteTextures(1, intArrayOf(sceneTex), 0); sceneTex = 0 }
    sceneIsFrame = true; sceneRev = a.revision; sceneScale = a.finalScale
    uploadedRev = a.revision
    return true
  }

  /** @return true if the texture is uploaded (a trial composite should follow). */
  private fun uploadScene(a: SceneAsset): Boolean {
    a.frame?.let { return uploadFrame(a, it) }
    sceneIsFrame = false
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

  private fun dropFrame() {
    if (frameTex[0] != 0) glDeleteTextures(4, frameTex, 0)
    frameTex.fill(0); frameId = null; frameLayout = null
    if (sceneIsFrame) { sceneIsFrame = false; sceneRev = -1 }
  }

  private fun dropScene() {
    if (sceneIsFrame) { sceneRev = -1; return }       // frame textures stay resident (a rescan of the same frame must not re-upload)
    if (sceneTex != 0) { glDeleteTextures(1, intArrayOf(sceneTex), 0); sceneTex = 0 }
    sceneRev = -1
  }

  /** Scene + live composite with refraction, into the full-size [cf] FBO. */
  private fun composePass(scale: Float, hasScene: Boolean, frameFinalScale: Float = 0f, fzm: Float = 1f, fzx: Float = 0.5f, fzy: Float = 0.5f) {
    val frame = frameFinalScale > 0f
    val s = if (hasScene && !frame) sceneScale else 0.60f
    val z = if (frame) fzm else scale / s
    val zStart = 1f / s
    val k = ((z - 1f) / (zStart - 1f)).coerceIn(0f, 1f)
    val cy = SceneGeometry.centerY(s)
    val centerY = if (frame) fzy else cy + (0.5f - cy) * k
    val aspect = width.toFloat() / height
    // A trial composite may precede the real pass. Only the last pass is published.
    heldCenterY = centerY
    heldZoom = if (frame) z else z*s
    pass(compose, cf[0], width, height) {
      val p = compose
      bindTex(p, "uLive", 0, previousTexId)
      glUniform1f(p.u("uFrame"), if (frame) 1f else 0f)
      if (hasScene && !frame) bindTex(p, "uScene", 1, sceneTex)
      glUniform2f(p.u("uC"), SceneGeometry.CX, cy)
      glUniform2f(p.u("uCz"), if (frame) fzx else 0.5f, centerY)
      glUniform1f(p.u("uS"), s)
      glUniform1f(p.u("uZ"), z)
      glUniform1f(p.u("uAspect"), aspect)
      glUniform1f(p.u("uK"), GLASS_K)
      glUniform1f(p.u("uR2Max"), 0.25f * aspect * aspect + 0.25f)
      glUniform1f(p.u("uHas"), if (hasScene && !frame) 1f else 0f)
      glUniform2f(p.u("uCamSh"), camSh[0], camSh[1])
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
    activeFrame = null
    currentMapping = null
    mappedBand = null
    if (::compose.isInitialized) { for (p in listOf(compose, blur, fin, copy, down)) glDeleteProgram(p.id) }
    for (i in 0 until levels) {
      glDeleteFramebuffers(1, tf[i], 0); glDeleteRenderbuffers(1, tr[i], 0); glDeleteTextures(1, tt[i], 0)
      glDeleteFramebuffers(1, oF[i], 0); glDeleteRenderbuffers(1, oR[i], 0); glDeleteTextures(1, ot[i], 0)
    }
    glDeleteFramebuffers(1, cf, 0); glDeleteRenderbuffers(1, cr, 0); glDeleteTextures(1, ct, 0)
    glDeleteFramebuffers(1, sf, 0); glDeleteRenderbuffers(1, sr, 0); glDeleteTextures(1, st, 0)
    glDeleteFramebuffers(1, rf, 0); glDeleteRenderbuffers(1, rr, 0); glDeleteTextures(1, rt, 0)
    dropFrame(); dropScene()
    pending.getAndSet(null)?.release()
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
    /** Frame parallax smoothing time constant, seconds. */
    private const val PARALLAX_TAU = 0.08f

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
uniform vec2 uPar; uniform float uFrame; uniform vec2 uCamSh;
varying vec2 v;
void main() {
  vec2 o = vec2(v.x, 1.0 - v.y);
  vec2 d = o - 0.5;
  vec2 da = d * vec2(uAspect, 1.0);
  float f = 1.0 + uK * (dot(da, da) - uR2Max);      // <= 1 everywhere: pulls samples inward, never out of the picture
  vec2 op = 0.5 + d * f;
  if (uFrame > 0.5) {                                // photo-frame mode: live fills the window; rigid zoom-out about uCz (shared with the frame lookup in FINAL_FRAG)
    vec2 fl = uCz + (op - 0.5) / uZ - uCamSh;       // camera layer: own zoom + small synthetic parallax (uCamSh = 0 without depth)
    gl_FragColor = vec4(texture2D(uLive, vec2(fl.x, 1.0 - fl.y)).rgb, 1.0);
    return;
  }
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
uniform sampler2D fS; uniform sampler2D fB; uniform sampler2D fM;
uniform float uF, uD, uAspect, uFr;
uniform vec2 uFc, uFv, uFsh, uBl, uZc;
uniform float uZ;
uniform vec4 uAp, uTint;
uniform sampler2D fD;
uniform float uDp, uWz;
uniform vec2 uWc, uWsh;
uniform vec4 uDa, uDb, uDc;   // Da: wallDepth, edge sigma px, edge fall, hide | Db: contact, fall, vignette, fall | Dc: apShort, W/h, reveal, rimBlend
varying vec2 v;
vec3 rgb2hsv(vec3 c) {
  vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
  vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
  vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
  float d = q.x - min(q.w, q.y);
  return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + 1e-10)), d / (q.x + 1e-10), q.x);
}
vec3 hsv2rgb(vec3 c) {
  vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
  vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
  return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}
// premultiplied frame sample -> recoloured by mask m (straight colour in, premultiplied out)
vec4 recolor(vec4 pm, float m) {
  if (uTint.w <= 0.0) return pm;
  vec3 rgb = pm.rgb / max(pm.a, 1e-3);
  vec3 hsv = rgb2hsv(clamp(rgb, 0.0, 1.0));
  hsv.x = fract(hsv.x + uTint.x / 6.2831853);
  hsv.y = clamp(hsv.y * uTint.y, 0.0, 1.0);
  hsv.z = clamp(hsv.z + uTint.z, 0.0, 1.0);
  rgb = mix(rgb, hsv2rgb(hsv), m * uTint.w);
  return vec4(rgb * pm.a, pm.a);
}
const float DR = 0.2;                                             // SDF range, frame widths (DepthMath.SDF_RANGE)
float sig2f(float s) { return s < 6.4 ? s / 6.4 : min(4.0, 1.0 + log2(s / 6.4)); }   // DepthMath.sigmaToF
void main() {
  vec2 o = vec2(v.x, 1.0 - v.y);
  bool dep = uFr > 0.5 && uDp > 0.5;
  vec2 fw = vec2(0.0); vec3 sdv = vec3(0.5); float dw = 1.0, dIn = 1.0, f = uF;
  if (dep) {
    // wall layer: own zoom + pose shift; dw = signed distance inside the opening (aperture short-side units), dIn = inside the recessed inner boundary
    fw = uFc + (uWc + (o - 0.5) / uWz - 0.5) * uFv + uWsh;
    sdv = texture2D(fD, fw).rgb;
    dw = (sdv.r - 0.5) * 2.0 * DR / uDc.x;
    dIn = dw - uDa.x;
    f = max(f, sig2f(uDa.y * (1.0 - smoothstep(0.0, uDa.z, dIn))));   // camera inner-edge blur: max with transition/hold blur, never stacked
  }
  vec3 c;
  if (f < 1.0) c = mix(texture2D(s0, v).rgb, texture2D(s1, v).rgb, f);
  else if (f < 2.0) c = mix(texture2D(s1, v).rgb, texture2D(s2, v).rgb, f - 1.0);
  else if (f < 3.0) c = mix(texture2D(s2, v).rgb, texture2D(s3, v).rgb, f - 2.0);
  else c = mix(texture2D(s3, v).rgb, texture2D(s4, v).rgb, f - 3.0);
  c = mix(c, vec3(0.88, 0.90, 0.93), 0.14 * uD);                 // frosted-glass lift
  vec2 da = (o - 0.5) * vec2(uAspect, 1.0);
  c *= 1.0 - 0.14 * smoothstep(0.30, 0.62, length(da));            // gentle vignette (scene only)
  if (dep) {
    float contact = uDb.x * uDc.z * exp(-max(dIn, 0.0) / uDb.y);
    float vig = uDb.z * uDc.z * (1.0 - smoothstep(0.0, uDb.w, dIn));
    c *= clamp((1.0 - contact) * (1.0 - vig), 0.0, 1.0);          // contact shadow + aperture vignette on the camera only
    // inner wall: rim material projected along the SDF normal, shaded by depth and a fixed upper-left key; extends [hide] under the rim
    vec2 nr = sdv.gb * 2.0 - 1.0; nr /= max(length(nr), 1e-3);
    vec2 pe = fw - vec2(nr.x, nr.y * uDc.y) * (max(dw, 0.0) * uDc.x + 0.012);
    vec4 w1 = texture2D(fS, pe);
    if (w1.a < 0.9) { pe = fw - vec2(nr.x, nr.y * uDc.y) * (max(dw, 0.0) * uDc.x + 0.045); w1 = texture2D(fS, pe); }   // frayed edge: step further out to solid material
    vec4 wr = recolor(w1, texture2D(fM, pe).r);
    float lit = 0.75 + 0.25 * dot(nr, vec2(-0.5, -0.85));
    vec3 wc = wr.rgb / max(wr.a, 0.5) * mix(0.95, 0.35, clamp(dw / max(uDa.x, 1e-3), 0.0, 1.0)) * lit;
    float wa = (1.0 - smoothstep(uDa.x * 0.75, uDa.x, dw)) * smoothstep(-uDa.w - 0.02, -uDa.w, dw);
    c = mix(c, wc, wa);
  }
  if (uFr > 0.5) {
    // frame: top-down uv with neutral view + parallax shift (bitmap rows are top-down, so no v flip here)
    vec2 fu = uFc + (uZc + (o - 0.5) / uZ - 0.5) * uFv + uFsh;
    float ad = length((fu - uAp.xy) / uAp.zw);
    float b = mix(dep ? uDc.w : uBl.y, uBl.x, smoothstep(1.0, 1.8, ad));
    vec3 mk = texture2D(fM, fu).rgb;
    vec4 fg = mix(recolor(texture2D(fS, fu), mk.r), recolor(texture2D(fB, fu), mk.g), b);
    c = fg.rgb + c * (1.0 - fg.a);
  }
  vec2 dm = vec2(min(o.x, 1.0 - o.x), min(o.y, 1.0 - o.y) / uAspect);   // distance to nearest edge, in width units
  float edge = min(dm.x, dm.y);
  c *= 1.0 - 0.26 * (1.0 - smoothstep(0.0, 0.040, edge));          // glass thickness at the rim
  vec2 hs = vec2(0.5, 0.5 / uAspect);
  vec2 pp = abs((o - 0.5) * vec2(1.0, 1.0 / uAspect)) - (hs - 0.010);
  float sd = length(max(pp, 0.0)) - 0.010;                          // rounded rect, radius ~1% of width
  c *= 1.0 - smoothstep(-0.0015, 0.0015, sd);
  gl_FragColor = vec4(c, 1.0);
}
"""
  }
}

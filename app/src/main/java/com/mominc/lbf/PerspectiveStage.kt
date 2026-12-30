package com.mominc.lbf

import android.content.res.AssetManager
import android.opengl.GLES20.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.max

/**
 * Phase 2 + 3 SceneStage (docs/MINIATURE_PERSPECTIVE_PLAN.md sections 5, 6): depth mesh rendered from a virtual camera that
 * orbits up around a pivot, with a coverage-driven controller. GL-THREAD ONLY. Wiring: docs/PERSPECTIVE_MESH_WIRING.md.
 *
 * Flow per [process]: pass through when [PerspectiveFlags.depthMesh] is off / no live depth / VTF unsupported / ladder at Q1;
 * else pivot readback -> controller (<= 3 low-res candidate renders) -> full mesh render -> tiny-hole fill -> coverage check
 * (drops to identity at once if a lifted frame fails it). Mesh work is skipped entirely when the flag is off.
 * Memory: two full-size RGBA targets + one 16-bit depth buffer (~21 MB at 1080x1920) + a few KB of probe targets.
 * ponytail: up to 5 tiny sync readbacks (<= ~8 KB each) per fresh pose; PBOs if profiling says the stalls matter.
 * Phase 5 (PerspectiveFlags.surfaceCache, Q3): a rolling keyframe cache (PerspectiveCache.kt) drawn ONLY into pixels the live mesh left
 * invalid; its coverage feeds the lift controller. Cache GL objects exist only while the flag is on; any cache failure disables the
 * cache alone (live mesh continues). Design + ceilings: docs/PERSPECTIVE_DECISIONS.md "Phase 5".
 * UNVERIFIED on device.
 */
class PerspectiveStage(
  private val assets: AssetManager,
  private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : SceneStage {

  /** Android thermal throttling flag, set from the UI thread (PowerManager thermal status >= MODERATE). */
  @Volatile var thermal = false
  /** Visible interior of the container, normalised, bottom-left origin. Default = full frame. */
  @Volatile var aperture: Aperture = Aperture.FULL

  val ladder = QualityLadder()
  val controller = LiftController()
  private val camera = VirtualCamera()
  private val camCache = VirtualCamera(CacheConst.CACHE_TRANSLATION_CAP)
  /** Top-down button path: translation cap that allows exactly 15 degrees (TopDownConst). The legacy Diag lift keeps the 8.6 degree camera. */
  private val camTd = VirtualCamera(TopDownConst.CAP)
  /** Readiness prober while the corrected view is not applied: same controller, result only reported, never rendered. */
  private val prep = LiftController()
  private var latchSerial = -1
  private var latchedDepth = Float.NaN
  private var zoom = 1f
  private var tick = 0
  private var lastLogMs = 0L
  private val qBuf = FloatArray(4)
  /** Camera whose cap/solve is in force this frame (the cache raises the translation cap only while it backs the view). */
  private var solveCam = camera
  private val pivot = PivotEstimator()
  private val meter = CoverageMeter(LOW_W * LOW_H_MAX)

  override var coverage = 1f
    private set

  // ---- status for the Diag panel (written on the GL thread, read anywhere)
  @Volatile private var pitchDeg = 0f
  @Volatile private var note = "idle"
  /** "pitch 31 lift 6.2/8.1 (cap 8.6) cov 99% grid 128 Q2 p95 3.1ms probes 1" */
  val status: String get() =
    "$note pitch ${"%.0f".format(pitchDeg)} lift ${"%.1f".format(controller.applied)}/${"%.1f".format(controller.desired)} (cap ${"%.1f".format(solveCam.maxLiftDeg)}) " +
      "cov ${(coverage * 100).toInt()}% grid ${ladder.grid} ${ladder.quality} p95 ${"%.1f".format(ladder.p95)}ms probes ${controller.probes}" +
      if (PerspectiveFlags.surfaceCache) " " + cacheStatus() else ""
  /** "cache 3/8 conf 41% fill 2% mem 3.9MB" (+ note when suppressed / off-tier / broken) */
  private fun cacheStatus(): String =
    "cache ${cache.count}/${cache.maxSlots} conf ${(cache.meanConfirmed * 100).toInt()}% fill ${(fillFrac * 100).toInt()}% mem ${"%.1f".format(cacheBytes / 1048576f)}MB" +
      (if (cacheBroken != null) " broken: $cacheBroken" else if (cache.suppressed) " motion" else if (!ladder.cacheOn) " off-tier" else "")

  // ---- GL objects
  private class Prog(val id: Int) {
    private val cache = HashMap<String, Int>()
    fun u(n: String) = cache.getOrPut(n) { glGetUniformLocation(id, n) }
    fun a(n: String) = glGetAttribLocation(id, n)
  }
  private class Target(val w: Int, val h: Int, depth: Boolean, linear: Boolean) {
    val fbo: Int; val tex: Int; val rb: Int
    init {
      val t = IntArray(1); val f = IntArray(1); val r = IntArray(1)
      glGenTextures(1, t, 0); glBindTexture(GL_TEXTURE_2D, t[0])
      glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
      val f2 = if (linear) GL_LINEAR else GL_NEAREST
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f2); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f2)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
      glGenFramebuffers(1, f, 0); glBindFramebuffer(GL_FRAMEBUFFER, f[0])
      glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t[0], 0)
      if (depth) {
        glGenRenderbuffers(1, r, 0); glBindRenderbuffer(GL_RENDERBUFFER, r[0])
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT16, w, h)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, r[0])
      }
      val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
      glBindFramebuffer(GL_FRAMEBUFFER, 0)
      fbo = f[0]; tex = t[0]; rb = r[0]
      if (st != GL_FRAMEBUFFER_COMPLETE) { free(); throw IllegalStateException("fbo ${w}x$h incomplete 0x${Integer.toHexString(st)}") }
    }
    fun free() {
      glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(1, intArrayOf(tex), 0)
      if (rb != 0) glDeleteRenderbuffers(1, intArrayOf(rb), 0)
    }
  }

  private var vtfOk = true
  private var failed: String? = null
  private var meshProg: Prog? = null; private var fillProg: Prog? = null; private var probeProg: Prog? = null
  private var meshTarget: Target? = null; private var outTarget: Target? = null
  private var lowTarget: Target? = null; private var pivotTarget: Target? = null
  private var vbo = 0; private var ibo = 0; private var indexCount = 0
  private var gridLongest = 0; private var gridW = 0; private var gridH = 0; private var gridNx = 0; private var gridNy = 0
  private var w = 0; private var h = 0
  private var lowH = 0; private var pivH = 0
  private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
    put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
  }
  private val readBuf: ByteBuffer = ByteBuffer.allocateDirect(LOW_W * LOW_H_MAX * 4).order(ByteOrder.nativeOrder())
  private val readArr = ByteArray(LOW_W * LOW_H_MAX * 4)
  private val dims = IntArray(2)

  // ---- per-frame scratch (no allocation in process())
  private val matId = FloatArray(16).also { VirtualCamera.identity(it) }
  private val matLift = FloatArray(16)
  private val pivotCam = FloatArray(3)
  private val upCam = FloatArray(3)
  private val k = FloatArray(4)
  private var epoch = Int.MIN_VALUE
  private var lastMeta: FrameMeta? = null

  // ---- Phase 5 surface cache (GL objects are created lazily on the first keyframe and freed when the flag goes off)
  /** Rebuilt on [init] (slot cap depends on the size); bookkeeping only, no GL. */
  var cache = SurfaceCache()
    private set
  private class KeySlotGl(val key: Target, val maskA: Target, val maskB: Target) {
    var cur = 0                                  // which mask holds the live state; the other is the agreement pass output
    val mask get() = if (cur == 0) maskA else maskB
    val spare get() = if (cur == 0) maskB else maskA
    fun free() { key.free(); maskA.free(); maskB.free() }
  }
  private val slotGl = arrayOfNulls<KeySlotGl>(CacheConst.SLOTS)
  private var kfProg: Prog? = null; private var agreeProg: Prog? = null; private var statsProg: Prog? = null
  private var cacheProg: Prog? = null; private var compProg: Prog? = null; private var unionProg: Prog? = null
  private var statTarget: Target? = null; private var lowCache: Target? = null; private var lowUnion: Target? = null
  private var kw = 0; private var kh = 0
  private var cacheBroken: String? = null
  private var cacheActive = false
  private var orderN = 0
  private var cacheBytes = 0L
  private var fillFrac = 0f
  private var fillTick = 0
  private var liveCov = 0f
  private var sampleFill = false
  private var haveLive = false
  private val order = IntArray(CacheConst.SLOTS)
  private val relM = FloatArray(16); private val keyM = FloatArray(16)

  override fun init(width: Int, height: Int) {
    releaseGl()
    w = width; h = height
    failed = null
    val n = IntArray(1)
    glGetIntegerv(GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS, n, 0)
    vtfOk = n[0] > 0
    if (!vtfOk) { note = "no vertex texture fetch: stage disabled"; coverage = 0f; return }
    try {
      meshProg = Prog(build("perspective_mesh.vert", "perspective_mesh.frag"))
      fillProg = Prog(build("perspective_quad.vert", "perspective_fill.frag"))
      probeProg = Prog(build("perspective_quad.vert", "perspective_probe.frag"))
      meshTarget = Target(w, h, depth = true, linear = false)
      outTarget = Target(w, h, depth = false, linear = true)
      lowH = (LOW_W * h.toFloat() / w).toInt().coerceIn(8, LOW_H_MAX)
      pivH = (PIV_W * h.toFloat() / w).toInt().coerceIn(8, 128)
      lowTarget = Target(LOW_W, lowH, depth = true, linear = false)
      pivotTarget = Target(PIV_W, pivH, depth = false, linear = false)
      val b = IntArray(2); glGenBuffers(2, b, 0); vbo = b[0]; ibo = b[1]
      gridLongest = 0
      initCacheSizing()
      note = "ready"
    } catch (e: Exception) { fail(e) }
  }

  override fun release() { releaseGl(); controller.reset(); pivot.reset() }

  override fun contextLost() {
    meshProg = null; fillProg = null; probeProg = null
    meshTarget = null; outTarget = null; lowTarget = null; pivotTarget = null
    vbo = 0; ibo = 0; gridLongest = 0
    kfProg = null; agreeProg = null; statsProg = null; cacheProg = null; compProg = null; unionProg = null
    statTarget = null; lowCache = null; lowUnion = null
    java.util.Arrays.fill(slotGl, null); cacheBytes = 0; cache.clear()
  }

  private fun releaseGl() {
    // deleting names from a dead context is harmless
    meshProg?.let { glDeleteProgram(it.id) }; fillProg?.let { glDeleteProgram(it.id) }; probeProg?.let { glDeleteProgram(it.id) }
    meshProg = null; fillProg = null; probeProg = null
    meshTarget?.free(); outTarget?.free(); lowTarget?.free(); pivotTarget?.free()
    meshTarget = null; outTarget = null; lowTarget = null; pivotTarget = null
    if (vbo != 0) { glDeleteBuffers(2, intArrayOf(vbo, ibo), 0); vbo = 0; ibo = 0 }
    gridLongest = 0
    freeCacheGl()
  }

  private fun fail(e: Exception) {
    failed = e.message ?: e.javaClass.simpleName
    note = "disabled: $failed"; coverage = 0f
    android.util.Log.w("LBF", "perspective stage disabled: $failed")
    releaseGl()
  }

  private fun passThrough(src: Int, why: String, cov: Float = 1f): Int {
    controller.reset(); pivot.reset(); cache.clear(); lastMeta = null; coverage = cov; note = why
    return src
  }

  override fun process(srcTex: Int, width: Int, height: Int, meta: FrameMeta?): Int {
    if (!PerspectiveFlags.surfaceCache && cacheBytes > 0) freeCacheGl()   // flag off: give the cache memory back
    if (!PerspectiveFlags.meshOn) return passThrough(srcTex, "off")
    if (!vtfOk) return tdBlind(srcTex, meta, "no VTF", 0f)
    if (failed != null) return tdBlind(srcTex, meta, "disabled", 0f)
    if (width != w || height != h) init(width, height) // size change: rebuild targets (also re-checks VTF)
    if (!vtfOk || failed != null) return tdBlind(srcTex, meta, "disabled", 0f)
    val t0 = clockMs()
    ladder.setCache(PerspectiveFlags.surfaceCache && cacheBroken == null)
    ladder.tick(t0, thermal)
    if (!ladder.meshOn) return tdBlind(srcTex, meta, if (thermal) "thermal" else "Q1")
    if (meta == null || !meta.tracking || !meta.depthLive || DepthStaleness.isStale(meta.depthAgeMs)) return tdBlind(srcTex, meta, "no depth")
    return try { render(srcTex, meta, t0) } catch (e: Exception) { fail(e); srcTex }
  }

  /** Top-down wanted but the mesh cannot run (VTF / thermal / Q1 / no depth): plain camera, and the controller is told geometry is NOT available. */
  private fun tdBlind(src: Int, meta: FrameMeta?, why: String, cov: Float = 1f): Int {
    val td = PerspectiveFlags.topDown
    if (td != null && !PerspectiveFlags.virtualLift && meta != null) publish(td, meta, td.generation, 0f, 0f)
    return passThrough(src, why, cov)
  }

  private fun publish(td: TopDownController, meta: FrameMeta, gen: Int, depthFraction: Float, reproj: Float) {
    val c = meta.cameraToWorld
    Quat.fromMatrix(c, qBuf)
    td.update(TdSample(meta.timestampNs, qBuf[0], qBuf[1], qBuf[2], qBuf[3], if (meta.tracking) c[12] else Float.NaN, if (meta.tracking) c[13] else Float.NaN, if (meta.tracking) c[14] else Float.NaN,
      meta.tracking, meta.depthAgeMs, depthFraction, reproj, gen))
  }

  private fun render(src: Int, meta: FrameMeta, t0: Long): Int {
    if (meta.sessionEpoch != epoch) { epoch = meta.sessionEpoch; controller.reset(); pivot.reset(); cache.clear() }
    ensureMesh(ladder.grid)
    val sx = w.toFloat() / meta.outW; val sy = h.toFloat() / meta.outH
    k[0] = meta.fx * sx; k[1] = meta.fy * sy; k[2] = meta.cx * sx; k[3] = meta.cy * sy
    lastMeta = meta
    pitchDeg = PitchPolicy.pitchDeg(meta.cameraToWorld, meta.upWorld)

    var liftNow = 0f
    VirtualCamera.identity(matLift)
    zoom = 1f
    val td = PerspectiveFlags.topDown?.takeIf { !PerspectiveFlags.virtualLift }     // button path; the Diag "Virtual lift" toggle keeps the legacy path
    val tdGen = td?.generation ?: 0
    var havePivot = false
    var pz = Float.NaN
    if (PerspectiveFlags.virtualLift || td != null) {
      readPivot(src)
      havePivot = pivot.valid
      pz = pivot.depth
      if (td != null && td.anchorSerial != latchSerial) {       // a new centre was committed: latch its pivot, refresh the depth focus distance once
        latchSerial = td.anchorSerial; latchedDepth = if (pivot.valid) pivot.depth else Float.NaN; PerspectiveFlags.focusEpoch++
      }
      if (td != null && td.applyView && !latchedDepth.isNaN()) pz = latchedDepth
      if (havePivot) {
        VirtualCamera.pivotPoint(pz, w, h, k[0], k[1], k[2], k[3], pivotCam)
        VirtualCamera.upInCamera(meta.cameraToWorld, meta.upWorld, upCam)
      }
    }
    // Phase 5: keyframe cache (agreement + insertion + eviction); the lift controller then sees COMBINED coverage
    cacheActive = false; orderN = 0
    if (PerspectiveFlags.surfaceCache && ladder.cacheOn) cacheActive = cachePrepare(src, meta, havePivot)
    else if (cache.count > 0) cache.clear()
    solveCam = if (cacheActive) camCache else if (td != null) camTd else camera
    var reproj = 1f
    if (td != null) {
      val want = TopDownPolicy.liftDeg(pitchDeg)
      val safe = meta.tracking && havePivot && !thermal
      controller.smoothMs = 300f
      // while the corrected view is not applied, a cheap prober (every 3rd pose) measures what lift the geometry would support
      if (!td.applyView && ++tick % 3 == 0) prep.update(t0, safe, want, solveCam.maxLiftDeg, probe.also { it.src = src })
      liftNow = controller.update(t0, safe, if (td.applyView) want else 0f, solveCam.maxLiftDeg, probe.also { it.src = src })
      reproj = if (want < LiftController.MIN_LIFT) 1f else ((if (td.applyView) controller.target else prep.target) / want).coerceIn(0f, 1f)
      if (!safe) reproj = 0f
      if (liftNow > 0f) liftNow = solveCam.solve(liftNow, pivotCam, upCam, matLift)
    } else if (PerspectiveFlags.virtualLift) {
      liftNow = controller.update(t0, meta.tracking && havePivot && !thermal, PitchPolicy.liftDeg(pitchDeg), solveCam.maxLiftDeg, probe.also { it.src = src })
      if (liftNow > 0f) liftNow = solveCam.solve(liftNow, pivotCam, upCam, matLift)
    } else controller.reset()
    zoom = if (liftNow > 0f) cropZoomFor(matLift, pz) else 1f

    renderFull(src, if (liftNow > 0f) matLift else matId)
    var cov = measureOutput()
    if (liftNow > 0f && (cov < controller.stay || !meter.centralOk)) {
      // a lifted frame that is broken is never shown, however smooth the controller wanted to be
      controller.panic(); liftNow = 0f; zoom = 1f; reproj = 0f
      renderFull(src, matId); cov = measureOutput()
    }
    coverage = cov
    if (haveLive) { fillFrac = max(0f, cov - liveCov); haveLive = false; sampleFill = false }
    else if (!cacheActive) fillFrac = 0f
    if (cacheActive && ++fillTick >= 16) { sampleFill = true; fillTick = 0 }
    note = if (liftNow > 0f) "lift" else if (PerspectiveFlags.virtualLift || td != null) "id" else "mesh"
    ladder.record((clockMs() - t0).toFloat())
    if (td != null) {
      publish(td, meta, tdGen, pivot.fraction, reproj)
      if (PerspectiveFlags.debugLog && t0 - lastLogMs >= 500) { lastLogMs = t0; logTopDown(td, meta, reproj, liftNow) }
    }
    return outTarget!!.tex
  }

  /** Opt-in Diag log (plan 5.1 item 2). Numbers and states only: no camera frames, no depth images. */
  private fun logTopDown(td: TopDownController, meta: FrameMeta, reproj: Float, applied: Float) {
    Quat.fromMatrix(meta.cameraToWorld, qBuf)
    val ypr = TopDownController.ypr(qBuf[0], qBuf[1], qBuf[2], qBuf[3])
    android.util.Log.i("LBF-TD", "${td.debugLine()} tracking=${meta.tracking} depthLive=${meta.depthLive} depthAgeMs=${"%.0f".format(meta.depthAgeMs)} depthTs=${meta.depthTimestampNs} " +
      "validDepth=${"%.2f".format(pivot.fraction)} reproj=${"%.2f".format(reproj)} cov=${"%.2f".format(coverage)} pitch=${"%.1f".format(ypr[0])} roll=${"%.1f".format(ypr[1])} yaw=${"%.1f".format(ypr[2])} " +
      "wantDeg=${"%.1f".format(TopDownPolicy.liftDeg(pitchDeg))} appliedDeg=${"%.1f".format(applied)} zoom=${"%.2f".format(zoom)} epoch=${meta.sessionEpoch} grid=${ladder.grid} out=$note")
  }

  private fun cropZoomFor(m: FloatArray, pz: Float) = CropZoom.solve(m, pz, w, h, k[0], k[1], k[2], k[3])

  // ---- candidate probe: low-res mesh render at a trial lift, coverage from a tiny readback
  private val probe = object : CoverageProbe {
    var src = 0
    override fun coverage(liftDeg: Float): Float {
      solveCam.solve(liftDeg, pivotCam, upCam, matLift)
      zoom = cropZoomFor(matLift, -pivotCam[2])
      val t = lowTarget!!
      drawMesh(src, t, matLift)
      if (cacheActive && orderN > 0) {
        // combined coverage = live OR cache at probe resolution (still one tiny readback)
        drawCache(lowCache!!, 0, matLift)
        quadPass(unionProg!!, lowUnion!!) { p -> bindTex(p, "uA", 0, t.tex); bindTex(p, "uB", 1, lowCache!!.tex) }
        glActiveTexture(GL_TEXTURE0)
        read(lowUnion!!)
      } else read(t)
      return meter.measure(readArr, t.w, t.h, aperture)
    }
    override fun centralOk() = meter.centralOk
  }

  private fun readPivot(src: Int) {
    val t = pivotTarget!!
    quadPass(probeProg!!, t) { p ->
      bindTex(p, "uTex", 0, src)
      glUniform2f(p.u("uSize"), w.toFloat(), h.toFloat()); glUniform2f(p.u("uCell"), 1f / t.w, 1f / t.h); glUniform1f(p.u("uMode"), 0f)
    }
    read(t)
    pivot.update(readArr, t.w, t.h)
  }

  /** Full-res mesh render -> tiny-hole fill / debug into the stage output. */
  private fun renderFull(src: Int, m: FloatArray) {
    drawMesh(src, meshTarget!!, m)
    val dbg = when (PerspectiveFlags.debugView) { DebugView.VALIDITY -> 1f; DebugView.COVERAGE -> 2f; else -> 0f }
    quadPass(fillProg!!, outTarget!!) { p ->
      bindTex(p, "uTex", 0, meshTarget!!.tex); bindTex(p, "uSrc", 1, src)
      glUniform2f(p.u("uTexel"), 1f / w, 1f / h); glUniform1f(p.u("uDebug"), dbg)
    }
    glActiveTexture(GL_TEXTURE0)
    if (cacheActive && orderN > 0) {
      if (sampleFill) { liveCov = measureOutput(); haveLive = true }                    // live-only coverage, for the diag fill%
      drawCache(meshTarget!!, outTarget!!.tex, m)                                        // only where the live result is invalid
      quadPass(compProg!!, outTarget!!) { p -> bindTex(p, "uCache", 0, meshTarget!!.tex); glUniform1f(p.u("uDebug"), dbg) }
      glActiveTexture(GL_TEXTURE0)
    }
  }

  /** Low-res validity of the real output, same meter as the candidates. Leaves [meter] holding the result. */
  private fun measureOutput(): Float {
    val t = lowTarget!!
    quadPass(probeProg!!, t) { p ->
      bindTex(p, "uTex", 0, outTarget!!.tex)
      glUniform2f(p.u("uSize"), w.toFloat(), h.toFloat()); glUniform2f(p.u("uCell"), 1f / t.w, 1f / t.h); glUniform1f(p.u("uMode"), 1f)
    }
    read(t)
    return meter.measure(readArr, t.w, t.h, aperture)
  }

  private fun read(t: Target) {
    glBindFramebuffer(GL_FRAMEBUFFER, t.fbo)
    readBuf.clear()
    glReadPixels(0, 0, t.w, t.h, GL_RGBA, GL_UNSIGNED_BYTE, readBuf)
    readBuf.position(0); readBuf.get(readArr, 0, t.w * t.h * 4)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  private fun drawMesh(src: Int, t: Target, m: FloatArray) {
    val p = meshProg!!
    glBindFramebuffer(GL_FRAMEBUFFER, t.fbo)
    glViewport(0, 0, t.w, t.h)
    glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST)
    glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LESS); glDepthMask(true)
    glClearColor(0f, 0f, 0f, 0f); glClearDepthf(1f)
    glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
    glUseProgram(p.id)
    glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, src); glUniform1i(p.u("uSrc"), 0)
    glUniform2f(p.u("uSize"), w.toFloat(), h.toFloat())
    glUniform4f(p.u("uK"), k[0], k[1], k[2], k[3])
    glUniform2f(p.u("uStep"), 1f / (gridNx - 1), 1f / (gridNy - 1))
    glUniformMatrix4fv(p.u("uM"), 1, false, m, 0); glUniform1f(p.u("uZoom"), zoom)
    glBindBuffer(GL_ARRAY_BUFFER, vbo); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
    val a = p.a("aGrid")
    glEnableVertexAttribArray(a); glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, 0)
    glDrawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0)
    glDisableVertexAttribArray(a)
    glBindBuffer(GL_ARRAY_BUFFER, 0); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
    glDisable(GL_DEPTH_TEST)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  private inline fun quadPass(p: Prog, t: Target, uniforms: (Prog) -> Unit) {
    glBindFramebuffer(GL_FRAMEBUFFER, t.fbo)
    glViewport(0, 0, t.w, t.h)
    glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST)
    glUseProgram(p.id)
    val a = p.a("aPos")
    quad.position(0)
    glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, quad); glEnableVertexAttribArray(a)
    uniforms(p)
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    glDisableVertexAttribArray(a)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  private fun bindTex(p: Prog, name: String, unit: Int, tex: Int) {
    glActiveTexture(GL_TEXTURE0 + unit); glBindTexture(GL_TEXTURE_2D, tex); glUniform1i(p.u(name), unit)
  }

  /** (Re)upload the grid when quality level or aspect changed; topology is otherwise uploaded once. */
  private fun ensureMesh(longest: Int) {
    if (gridLongest == longest && gridW == w && gridH == h) return
    MeshGrid.dims(longest, w, h, dims)
    val nx = dims[0]; val ny = dims[1]
    val v = FloatArray(nx * ny * 2)
    for (j in 0 until ny) for (i in 0 until nx) { v[(j * nx + i) * 2] = i / (nx - 1f); v[(j * nx + i) * 2 + 1] = j / (ny - 1f) }
    val idx = MeshGrid.indices(nx, ny)
    glBindBuffer(GL_ARRAY_BUFFER, vbo)
    val vb = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(v).also { it.position(0) }
    glBufferData(GL_ARRAY_BUFFER, v.size * 4, vb, GL_STATIC_DRAW)
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
    val ib: ShortBuffer = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().put(idx).also { it.position(0) }
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, idx.size * 2, ib, GL_STATIC_DRAW)
    glBindBuffer(GL_ARRAY_BUFFER, 0); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
    gridLongest = longest; gridW = w; gridH = h; gridNx = nx; gridNy = ny; indexCount = idx.size
  }

  // =====================================================================================================================
  // Phase 5: keyframe cache GL passes. Scheduling/eviction rules live in PerspectiveCache.kt (unit tested).
  // =====================================================================================================================

  private fun initCacheSizing() {
    val d = IntArray(2); CacheBudget.keyDims(w, h, d); kw = d[0]; kh = d[1]
    val cap = CacheBudget.maxSlots(kw, kh, LOW_W, lowH)
    cache = SurfaceCache(cap.coerceIn(1, CacheConst.SLOTS))
    // hard 32 MB cap including textures + metadata: asserted, not assumed
    check(CacheBudget.totalBytes(cache.maxSlots, kw, kh, LOW_W, lowH) <= CacheConst.HARD_CAP_BYTES) { "cache over 32 MB" }
    cacheBroken = null
  }

  private fun cacheFail(e: Exception) {
    cacheBroken = e.message ?: e.javaClass.simpleName
    android.util.Log.w("LBF", "perspective cache disabled: $cacheBroken")
    cache.clear(); freeCacheGl()
  }

  private fun freeCacheGl() {
    for (i in slotGl.indices) { slotGl[i]?.free(); slotGl[i] = null }
    for (p in arrayOf(kfProg, agreeProg, statsProg, cacheProg, compProg, unionProg)) if (p != null) glDeleteProgram(p.id)
    kfProg = null; agreeProg = null; statsProg = null; cacheProg = null; compProg = null; unionProg = null
    statTarget?.free(); lowCache?.free(); lowUnion?.free()
    statTarget = null; lowCache = null; lowUnion = null
    cacheBytes = 0; cache.clear()
  }

  private fun ensureCacheGl() {
    if (kfProg != null) return
    kfProg = Prog(build("perspective_quad.vert", "perspective_kf.frag"))
    agreeProg = Prog(build("perspective_quad.vert", "perspective_agree.frag"))
    statsProg = Prog(build("perspective_quad.vert", "perspective_stats.frag"))
    cacheProg = Prog(build("perspective_cache.vert", "perspective_cache.frag"))
    compProg = Prog(build("perspective_quad.vert", "perspective_cachecomp.frag"))
    unionProg = Prog(build("perspective_quad.vert", "perspective_union.frag"))
    statTarget = Target(CacheConst.STAT_CELLS * CacheConst.SLOTS, CacheConst.STAT_CELLS, depth = false, linear = false)
    lowCache = Target(LOW_W, lowH, depth = true, linear = false)
    lowUnion = Target(LOW_W, lowH, depth = false, linear = false)
    cacheBytes = CacheBudget.fixedBytes(LOW_W, lowH)
  }

  private fun slotGlFor(i: Int): KeySlotGl {
    slotGl[i]?.let { return it }
    val g = KeySlotGl(Target(kw, kh, depth = false, linear = true), Target(kw, kh, depth = false, linear = false), Target(kw, kh, depth = false, linear = false))
    slotGl[i] = g; cacheBytes += CacheBudget.slotBytes(kw, kh)
    check(cacheBytes <= CacheConst.HARD_CAP_BYTES) { "cache over 32 MB" }
    return g
  }

  /** Per fresh pose: expire, ONE agreement pass (only on a new depth timestamp), at most ONE insertion. True when cache pixels may be drawn. */
  private fun cachePrepare(src: Int, meta: FrameMeta, havePivot: Boolean): Boolean {
    if (cacheBroken != null) return false
    if (!cache.beginFrame(meta.sessionEpoch, meta.tracking)) return false
    try {
      ensureCacheGl()
      val now = meta.timestampNs; val tsd = meta.depthTimestampNs
      cache.expire(now, meta.cameraToWorld, if (havePivot) pivotCam else null)
      if (cache.agreementDue(tsd, now)) { runAgreement(src, meta, now); cache.markAgreement(tsd, now) }
      val frac = if (havePivot) pivot.fraction else 0f
      if (cache.shouldInsert(now, meta.cameraToWorld, tsd, if (havePivot) frac - cache.lastKeyValidFrac else 0f)) insertKeyframe(src, meta, tsd, frac)
      if (cache.suppressed) return false
      orderN = cache.order(now, meta.cameraToWorld, order)
      return orderN > 0
    } catch (e: Exception) { cacheFail(e); return false }
  }

  private fun insertKeyframe(src: Int, meta: FrameMeta, tsd: Long, validFrac: Float) {
    val sx = kw.toFloat() / w; val sy = kh.toFloat() / h
    val i = cache.insert(meta.timestampNs, meta.cameraToWorld, tsd, k[0] * sx, k[1] * sy, k[2] * sx, k[3] * sy, validFrac)
    val g = slotGlFor(i)
    quadPass(kfProg!!, g.key) { p -> bindTex(p, "uSrc", 0, src); glUniform2f(p.u("uSize"), w.toFloat(), h.toFloat()) }
    g.cur = 0
    glBindFramebuffer(GL_FRAMEBUFFER, g.mask.fbo); glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT) // obs 1, alive
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  /** Agreement of every counted keyframe against the CURRENT depth, then one 2 KB stats readback (confirmed/alive shares + motion gate). */
  private fun runAgreement(src: Int, meta: FrameMeta, now: Long) {
    val ap = agreeProg!!
    var bits = 0; var passes = 0
    for (i in cache.slots.indices) {
      if (!cache.canObserve(i, now)) continue
      val g = slotGl[i] ?: continue
      val s = cache.slots[i]
      CachePose.relative(meta.cameraToWorld, s.c2w, relM)
      quadPass(ap, g.spare) { p ->
        bindTex(p, "uKey", 0, g.key.tex); bindTex(p, "uMaskIn", 1, g.mask.tex); bindTex(p, "uCur", 2, src)
        glUniform2f(p.u("uKeySize"), kw.toFloat(), kh.toFloat()); glUniform2f(p.u("uCurSize"), w.toFloat(), h.toFloat())
        glUniform4f(p.u("uKs"), s.fx, s.fy, s.cx, s.cy); glUniform4f(p.u("uKc"), k[0], k[1], k[2], k[3])
        glUniformMatrix4fv(p.u("uKeyToCur"), 1, false, relM, 0)
        glUniform1f(p.u("uReject"), 1f); glUniform1f(p.u("uInc"), CacheConst.STEP_8 / 255f)
      }
      g.cur = 1 - g.cur
      cache.observed(i, now); bits = bits or (1 shl i); passes++
    }
    glActiveTexture(GL_TEXTURE0)
    if (passes == 0) return
    val st = statTarget!!; val sp = statsProg!!
    glBindFramebuffer(GL_FRAMEBUFFER, st.fbo)
    glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST); glDisable(GL_SCISSOR_TEST)
    glUseProgram(sp.id)
    val a = sp.a("aPos"); quad.position(0)
    glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, quad); glEnableVertexAttribArray(a)
    val cells = CacheConst.STAT_CELLS
    for (i in cache.slots.indices) {
      if (bits and (1 shl i) == 0) continue
      val g = slotGl[i]!!
      glViewport(i * cells, 0, cells, cells)
      bindTex(sp, "uKey", 0, g.key.tex); bindTex(sp, "uMask", 1, g.mask.tex)
      glUniform2f(sp.u("uKeySize"), kw.toFloat(), kh.toFloat()); glUniform1f(sp.u("uConf"), ((CacheConst.OBS_REQUIRED - 1) * CacheConst.STEP_8 - 0.5f) / 255f)
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
    }
    glDisableVertexAttribArray(a); glBindFramebuffer(GL_FRAMEBUFFER, 0); glActiveTexture(GL_TEXTURE0)
    read(st)
    var cmp = 0f; var vio = 0f
    val n = cells * cells * 255f
    for (i in cache.slots.indices) {
      if (bits and (1 shl i) == 0) continue
      var c0 = 0; var c1 = 0; var c2 = 0; var c3 = 0
      for (y in 0 until cells) for (x in 0 until cells) {
        val o = (y * st.w + i * cells + x) * 4
        c0 += readArr[o].toInt() and 255; c1 += readArr[o + 1].toInt() and 255; c2 += readArr[o + 2].toInt() and 255; c3 += readArr[o + 3].toInt() and 255
      }
      cmp += c1 / n; vio += c2 / n
      cache.applyStats(i, c0 / n, c3 / n, c2 / n)
    }
    cache.applyMotion(cmp, vio, passes)
  }

  /** Draw the ordered keyframe meshes into [t] (cleared first). [live] != 0: drop fragments where that texture is already valid. */
  private fun drawCache(t: Target, live: Int, m: FloatArray) {
    val p = cacheProg!!
    glBindFramebuffer(GL_FRAMEBUFFER, t.fbo)
    glViewport(0, 0, t.w, t.h)
    glDisable(GL_BLEND); glDisable(GL_CULL_FACE); glDisable(GL_SCISSOR_TEST)
    glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LESS); glDepthMask(true)
    glClearColor(0f, 0f, 0f, 0f); glClearDepthf(1f)
    glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
    glUseProgram(p.id)
    glUniform2f(p.u("uKeySize"), kw.toFloat(), kh.toFloat()); glUniform4f(p.u("uKp"), k[0], k[1], k[2], k[3])
    glUniform2f(p.u("uOut"), w.toFloat(), h.toFloat()); glUniform2f(p.u("uStep"), 1f / (gridNx - 1), 1f / (gridNy - 1))
    glUniform1f(p.u("uZoom"), zoom)
    glUniform1f(p.u("uConf"), ((CacheConst.OBS_REQUIRED - 1) * CacheConst.STEP_8 - 0.5f) / 255f); glUniform1f(p.u("uUseLive"), if (live != 0) 1f else 0f)
    glBindBuffer(GL_ARRAY_BUFFER, vbo); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo)
    val a = p.a("aGrid")
    glEnableVertexAttribArray(a); glVertexAttribPointer(a, 2, GL_FLOAT, false, 0, 0)
    val c2w = lastMeta!!.cameraToWorld
    for (n in 0 until orderN) {
      val i = order[n]; val g = slotGl[i] ?: continue; val s = cache.slots[i]
      CachePose.relative(c2w, s.c2w, relM); CachePose.mul(m, relM, keyM)
      bindTex(p, "uKey", 0, g.key.tex); bindTex(p, "uMask", 1, g.mask.tex); bindTex(p, "uLive", 2, if (live != 0) live else g.key.tex)
      glUniform4f(p.u("uKs"), s.fx, s.fy, s.cx, s.cy); glUniformMatrix4fv(p.u("uM"), 1, false, keyM, 0)
      glUniform1f(p.u("uBias"), n * 0.01f) // later (less compatible) keyframes must be >= 1 cm nearer per rank to win a pixel
      glDrawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0)
    }
    glDisableVertexAttribArray(a)
    glBindBuffer(GL_ARRAY_BUFFER, 0); glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0)
    glDisable(GL_DEPTH_TEST)
    glActiveTexture(GL_TEXTURE0)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
  }

  private fun build(vert: String, frag: String): Int {
    fun text(n: String) = assets.open("shaders/$n").use { String(it.readBytes(), Charsets.UTF_8) }
    fun compile(type: Int, src: String, name: String): Int {
      val s = glCreateShader(type); glShaderSource(s, src); glCompileShader(s)
      val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
      if (ok[0] == 0) { val log = glGetShaderInfoLog(s); glDeleteShader(s); throw IllegalStateException("$name: $log") }
      return s
    }
    val vs = compile(GL_VERTEX_SHADER, text(vert), vert); val fs = compile(GL_FRAGMENT_SHADER, text(frag), frag)
    val p = glCreateProgram(); glAttachShader(p, vs); glAttachShader(p, fs); glLinkProgram(p)
    glDeleteShader(vs); glDeleteShader(fs)
    val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
    if (ok[0] == 0) { val log = glGetProgramInfoLog(p); glDeleteProgram(p); throw IllegalStateException("$vert+$frag: $log") }
    return p
  }

  companion object {
    const val LOW_W = 64
    private const val LOW_H_MAX = 128
    private const val PIV_W = 32
  }
}

package com.mominc.lbf

import android.content.res.AssetManager
import android.opengl.GLES20.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * Phase 2 + 3 SceneStage (docs/MINIATURE_PERSPECTIVE_PLAN.md sections 5, 6): depth mesh rendered from a virtual camera that
 * orbits up around a pivot, with a coverage-driven controller. GL-THREAD ONLY. Wiring: docs/PERSPECTIVE_MESH_WIRING.md.
 *
 * Flow per [process]: pass through when [PerspectiveFlags.depthMesh] is off / no live depth / VTF unsupported / ladder at Q1;
 * else pivot readback -> controller (<= 3 low-res candidate renders) -> full mesh render -> tiny-hole fill -> coverage check
 * (drops to identity at once if a lifted frame fails it). Mesh work is skipped entirely when the flag is off.
 * Memory: two full-size RGBA targets + one 16-bit depth buffer (~21 MB at 1080x1920) + a few KB of probe targets.
 * ponytail: up to 5 tiny sync readbacks (<= ~8 KB each) per fresh pose; PBOs if profiling says the stalls matter.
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
  private val pivot = PivotEstimator()
  private val meter = CoverageMeter(LOW_W * LOW_H_MAX)

  override var coverage = 1f
    private set

  // ---- status for the Diag panel (written on the GL thread, read anywhere)
  @Volatile private var pitchDeg = 0f
  @Volatile private var note = "idle"
  /** "pitch 31 lift 6.2/8.1 (cap 8.6) cov 99% grid 128 Q2 p95 3.1ms probes 1" */
  val status: String get() =
    "$note pitch ${"%.0f".format(pitchDeg)} lift ${"%.1f".format(controller.applied)}/${"%.1f".format(controller.desired)} (cap ${"%.1f".format(camera.maxLiftDeg)}) " +
      "cov ${(coverage * 100).toInt()}% grid ${ladder.grid} ${ladder.quality} p95 ${"%.1f".format(ladder.p95)}ms probes ${controller.probes}"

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
      note = "ready"
    } catch (e: Exception) { fail(e) }
  }

  override fun release() { releaseGl(); controller.reset(); pivot.reset() }

  override fun contextLost() {
    meshProg = null; fillProg = null; probeProg = null
    meshTarget = null; outTarget = null; lowTarget = null; pivotTarget = null
    vbo = 0; ibo = 0; gridLongest = 0
  }

  private fun releaseGl() {
    // deleting names from a dead context is harmless
    meshProg?.let { glDeleteProgram(it.id) }; fillProg?.let { glDeleteProgram(it.id) }; probeProg?.let { glDeleteProgram(it.id) }
    meshProg = null; fillProg = null; probeProg = null
    meshTarget?.free(); outTarget?.free(); lowTarget?.free(); pivotTarget?.free()
    meshTarget = null; outTarget = null; lowTarget = null; pivotTarget = null
    if (vbo != 0) { glDeleteBuffers(2, intArrayOf(vbo, ibo), 0); vbo = 0; ibo = 0 }
    gridLongest = 0
  }

  private fun fail(e: Exception) {
    failed = e.message ?: e.javaClass.simpleName
    note = "disabled: $failed"; coverage = 0f
    android.util.Log.w("LBF", "perspective stage disabled: $failed")
    releaseGl()
  }

  private fun passThrough(src: Int, why: String, cov: Float = 1f): Int {
    controller.reset(); pivot.reset(); coverage = cov; note = why
    return src
  }

  override fun process(srcTex: Int, width: Int, height: Int, meta: FrameMeta?): Int {
    if (!PerspectiveFlags.depthMesh) return passThrough(srcTex, "off")
    if (!vtfOk) return passThrough(srcTex, "no VTF", 0f)
    if (failed != null) return passThrough(srcTex, "disabled", 0f)
    if (width != w || height != h) init(width, height) // size change: rebuild targets (also re-checks VTF)
    if (!vtfOk || failed != null) return passThrough(srcTex, "disabled", 0f)
    val t0 = clockMs()
    ladder.tick(t0, thermal)
    if (!ladder.meshOn) return passThrough(srcTex, if (thermal) "thermal" else "Q1")
    if (meta == null || !meta.depthLive) return passThrough(srcTex, "no depth")
    return try { render(srcTex, meta, t0) } catch (e: Exception) { fail(e); srcTex }
  }

  private fun render(src: Int, meta: FrameMeta, t0: Long): Int {
    if (meta.sessionEpoch != epoch) { epoch = meta.sessionEpoch; controller.reset(); pivot.reset() }
    ensureMesh(ladder.grid)
    val sx = w.toFloat() / meta.outW; val sy = h.toFloat() / meta.outH
    k[0] = meta.fx * sx; k[1] = meta.fy * sy; k[2] = meta.cx * sx; k[3] = meta.cy * sy
    lastMeta = meta
    pitchDeg = PitchPolicy.pitchDeg(meta.cameraToWorld, meta.upWorld)

    var liftNow = 0f
    VirtualCamera.identity(matLift)
    if (PerspectiveFlags.virtualLift) {
      readPivot(src)
      val havePivot = pivot.valid
      if (havePivot) {
        VirtualCamera.pivotPoint(pivot.depth, w, h, k[0], k[1], k[2], k[3], pivotCam)
        VirtualCamera.upInCamera(meta.cameraToWorld, meta.upWorld, upCam)
      }
      liftNow = controller.update(t0, meta.tracking && havePivot && !thermal, PitchPolicy.liftDeg(pitchDeg), camera.maxLiftDeg, probe.also { it.src = src })
      if (liftNow > 0f) liftNow = camera.solve(liftNow, pivotCam, upCam, matLift)
    } else controller.reset()

    renderFull(src, if (liftNow > 0f) matLift else matId)
    var cov = measureOutput()
    if (liftNow > 0f && (cov < controller.stay || !meter.centralOk)) {
      // a lifted frame that is broken is never shown, however smooth the controller wanted to be
      controller.panic(); liftNow = 0f
      renderFull(src, matId); cov = measureOutput()
    }
    coverage = cov
    note = if (liftNow > 0f) "lift" else if (PerspectiveFlags.virtualLift) "id" else "mesh"
    ladder.record((clockMs() - t0).toFloat())
    return outTarget!!.tex
  }

  // ---- candidate probe: low-res mesh render at a trial lift, coverage from a tiny readback
  private val probe = object : CoverageProbe {
    var src = 0
    override fun coverage(liftDeg: Float): Float {
      camera.solve(liftDeg, pivotCam, upCam, matLift)
      val t = lowTarget!!
      drawMesh(src, t, matLift)
      read(t)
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
    glUniformMatrix4fv(p.u("uM"), 1, false, m, 0)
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

package com.mominc.lbf

import android.content.Context
import android.opengl.GLES20.*
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.utils.gl.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * STAGE 1 of the look (held live-texture stage; plan v2 §3): tilt-shift blur only.
 * Runs on RootEncoder's GL thread, followed by [FinishFilter] (stage 2) which runs on EVERY output tick.
 *
 * Passes: 4-level blur pyramid (1/2..1/16 res, separable 9-tap Gaussian each, cumulative)
 * -> composite (band mask, pyramid interpolation, unsharp) into our output FBO.
 * Pose hold = skip rendering: the output FBO keeps the last pose, so only THIS stage is held;
 * grade, grain (and later zoom/glass) keep moving at output cadence in later stages.
 * Shaders work display-referred (no linearisation); documented in docs/DECISIONS.md.
 */
class MiniatureFilter : BaseFilterRender() {

  /** Effective (intensity-applied) params in Look.PARAMS order. Swapped atomically from UI. */
  @Volatile var params: FloatArray = Look.effective(Look.BUILT_IN[Look.DEFAULT]!!, 1f)
  /** Look A/B: raw image (motion cadence still applies). */
  @Volatile var bypass = false
  /** One-tap Natural motion: every camera frame is shown. */
  @Volatile var motionBypass = false
  /** Last full render CPU-submit time, ms (rough; GPU timer queries are a later step). */
  @Volatile var renderMs = 0f
    private set
  /** Id of the camera pose currently held in the output texture (increments on each accepted pose). GL-thread write. */
  @Volatile var frameId = 0L
    private set
  /** Extreme 8 Live (handoff 3): 150 ms buffered lag, 250 ms anticipation hold, 1.5x catch-up. UI sets; GL thread reads. */
  @Volatile var tempo = false
  /** Motion-settings switch: false = plain 8 fps stop-motion (no ring, no lag, no holds). */
  @Volatile var anticipate = true
  /** Phone-motion level (Stability.motion, 1.0 = moved); suppresses/aborts holds. */
  @Volatile var phoneMotion: () -> Float = { 0f }
  /** Debug counters for the status overlay ("" when tempo is off). GL-thread write. */
  @Volatile var tempoStatus = ""
    private set
  // ---- Material Worlds (docs/MATERIALS_CONTRACT.md). UI sets [materialId]; GL thread applies it at the next tick.
  @Volatile var materialId = MaterialRegistry.ORIGINAL
  /** Registry + asset dir, set once by the activity before the first draw. */
  @Volatile var materialRegistry = MaterialRegistry.EMPTY
  @Volatile var materialDebug = false
  /** Look strength 0..2 (1 = tuned). A change re-renders the held pose exactly like a material switch (no pose, no counters). */
  @Volatile var materialAmt = MaterialAmt.DEFAULT
  private var appliedAmt = MaterialAmt.DEFAULT
  /** Id actually rendering (differs from [materialId] while a failed material has fallen back to Original). GL-thread write. */
  @Volatile var materialActive = MaterialRegistry.ORIGINAL
    private set
  /** Short user-facing status ("" = fine), e.g. a shader failure. */
  @Volatile var materialStatus = ""
    private set
  /** Handoff section 8 counters (cumulative; read from the UI thread, written on the GL thread). */
  val materialGate = MaterialGate()
  @Volatile var materialCounters = ""
    private set
  private var renderer: MaterialRenderer? = null
  private var appliedId = MaterialRegistry.ORIGINAL
  private val disabled = HashSet<String>()
  private var switchPending = false
  private var assetsMgr: android.content.res.AssetManager? = null

  /** Per-second diagnostics, published from the GL thread. */
  @Volatile var stats = Stats(0f, 0f, 0f, 0L)
    private set
  /** ticks = output frames/s (one per camera frame); unique = fresh images/s; held = intentional repeats/s; misses = cadence slots with no camera frame (accidental). */
  data class Stats(val ticksPerSec: Float, val uniquePerSec: Float, val heldPerSec: Float, val misses: Long)

  private class Prog(val id: Int) {
    val aPos = glGetAttribLocation(id, "aPosition")
    val aTex = glGetAttribLocation(id, "aTextureCoord")
    private val cache = HashMap<String, Int>()
    fun u(name: String) = cache.getOrPut(name) { glGetUniformLocation(id, name) }
  }

  private lateinit var blur: Prog
  private lateinit var composite: Prog
  private lateinit var copy: Prog
  private lateinit var down: Prog

  private val levels = 4
  private val lvW = IntArray(levels); private val lvH = IntArray(levels)
  // initFBO fills 1-element int[]s: tmp = horizontal-pass target, o = level result.
  private val tfA = Array(levels) { IntArray(1) }; private val trA = Array(levels) { IntArray(1) }; private val ttA = Array(levels) { IntArray(1) }
  private val ofA = Array(levels) { IntArray(1) }; private val orA = Array(levels) { IntArray(1) }; private val otA = Array(levels) { IntArray(1) }

  private val cadence = Cadence()
  private var windowStart = 0L
  private var needsRender = true

  // Tempo ring: owned textures (slot = frame id % size) + one FBO we re-attach per copy; ~RING_BUDGET bytes total.
  private var model: TempoModel? = null
  private var ringTex: IntArray? = null
  private val ringFbo = IntArray(1)
  private val lf = IntArray(1); private val lr = IntArray(1); private val lt = IntArray(1)
  private var lumaW = 32; private var lumaH = 32
  private var lumaBuf: ByteBuffer? = null
  private var lumaPrev: ByteArray? = null
  private val onsetDet = MotionOnset()
  private var shownId = -1L
  private var tempoUnique = 0

  init {
    val quad = floatArrayOf(
      -1f, -1f, 0f, 0f, 0f,
      1f, -1f, 0f, 1f, 0f,
      -1f, 1f, 0f, 0f, 1f,
      1f, 1f, 0f, 1f, 1f,
    )
    squareVertex = ByteBuffer.allocateDirect(quad.size * FLOAT_SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    squareVertex.put(quad).position(0)
  }

  override fun initGlFilter(context: Context) {
    assetsMgr = context.assets
    renderer?.contextLost(); renderer = null; appliedId = MaterialRegistry.ORIGINAL // old programs/FBOs are gone; re-applied on the next tick
    blur = Prog(GlUtil.createProgram(VERT, BLUR_FRAG))
    composite = Prog(GlUtil.createProgram(VERT, COMPOSITE_FRAG))
    copy = Prog(GlUtil.createProgram(VERT, COPY_FRAG))
    down = Prog(GlUtil.createProgram(VERT, DOWN_FRAG))
    model = null; ringTex = null; shownId = -1 // GL context/size changed: old textures are gone
    var w = width; var h = height
    for (i in 0 until levels) {
      w = max(1, w / 2); h = max(1, h / 2)
      lvW[i] = w; lvH[i] = h
      // ponytail: initFBO also allocates a depth RBO we don't need; small, revisit if VRAM matters.
      initFBO(w, h, tfA[i], trA[i], ttA[i])
      initFBO(w, h, ofA[i], orA[i], otA[i])
    }
    needsRender = true // fresh output FBO: never show an empty held frame
  }

  override fun drawFilter() {}
  override fun disableResources() {}

  override fun draw() {
    val now = System.nanoTime()
    // RootEncoder draws filters twice per camera frame while encoding (encoder + preview):
    // the 2nd call must not count as a tick or re-render. Output FBO already holds the image.
    if (cadence.isDuplicate(now)) return
    val p = params
    val live = tempo && anticipate && !motionBypass
    cadence.uniqueFps = if (motionBypass) 0f else if (tempo) 8f else p[I_CADENCE]
    if (live) ingest(now) else freeRing()
    syncMaterial()
    val natural = cadence.tick(now)
    val switchOnly = switchPending && !natural
    var fresh = natural || needsRender
    var srcTex = previousTexId
    if (live && fresh) {
      val m = model!!
      if (switchOnly && shownId >= 0) {
        srcTex = ringTex!![(shownId % m.capacity).toInt()] // material switch: re-render the SAME held pose, no motion step
      } else {
        val id = m.select()
        fresh = id != shownId || needsRender
        if (fresh) { srcTex = ringTex!![(id % m.capacity).toInt()]; shownId = id; tempoUnique++ }
      }
    }
    publishStats(now, live)
    val pose = fresh && !switchOnly
    val matOn = materialActive != MaterialRegistry.ORIGINAL && !bypass
    val runMaterial = materialGate.tick(pose, fresh && switchOnly, matOn)
    // Hold = don't touch our output texture; encoder still gets a frame with a fresh PTS this tick.
    if (!fresh) return
    needsRender = false; switchPending = false
    if (pose) frameId++ // = selected pose changed (grain-seed hook for the look worker); a material switch keeps the pose + seed
    // Material stage: held pose -> material -> tilt-shift. Original never reaches here (exact bypass: no pass, no copy).
    if (runMaterial) srcTex = runMaterial(srcTex)

    val out = getRenderHandler().fboId[0]
    if (bypass || Look.isBlurNeutral(p)) {
      pass(copy, out, width, height) { bindTex(copy, "uTex", 0, srcTex) }
    } else {
      var src = srcTex
      for (i in 0 until levels) {
        val w = lvW[i]; val h = lvH[i]
        pass(blur, tfA[i][0], w, h) {
          bindTex(blur, "uTex", 0, src)
          glUniform2f(blur.u("uDir"), STEP / w, 0f)
        }
        pass(blur, ofA[i][0], w, h) {
          bindTex(blur, "uTex", 0, ttA[i][0])
          glUniform2f(blur.u("uDir"), 0f, STEP / h)
        }
        src = otA[i][0]
      }
      pass(composite, out, width, height) {
        val c = composite
        bindTex(c, "s0", 0, srcTex)
        for (i in 0 until levels) bindTex(c, "s${i + 1}", i + 1, otA[i][0])
        glUniform1f(c.u("uFocusY"), p[Look.idx("focusY")])
        glUniform1f(c.u("uWidth"), p[Look.idx("focusWidth")])
        glUniform1f(c.u("uFeather"), p[Look.idx("feather")])
        glUniform1f(c.u("uTop"), p[Look.idx("top")])
        glUniform1f(c.u("uBottom"), p[Look.idx("bottom")])
        // radius is in 1080-wide reference px; scale to this output width
        glUniform1f(c.u("uRadiusPx"), p[Look.idx("radius")] * width / 1080f)
        glUniform1f(c.u("uAngle"), Math.toRadians(p[Look.idx("angle")].toDouble()).toFloat())
        glUniform1f(c.u("uAspect"), width.toFloat() / height)
        glUniform1f(c.u("uSharp"), p[Look.idx("sharpness")])
      }
    }
    glActiveTexture(GL_TEXTURE0)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    renderMs = (System.nanoTime() - now) / 1e6f
  }

  /** Apply a requested material id on the GL thread: compile once, fall back to Original on any failure (never black). */
  private fun syncMaterial() {
    if (materialAmt != appliedAmt) { appliedAmt = materialAmt; switchPending = true; needsRender = true }
    val want = materialId
    if (want == appliedId) return
    appliedId = want
    switchPending = true; needsRender = true; materialGate.onSwitch()
    val m = materialRegistry.resolve(want, materialDebug)
    if (m.isOriginal) { renderer?.unload(); materialActive = MaterialRegistry.ORIGINAL; if (want == MaterialRegistry.ORIGINAL) materialStatus = ""; return }
    if (m.id in disabled) { materialActive = MaterialRegistry.ORIGINAL; materialStatus = "${m.name} unavailable, using Original"; return }
    val mgr = assetsMgr ?: return
    try {
      val r = renderer ?: MaterialRenderer(mgr).also { renderer = it }
      r.load(m, m.dir)
      materialActive = m.id; materialStatus = ""
    } catch (e: Exception) { failMaterial(m, e) }
  }

  private fun runMaterial(src: Int): Int {
    val r = renderer ?: return src
    val id = materialActive
    return try { r.render(src, width, height, ((frameId * 0.6180339887) % 1.0).toFloat(), appliedAmt) }
    catch (e: Exception) { failMaterial(materialRegistry.resolve(id, materialDebug), e); src }
  }

  private fun failMaterial(m: Material, e: Exception) {
    disabled.add(m.id); renderer?.unload(); materialActive = MaterialRegistry.ORIGINAL
    materialStatus = "${m.name} unavailable, using Original"
    android.util.Log.w("LBF", "material ${m.id} disabled: ${e.message}")
  }

  private fun publishStats(now: Long, live: Boolean) {

    if (windowStart == 0L) windowStart = now
    val dt = now - windowStart
    if (dt < 1_000_000_000L) return
    val g = materialGate
    materialCounters = "mat=$materialActive pose_accepted=${g.poseAccepted} material_executions=${g.executions} cache_reuse=${g.cacheReuse} presented_output=${g.presented} switches=${g.switches}"
    android.util.Log.i("LBF", "MATCOUNT $materialCounters")
    val k = 1e9f / dt
    val uq = if (live) tempoUnique else cadence.refreshes
    stats = Stats(cadence.ticks * k, uq * k, (cadence.ticks - uq) * k, cadence.misses)
    val m = model
    tempoStatus = if (live && m != null) "${m.state} lag ${(m.lag(now / 1e9) * 1000).toInt()}ms ring ${m.count}/${m.capacity} uniq ${"%.1f".format(uq * k)}/s sel #$shownId holds ${m.events}" else ""
    tempoUnique = 0; cadence.resetWindow(); windowStart = now
  }

  /** Copy this camera frame into its ring slot, then feed the motion detector from a tiny luma readback (every frame; sync ~4 KB). */
  private fun ingest(nowNs: Long) {
    val t = nowNs / 1e9
    var m = model
    if (m == null) {
      val slots = (RING_BUDGET / (width.toLong() * height * 4)).toInt().coerceIn(8, 22)
      m = TempoModel(slots).also { model = it }
      val tex = IntArray(slots)
      glGenTextures(slots, tex, 0)
      for (x in tex) {
        glBindTexture(GL_TEXTURE_2D, x)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
      }
      ringTex = tex
      glGenFramebuffers(1, ringFbo, 0)
      lumaH = (lumaW * height.toFloat() / width).toInt().coerceIn(16, 64)
      initFBO(lumaW, lumaH, lf, lr, lt)
      lumaBuf = ByteBuffer.allocateDirect(lumaW * lumaH * 4).order(ByteOrder.nativeOrder())
      shownId = -1; lumaPrev = null; onsetDet.reset()
    }
    val before = m.head
    val id = m.onFrame(t)
    if (id <= before) { shownId = -1; lumaPrev = null; onsetDet.reset() } // timestamp reset: ring + state cleared together
    m.advance(t)
    val tex = ringTex!![(id % m.capacity).toInt()]
    glBindFramebuffer(GL_FRAMEBUFFER, ringFbo[0])
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
    pass(copy, ringFbo[0], width, height) { bindTex(copy, "uTex", 0, previousTexId) }
    // ponytail: sparse 3x3 box into a 32 px wide grid; readback stalls the GL thread a little, PBO if profiling says so.
    pass(down, lf[0], lumaW, lumaH) { bindTex(down, "uTex", 0, tex); glUniform2f(down.u("uCell"), 1f / lumaW, 1f / lumaH) }
    val b = lumaBuf!!; b.clear()
    glReadPixels(0, 0, lumaW, lumaH, GL_RGBA, GL_UNSIGNED_BYTE, b)
    val luma = ByteArray(lumaW * lumaH)
    for (i in luma.indices) luma[i] = (((b.get(i * 4).toInt() and 255) * 77 + (b.get(i * 4 + 1).toInt() and 255) * 150 + (b.get(i * 4 + 2).toInt() and 255) * 29) shr 8).toByte()
    val prev = lumaPrev; lumaPrev = luma
    val phone = phoneMotion()
    if (phone >= 1f) m.abortHold()
    if (prev != null) {
      val onset = onsetDet.feed(t, FrameDiff.score(prev, luma, lumaW, lumaH, 1f), phone >= 0.6f || m.state != TempoModel.State.NORMAL)
      if (!onset.isNaN()) m.onset(t, onset)
    }
  }

  private fun freeRing() {
    val tex = ringTex ?: return
    glDeleteTextures(tex.size, tex, 0); glDeleteFramebuffers(1, ringFbo, 0)
    glDeleteFramebuffers(1, lf, 0); glDeleteRenderbuffers(1, lr, 0); glDeleteTextures(1, lt, 0)
    ringTex = null; model = null; shownId = -1; needsRender = true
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
    freeRing()
    renderer?.unload(); renderer = null; appliedId = MaterialRegistry.ORIGINAL
    if (::blur.isInitialized) {
      glDeleteProgram(blur.id); glDeleteProgram(composite.id); glDeleteProgram(copy.id); glDeleteProgram(down.id)
    }
    for (i in 0 until levels) {
      glDeleteFramebuffers(1, tfA[i], 0); glDeleteRenderbuffers(1, trA[i], 0); glDeleteTextures(1, ttA[i], 0)
      glDeleteFramebuffers(1, ofA[i], 0); glDeleteRenderbuffers(1, orA[i], 0); glDeleteTextures(1, otA[i], 0)
    }
  }

  companion object {
    private val I_CADENCE = Look.idx("cadence")
    /** Tap spacing in level texels. 2.0 keeps a 9-tap kernel gap-free with bilinear taps. */
    private const val STEP = 2f
    /** Tempo ring byte budget: 22 slots at 720x1280 (~81 MB), 15 slots at 1080x1920 (~124 MB). */
    private const val RING_BUDGET = 128L * 1024 * 1024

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
    // 3x3 sparse box for the tiny motion-detector grid (RGB; luma computed on CPU).
    private const val DOWN_FRAG = """
precision mediump float;
uniform sampler2D uTex;
uniform vec2 uCell;
varying vec2 v;
void main() {
  vec3 c = vec3(0.0);
  for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) c += texture2D(uTex, v + vec2(float(i), float(j)) * uCell * 0.33).rgb;
  gl_FragColor = vec4(c / 9.0, 1.0);
}
"""
    // 9-tap Gaussian via 5 bilinear fetches. Sigma ~1.6 taps * STEP texels per level.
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
    // uv.y = 0 at TOP of the upright output (FBO v.y = 0 is bottom).
    // Pyramid sigmas in output px are roughly 6.4, 12.8, 25.6, 51.2 -> blend by log2.
    private const val COMPOSITE_FRAG = """
precision highp float;
uniform sampler2D s0; uniform sampler2D s1; uniform sampler2D s2; uniform sampler2D s3; uniform sampler2D s4;
uniform float uFocusY, uWidth, uFeather, uTop, uBottom, uRadiusPx, uAngle, uAspect;
uniform float uSharp;
varying vec2 v;
void main() {
  vec2 uv = vec2(v.x, 1.0 - v.y);
  vec2 p = (uv - vec2(0.5, uFocusY)) * vec2(uAspect, 1.0);
  float d = dot(p, vec2(-sin(uAngle), cos(uAngle)));
  float outside = max(abs(d) - uWidth * 0.5, 0.0);
  float m = smoothstep(0.0, max(uFeather, 0.001), outside);
  float strength = d < 0.0 ? uTop : uBottom;
  float sigma = m * strength * uRadiusPx * 0.5;
  float f = sigma < 6.4 ? sigma / 6.4 : min(4.0, 1.0 + log2(sigma / 6.4));

  vec3 c0 = texture2D(s0, v).rgb;
  vec3 c1 = texture2D(s1, v).rgb;
  c0 = clamp(c0 + uSharp * (c0 - c1), 0.0, 1.0);   // limited-overshoot unsharp
  vec3 c;
  if (f < 1.0) c = mix(c0, c1, f);
  else if (f < 2.0) c = mix(c1, texture2D(s2, v).rgb, f - 1.0);
  else if (f < 3.0) c = mix(texture2D(s2, v).rgb, texture2D(s3, v).rgb, f - 2.0);
  else c = mix(texture2D(s3, v).rgb, texture2D(s4, v).rgb, f - 3.0);

  gl_FragColor = vec4(c, 1.0);
}
"""
  }
}

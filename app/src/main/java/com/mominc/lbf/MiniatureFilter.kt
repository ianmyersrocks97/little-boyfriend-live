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
  // Written and sampled on the same GL thread, only when the held output changes.
  internal var displayedBand: FloatArray? = null
    private set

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
  /** Slow preset playback rate (0 = off; 0.75 / 0.50). Recording: master kept at 8/s source images and retimed on export; otherwise bounded live bursts. */
  @Volatile var slowRate = 0f
  /** True while the recorder is writing a master (activity sets). Slow mode then records the unbursted scene at SlowMotion.recordFps. */
  @Volatile var recording = false
  /** Saved-speed multiplier that will also be applied on export (1 = none). */
  @Volatile var savedSpeed = 1f
  /** Manual "slow now": starts a burst on the next stored frame. */
  @Volatile var slowForce = false
  /** Slow-burst status for the Motion tab / status line ("" when not buffering). */
  @Volatile var slowStatus = ""
    private set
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
  /** Material Size 0.25..4 (1 = authored). Same re-render path as [materialAmt]; preview, photo and recording all draw this one material stage. */
  @Volatile var materialSize = MaterialSize.DEFAULT
  private var appliedSize = MaterialSize.DEFAULT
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
  /** Temporary comparison never replaces the chosen ID or unloads the working chain. */
  @Volatile var compareOriginal = false
  @Volatile var surfaceDetail = false
  @Volatile var detailStatus = "Screen detail"
    private set
  private var comparing = false
  private var detailRequested = false
  private var inbox: MaterialInbox? = null
  private var pending: MaterialRenderer? = null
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
  private var lumaA = ByteArray(0)
  private var lumaB = ByteArray(0)
  private val depthCodes = IntArray(DS_W * DS_H)
  private val depthBand = BooleanArray(DS_W * DS_H)
  private var poseMeta: PoseMetadata? = null
  private var renderMeta: FrameMeta? = null
  @Volatile internal var presentationNs: (() -> Long)? = null
  @Volatile var joinStatus = "awaiting frames"
    private set
  private val onsetDet = MotionOnset()
  private var shownId = -1L
  private var tempoUnique = 0
  private var burst: SlowBurst? = null
  private val storeCadence = Cadence()

  // ---- Miniature Perspective (docs/PERSPECTIVE_DECISIONS.md). Everything below is inert unless PerspectiveFlags.enabled.
  /** Hook for the depth-mesh lane: runs on fresh renders, before the material stage, only when enabled && depthMesh. Null = pass-through. */
  @Volatile var sceneStage: SceneStage? = null
  /** android.os.PowerManager thermal status; the activity pushes it. >= SEVERE forces Q0. */
  @Volatile var thermalStatus = 0
  @Volatile var qualityTier = Quality.Q0
    private set
  /** Smoothed focus depth in metres (NaN = none) and why depth is/isn't applied; for the Diag line. */
  @Volatile var focusMeters = Float.NaN
    private set
  @Volatile var depthNote = ""
    private set
  private val quality = QualityController()
  private val focusTracker = FocusTracker()
  private var lastMeta: FrameMeta? = null
  private var lastMetaNs = 0L
  private var liveSinceMs = -1L
  private var depthActive = false
  /** Phase 4: depth is live for materials (flag + surfaceMaterials + tier >= Q1 + fresh depth). Independent of depthFocus. */
  private var surfLive = false
  private var stageInit: SceneStage? = null
  private var dGlReady = false; private var dGlFailed = false
  private lateinit var compositeD: Prog
  private lateinit var opaque: Prog
  private lateinit var dSample: Prog
  private val opF = IntArray(1); private val opR = IntArray(1); private val opT = IntArray(1)
  private val dsF = IntArray(1); private val dsR = IntArray(1); private val dsT = IntArray(1)
  private var dsBuf: ByteBuffer? = null
  private var opaqueReady = false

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
    val assets = context.assets
    assetsMgr = assets
    inbox?.close()
    inbox = MaterialInbox(read = { path -> assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } })
    pending?.contextLost(); pending = null
    disabled.clear()
    materialActive = MaterialRegistry.ORIGINAL; materialStatus = ""
    renderer?.contextLost(); renderer = null; appliedId = MaterialRegistry.ORIGINAL // old programs/FBOs are gone; re-applied on the next tick
    blur = Prog(GlUtil.createProgram(VERT, BLUR_FRAG))
    composite = Prog(GlUtil.createProgram(VERT, COMPOSITE_FRAG))
    copy = Prog(GlUtil.createProgram(VERT, COPY_FRAG))
    down = Prog(GlUtil.createProgram(VERT, DOWN_FRAG))
    model = null; ringTex = null; shownId = -1 // GL context/size changed: old textures are gone
    dGlReady = false; dGlFailed = false; opaqueReady = false; dsBuf = null // perspective programs/FBOs are gone: rebuilt lazily when first needed
    // Stage GL is built lazily on the first enabled draw (flag off = zero stage GPU memory). New context: forget, never delete.
    // ponytail: a same-context re-init leaks the old stage targets (~21 MB), like this filter's own initFBO calls do.
    stageInit?.contextLost(); stageInit = null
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
    val persp = PerspectiveFlags.enabled
    val strict = FrameMetaBox.verifyFrames
    val source = if (!persp) null else if (strict) {
      val stamp = try { presentationNs?.invoke() ?: 0L } catch (_: RuntimeException) { 0L }
      FrameMetaBox.frames.consume(stamp)
    } else FrameMetaBox.latest
    updateQuality(now, persp, source, strict)
    val p = params
    val tempoOn = tempo && anticipate && !motionBypass
    val slow = slowRate > 0f && !motionBypass && !tempo
    val slowLive = slow && !recording // recording: plain scene at recordFps, retimed on export (no live burst baked in)
    val live = tempoOn || slowLive    // both keep the pooled ring
    cadence.uniqueFps = if (motionBypass) 0f else if (tempo) 8f else if (slowLive) 8f else if (slow) SlowMotion.recordFps(slowRate, savedSpeed) else p[I_CADENCE]
    if (tempoOn) ingest(now, source) else if (slowLive) ingestSlow(now, source) else freeRing()
    if (!slowLive) slowStatus = ""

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
        val id = if (slowLive) m.selectAt(burst!!.sourceTime(now / 1e9)) else m.select()
        fresh = id != shownId || needsRender
        if (fresh) { srcTex = ringTex!![(id % m.capacity).toInt()]; shownId = id; tempoUnique++ }
      }
    }
    publishStats(now, live, tempoOn)
    // A material-only rerender selects the same slot and metadata as the held pose.
    val selected = if (strict && live) poseMeta?.get(shownId) else source
    val matched = if (strict) FrameMetaBox.frames.current(selected) else selected
    if (strict && renderMeta != null && matched == null) fresh = true  // drop cached geometry immediately
    val pose = fresh && !switchOnly
    val matOn = !comparing && !bypass && (pending != null || materialActive != MaterialRegistry.ORIGINAL)
    val runMaterial = materialGate.tick(pose, fresh && switchOnly, matOn)
    // Hold = don't touch our output texture; encoder still gets a frame with a fresh PTS this tick.
    if (!fresh) return
    needsRender = false; switchPending = false
    renderMeta = matched
    if (strict) joinStatus = if (matched == null) "colour only · no verified depth frame" else
      "matched " + matched.timestampNs + " · depth " + matched.depthAgeMs.toInt() + " ms"
    if (pose) frameId++ // = selected pose changed (grain-seed hook for the look worker); a material switch keeps the pose + seed
    // Material stage: held pose -> material -> tilt-shift. Original never reaches here (exact bypass: no pass, no copy).
    // Perspective: depth rides in the held texture's ALPHA. Keep that texture for the depth reads (material output may write alpha 1).
    var depthTex = srcTex
    val nowMs = now / 1_000_000
    var dOn = false; var dbg = DebugView.OFF
    if (persp) {
      val st = sceneStage
      if (st != null && PerspectiveFlags.meshOn) { // after the held pose, before the material stage
        if (st !== stageInit) { stageInit?.release(); st.init(width, height); stageInit = st }
        srcTex = st.process(srcTex, width, height, matched); depthTex = srcTex
      }
      if ((!strict || matched != null) && PerspectiveFlags.depthFocus && depthGl()) {
        dOn = depthActive
        val d = PerspectiveFlags.debugView
        if (d == DebugView.DEPTH || d == DebugView.VALIDITY || d == DebugView.NORMALS) dbg = d
      }
      if (dOn) readFocus(depthTex, nowMs, p)
    }
    // Materials never see the depth alpha (some feed alpha into later passes): hand them an opaque copy. Surface variants additionally get the
    // held depth texture + intrinsics (Phase 4); flag off / no live depth = null = today's shaders byte-for-byte.
    if (runMaterial) {
      val m = matched
      var surf = if (persp && surfLive && m != null) SurfaceMath.fromMeta(m, depthTex, width, height, focusMeters) else null
      val opaqueIn = (dOn || surf != null) && opaqueGl()
      if (!opaqueIn) surf = null // surface shaders read depth from the held alpha; without the opaque colour copy they stay legacy
      srcTex = runMaterial(if (opaqueIn) opaqueCopy(srcTex) else srcTex, surf)
      detailStatus = when {
        !detailRequested -> "Screen detail"
        !strict -> "Screen detail · needs verified camera timestamps"
        matched == null -> "Screen detail · no matched depth"
        surf == null -> "Screen detail · " + depthNote.ifEmpty { "depth unavailable" }
        else -> renderer?.surfaceLimitation()?.ifEmpty { "Surface detail active" } ?: "Screen detail"
      }
    }

    val out = getRenderHandler().fboId[0]
    displayedBand = if (dbg == DebugView.OFF && !bypass && !Look.isBlurNeutral(p)) p else null
    if (dbg != DebugView.OFF) {
      drawDebug(dbg, out, srcTex, depthTex)
    } else if (bypass || Look.isBlurNeutral(p)) {
      // flag off: the original copy program, untouched. flag on: alpha forced to 1 (MiniatureFilter output alpha is always 1).
      if (persp && depthGl()) pass(opaque, out, width, height) { bindTex(opaque, "uTex", 0, srcTex) }
      else pass(copy, out, width, height) { bindTex(copy, "uTex", 0, srcTex) }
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
      val cp = if (dOn) compositeD else composite
      pass(cp, out, width, height) {
        val c = cp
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
        if (dOn) setDepthUniforms(c, depthTex, nowMs)
      }
    }
    glActiveTexture(GL_TEXTURE0)
    glBindFramebuffer(GL_FRAMEBUFFER, 0)
    renderMs = (System.nanoTime() - now) / 1e6f
  }

  /** Only the newest prepared text may enter the GL context. Keep rendering the old chain meanwhile. */
  private fun syncMaterial() {
    val want = materialId
    if (compareOriginal != comparing || detailRequested != surfaceDetail) {
      comparing = compareOriginal
      detailRequested = surfaceDetail
      switchPending = true; needsRender = true
    }
    if (materialSize != appliedSize) {
      appliedSize = materialSize
      switchPending = true; needsRender = true
    }
    if (want == materialActive && materialAmt != appliedAmt) {
      appliedAmt = materialAmt
      switchPending = true; needsRender = true
    }
    if (pending != null && pending?.activeId != want) { pending?.unload(); pending = null }
    if (want != appliedId) {
      inbox?.cancel()
      appliedId = want
      materialStatus = ""
    }
    if (want == materialActive || comparing || bypass || pending != null) return
    if (want in disabled && materialStatus.isNotEmpty()) return
    val m = materialRegistry.resolve(want, materialDebug)
    if (m.id in disabled) { unavailable(m); return }
    val mgr = assetsMgr ?: return
    if (m.isOriginal) {
      renderer?.unload(); renderer = null
      materialActive = MaterialRegistry.ORIGINAL
    } else {
      val ready = inbox?.request(m)
      if (ready == null) { materialStatus = "Preparing ${m.name}"; return }
      inbox?.cancel()
      val candidate = MaterialRenderer(mgr)
      try {
        candidate.load(ready.getOrThrow())
        if (want != materialId || compareOriginal) { candidate.unload(); return }
        pending = candidate
      } catch (_: Exception) {
        rejectCandidate(candidate)
        unavailable(m)
        return
      }
    }
    switchPending = true; needsRender = true; materialGate.onSwitch()
  }

  private fun runMaterial(src: Int, surf: SurfaceInput? = null): Int {
    val seed = ((frameId * 0.6180339887) % 1.0).toFloat()
    val next = pending
    pending = null
    if (next != null) {
      val requested = next.activeId
      try {
        val amt = materialAmt
        val image = next.render(src,width,height,seed,amt,surf,appliedSize)
        if (requested == materialId && !compareOriginal) {
          val old = renderer
          renderer = next; appliedAmt = amt; materialActive = requested; materialStatus = ""
          old?.unload()
          return image
        }
      } catch (_: Exception) { unavailable(materialRegistry.resolve(requested,materialDebug)) }
      rejectCandidate(next)
    }
    val r = renderer ?: return src
    return try { r.render(src,width,height,seed,appliedAmt,surf,appliedSize) }
    catch (_: Exception) {
      val m = materialRegistry.resolve(materialActive,materialDebug)
      r.unload(); renderer = null; materialActive = MaterialRegistry.ORIGINAL; unavailable(m)
      src
    }
  }

  private fun rejectCandidate(candidate: MaterialRenderer) {
    candidate.unload()
    // Only on the failed/cancelled path. Keep its GL state out of the validated chain.
    glActiveTexture(GL_TEXTURE0); glBindFramebuffer(GL_FRAMEBUFFER,0)
    for (i in 0..7) if (glGetError() == GL_NO_ERROR) break
  }

  private fun unavailable(m: Material) {
    disabled.add(m.id)
    val still = materialRegistry.resolve(materialActive,materialDebug).name
    materialStatus = "${m.name} unavailable · showing $still"
  }

  // ------------------------------------------------------------------ Miniature Perspective

  /** Q0/Q1 controller, once per output tick. Flag off: nothing but a cheap reset. */
  private fun updateQuality(nowNs: Long, flagOn: Boolean, meta: FrameMeta?, strict: Boolean) {
    if (!flagOn) {
      if (qualityTier != Quality.Q0 || depthActive || surfLive) { quality.reset(); qualityTier = Quality.Q0; depthActive = false; surfLive = false; liveSinceMs = -1; focusTracker.reset(); focusMeters = Float.NaN; depthNote = "" }
      return
    }
    if (meta?.sessionEpoch != lastMeta?.sessionEpoch) {
      quality.reset(); focusTracker.reset(); focusMeters = Float.NaN; liveSinceMs = -1
      if (strict) needsRender = true
    }
    if (meta !== lastMeta) { lastMeta = meta; lastMetaNs = nowNs }
    val fresh = meta != null && (strict || nowNs - lastMetaNs < META_STALE_NS) // no new frame metadata for 0.5 s = camera gone
    val tracking = fresh && meta!!.tracking
    val live = tracking && meta!!.depthLive && !DepthStaleness.isStale(meta.depthAgeMs)
    val nowMs = nowNs / 1_000_000
    val tier = quality.update(nowMs, true, tracking, live, thermalStatus)
    qualityTier = tier
    val on = tier >= Quality.Q1 && PerspectiveFlags.depthFocus && live
    if (on && !depthActive) liveSinceMs = nowMs
    if (!on) { liveSinceMs = -1; focusTracker.reset(); focusMeters = Float.NaN }
    if (on != depthActive) needsRender = true // re-render the held pose once so the held image matches the new tier
    depthActive = on
    // Existing diagnostic preference keeps the original behaviour until the verified path ships.
    val sl = tier >= Quality.Q1 && (PerspectiveFlags.surfaceMaterials || (strict && surfaceDetail)) && live
    if (sl != surfLive) { surfLive = sl; if (materialActive != MaterialRegistry.ORIGINAL) needsRender = true } // re-render the held pose once with/without surface mapping
    depthNote = when {
      meta == null -> "no ARCore frames"
      !fresh -> "ARCore frames stalled"
      !meta.tracking -> "not tracking"
      !meta.depthLive -> "no depth yet"
      DepthStaleness.isStale(meta.depthAgeMs) -> "depth stale ${meta.depthAgeMs.toInt()} ms"
      thermalStatus >= QualityController.THERMAL_SEVERE -> "thermal"
      tier < Quality.Q1 -> "settling"
      else -> "depth on"
    }
  }

  /** Compile the depth programs once (GL thread). A compile failure disables depth for this GL context and never touches the original path. */
  private fun depthGl(): Boolean {
    if (dGlReady) return true
    if (dGlFailed) return false
    return try {
      compositeD = Prog(GlUtil.createProgram(VERT, COMPOSITE_DEPTH_FRAG))
      opaque = Prog(GlUtil.createProgram(VERT, OPAQUE_FRAG))
      dSample = Prog(GlUtil.createProgram(VERT, DSAMPLE_FRAG))
      for (pr in listOf(compositeD, opaque, dSample)) {
        val ok = IntArray(1); glGetProgramiv(pr.id, GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { "depth program link" }
      }
      initFBO(DS_W, DS_H, dsF, dsR, dsT)
      dsBuf = ByteBuffer.allocateDirect(DS_W * DS_H * 4).order(ByteOrder.nativeOrder())
      dGlReady = true; true
    } catch (e: Throwable) {
      dGlFailed = true; depthNote = "depth shader unavailable"
      android.util.Log.w("LBF", "depth shaders disabled: ${e.message}")
      false
    }
  }

  private fun opaqueGl(): Boolean {
    if (!depthGl()) return false
    if (!opaqueReady) { initFBO(width, height, opF, opR, opT); opaqueReady = true }
    return true
  }

  private fun opaqueCopy(src: Int): Int {
    pass(opaque, opF[0], width, height) { bindTex(opaque, "uTex", 0, src) }
    return opT[0]
  }

  /** Tiny alpha readback (24x32 points) -> robust median depth inside the focal band -> ~200 ms smoothing. Fresh poses only. */
  private var focusEpochSeen = 0
  private fun readFocus(depthTex: Int, nowMs: Long, p: FloatArray) {
    if (PerspectiveFlags.focusEpoch != focusEpochSeen) { focusEpochSeen = PerspectiveFlags.focusEpoch; focusTracker.reset() } // new top-down centre: refresh the depth focus distance
    pass(dSample, dsF[0], DS_W, DS_H) { bindTex(dSample, "uTex", 0, depthTex) }
    val b = dsBuf!!; b.clear()
    glReadPixels(0, 0, DS_W, DS_H, GL_RGBA, GL_UNSIGNED_BYTE, b)
    for (i in depthCodes.indices) depthCodes[i] = b.get(i * 4).toInt() and 255
    val band = FocusBand.mask(DS_W, DS_H, p[Look.idx("focusY")], p[Look.idx("focusWidth")], Math.toRadians(p[Look.idx("angle")].toDouble()).toFloat(), width.toFloat() / height, depthBand)
    val inv = focusTracker.update(nowMs, depthCodes, band)
    focusMeters = if (inv.isNaN()) Float.NaN else 1f / inv
  }

  private fun setDepthUniforms(c: Prog, depthTex: Int, nowMs: Long) {
    bindTex(c, "sD", 5, depthTex)
    val m = renderMeta
    val fxn = if (m != null) m.fx / m.outW else 1.3f; val fyn = if (m != null) m.fy / m.outH else 1.3f * width / height
    val cxn = if (m != null) m.cx / m.outW else 0.5f; val cyn = if (m != null) m.cy / m.outH else 0.5f
    glUniform2f(c.u("uFocalN"), fxn, fyn); glUniform2f(c.u("uCenterN"), cxn, cyn)
    val tap = TAP_PX * width / 1080f
    glUniform2f(c.u("uTap"), tap / width, tap / height)
    val inv = focusTracker.invFocus
    glUniform1f(c.u("uInvFocus"), if (inv.isNaN()) -1f else inv)
    glUniform1f(c.u("uK"), DEPTH_K); glUniform1f(c.u("uShade"), DEPTH_SHADE)
    glUniform1f(c.u("uMix"), DepthFade.mix(nowMs, liveSinceMs))
    glUniform1i(c.u("uDebug"), 0)
    glActiveTexture(GL_TEXTURE0)
  }

  /** DEPTH / VALIDITY / NORMALS replace the picture (alignment check on the phone). */
  private fun drawDebug(mode: DebugView, out: Int, src: Int, depthTex: Int) {
    pass(compositeD, out, width, height) {
      val c = compositeD
      for (i in 0..4) bindTex(c, "s$i", i, src)
      setDepthUniforms(c, depthTex, System.nanoTime() / 1_000_000)
      glUniform1i(c.u("uDebug"), mode.ordinal) // DEPTH=1, VALIDITY=2, NORMALS=3
      glUniform1f(c.u("uAspect"), width.toFloat() / height)
    }
  }

  private fun publishStats(now: Long, live: Boolean, tempoStats: Boolean) {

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
    tempoStatus = if (tempoStats && m != null) "${m.state} lag ${(m.lag(now / 1e9) * 1000).toInt()}ms ring ${m.count}/${m.capacity} uniq ${"%.1f".format(uq * k)}/s sel #$shownId holds ${m.events}" else ""
    tempoUnique = 0; cadence.resetWindow(); windowStart = now
  }

  /** Pooled ring of [slots] owned RGBA textures + luma grid for the motion detector. Bounded: slots * w*h*4 bytes, allocated once. */
  private fun allocRing(slots: Int): TempoModel {
    val m = TempoModel(slots).also { model = it }
    val tex = IntArray(slots)
    glGenTextures(slots, tex, 0)
    for (x in tex) {
      glBindTexture(GL_TEXTURE_2D, x)
      glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }
    ringTex = tex
    poseMeta = if (FrameMetaBox.verifyFrames) PoseMetadata(tex.size) else null
    glGenFramebuffers(1, ringFbo, 0)
    lumaH = (lumaW * height.toFloat() / width).toInt().coerceIn(16, 64)
    initFBO(lumaW, lumaH, lf, lr, lt)
    lumaBuf = ByteBuffer.allocateDirect(lumaW * lumaH * 4).order(ByteOrder.nativeOrder())
    lumaA = ByteArray(lumaW * lumaH)
    lumaB = ByteArray(lumaW * lumaH)
    shownId = -1; lumaPrev = null; onsetDet.reset()
    return m
  }

  /**
   * Slow-burst ingest: store only the images a burst can show (8 per playback second = 8/rate per source second), so the
   * 2 s cap costs <= 34 slots. Capture, gyro and depth keep running at native cadence elsewhere; this only gates the ring copy.
   */
  private fun ingestSlow(nowNs: Long, source: FrameMeta?) {
    val rate = slowRate.toDouble()
    var m = model
    if (m != null && burst?.rate != rate) { freeRing(); m = null }
    if (m == null) {
      val slots = SlowMotion.slotsFor(rate, RING_BUDGET, width, height)
      m = allocRing(slots)
      burst = SlowBurst(rate, SlowMotion.delayCap(slots, rate))
      storeCadence.uniqueFps = (SlowMotion.UNIQUE_PER_PLAYBACK_SEC / rate).toFloat()
    }
    if (!storeCadence.tick(nowNs)) return
    val t = nowNs / 1e9
    val before = m.head
    val id = m.onFrame(t)
    if (id <= before) { shownId = -1; lumaPrev = null; burst!!.abort() }
    poseMeta?.store(id, source)
    val tex = ringTex!![(id % m.capacity).toInt()]
    glBindFramebuffer(GL_FRAMEBUFFER, ringFbo[0])
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
    pass(copy, ringFbo[0], width, height) { bindTex(copy, "uTex", 0, previousTexId) }
    pass(down, lf[0], lumaW, lumaH) { bindTex(down, "uTex", 0, tex); glUniform2f(down.u("uCell"), 1f / lumaW, 1f / lumaH) }
    val b = lumaBuf!!; b.clear()
    glReadPixels(0, 0, lumaW, lumaH, GL_RGBA, GL_UNSIGNED_BYTE, b)
    val luma = if (lumaPrev === lumaA) lumaB else lumaA
    for (i in luma.indices) luma[i] = (((b.get(i * 4).toInt() and 255) * 77 + (b.get(i * 4 + 1).toInt() and 255) * 150 + (b.get(i * 4 + 2).toInt() and 255) * 29) shr 8).toByte()
    val prev = lumaPrev; lumaPrev = luma
    val phoneMoving = phoneMotion() >= 0.6f // pointing the phone around: never buffer
    val sb = burst!!
    if (phoneMoving) sb.abort()
    // ponytail: absolute residual-motion threshold (unmeasured, tune on the phone); MotionOnset's adaptive baseline is tuned for 30 Hz frames.
    val moving = !phoneMoving && prev != null && FrameDiff.score(prev, luma, lumaW, lumaH, 1f) > MOVE_SCORE
    val force = slowForce && !phoneMoving; if (force) slowForce = false
    sb.update(t, moving, force)
    slowStatus = "SLOW ${"%.2f".format(rate)}x ${sb.state} buffered lag ${(sb.lag(t) * 1000).toInt()}ms/${(sb.cap * 1000).toInt()} ring ${m.count}/${m.capacity} cuts ${sb.cuts} skips ${sb.skips}"
  }

  /** Copy this camera frame into its ring slot, then feed the motion detector from a tiny luma readback (every frame; sync ~4 KB). */
  private fun ingest(nowNs: Long, source: FrameMeta?) {
    val t = nowNs / 1e9
    var m = model
    if (m == null) {
      m = allocRing((RING_BUDGET / (width.toLong() * height * 4)).toInt().coerceIn(8, 22))
    }
    val before = m.head
    val id = m.onFrame(t)
    if (id <= before) { shownId = -1; lumaPrev = null; onsetDet.reset() } // timestamp reset: ring + state cleared together
    m.advance(t)
    poseMeta?.store(id, source)
    val tex = ringTex!![(id % m.capacity).toInt()]
    glBindFramebuffer(GL_FRAMEBUFFER, ringFbo[0])
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
    pass(copy, ringFbo[0], width, height) { bindTex(copy, "uTex", 0, previousTexId) }
    // ponytail: sparse 3x3 box into a 32 px wide grid; readback stalls the GL thread a little, PBO if profiling says so.
    pass(down, lf[0], lumaW, lumaH) { bindTex(down, "uTex", 0, tex); glUniform2f(down.u("uCell"), 1f / lumaW, 1f / lumaH) }
    val b = lumaBuf!!; b.clear()
    glReadPixels(0, 0, lumaW, lumaH, GL_RGBA, GL_UNSIGNED_BYTE, b)
    val luma = if (lumaPrev === lumaA) lumaB else lumaA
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
    poseMeta = null; lumaPrev = null; lumaBuf = null
    ringTex = null; model = null; burst = null; shownId = -1; needsRender = true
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
    displayedBand = null
    renderMeta = null; lastMeta = null; lastMetaNs = 0
    updateQuality(0, false, null, false)
    joinStatus = "awaiting frames"
    freeRing()
    stageInit?.release(); stageInit = null
    if (dGlReady) {
      glDeleteProgram(compositeD.id); glDeleteProgram(opaque.id); glDeleteProgram(dSample.id)
      glDeleteFramebuffers(1, dsF, 0); glDeleteRenderbuffers(1, dsR, 0); glDeleteTextures(1, dsT, 0)
      if (opaqueReady) { glDeleteFramebuffers(1, opF, 0); glDeleteRenderbuffers(1, opR, 0); glDeleteTextures(1, opT, 0) }
      dGlReady = false; opaqueReady = false
    }
    inbox?.close(); inbox = null
    pending?.unload(); pending = null
    renderer?.unload(); renderer = null; appliedId = MaterialRegistry.ORIGINAL
    materialActive = MaterialRegistry.ORIGINAL; compareOriginal = false; comparing = false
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
    /** Residual-motion score (FrameDiff, stored-frame spacing) above which the scene counts as moving. Unmeasured starting value. */
    private const val MOVE_SCORE = 0.02f
    // Perspective internals (restrained on purpose; tune with the DEPTH debug view and A/B on the phone).
    private const val DS_W = 24; private const val DS_H = 32
    private const val META_STALE_NS = 500_000_000L
    /** CoC per 1/m of inverse-depth difference: |1/z - 1/zFocus| ~ 0.85 -> full blur. */
    private const val DEPTH_K = 1.2f
    /** Contact/normal shading strength (not shadows). */
    private const val DEPTH_SHADE = 0.18f
    /** Depth neighbourhood radius in output px at 1080 wide: foreground dilation, creases, normals. */
    private const val TAP_PX = 8f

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
    private const val OPAQUE_FRAG = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 v;
void main() { gl_FragColor = vec4(texture2D(uTex, v).rgb, 1.0); }
"""
    // Alpha (depth code) of the held texture on a coarse grid -> R, for the CPU median.
    private const val DSAMPLE_FRAG = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 v;
void main() { gl_FragColor = vec4(texture2D(uTex, v).a, 0.0, 0.0, 1.0); }
"""
    /**
     * Depth-aware composite (Q1 only; Q0 uses COMPOSITE_FRAG unchanged). Same band + pyramid as COMPOSITE_FRAG, plus:
     * - CoC proxy from |1/z - 1/zFocus| blended with the band (band = fallback where depth is invalid, and art direction: 30% stays),
     * - foreground dilation: CoC uses the NEAREST valid depth in a small cross, so sharp foreground edges stay sharp,
     * - subtle crease shading from opposite-neighbour pairs (not shadows) + a faint normal term, fading out across big jumps,
     * - debug views (uDebug 1 depth, 2 validity, 3 normals).
     * Depth: alpha of sD (held pre-material texture), decoded with DepthCodec.GLSL. Output alpha is always 1.
     */
    private const val COMPOSITE_DEPTH_FRAG = """
precision highp float;
uniform sampler2D s0; uniform sampler2D s1; uniform sampler2D s2; uniform sampler2D s3; uniform sampler2D s4;
uniform sampler2D sD;
uniform float uFocusY, uWidth, uFeather, uTop, uBottom, uRadiusPx, uAngle, uAspect;
uniform float uSharp;
uniform float uInvFocus, uK, uMix, uShade;
uniform vec2 uTap, uFocalN, uCenterN;
uniform int uDebug;
varying vec2 v;
${DepthCodec.GLSL}
float invAt(vec2 p) { float z = lbfDepth(texture2D(sD, p).a); return z < 0.0 ? -1.0 : 1.0 / z; }
vec3 posAt(vec2 p, float z) { return vec3((p - uCenterN) / uFocalN * z, -z); }
float crease(float zc, float i1, float i2) {
  if (i1 <= 0.0 || i2 <= 0.0) return 0.0;
  float z1 = 1.0 / i1; float z2 = 1.0 / i2;
  if (abs(z1 - z2) > 0.3 * zc) return 0.0;
  float rel = (zc - 0.5 * (z1 + z2)) / zc;
  float q = 0.0153 * zc; // one 8-bit inverse-depth step relative to depth: never read quantisation terraces as creases
  return smoothstep(1.5 * q + 0.01, 1.5 * q + 0.07, rel) * (1.0 - smoothstep(0.35, 0.55, rel));
}
void main() {
  vec2 tx = vec2(uTap.x, 0.0); vec2 ty = vec2(0.0, uTap.y);
  float ic = invAt(v);
  float iR = invAt(v + tx); float iL = invAt(v - tx); float iU = invAt(v + ty); float iD = invAt(v - ty);
  bool nOk = ic > 0.0 && iR > 0.0 && iL > 0.0 && iU > 0.0 && iD > 0.0;
  vec3 n = vec3(0.0, 0.0, 1.0);
  if (nOk) {
    float zc = 1.0 / ic;
    float tz = max(0.1, 0.12 * zc);
    float zr = 1.0 / iR; float zl = 1.0 / iL; float zu = 1.0 / iU; float zd = 1.0 / iD;
    nOk = abs(zr - zc) < tz && abs(zl - zc) < tz && abs(zu - zc) < tz && abs(zd - zc) < tz;
    if (nOk) n = normalize(cross(posAt(v + tx, zr) - posAt(v - tx, zl), posAt(v + ty, zu) - posAt(v - ty, zd)));
  }
  if (uDebug == 1) {
    if (ic < 0.0) { gl_FragColor = vec4(0.12, 0.0, 0.12, 1.0); return; }
    float t = sqrt(clamp((ic - 0.125) / 3.875, 0.0, 1.0));
    gl_FragColor = vec4(clamp(vec3(1.5 - abs(4.0 * t - 3.0), 1.5 - abs(4.0 * t - 2.0), 1.5 - abs(4.0 * t - 1.0)), 0.0, 1.0), 1.0);
    return;
  }
  if (uDebug == 2) { gl_FragColor = ic > 0.0 ? vec4(0.0, 0.8, 0.25, 1.0) : vec4(0.85, 0.0, 0.1, 1.0); return; }
  if (uDebug == 3) { gl_FragColor = nOk ? vec4(n * 0.5 + 0.5, 1.0) : vec4(0.3, 0.3, 0.3, 1.0); return; }

  vec2 uv = vec2(v.x, 1.0 - v.y);
  vec2 p = (uv - vec2(0.5, uFocusY)) * vec2(uAspect, 1.0);
  float d = dot(p, vec2(-sin(uAngle), cos(uAngle)));
  float outside = max(abs(d) - uWidth * 0.5, 0.0);
  float m = smoothstep(0.0, max(uFeather, 0.001), outside);
  float strength = d < 0.0 ? uTop : uBottom;
  float sigma = m * strength * uRadiusPx * 0.5;
  float f = sigma < 6.4 ? sigma / 6.4 : min(4.0, 1.0 + log2(sigma / 6.4));

  float iN = max(max(ic, iR), max(max(iL, iU), iD)); // nearest valid in the cross (foreground dilation)
  if (iN > 0.0 && uInvFocus > 0.0) f = mix(f, clamp(uK * abs(iN - uInvFocus), 0.0, 1.0) * 4.0, 0.7 * uMix);

  vec3 c0 = texture2D(s0, v).rgb;
  vec3 c1 = texture2D(s1, v).rgb;
  c0 = clamp(c0 + uSharp * (c0 - c1), 0.0, 1.0);
  vec3 c;
  if (f < 1.0) c = mix(c0, c1, f);
  else if (f < 2.0) c = mix(c1, texture2D(s2, v).rgb, f - 1.0);
  else if (f < 3.0) c = mix(texture2D(s2, v).rgb, texture2D(s3, v).rgb, f - 2.0);
  else c = mix(texture2D(s3, v).rgb, texture2D(s4, v).rgb, f - 3.0);

  if (ic > 0.0) {
    float zc = 1.0 / ic;
    float occ = 0.25 * (crease(zc, iR, iL) + crease(zc, iU, iD)
      + crease(zc, invAt(v + tx + ty), invAt(v - tx - ty)) + crease(zc, invAt(v + tx - ty), invAt(v - tx + ty)));
    float shade = 1.0 - 1.2 * uShade * uMix * occ;
    if (nOk) shade += 0.25 * uShade * uMix * (dot(n, normalize(vec3(0.35, 0.6, 0.7))) - 0.8);
    c *= clamp(shade, 0.75, 1.08);
  }
  gl_FragColor = vec4(c, 1.0);
}
"""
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

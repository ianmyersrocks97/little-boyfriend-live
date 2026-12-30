package com.mominc.lbf

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Glue: samples stability + GL acks at 10 Hz into the [ViewfinderCoordinator], turns its scene requests into [SceneSource] jobs, and
 * hands finished surrounds to [GlassFilter]. Main thread. Start/stop with the activity (stop frosts and resets readiness).
 */
class ViewfinderRuntime(
  ctx: Context,
  val glass: GlassFilter,
  source: SceneSource,
  cfg: VConfig,
  var style: SceneStyle,
) : ViewfinderHost {
  private val main = Handler(Looper.getMainLooper())
  private var source: SceneSource = source
  /** Photo styles always use this, whatever the scene-model picker says. */
  val photoSource = PhotoFrameSource(ctx.applicationContext)
  /** Material colour for a frame id: remembered for scans, and swapped into the live textures now. */
  fun setMaterial(id: String, idx: Int) { photoSource.colors[id] = idx; photoSource.recolor(id) { f, b -> glass.swapFrame(id, f, b) } }
  val stability = StabilityAnalyzer(ctx)
  val pose = PoseTracker(ctx)
  val coord = ViewfinderCoordinator(cfg, this)
  private var job: Cancelable? = null
  private var running = false
  var bypass = false
    private set
  private var pendingCfg: VConfig? = null

  init { glass.coordinator = coord; glass.onSample = stability::onSample; glass.pose = pose; glass.frameWanted = style.frameId }

  private fun now() = SystemClock.elapsedRealtime()

  private val loop = object : Runnable {
    override fun run() {
      if (!running) return
      if (!bypass) {
        coord.update(now(), Signals(glass.frames > 2, stability.motion, stability.alignment, glass.uploadedRev, glass.compositeRev, glass.failedRev, pose.tilt))
        // lock the AR hold pose when the surround starts revealing; any other state drops it (next reveal re-locks)
        val held = coord.state == VState.REVEALING || coord.state == VState.FOCUSED
        if (held && !pose.locked) pose.lock() else if (!held && pose.locked) pose.clear()
      }
      main.postDelayed(this, 100)
    }
  }

  fun start() {
    if (running) return
    running = true
    stability.start()
    pose.start()
    if (pendingCfg != null) applyCfg.run()
    main.post(loop)
  }

  /** Pause/background: frost, drop readiness, cancel the scene job. */
  fun stop() {
    running = false; main.removeCallbacks(applyCfg); main.removeCallbacks(loop); stability.stop(); stability.clearReference(); pose.stop()
    job?.cancel(); job = null
    coord.reset(now())
  }

  override fun requestScene(rev: Long, local: Boolean) {
    job?.cancel()
    stability.captureReference()
    job = (if (style.frameId != null) photoSource else source).prepare(SceneRequest(rev, style, coord.cfg.scale), local) { res ->
      if (!running || rev != coord.sceneRevision) {
        if (res is SceneResult.Ready) res.asset.release()
        return@prepare
      }
      when (res) {
        is SceneResult.Ready -> {
          val ok = res.asset.validate()
          if (ok) glass.offerScene(res.asset) else res.asset.release()
          coord.onSceneResult(rev, true, ok, now(), if (ok) null else "Scene failed validation")
        }
        is SceneResult.Failed -> coord.onSceneResult(rev, false, false, now(), res.reason)
      }
    }
  }

  /** Settings > Scene model change: swap the surround source and cfg together, then rescan. */
  fun useSource(s: SceneSource, cfg: VConfig) {
    job?.cancel(); job = null
    source = s
    coord.configChanged(now(), cfg, force = true)
  }

  override fun cancelScene(rev: Long) { job?.cancel(); job = null }

  /** Normal-camera bypass (outside the default viewfinder experience). Turning it off starts a fresh scan. */
  fun setBypass(on: Boolean) {
    bypass = on; glass.bypass = on
    if (!on) coord.reset(now())
  }

  /** Debounced: slider drags must not rebuild a scene on every tick. */
  fun setConfig(cfg: VConfig, newStyle: SceneStyle) {
    val styleChanged = newStyle != style
    style = newStyle
    pendingCfg = cfg
    main.removeCallbacks(applyCfg)
    if (styleChanged) { applyCfg.force = true; glass.frameWanted = newStyle.frameId }
    if (running) main.postDelayed(applyCfg, if (styleChanged) 0L else 500L)   // a frame switch is a deliberate tap: no debounce
  }

  private val applyCfg = object : Runnable {
    var force = false
    override fun run() { pendingCfg?.let { coord.configChanged(now(), it, force) }; pendingCfg = null; force = false }
  }

  /** User asked to rescan now. */
  fun rescan() { coord.configChanged(now(), coord.cfg, force = true); if (coord.state == VState.FALLBACK) coord.retry(now()) }

  fun photoNotReadyReason(): String? = if (bypass) null else coord.photoNotReadyReason()
  fun statusText(): String = if (bypass) "Normal camera (viewfinder bypass)" else coord.statusText()
  fun debug(): String = "state ${coord.state} rev ${coord.sceneRevision} · motion ${"%.2f".format(stability.motion)} · align ${"%.2f".format(stability.alignment)} · " +
    "tilt ${"%.1f".format(pose.tilt)}° · gl frames ${glass.frames} up ${glass.uploadedRev} comp ${glass.compositeRev}"
}

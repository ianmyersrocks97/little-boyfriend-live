package com.mominc.lbf

import kotlin.math.exp
import kotlin.math.ln

/** Plan v2 §9.4 states. */
enum class VState { SCANNING, SETTLING, PREPARING, VALIDATING, REVEALING, FOCUSED, REACQUIRING, FALLBACK }

/**
 * Tunables. All motion thresholds are device-tested parameters (plan §9.4), these are starting values.
 * Times are ms on the monotonic clock (SystemClock.elapsedRealtime) supplied by the caller, so the machine is deterministic in tests.
 */
data class VConfig(
  val stabilityMs: Long = 2_000,
  val revealMs: Long = 8_000,
  /** Live rectangle at full reveal, linear fraction of output. Plan: 0.60, adjustable 0.45-0.85. */
  val finalScale: Float = 0.60f,
  /** Fast defocus on a small disturbance. Clamped to 120-250 ms. */
  val reacquireMs: Long = 200,
  /** Cosmetic minimum between "all checks pass" and reveal; never overrides the checks. */
  val minDwellMs: Long = 250,
  /** After an invalidation, no new Settling until this has passed (anti-thrash). */
  val cooldownMs: Long = 600,
  /** Motion above threshold must persist this long before it counts as a disturbance once a scene exists. */
  val moveDebounceMs: Long = 150,
  val prepTimeoutMs: Long = 45_000,
  val validateTimeoutMs: Long = 10_000,
  val maxRetries: Int = 2,
  /** Motion is "normalised": 1.0 == threshold. Hysteresis: moving above [movingAbove], still below [stillBelow], else unchanged. */
  val movingAbove: Float = 1.0f,
  val stillBelow: Float = 0.55f,
  /** Background drift vs the scene's source frame; 1.0 == alignment budget. */
  val alignBudget: Float = 1.0f,
  /** True when the primary SceneSource is already local/procedural (then FALLBACK has nothing better to try). */
  val primaryIsLocal: Boolean = true,
  /** AR hold zone (Phase 3): once the scene is up, aiming within [safeDeg] of the locked pose stays sharp, blur ramps to
   *  [limitDeg], beyond it (for [moveDebounceMs]) the scene is dropped and rescanned. Small hand motion no longer invalidates. */
  val safeDeg: Float = 15f,
  val limitDeg: Float = 25f,
  /** Normalised motion that still breaks a held scene (a real shake/swing, not a hand wobble). */
  val shakeAbove: Float = 4f,
) {
  val reacqMs get() = reacquireMs.coerceIn(120, 250)
  val scale get() = finalScale.coerceIn(0.45f, 0.85f)
}

/** What the host samples (~10 Hz) and hands to [ViewfinderCoordinator.update]. */
data class Signals(
  val surfaceReady: Boolean,
  val motion: Float,
  val alignment: Float,
  val glUploadedRev: Long,
  val glCompositeRev: Long,
  val glFailedRev: Long,
  /** Angle from the pose locked at reveal start, degrees (0 when no pose is locked). */
  val tiltDeg: Float = 0f,
)

/** The conjunctive readiness gate. Every field must hold for the SAME current revision. */
data class Checks(
  val surface: Boolean, val stable: Boolean, val candidate: Boolean, val valid: Boolean,
  val uploaded: Boolean, val composited: Boolean, val aligned: Boolean,
) {
  val allPass get() = surface && stable && candidate && valid && uploaded && composited && aligned
}

/** Reveal/reacquire animation anchors; immutable, published atomically with the state. */
data class Timeline(
  val revealStartMs: Long = 0, val revealMs: Long = 8000, val finalScale: Float = 0.60f,
  val reacqStartMs: Long = 0, val reacqMs: Long = 200, val reacqFromScale: Float = 1f, val reacqFromDefocus: Float = 1f,
)

/** Immutable snapshot read by the GL thread. */
data class Snap(val state: VState, val rev: Long, val t: Timeline)

/** Live-rect scale (1.0 = fills output) and extra glass defocus (1 = fully frosted). */
data class Optics(val scale: Float, val defocus: Float)

interface ViewfinderHost {
  /** Build a surround for [rev] (async). [local] = must be an on-device/procedural source (fallback). Answer via onSceneResult. */
  fun requestScene(rev: Long, local: Boolean)
  fun cancelScene(rev: Long)
}

/** Pure curve math (plan §9.5). */
object RevealMath {
  fun smoothstep(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
  /** s = exp(lerp(ln sStart, ln sEnd, e)), e = 3u^2 - 2u^3. */
  fun scale(u: Float, sEnd: Float, sStart: Float = 1f): Float {
    val e = smoothstep(0f, 1f, u)
    return exp(ln(sStart) + (ln(sEnd) - ln(sStart)) * e)
  }
  /** Extra glass defocus: heavy at the start, eased out over the middle/end (smoothstep(0.10, 0.85, u)). */
  fun defocus(u: Float) = 1f - smoothstep(0.10f, 0.85f, u)

  fun sample(snap: Snap, now: Long): Optics {
    val t = snap.t
    return when (snap.state) {
      VState.REVEALING -> {
        val u = ((now - t.revealStartMs).toFloat() / t.revealMs).coerceIn(0f, 1f)
        Optics(scale(u, t.finalScale), defocus(u))
      }
      VState.FOCUSED -> Optics(t.finalScale, 0f)
      VState.REACQUIRING -> {
        val v = ((now - t.reacqStartMs).toFloat() / t.reacqMs).coerceIn(0f, 1f)
        Optics(t.reacqFromScale + (1f - t.reacqFromScale) * smoothstep(0f, 1f, v), t.reacqFromDefocus + (1f - t.reacqFromDefocus) * v)
      }
      else -> Optics(1f, 1f) // scanning .. validating, fallback: fully frosted, no surround exposed
    }
  }
}

/**
 * Plan v2 §9.4 state machine. Main-thread only; the GL thread reads [snap] (a volatile immutable snapshot).
 * Readiness is a conjunction of real checks for the current [sceneRevision], never elapsed time alone.
 * Late results for an old revision are ignored ([onSceneResult]).
 */
class ViewfinderCoordinator(var cfg: VConfig = VConfig(), private val host: ViewfinderHost) {
  @Volatile var snap = Snap(VState.SCANNING, 0, Timeline())
    private set
  val state get() = snap.state
  val sceneRevision get() = snap.rev

  // per-revision scene facts
  private var candidateRev = -1L
  private var candidateValid = false
  private var retries = 0
  private var usedFallback = false
  var lastFailure: String? = null
    private set

  // motion tracking
  private var moving = false
  private var movingSince = -1L
  private var stillSince = -1L
  private var cooldownUntil = 0L
  private var phaseStart = 0L
  private var tiltOutSince = -1L

  fun checks(sig: Signals, now: Long): Checks {
    val rev = snap.rev
    return Checks(
      surface = sig.surfaceReady,
      stable = !moving && stillSince >= 0 && now - stillSince >= cfg.stabilityMs,
      candidate = candidateRev == rev,
      valid = candidateRev == rev && candidateValid,
      uploaded = sig.glUploadedRev == rev,
      composited = sig.glCompositeRev == rev,
      aligned = sig.alignment <= cfg.alignBudget,
    )
  }

  /** Call ~10 Hz from the main thread. */
  fun update(now: Long, sig: Signals) {
    trackMotion(now, sig.motion)
    // Surface/context lost (pause, recreation): old texture handles are invalid, readiness is re-earned from scratch.
    if (!sig.surfaceReady && state != VState.SCANNING) { reset(now); return }
    val held = state == VState.REVEALING || state == VState.FOCUSED
    if (sig.tiltDeg <= cfg.limitDeg) tiltOutSince = -1L else if (tiltOutSince < 0) tiltOutSince = now
    val disturbed = if (held) (tiltOutSince >= 0 && now - tiltOutSince >= cfg.moveDebounceMs) || sig.motion > cfg.shakeAbove
      else (moving && movingSince >= 0 && now - movingSince >= cfg.moveDebounceMs) || sig.alignment > cfg.alignBudget
    when (state) {
      VState.SCANNING -> if (sig.surfaceReady && now >= cooldownUntil && !moving) enter(VState.SETTLING, now)
      VState.SETTLING -> when {
        moving -> enter(VState.SCANNING, now)
        stillSince >= 0 && now - stillSince >= cfg.stabilityMs -> startPrepare(now, local = false)
      }
      VState.PREPARING -> when {
        disturbed -> invalidate(now)
        now - phaseStart > cfg.prepTimeoutMs -> toFallback(now, "Scene preparation timed out")
      }
      VState.VALIDATING -> when {
        disturbed -> invalidate(now)
        sig.glFailedRev == snap.rev -> rejectCandidate(now, "GPU composite failed")
        checks(sig, now).allPass && now - phaseStart >= cfg.minDwellMs -> beginReveal(now)
        now - phaseStart > cfg.validateTimeoutMs -> rejectCandidate(now, "Scene validation timed out")
      }
      VState.REVEALING -> when {
        disturbed -> invalidate(now)
        now - snap.t.revealStartMs >= snap.t.revealMs -> publish(VState.FOCUSED, snap.rev, snap.t)
      }
      VState.FOCUSED -> if (disturbed) invalidate(now)
      VState.REACQUIRING -> if (now - snap.t.reacqStartMs >= snap.t.reacqMs) enter(VState.SCANNING, now)
      VState.FALLBACK -> if (moving) enter(VState.SCANNING, now) // camera moved: start over; otherwise wait for retry()
    }
  }

  /** Candidate from the SceneSource. Stale revision or wrong state: ignored. */
  fun onSceneResult(rev: Long, ok: Boolean, valid: Boolean, now: Long, reason: String? = null) {
    if (rev != snap.rev) return
    if (state != VState.PREPARING && state != VState.FALLBACK) return
    if (!ok) { rejectCandidate(now, reason ?: "Scene unavailable"); return }
    candidateRev = rev; candidateValid = valid
    if (!valid) { rejectCandidate(now, reason ?: "Scene failed validation"); return }
    lastFailure = null
    enter(VState.VALIDATING, now)
  }

  /** Camera surface gone or app paused: drop everything, frosted Scanning with a fresh revision. */
  fun reset(now: Long) {
    bumpRev(); retries = 0; usedFallback = false; cooldownUntil = now + cfg.cooldownMs
    enter(VState.SCANNING, now)
  }

  /** User retry from FALLBACK (or any state): back to Scanning with a fresh revision. */
  fun retry(now: Long) { if (state == VState.FALLBACK) { bumpRev(); retries = 0; usedFallback = false; enter(VState.SCANNING, now) } }

  /** Config changed. A different final scale (or [force], e.g. new scene style) makes whatever is on screen stale; timing-only changes just apply. */
  fun configChanged(now: Long, newCfg: VConfig, force: Boolean = false) {
    val stale = force || newCfg.scale != cfg.scale
    cfg = newCfg
    if (stale && state != VState.SCANNING && state != VState.SETTLING && state != VState.REACQUIRING) invalidate(now)
  }

  /** Photo is only for a validated, revealed scene. */
  fun photoNotReadyReason(): String? = if (state == VState.FOCUSED) null else "Still focusing. Photo unlocks when the scene is ready."

  fun statusText(): String = when (state) {
    VState.SCANNING -> "Hold steady..."
    VState.SETTLING -> "Steady, settling..."
    VState.PREPARING -> "Preparing miniature scene"
    VState.VALIDATING -> "Checking scene"
    VState.REVEALING, VState.FOCUSED -> ""
    VState.REACQUIRING -> "Camera moved"
    VState.FALLBACK -> (lastFailure ?: "Scene unavailable") + ". Move the phone to retry, or use normal camera in Settings."
  }

  // ------------------------------------------------------------------ internals

  private fun trackMotion(now: Long, m: Float) {
    val was = moving
    if (m > cfg.movingAbove) moving = true else if (m < cfg.stillBelow) moving = false
    if (moving && !was) movingSince = now
    if (!moving) movingSince = -1
    if (moving) stillSince = -1 else if (stillSince < 0) stillSince = now
  }

  private fun publish(s: VState, rev: Long, t: Timeline) { snap = Snap(s, rev, t) }

  private fun bumpRev() { host.cancelScene(snap.rev); publish(snap.state, snap.rev + 1, snap.t); candidateRev = -1; candidateValid = false }

  private fun enter(s: VState, now: Long) {
    phaseStart = now
    publish(s, snap.rev, snap.t)
  }

  private fun startPrepare(now: Long, local: Boolean) {
    bumpRev()
    retries = 0; usedFallback = local
    phaseStart = now
    publish(VState.PREPARING, snap.rev, snap.t)
    host.requestScene(snap.rev, local)
  }

  /** Candidate rejected / failed: retry within budget, then local fallback, then stay frosted in FALLBACK. */
  private fun rejectCandidate(now: Long, why: String) {
    lastFailure = why
    if (retries < cfg.maxRetries && state != VState.FALLBACK) {
      retries++; bumpRev(); phaseStart = now
      publish(VState.PREPARING, snap.rev, snap.t)
      host.requestScene(snap.rev, usedFallback)
      return
    }
    toFallback(now, why)
  }

  private fun toFallback(now: Long, why: String) {
    lastFailure = why
    bumpRev(); phaseStart = now
    publish(VState.FALLBACK, snap.rev, snap.t)
    if (!cfg.primaryIsLocal && !usedFallback) { usedFallback = true; retries = 0; host.requestScene(snap.rev, true) }
  }

  private fun beginReveal(now: Long) {
    phaseStart = now
    publish(VState.REVEALING, snap.rev, Timeline(revealStartMs = now, revealMs = cfg.revealMs, finalScale = cfg.scale, reacqMs = cfg.reacqMs))
  }

  /** Scene stale: drop it (rev++ so any late result is rejected) and frost. Visible content -> Reacquiring, else back to Scanning. */
  private fun invalidate(now: Long) {
    val visible = state == VState.REVEALING || state == VState.FOCUSED
    val o = if (visible) RevealMath.sample(snap, now) else Optics(1f, 1f)
    bumpRev()
    cooldownUntil = now + cfg.cooldownMs
    retries = 0; usedFallback = false
    if (visible) {
      phaseStart = now
      publish(VState.REACQUIRING, snap.rev, snap.t.copy(reacqStartMs = now, reacqMs = cfg.reacqMs, reacqFromScale = o.scale, reacqFromDefocus = o.defocus))
    } else enter(VState.SCANNING, now)
  }
}

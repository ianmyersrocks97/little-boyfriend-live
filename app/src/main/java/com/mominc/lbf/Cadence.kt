package com.mominc.lbf

/**
 * Live stop-motion scheduler (plan v2 §5.5). Pure logic, no GL, so it's unit-tested.
 *
 * slot = floor((now - origin) * uniqueFps); a new image is retained only when the slot changes.
 * Drift-free (absolute monotonic clock, never "time since last render"), no backlog:
 * a late tick jumps to the current slot and the skipped slots are counted as misses.
 * Natural (uniqueFps >= 30 or <= 0) refreshes on every new camera frame.
 */
class Cadence {
  var uniqueFps = 15f
    set(v) { if (v != field) { field = v; origin = -1L } } // rebase on change; PTS untouched

  private var origin = -1L
  private var lastSlot = -1L
  private var lastTickNs = 0L

  // diagnostics, per window
  var ticks = 0; private set
  var refreshes = 0; private set
  var misses = 0L; private set

  val natural get() = uniqueFps <= 0f || uniqueFps >= 30f

  /** Same camera frame drawn twice (RootEncoder draws filters for encoder AND preview). */
  fun isDuplicate(nowNs: Long) = lastTickNs != 0L && nowNs - lastTickNs < DUP_NS

  /** Call once per distinct output tick. True = process and retain a fresh camera image. */
  fun tick(nowNs: Long): Boolean {
    lastTickNs = nowNs
    ticks++
    if (natural) { refreshes++; return true }
    if (origin < 0) { origin = nowNs; lastSlot = 0; refreshes++; return true }
    // +half a 30 fps output period: frames that land exactly on a slot edge (perfect pacing)
    // don't truncate into the previous slot, and ±16 ms jitter can't flip the decision.
    val slot = ((nowNs - origin + HALF_TICK_NS) * uniqueFps.toDouble() / 1e9).toLong()
    if (slot == lastSlot) return false
    if (slot > lastSlot + 1) misses += slot - lastSlot - 1
    lastSlot = slot
    refreshes++
    return true
  }

  fun resetWindow() { ticks = 0; refreshes = 0 }

  companion object {
    /** 8 fps + anticipation hold + 1.5x catch-up ([TempoModel]); same cadence as Exp 8, different time model. */
    const val LIVE = "Extreme 8 Live"
    const val DUP_NS = 4_000_000L
    const val HALF_TICK_NS = 1_000_000_000L / 60
    /** Motion presets: label -> unique images/sec (0 = Natural). */
    val PRESETS = linkedMapOf("Natural" to 0f, "Light 20" to 20f, "LB 15" to 15f, "Clay 12" to 12f, "Extreme 10" to 10f, "Exp 8" to 8f, LIVE to 8f)
  }
}

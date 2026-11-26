package com.mominc.lbf

import kotlin.math.floor
import kotlin.math.min

/**
 * Slow presets (plan section 6). Pure logic, no GL/Android, unit-tested.
 * Saved video: master recorded at [recordFps] unique source images/s, then retimed by [exportSpeed] (PlaybackExportWorker):
 * sourceTime = start + s * playbackTime, outputDuration = sourceDuration / s, 8 unique images per PLAYBACK second.
 * Live: bounded buffered bursts ([SlowBurst]) over a pooled ring, never more than [MAX_EXTRA_DELAY] behind real time.
 */
object SlowMotion {
  const val UNIQUE_PER_PLAYBACK_SEC = 8
  const val MAX_EXTRA_DELAY = 2.0
  const val BYTES_720x1280 = 720L * 1280 * 4 // 3.52 MiB
  /** Preset label -> playback rate. Natural 1.00x and every older preset stay in Cadence.PRESETS. */
  val PRESETS = linkedMapOf("Slow 75%" to 0.75f, "Slow 50%" to 0.50f)

  /** Total retime factor; rate 0 = slow preset off, so the legacy Saved-speed value is untouched. */
  fun exportSpeed(rate: Float, saved: Float): Float = if (rate <= 0f) saved else rate * saved

  /** Unique source images per source second the recorder must keep so the retimed clip has 8 unique per playback second. */
  fun recordFps(rate: Float, saved: Float = 1f): Float = min(30f, UNIQUE_PER_PLAYBACK_SEC / exportSpeed(rate, saved))

  /** Source time shown at playback time [playbackSec] (continuous map; unique frames sample it every s/8 s). */
  fun sourceTime(startSec: Double, s: Double, playbackSec: Double) = startSec + s * playbackSec

  /** Ring slots for a pooled GPU ring of [budgetBytes] at [w]x[h] RGBA (bounded 8..40). */
  fun ringSlots(budgetBytes: Long, w: Int, h: Int) = (budgetBytes / (w.toLong() * h * 4)).toInt().coerceIn(8, 40)

  /** Slots a burst of [rate] needs for the full cap (8 stored images per playback second, 2 spare), bounded by the byte budget. */
  fun slotsFor(rate: Double, budgetBytes: Long, w: Int, h: Int) =
    minOf(ringSlots(budgetBytes, w, h), Math.ceil(MAX_EXTRA_DELAY * UNIQUE_PER_PLAYBACK_SEC / rate).toInt() + 2)

  /** Largest lag the ring can hold: slots store 8/s source images, 2 slots spare, never above the 2 s cap. */
  fun delayCap(slots: Int, rate: Double) = min(MAX_EXTRA_DELAY, (slots - 2) * rate / UNIQUE_PER_PLAYBACK_SEC)
}

/**
 * Live bounded slow burst. Inputs: wall time [now] (s) and whether the scene is moving, once per stored frame.
 * IDLE: source time == now (no delay). Motion for [startSec] (or force) -> BURST: the shown source time advances
 * at [rate]x in steps of rate/8 s every 1/8 s of playback (hold/repeat, no interpolation), so lag grows (1 - rate) per second.
 * Rest for [restSec] -> cut back to now (never a catch-up). Lag reaching [cap] -> controlled skip to now.
 * sourceTime() is monotone and, between cuts/skips, never advances faster than real time.
 */
class SlowBurst(val rate: Double, val cap: Double = SlowMotion.MAX_EXTRA_DELAY, private val startSec: Double = 0.1, private val restSec: Double = 0.4) {
  enum class State { IDLE, BURST }
  var state = State.IDLE; private set
  var cuts = 0; private set
  var skips = 0; private set
  private var t0 = 0.0; private var src0 = 0.0
  private var movingSince = Double.NaN; private var quietSince = Double.NaN

  /** Source time to display now. */
  fun sourceTime(now: Double): Double {
    if (state == State.IDLE) return now
    val slot = floor((now - t0) * SlowMotion.UNIQUE_PER_PLAYBACK_SEC)
    return src0 + rate * slot / SlowMotion.UNIQUE_PER_PLAYBACK_SEC
  }
  fun lag(now: Double) = now - sourceTime(now)

  fun update(now: Double, moving: Boolean, force: Boolean = false) {
    if (state == State.IDLE) {
      if (!moving) movingSince = Double.NaN else if (movingSince.isNaN()) movingSince = now
      if (force || (!movingSince.isNaN() && now - movingSince >= startSec)) {
        state = State.BURST; t0 = now; src0 = now; quietSince = Double.NaN; movingSince = Double.NaN
      }
      return
    }
    if (moving) quietSince = Double.NaN else if (quietSince.isNaN()) quietSince = now
    when {
      !quietSince.isNaN() && now - quietSince >= restSec -> { state = State.IDLE; cuts++ }
      lag(now) >= cap - rate / SlowMotion.UNIQUE_PER_PLAYBACK_SEC -> { state = State.IDLE; skips++ } // next step would pass the cap
    }
  }

  /** Phone moved a lot / mode switched: drop out of the burst without counting. */
  fun abort() { state = State.IDLE; movingSince = Double.NaN; quietSince = Double.NaN }
}

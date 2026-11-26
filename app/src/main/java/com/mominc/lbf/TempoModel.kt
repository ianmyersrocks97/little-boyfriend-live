package com.mominc.lbf

/**
 * Extreme 8 Live time model (handoff §3). Pure logic, no GL: the GL side keeps a ring of owned textures,
 * slot = frame id % [capacity]; this class owns timestamps, the playhead clock and the state machine.
 * Units: seconds on ONE monotonic clock (frame ts == arrival time, same clock as `now`).
 *
 *   WARMUP -> NORMAL -> HOLD -> CATCH_UP -> NORMAL ;  NORMAL/CATCH_UP -> RECOVERY -> NORMAL
 *
 * playhead = the source time being shown; lag = now - playhead. NORMAL keeps lag at [targetDelay]; an onset pins the
 * last shown (pre-motion) frame and freezes the playhead for [holdSec]; CATCH_UP runs it at [speed]x until the lag
 * is back at target: catchup = (lag - target) / (speed - 1). Frames are never requested from the future and the
 * selected id never goes backwards.
 */
class TempoModel(val capacity: Int = 22) {
  enum class State { WARMUP, NORMAL, HOLD, CATCH_UP, RECOVERY }

  var targetDelay = 0.15; var maxDelay = 0.45; var holdSec = 0.25; var speed = 1.5
  var safety = 0.05; var minSpacing = 1.0
  /** Max age of the shown frame: maxDelay + 125 ms selection margin (ring history ~0.65 s with 2 source frames spare). */
  var maxAge = 0.575
  /** Off = no lag, no holds: plays the newest frame (plain 8 fps). */
  var anticipate = true
  private val target get() = if (anticipate) targetDelay else 0.0

  var state = State.WARMUP; private set
  var playhead = Double.NaN; private set
  var events = 0; private set
  /** Newest frame id, -1 = none. */
  var head = -1L; private set
  val count get() = if (head < 0) 0 else minOf(head + 1, capacity.toLong()).toInt()
  private val ts = DoubleArray(capacity)
  private var dt = 1.0 / 30
  private var lastNow = Double.NaN
  private var holdUntil = 0.0
  private var lastEventAt = -1e9
  private var recoverUntil = 0.0
  private var pinned = -1L
  var lastSel = -1L; private set

  fun tsOf(id: Long) = ts[(id % capacity).toInt()]
  private fun oldest() = maxOf(0L, head - capacity + 1)
  fun lag(now: Double) = if (playhead.isNaN()) 0.0 else now - playhead
  /** Age limit actually usable with this ring (2 frames spare); clamps hold, never grows memory. */
  private fun ageMax() = minOf(maxAge, (capacity - 3) * dt)

  fun reset() { head = -1; lastSel = -1; pinned = -1; playhead = Double.NaN; lastNow = Double.NaN; state = State.WARMUP }

  /** Ingest a camera frame; returns its id (GL copies it into slot id % capacity). A non-monotonic ts clears everything. */
  fun onFrame(t: Double): Long {
    if (head >= 0) {
      val prev = tsOf(head)
      if (t <= prev) reset()
      else {
        dt += 0.1 * ((t - prev).coerceAtMost(0.2) - dt)
        if (t - prev > 0.3 && state != State.WARMUP) { state = State.RECOVERY; recoverUntil = t + 0.2 }
      }
    }
    head++; ts[(head % capacity).toInt()] = t
    return head
  }

  /** Move the playhead to wall time [now] (call after [onFrame], every GL tick). */
  fun advance(now: Double) {
    if (head < 0) return
    if (state == State.WARMUP) {
      if (now - tsOf(oldest()) < target) return
      playhead = now - target; state = State.NORMAL; lastNow = now; return
    }
    var t = if (lastNow.isNaN()) now else lastNow
    lastNow = now
    var guard = 0
    while (t < now - 1e-9 && guard++ < 8) {
      val rem = now - t
      when (state) {
        State.HOLD -> {
          val seg = minOf(rem, holdUntil - t); t += seg.coerceAtLeast(0.0)
          if (t >= holdUntil - 1e-9) state = State.CATCH_UP
        }
        State.CATCH_UP -> {
          val need = (t - playhead - target) / (speed - 1)
          if (need <= 1e-9) { playhead = maxOf(playhead, t - target); state = State.NORMAL; continue }
          val seg = minOf(rem, need); playhead += seg * speed; t += seg
          if (seg >= need - 1e-9) { playhead = t - target; state = State.NORMAL }
        }
        State.NORMAL -> {
          val lag = t - playhead
          if (lag > target + 0.003) { state = State.CATCH_UP; continue }
          // lag below target (anticipation just enabled): play at 0.75x until it refills; never rewinds.
          val slow = lag < target - 0.003
          val seg = if (slow) minOf(rem, (target - lag) / 0.25) else rem
          playhead += seg * (if (slow) 0.75 else 1.0); t += seg
        }
        State.RECOVERY -> { playhead = maxOf(playhead, now - target); t = now; if (now >= recoverUntil) state = State.NORMAL }
        State.WARMUP -> return
      }
    }
    if ((state == State.NORMAL || state == State.CATCH_UP) && (now - playhead > maxDelay + 0.02 || now - tsOf(maxOf(lastSel, oldest())) > ageMax() + dt)) {
      state = State.RECOVERY; recoverUntil = now + 0.2; playhead = maxOf(playhead, now - target) // bounded forward resync
    }
  }

  /**
   * Motion onset whose first moving frame is [onsetTs]. Starts an anticipation hold if allowed; false = skipped
   * (cooldown, lag not recovered, no pre-onset frame on screen, or no headroom).
   */
  fun onset(now: Double, onsetTs: Double): Boolean {
    if (!anticipate || state != State.NORMAL || lastSel < oldest() || now - lastEventAt < minSpacing) return false
    if (kotlin.math.abs(now - playhead - target) > 0.02 || tsOf(lastSel) >= onsetTs) return false
    val hold = minOf(holdSec, ageMax() - safety - (now - tsOf(lastSel)), maxDelay - (now - playhead) - safety)
    if (hold < MIN_HOLD) return false
    state = State.HOLD; holdUntil = now + hold; lastEventAt = now; pinned = lastSel; events++
    return true
  }

  /** Large phone motion mid-hold: end the freeze now and catch up (bounded). */
  fun abortHold() { if (state == State.HOLD) state = State.CATCH_UP }

  /** Frame id to show on a selection tick: latest retained frame at or before the playhead (the pinned one while holding). */
  fun select(): Long {
    if (head < 0) return -1
    val cand = when {
      state == State.HOLD && pinned >= oldest() -> pinned
      state == State.WARMUP -> oldest()
      else -> { var i = head; while (i > oldest() && tsOf(i) > playhead) i--; i }
    }
    lastSel = maxOf(cand, lastSel, oldest())
    return lastSel
  }

  /** Slow-burst selection ([SlowBurst] owns the clock, this class only the ring): latest retained frame at or before [src]; never goes backwards. */
  fun selectAt(src: Double): Long {
    if (head < 0) return -1
    var i = head; while (i > oldest() && tsOf(i) > src) i--
    lastSel = maxOf(i, lastSel, oldest())
    return lastSel
  }

  companion object { const val MIN_HOLD = 0.125 }
}

/**
 * Motion-onset trigger on a per-frame residual-motion score (FrameDiff on low-res luma of consecutive frames).
 * Baseline = rolling stationary median; trigger above median + 4 MAD for [need] consecutive frames, re-arm below
 * median + 2 MAD for [quiet] s. Absolute floors keep a noise-free fixture from triggering on rounding. Starting
 * constants for device tuning, not measured.
 */
class MotionOnset(private val need: Int = 3, private val quiet: Double = 0.2, private val floorHi: Float = 0.012f) {
  private val hist = FloatArray(45); private var n = 0
  private var armed = true; private var run = 0; private var runStart = 0.0; private var quietSince = -1.0

  fun reset() { n = 0; armed = true; run = 0; quietSince = -1.0 }

  /** Returns the ts of the first moving frame when an onset fires, else NaN. [suppress] = phone moving / not ready. */
  fun feed(t: Double, score: Float, suppress: Boolean): Double {
    if (suppress) { run = 0; return Double.NaN }
    val k = minOf(n, hist.size)
    val s = hist.copyOf(k).also { it.sort() }
    val med = if (k == 0) score else s[k / 2]
    val dev = FloatArray(k) { kotlin.math.abs(s[it] - med) }.also { it.sort() }
    val mad = maxOf(if (k == 0) 0f else dev[k / 2], 0.0015f)
    val hi = maxOf(floorHi, med + 4 * mad); val lo = maxOf(floorHi / 2, med + 2 * mad)
    if (!armed) {
      if (score < lo) { if (quietSince < 0) quietSince = t; if (t - quietSince >= quiet) armed = true } else quietSince = -1.0
      return Double.NaN
    }
    if (score > hi && k >= 8) {
      if (run++ == 0) runStart = t
      if (run >= need) { armed = false; run = 0; quietSince = -1.0; return runStart }
    } else { run = 0; hist[n++ % hist.size] = score }
    return Double.NaN
  }
}

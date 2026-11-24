package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** §8 Temporal acceptance: 30 fps capture, Cadence selection ticks at 8 unique/s, 150 ms lag, 250 ms hold, 1.5x catch-up. */
class TempoModelTest {
  private val S = 1_000_000_000L

  /** Drives model + Cadence like MiniatureFilter.draw: one step per 30 fps camera frame. */
  private class Rig(capacity: Int = 22, fps: Double = 30.0, jitterMs: Double = 0.0, seed: Int = 3) {
    val m = TempoModel(capacity)
    val cad = Cadence().apply { uniqueFps = 8f }
    val t0 = 100.0
    var i = 0L
    var now = t0
    private val rnd = Random(seed)
    private val dt = 1.0 / fps
    private val jit = jitterMs / 1000
    val selTs = ArrayList<Double>(); val lags = ArrayList<Double>(); val times = ArrayList<Double>(); val states = ArrayList<TempoModel.State>()
    var lastId = -2L; var unique = 0
    var onFrame: (Rig) -> Unit = {}

    fun step() {
      now = t0 + i * dt + (if (jit > 0) (rnd.nextDouble() * 2 - 1) * jit else 0.0); i++
      m.onFrame(now); m.advance(now); onFrame(this)
      if (cad.tick((now * 1e9).toLong())) {
        val id = m.select()
        if (id != lastId) { unique++; lastId = id }
      }
      selTs += if (m.lastSel >= 0) m.tsOf(m.lastSel) else Double.NaN
      lags += m.lag(now); times += now; states += m.state
    }
    fun run(sec: Double) { val end = i + (sec / dt).toLong(); while (i < end) step() }
  }

  @Test fun eightUniquePerSecondNoEvents() {
    val r = Rig(jitterMs = 3.0)
    r.run(10.0)
    // skip 1 s warm-up; count id changes over the next 8 s
    val rig2 = Rig(jitterMs = 3.0); rig2.run(1.0); val u0 = rig2.unique; rig2.run(8.0)
    val per = (rig2.unique - u0) / 8.0
    assertTrue("unique/s $per", abs(per - 8.0) <= 0.5)
    assertTrue(r.states.drop(10).all { it == TempoModel.State.NORMAL })
    assertEquals(0.15, r.lags.last(), 0.004)
  }

  @Test fun onsetHoldsThenCatchesUp() {
    val r = Rig()
    r.run(3.0)
    val before = r.m.tsOf(r.m.lastSel)
    assertTrue(r.m.onset(r.now, r.now - 0.05))
    val holdStart = r.now
    r.run(1.5)
    val i0 = r.times.indexOfFirst { it >= holdStart }
    var holdEnd = holdStart; var catchEnd = holdStart; var peak = 0.0
    for (k in i0 until r.times.size) {
      if (r.states[k] == TempoModel.State.HOLD) holdEnd = r.times[k]
      if (r.states[k] == TempoModel.State.CATCH_UP) catchEnd = r.times[k]
      peak = maxOf(peak, r.lags[k])
    }
    assertEquals(0.25, holdEnd - holdStart, 0.04)
    assertEquals(0.5, catchEnd - holdEnd, 0.05)
    assertEquals(0.40, peak, 0.02)
    assertEquals(0.15, r.lags.last(), 0.004)
    // frame shown through the hold is exactly the pre-motion frame (selection ticks keep it pinned)
    val inHold = (i0 until r.times.size).filter { r.states[it] == TempoModel.State.HOLD }
    assertTrue(inHold.all { r.selTs[it] == before })
  }

  @Test fun catchUpRateIsOnePointFive() {
    val r = Rig()
    r.run(3.0); r.m.onset(r.now, r.now - 0.05); r.run(0.3)
    val ph = r.m.playhead; val n = r.now
    assertEquals(TempoModel.State.CATCH_UP, r.m.state)
    r.run(0.2)
    assertEquals(1.5, (r.m.playhead - ph) / (r.now - n), 0.05)
  }

  @Test fun repeatedEventsStayBoundedAndMonotonic() {
    val r = Rig()
    var fired = 0
    r.onFrame = { rig -> if (rig.i % 31 == 0L && rig.m.onset(rig.now, rig.now - 0.05)) fired++ } // asks ~every 1.03 s
    r.run(45.0)
    assertTrue("fired $fired", fired >= 30)
    assertTrue(r.lags.max() <= r.m.maxDelay + 0.02)
    assertTrue(r.m.count <= r.m.capacity)
    for (k in 1 until r.selTs.size) assertTrue("reverse at $k", r.selTs[k] >= r.selTs[k - 1] || r.selTs[k - 1].isNaN())
    r.onFrame = {}; r.run(1.0)
    assertEquals(0.15, r.lags.last(), 0.01)
  }

  @Test fun cooldownRejectsReentrantHold() {
    val r = Rig()
    r.run(3.0)
    assertTrue(r.m.onset(r.now, r.now - 0.05))
    r.run(0.4); assertFalse(r.m.onset(r.now, r.now - 0.05)) // still catching up
    r.run(0.5); assertFalse(r.m.onset(r.now, r.now - 0.05)) // lag recovered but inside 1 s spacing
    r.run(0.5); assertTrue(r.m.onset(r.now, r.now - 0.05))
  }

  @Test fun skipsWhenMotionAlreadyOnScreen() {
    val r = Rig(); r.run(3.0)
    assertFalse(r.m.onset(r.now, r.m.tsOf(r.m.lastSel) - 0.01)) // onset older than displayed frame
  }

  @Test fun phoneMotionEndsHoldIntoCatchUp() {
    val r = Rig(); r.run(3.0); r.m.onset(r.now, r.now - 0.05); r.run(0.1)
    assertEquals(TempoModel.State.HOLD, r.m.state)
    r.m.abortHold(); assertEquals(TempoModel.State.CATCH_UP, r.m.state)
    r.run(1.0); assertEquals(TempoModel.State.NORMAL, r.m.state)
  }

  @Test fun smallRingClampsHoldWithoutGrowing() {
    val r = Rig(capacity = 10) // ageMax = 7 frames = 0.233 s: not enough for 150 ms lag + selection margin + 125 ms hold
    r.run(3.0)
    val ok = r.m.onset(r.now, r.now - 0.05)
    r.run(3.0)
    assertTrue(r.m.count <= 10)
    assertTrue(r.lags.max() <= r.m.maxDelay + 0.02)
    if (ok) assertTrue(r.states.contains(TempoModel.State.HOLD))
  }

  @Test fun timestampResetClearsRingAndState() {
    val r = Rig(); r.run(2.0)
    r.m.onFrame(r.now - 50.0) // clock went backwards
    assertEquals(1, r.m.count); assertEquals(TempoModel.State.WARMUP, r.m.state); assertEquals(-1L, r.m.lastSel)
    assertEquals(0L, r.m.select().coerceAtLeast(0))
  }

  @Test fun captureStallRecoversForwardOnly() {
    val r = Rig(); r.run(2.0)
    val selBefore = r.m.tsOf(r.m.lastSel)
    r.now += 1.0; val t = r.now + 0.0
    r.m.onFrame(t); r.m.advance(t)
    assertEquals(TempoModel.State.RECOVERY, r.m.state)
    assertTrue(r.m.select() >= 0 && r.m.tsOf(r.m.lastSel) >= selBefore)
  }

  @Test fun anticipationOffPlaysNewest() {
    val r = Rig(); r.m.anticipate = false; r.run(4.0)
    assertEquals(0.0, r.lags.last(), 0.004)
    assertFalse(r.m.onset(r.now, r.now - 0.05))
    r.run(2.0); assertEquals(0, r.m.events)
  }

  @Test fun togglingAnticipationOnRefillsLagWithoutRewind() {
    val r = Rig(); r.m.anticipate = false; r.run(3.0); r.m.anticipate = true; r.run(2.0)
    assertEquals(0.15, r.lags.last(), 0.004)
    for (k in 1 until r.selTs.size) assertTrue(r.selTs[k] >= r.selTs[k - 1] || r.selTs[k - 1].isNaN())
  }

  @Test fun catchUpFormula() { // (400-150)/(1.5-1) = 500 ms
    assertEquals(0.5, (0.40 - 0.15) / (1.5 - 1.0), 1e-9)
  }

  // ---- MotionOnset ----
  private fun feedNoise(d: MotionOnset, from: Int, n: Int, rnd: Random) {
    for (k in from until from + n) assertTrue(d.feed(k / 30.0, 0.003f + rnd.nextFloat() * 0.002f, false).isNaN())
  }

  @Test fun stationaryNoiseNeverTriggers() { feedNoise(MotionOnset(), 0, 600, Random(1)) }

  @Test fun stepTriggersOnceAfterThreeFramesAndReportsFirstFrame() {
    val d = MotionOnset(); val rnd = Random(2); feedNoise(d, 0, 60, rnd)
    assertTrue(d.feed(60 / 30.0, 0.08f, false).isNaN()); assertTrue(d.feed(61 / 30.0, 0.09f, false).isNaN())
    assertEquals(60 / 30.0, d.feed(62 / 30.0, 0.09f, false), 1e-9)
    for (k in 63..80) assertTrue(d.feed(k / 30.0, 0.09f, false).isNaN()) // sustained: no re-trigger
  }

  @Test fun rearmsAfterQuietWindow() {
    val d = MotionOnset(); val rnd = Random(3); feedNoise(d, 0, 60, rnd)
    for (k in 60..62) d.feed(k / 30.0, 0.09f, false)
    for (k in 63..70) d.feed(k / 30.0, 0.003f, false) // 8 quiet frames > 200 ms
    var got = false
    for (k in 71..73) if (!d.feed(k / 30.0, 0.09f, false).isNaN()) got = true
    assertTrue(got)
  }

  @Test fun suppressedWhilePhoneMoves() {
    val d = MotionOnset(); feedNoise(d, 0, 60, Random(4))
    for (k in 60..80) assertTrue(d.feed(k / 30.0, 0.09f, true).isNaN())
  }

  @Test fun singleSpikeIgnored() {
    val d = MotionOnset(); val rnd = Random(5); feedNoise(d, 0, 60, rnd)
    assertTrue(d.feed(2.0, 0.1f, false).isNaN()); feedNoise(d, 61, 30, rnd)
  }
}

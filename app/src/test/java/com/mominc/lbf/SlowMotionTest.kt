package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class SlowMotionTest {
  private val S = 1_000_000_000L

  @Test fun exportDurations() {
    assertEquals(8000, SpeedMap.expectedMs(6000, 0.75f)); assertEquals(12000, SpeedMap.expectedMs(6000, 0.5f))
    assertEquals(1.0f, SlowMotion.exportSpeed(0f, 1f), 0f); assertEquals(1.25f, SlowMotion.exportSpeed(0f, 1.25f), 0f)
    assertEquals(0.75f, SlowMotion.exportSpeed(0.75f, 1f), 0f)
    assertEquals(8.0 / 0.75, SlowMotion.recordFps(0.75f).toDouble(), 1e-4)
    assertEquals(16f, SlowMotion.recordFps(0.5f), 1e-4f)
    assertEquals(0.5, SlowMotion.sourceTime(0.0, 0.5, 1.0), 1e-9)
  }

  /** Host model of the pipeline: master at 30 fps cadence-held to recordFps, retimed by s; returns output pts (us), content id per frame. */
  private fun model(rate: Float, sourceSec: Int = 6): Pair<List<Long>, List<Int>> {
    val c = Cadence().apply { uniqueFps = SlowMotion.recordFps(rate) }
    var img = 0
    val pts = ArrayList<Long>(); val ids = ArrayList<Int>()
    var i = 0L
    while (i * S / 30 < sourceSec * S) {
      if (c.tick(5 * S + i * S / 30)) img++
      pts += SpeedMap.outUs(i * S / 30 / 1000, 0, rate); ids += img
      i++
    }
    return pts to ids
  }

  @Test fun slowRetimeFramesAndPts() {
    for ((rate, wantSec) in listOf(0.75f to 8.0, 0.5f to 12.0)) {
      val (pts, ids) = model(rate)
      assertTrue(pts.zipWithNext().all { it.second > it.first })
      val outSec = (pts.last() + 1_000_000.0 / 30 / rate) / 1e6
      assertEquals(wantSec, outSec, 1.0 / 30) // within one output frame
      val perSec = ids.indices.groupBy { pts[it] / 1_000_000 }.filter { it.key > 0 && it.key < wantSec.toInt() - 1 }
        .map { (_, ix) -> ids[ix.last()] - ids[ix.first()] + 1 }
      assertTrue("$rate $perSec", perSec.isNotEmpty() && perSec.all { abs(it - 8) <= 1 })
    }
  }

  @Test fun naturalUnchanged() {
    assertEquals(0f, Cadence.PRESETS["Natural"]!!, 0f); assertEquals(8f, Cadence.PRESETS[Cadence.LIVE]!!, 0f)
    assertEquals(1f, SlowMotion.exportSpeed(0f, 1f), 0f)
    assertEquals(30f, SlowMotion.recordFps(0.2f), 0f)
  }

  @Test fun ringBudget() {
    assertEquals(36, SlowMotion.ringSlots(128L shl 20, 720, 1280))
    assertEquals(2.0, SlowMotion.delayCap(36, 0.5), 1e-9)
    assertEquals(2.0, SlowMotion.delayCap(36, 0.75), 1e-9)
    assertTrue(SlowMotion.delayCap(15, 0.5) < 1.0) // larger frames shrink the cap, never grow memory
  }

  private fun sim(rate: Double, moveFrom: Double, moveTo: Double, secs: Double): Triple<SlowBurst, Double, Boolean> {
    val b = SlowBurst(rate); var maxLag = 0.0; var ok = true
    var prevSrc = 0.0; var prevT = 0.0; var t = 0.0; var inBurst = false; var bt0 = 0.0; var bs0 = 0.0
    while (t < secs) {
      b.update(t, t in moveFrom..moveTo)
      val src = b.sourceTime(t)
      maxLag = maxOf(maxLag, b.lag(t))
      if (src < prevSrc - 1e-9) ok = false
      if (b.state == SlowBurst.State.BURST) {
        if (!inBurst) { inBurst = true; bt0 = t; bs0 = src }
        if (src - bs0 > rate * (t - bt0) + 1e-9) ok = false // slower than real time overall (quantized steps), never a catch-up
      } else inBurst = false
      prevSrc = src; prevT = t; t += 1.0 / 30
    }
    return Triple(b, maxLag, ok)
  }

  @Test fun liveLagNeverExceedsCap() {
    for (rate in listOf(0.75, 0.5)) {
      val (b, maxLag, ok) = sim(rate, 1.0, 30.0, 20.0)
      assertTrue(ok); assertTrue("lag $maxLag", maxLag <= SlowMotion.MAX_EXTRA_DELAY + 1e-9)
      assertTrue(b.skips >= 1) // constant motion: cap hit -> controlled skip
    }
  }

  @Test fun restCutsBackWithoutSpeedUp() {
    val (b, maxLag, ok) = sim(0.5, 1.0, 3.0, 8.0)
    assertTrue(ok); assertEquals(1, b.cuts); assertEquals(0, b.skips); assertTrue("lag $maxLag", maxLag > 0.5 && maxLag < 2.0)
    assertEquals(SlowBurst.State.IDLE, b.state); assertEquals(0.0, b.lag(8.0), 1e-9)
  }

  @Test fun noMotionNoBurst() {
    val (b, maxLag, _) = sim(0.5, 100.0, 101.0, 10.0)
    assertEquals(0.0, maxLag, 1e-9); assertEquals(0, b.cuts + b.skips)
  }

  @Test fun burstShowsEightUniquePerPlaybackSecond() {
    val b = SlowBurst(0.5); b.update(0.0, false, true)
    val srcs = (0 until 60).map { b.sourceTime(it / 30.0) } // 2 s at 30 fps
    assertEquals(16, srcs.toSet().size)
    assertTrue(srcs.zipWithNext().all { it.second >= it.first })
  }

  @Test fun manualForceStartsBurst() {
    val b = SlowBurst(0.75); b.update(1.0, false, true); assertEquals(SlowBurst.State.BURST, b.state)
  }
}

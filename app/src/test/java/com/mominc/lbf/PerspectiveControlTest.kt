package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerspectiveControlTest {
  @Test fun invalidCaptureStopsQualityEvenDuringAValidLookingHold() {
    val q = QualityController()
    val frames = FrameMetadataRing()
    for (i in 1L..32L) {
      val now = i * 100_000_000
      assertTrue(frames.prepare(shot(i),now,true))
      q.update(now / 1_000_000,true,true,frames.consume(i,now) != null,0)
    }
    assertEquals(Quality.Q1,q.tier)
    assertTrue(!frames.prepare(shot(33,age=201f),3_300_000_000L,true))
    assertEquals(Quality.Q0,q.update(3300,true,true,frames.consume(33,3_300_000_000L) != null,0))
  }

  /** coverage(lift) from a function; central hole controllable. */
  private class Probe(val cov: (Float) -> Float) : CoverageProbe {
    var central = true
    var calls = 0
    val asked = ArrayList<Float>()
    override fun coverage(liftDeg: Float): Float { calls++; asked.add(liftDeg); return cov(liftDeg) }
    override fun centralOk() = central
  }

  private fun settle(c: LiftController, p: CoverageProbe, policy: Float, cap: Float, t0: Long = 0L, n: Int = 40): Float {
    var t = t0; var out = 0f
    repeat(n) { out = c.update(t, true, policy, cap, p); t += 125 }
    return out
  }

  // ---- LiftController
  @Test fun zeroWhenUnsafe() {
    val c = LiftController(); val p = Probe { 1f }
    settle(c, p, 8f, 8.6f)
    assertTrue(c.applied > 5f)
    assertEquals(0f, c.update(10_000, false, 8f, 8.6f, p), 0f) // thermal / no pivot / not tracking: snap to 0, no smoothing
    assertEquals(0f, c.desired, 0f)
  }

  @Test fun desiredIsMinOfPolicyAndGeometricCap() {
    val c = LiftController(); val p = Probe { 1f }
    settle(c, p, 15f, 8.6f); assertEquals(8.6f, c.desired, 1e-4f); assertEquals(8.6f, c.applied, 0.05f)
    val c2 = LiftController(); settle(c2, p, 4f, 8.6f); assertEquals(4f, c2.applied, 0.05f)
  }

  @Test fun boundedCandidatesAndLargestPassingWins() {
    val c = LiftController()
    val none = Probe { 0.2f }
    for (i in 0 until 10) c.update(i * 125L, true, 10f, 10f, none)
    assertTrue(none.calls <= 3 * 10); assertEquals(3, c.probes); assertEquals(0f, c.applied, 0f)
    // passes only at <= 0.6x: first update probes 1.0x (fail) then 0.6x (pass), never the 0.3x
    val c2 = LiftController(); val p = Probe { l -> if (l > 6.5f) 0.5f else 0.995f }
    c2.update(0, true, 10f, 10f, p); assertEquals(2, c2.probes); assertEquals(6f, c2.target, 1e-4f)
  }

  @Test fun stopsAtFirstPass() {
    val c = LiftController(); val p = Probe { 1f }
    c.update(0, true, 8f, 8.6f, p); assertEquals(1, c.probes)
  }

  @Test fun hysteresisEnterVersusStay() {
    // coverage 0.96: below enter (0.98), above stay (0.95)
    val c = LiftController(); val p = Probe { 0.96f }
    settle(c, p, 8f, 8.6f, n = 20)
    assertEquals("must not enter at 96%", 0f, c.applied, 0f)
    // once running at a passing coverage, 96% is enough to stay
    val good = Probe { 0.99f }
    settle(c, good, 8f, 8.6f, n = 40); assertTrue(c.applied > 7f)
    val stay = Probe { 0.96f }
    settle(c, stay, 8f, 8.6f, t0 = 100_000, n = 20); assertEquals(8f, c.target, 1e-4f); assertTrue(c.applied > 7f)
  }

  @Test fun fallbackSnapsImmediatelyNeverSmoothsABrokenFrame() {
    val c = LiftController(); val good = Probe { 0.99f }
    settle(c, good, 8f, 8.6f); val before = c.applied; assertTrue(before > 7.5f)
    // coverage collapses at anything above 3 deg: next update snaps to the best passing candidate (0.3x = 2.4) at once
    val bad = Probe { l -> if (l > 3f) 0.80f else 0.99f }
    val out = c.update(10_000, true, 8f, 8.6f, bad)
    assertEquals(2.4f, out, 1e-3f)
    // everything fails: straight to 0
    assertEquals(0f, c.update(10_125, true, 8f, 8.6f, Probe { 0.5f }), 0f)
  }

  @Test fun centralHoleRejectsEvenWithGoodCoverage() {
    val c = LiftController(); val p = Probe { 0.999f }.apply { central = false }
    assertEquals(0f, settle(c, p, 8f, 8.6f), 0f); assertEquals(3, c.probes)
  }

  @Test fun smoothingTimeConstant() {
    val c = LiftController(smoothMs = 200f); val p = Probe { 1f }
    c.update(0, true, 8f, 8.6f, p)                 // first update: dt 0, nothing yet
    val a = c.update(200, true, 8f, 8.6f, p)       // one time constant: ~63% of the way
    assertEquals(8f * (1f - Math.exp(-1.0).toFloat()), a, 0.05f)
  }

  @Test fun policyDecreaseSmoothsDown() {
    val c = LiftController(); val p = Probe { 1f }
    settle(c, p, 8f, 8.6f)
    val a = c.update(10_000, true, 2f, 8.6f, p)    // policy fell, everything passes: eased, not snapped
    assertTrue(a > 2f && a < 8f)
  }

  @Test fun panicDropsToZeroAndRequalifiesAtEnter() {
    val c = LiftController(); settle(c, Probe { 0.99f }, 8f, 8.6f); c.panic()
    assertEquals(0f, c.applied, 0f)
    val p = Probe { 0.96f }                          // not enough to re-enter
    assertEquals(0f, settle(c, p, 8f, 8.6f, t0 = 50_000, n = 10), 0f)
  }

  // ---- CoverageMeter
  private fun mask(w: Int, h: Int, f: (Int, Int) -> Boolean): ByteArray {
    val a = ByteArray(w * h * 4); for (y in 0 until h) for (x in 0 until w) a[(y * w + x) * 4 + 3] = if (f(x, y)) 100 else 0; return a
  }

  @Test fun meterFullAndTinyHoleFill() {
    val m = CoverageMeter(64 * 128)
    assertEquals(1f, m.measure(mask(64, 100) { _, _ -> true }, 64, 100, Aperture.FULL), 0f); assertTrue(m.centralOk)
    // an isolated pixel and a 1 px line are "tiny": filled by the >=5 of 8 rule; a 2 px line is not
    assertEquals(1f, m.measure(mask(64, 100) { x, y -> !(x == 30 && y == 50) }, 64, 100, Aperture.FULL), 0f)
    assertEquals(1f, m.measure(mask(64, 100) { x, y -> !(x == 30 && y in 10..89) }, 64, 100, Aperture.FULL), 0f)
    assertTrue(m.centralOk)
    assertEquals(1f - 156f / 6400f, m.measure(mask(64, 100) { x, y -> !(x in 30..31 && y in 10..89) }, 64, 100, Aperture.FULL), 1e-4f) // 4 line-end corners fill
    assertTrue(m.centralOk)   // a 2 px line is the thin silhouette halo, not a FAT hole (LB 0.16.0 lane C: the halo is always there, also at lift 0)
    m.measure(mask(64, 100) { x, y -> !(x in 30..33 && y in 10..89) }, 64, 100, Aperture.FULL)
    assertTrue(!m.centralOk)  // a 4 px wide gap has core cells: fat
  }

  @Test fun meterLargeCentralHoleFails() {
    val m = CoverageMeter(64 * 128)
    val f = m.measure(mask(64, 100) { x, y -> !(x in 28..35 && y in 45..54) }, 64, 100, Aperture.FULL)
    assertEquals(1f - 76f / 6400f, f, 1e-4f) // the four block corners (5 valid neighbours) are filled
    assertTrue(!m.centralOk) // 76 cells in one blob of a 1600-cell central region (> 1%)
    // same area as scattered single pixels: fine
    m.measure(mask(64, 100) { x, y -> !(x % 4 == 0 && y % 4 == 0 && x in 20..43 && y in 30..69) }, 64, 100, Aperture.FULL)
    assertTrue(m.centralOk)
  }

  @Test fun meterRespectsAperture() {
    val m = CoverageMeter(64 * 128)
    val a = mask(64, 100) { x, _ -> x >= 16 && x < 48 }          // valid only in the middle half horizontally
    assertEquals(0.5f, m.measure(a, 64, 100, Aperture.FULL), 1e-3f)
    assertEquals(1f, m.measure(a, 64, 100, Aperture(0.25f, 0f, 0.75f, 1f)), 1e-3f)
  }

  // ---- QualityLadder
  @Test fun stepsDownOnRepeatedDeadlineMissesAndGridShrinks() {
    val q = QualityLadder(budgetMs = 8f)
    assertEquals(128, q.grid); assertEquals(Quality.Q2, q.quality)
    repeat(11) { q.record(12f) }; assertTrue(!q.tick(1000, false)) // not enough samples yet
    q.record(12f)
    assertTrue(q.tick(1100, false)); assertEquals(96, q.grid); assertEquals(Quality.Q2, q.quality)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1200, false)); assertEquals(64, q.grid)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1300, false)); assertEquals(Quality.Q1, q.quality); assertTrue(!q.meshOn)
  }

  @Test fun fewSlowFramesDoNotStepDown() {
    val q = QualityLadder(budgetMs = 8f)
    repeat(30) { q.record(if (it == 5) 30f else 3f) }   // 1 spike in 30: p95 stays under budget
    assertTrue(!q.tick(1000, false)); assertEquals(128, q.grid)
  }

  @Test fun thermalDropsToQ1ImmediatelyAndRecoversAfterCooldown() {
    val q = QualityLadder(budgetMs = 8f, cooldownMs = 4000)
    assertTrue(q.tick(1000, true)); assertEquals(Quality.Q1, q.quality)
    assertTrue(!q.tick(3000, true)) // still hot: stays, cooldown keeps restarting
    assertTrue(!q.tick(6500, false)); assertEquals(Quality.Q1, q.quality) // < 4 s since it cooled... (last hot tick at 3000)
    assertTrue(q.tick(7100, false)); assertEquals(Quality.Q2, q.quality); assertEquals(64, q.grid)
    assertTrue(!q.tick(8000, false))                       // next step needs another cooldown AND measured headroom
    repeat(12) { q.record(2f) }
    assertTrue(!q.tick(10_000, false))
    assertTrue(q.tick(11_200, false)); assertEquals(96, q.grid)
  }

  @Test fun noStepUpWithoutHeadroom() {
    val q = QualityLadder(budgetMs = 8f, cooldownMs = 4000)
    repeat(12) { q.record(12f) }; q.tick(0, false); assertEquals(96, q.grid)
    repeat(12) { q.record(6f) }                              // under budget but above 0.6 x budget
    assertTrue(!q.tick(9000, false)); assertEquals(96, q.grid)
  }
}

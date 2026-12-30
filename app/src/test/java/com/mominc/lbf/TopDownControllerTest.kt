package com.mominc.lbf

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class TopDownControllerTest {
  /** Simulated phone: yaw about world Y in degrees, constant 10 ms sample period. */
  private class Sim(val c: TopDownController, var depth: Float = 0.95f, var reproj: Float = 1f, var depthAge: Float = 40f, var tracking: Boolean = true) {
    var t = 0L; var yaw = 0f; var jitter = 0f
    fun step(gen: Int = c.generation) {
      val a = Math.toRadians((yaw + jitter).toDouble()) / 2
      c.update(TdSample(t, 0f, sin(a).toFloat(), 0f, cos(a).toFloat(), tracking = tracking, depthAgeMs = depthAge, depthFraction = depth, reproj = reproj, generation = gen))
      t += 10_000_000L
    }
    fun hold(msTotal: Int, gen: () -> Int = { c.generation }) { repeat(msTotal / 10) { step(gen()) } }
    /** Smooth turn to [deg] over [overMs]. */
    fun turn(deg: Float, overMs: Int) { val y0 = yaw; val n = overMs / 10; for (i in 1..n) { yaw = y0 + (deg - y0) * i / n; step() } }
  }

  private fun engine(): TopDownController = TopDownController().apply { setSupport(true); setEngine(true) }

  @Test fun everyCameraRestartRequiresFreshStableReadiness() {
    val c = engine()
    val scene = Sim(c)
    repeat(30) {
      scene.hold(1600)
      assertTrue(c.tap())
      c.setEngine(false)
      assertFalse(c.requested)
      assertFalse(c.viewReady)
      c.setEngine(true)
      assertFalse(c.tap())
      assertEquals(TdState.SCANNING, c.state)
    }
  }

  @Test fun unsupportedAndOff() {
    val c = TopDownController()
    assertEquals(TdState.OFF, c.state)
    c.setSupport(false, "no depth"); assertEquals(TdState.UNSUPPORTED, c.state); assertFalse(c.tap())
    c.setSupport(true); c.setEngine(true); assertEquals(TdState.SCANNING, c.state)
    c.setEngine(false); assertEquals(TdState.OFF, c.state)
  }

  @Test fun stable149sCannotActivate() {
    val c = engine(); val s = Sim(c)
    s.hold(1500 - 10)                       // samples at 0..1480 ms; last sample stamps 1.48 s of continuous stability
    s.step(); assertEquals(1490L, c.stableMsNow)
    assertEquals(TdState.STABILIZING, c.state); assertFalse(c.viewReady); assertFalse(c.tap()); assertFalse(c.requested)
    assertTrue(c.progress < 1f)
  }

  @Test fun stable15sValidCanActivate() {
    val c = engine(); val s = Sim(c)
    s.hold(1500 + 10)
    assertEquals(TdState.READY, c.state); assertTrue(c.viewReady)
    assertTrue(c.tap()); assertEquals(TdState.ACTIVE, c.state); assertTrue(c.requested)
  }

  @Test fun invalidDepthStaysUnavailable() {
    val c = engine(); val s = Sim(c, depth = 0.1f)
    s.hold(4000)
    assertNotEquals(TdState.READY, c.state); assertFalse(c.viewReady); assertFalse(c.tap())
    s.depth = 0.95f; s.hold(100)             // geometry arrives while the phone is still: ready at once (the timer alone never was enough)
    assertEquals(TdState.READY, c.state)
  }

  @Test fun staleDepthOrLostTrackingOrWeakReprojectionBlocks() {
    for (mk in listOf<(Sim) -> Unit>({ it.depthAge = 900f }, { it.tracking = false }, { it.reproj = 0.2f })) {
      val c = engine(); val s = Sim(c); mk(s); s.hold(3000)
      assertFalse(c.viewReady)
    }
  }

  @Test fun movingResetsTimer() {
    val c = engine(); val s = Sim(c)
    s.hold(1000); s.turn(20f, 400)           // 50 deg/s turn
    assertEquals(TdState.SCANNING, c.state); assertTrue(c.stableMsNow < 100)
    s.hold(1200); assertFalse(c.viewReady)
    s.hold(700); assertTrue(c.viewReady)   // speed is a 100 ms net measurement: the window opens <= ~200 ms after the turn ends
  }

  @Test fun activeRotate5ThenHoldRecentersExactlyOnceAndNeverBack() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); assertTrue(c.tap()); val serial0 = c.anchorSerial; val gen0 = c.generation
    s.turn(5f, 400)
    assertEquals(TdState.REACQUIRING, c.state); assertTrue(c.requested); assertEquals(gen0 + 1, c.generation) // invalidated once
    s.hold(1300); assertEquals(TdState.REACQUIRING, c.state)  // 1.3 s is not enough
    s.hold(700); assertEquals(TdState.ACTIVE, c.state)
    assertEquals(1, c.recenters); assertEquals(serial0 + 1, c.anchorSerial)
    s.hold(6000)                                              // holding the new direction: no more recentres, no drag back
    assertEquals(1, c.recenters); assertEquals(TdState.ACTIVE, c.state); assertEquals(gen0 + 1, c.generation)
    s.turn(s.yaw + 1f, 1000); s.hold(2000); assertEquals(1, c.recenters) // a slow 1 deg drift around the NEW centre (< 2 deg) is not a movement
  }

  @Test fun activeRotate12SameBehavior() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); c.tap()
    s.turn(12f, 600); s.hold(2000)
    assertEquals(TdState.ACTIVE, c.state); assertEquals(1, c.recenters)
    s.hold(5000); assertEquals(1, c.recenters)
  }

  @Test fun slowTenDegreePanAccumulatesEvenWithLowPeakSpeed() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); c.tap()
    s.turn(10f, 5000)                         // 2 deg/s: never reaches the 5 deg/s move threshold
    s.hold(1700)
    assertEquals(TdState.ACTIVE, c.state); assertEquals(1, c.recenters)
  }

  @Test fun tremorAndMovingPersonWithStillPhoneNeverRecenter() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); c.tap(); val serial = c.anchorSerial
    for (i in 0 until 600) { s.jitter = (0.25 * sin(2 * Math.PI * 10 * i * 0.01)).toFloat(); s.depth = 0.72f + 0.2f * (i % 7) / 7f; s.step() }  // 6 s of 10 Hz tremor + person-driven depth wobble
    assertEquals(TdState.ACTIVE, c.state); assertEquals(0, c.recenters); assertEquals(serial, c.anchorSerial)
  }

  @Test fun tapOffWhileReacquiringCancelsAndNoLateResultReenables() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); c.tap()
    s.turn(8f, 400); assertEquals(TdState.REACQUIRING, c.state)
    val staleGen = c.generation
    assertTrue(c.tap())                                       // off
    assertFalse(c.requested); assertNotEquals(TdState.ACTIVE, c.state); assertNotEquals(TdState.REACQUIRING, c.state)
    val re = c.recenters
    s.hold(4000) { staleGen }                                 // late geometry from the old generation
    s.hold(4000)                                              // and fresh ones: READY at most, never ACTIVE
    assertFalse(c.requested); assertEquals(TdState.READY, c.state); assertEquals(re, c.recenters)
  }

  @Test fun losingGeometryWhileActiveReacquiresThenRecommits() {
    val c = engine(); val s = Sim(c)
    s.hold(1600); c.tap()
    s.reproj = 0.1f; s.hold(600)
    assertEquals(TdState.REACQUIRING, c.state); assertTrue(c.requested)
    s.reproj = 1f; s.hold(1700)
    assertEquals(TdState.ACTIVE, c.state); assertEquals(1, c.recenters)
  }

  @Test fun nonMonotonicTimestampsIgnored() {
    val c = engine(); val s = Sim(c)
    s.hold(1600)
    val before = c.stableMsNow
    c.update(TdSample(1L, 0f, 0f, 0f, 1f, tracking = true, depthAgeMs = 0f, depthFraction = 1f, reproj = 1f, generation = c.generation))
    assertEquals(before, c.stableMsNow)
  }

  @Test fun firstReadyHapticOncePerSession() {
    val c = engine(); var n = 0; c.onFirstReady = { n++ }
    val s = Sim(c); s.hold(1700); s.turn(30f, 300); s.hold(1700)
    assertEquals(1, n)
  }

  @Test fun quaternionAngleHasNoWraparoundAndMatrixConversion() {
    fun q(deg: Double) = floatArrayOf(0f, sin(Math.toRadians(deg / 2)).toFloat(), 0f, cos(Math.toRadians(deg / 2)).toFloat())
    val a = q(359.0); val b = q(1.0)
    assertEquals(2f, Quat.angleDeg(a[0], a[1], a[2], a[3], b[0], b[1], b[2], b[3]), 0.05f)
    val m = floatArrayOf(0f, 0f, -1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 1f) // 90 deg about Y, column-major
    val o = FloatArray(4); Quat.fromMatrix(m, o)
    assertEquals(90f, Quat.angleDeg(0f, 0f, 0f, 1f, o[0], o[1], o[2], o[3]), 0.1f)
  }

  @Test fun policyReducesWhenLookingDownAndNeverExceeds15() {
    assertEquals(0f, TopDownPolicy.liftDeg(-10f), 1e-4f)
    assertEquals(15f, TopDownPolicy.liftDeg(5f), 1e-4f)
    assertTrue(TopDownPolicy.liftDeg(40f) in 1f..12f)
    assertEquals(0f, TopDownPolicy.liftDeg(60f), 1e-4f)
    for (p in -20..90) { val l = TopDownPolicy.liftDeg(p.toFloat()); assertTrue(l in 0f..15.0001f); assertTrue(l + maxOf(0, p) <= 52.001f || p > 52) }
    assertEquals(15.0, Math.toDegrees(2.0 * Math.asin(TopDownConst.CAP / 2.0)), 0.01)
  }
}

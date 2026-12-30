package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

class ViewfinderCoordinatorTest {
  private class FakeHost : ViewfinderHost {
    val requests = ArrayList<Pair<Long, Boolean>>(); val cancels = ArrayList<Long>()
    override fun requestScene(rev: Long, local: Boolean) { requests += rev to local }
    override fun cancelScene(rev: Long) { cancels += rev }
  }

  private val host = FakeHost()
  private val c = ViewfinderCoordinator(VConfig(), host)
  private var t = 1_000L
  private var motion = 0f
  private var uploaded = -1L; private var composite = -1L; private var failed = -1L
  private var align = 0f
  private var surface = true
  private var tilt = 0f
  private fun sig() = Signals(surface, motion, align, uploaded, composite, failed, tilt)
  private fun step(ms: Long = 100) { t += ms; c.update(t, sig()) }
  private fun run(ms: Long) { var e = 0L; while (e < ms) { step(); e += 100 } }

  /** Drive to PREPARING with a scene requested. */
  private fun toPreparing() { step(); assertEquals(VState.SETTLING, c.state); run(2_100); assertEquals(VState.PREPARING, c.state) }
  private fun glReady() { uploaded = c.sceneRevision; composite = c.sceneRevision }
  private fun toFocused() {
    toPreparing(); c.onSceneResult(c.sceneRevision, true, true, t); assertEquals(VState.VALIDATING, c.state)
    glReady(); run(400); assertEquals(VState.REVEALING, c.state); run(8_100); assertEquals(VState.FOCUSED, c.state)
  }

  @Test fun heldSceneSurvivesWobbleAndAimInsideZoneButNotPastLimit() {
    toFocused()
    motion = 2f; align = 3f; tilt = 20f; run(2_000)          // hand wobble + background drift + aim inside 25 deg limit
    assertEquals(VState.FOCUSED, c.state)
    motion = 0f; tilt = 26f; run(100); assertEquals(VState.FOCUSED, c.state)   // debounced
    run(200); assertEquals(VState.REACQUIRING, c.state)
  }

  @Test fun realShakeBreaksHeldScene() { toFocused(); motion = 5f; step(); assertEquals(VState.REACQUIRING, c.state) }

  @Test fun thirtyLateSceneRevisionsAfterPauseCannotUnfrost() {
    repeat(30) {
      surface = true
      toPreparing()
      val stale = c.sceneRevision
      c.reset(t)
      c.onSceneResult(stale, true, true, t)
      uploaded = stale
      composite = stale
      surface = false
      step(c.cfg.cooldownMs)
      assertEquals(VState.SCANNING, c.state)
      assertNotNull(c.photoNotReadyReason())
    }
  }

  @Test fun changingAWindowDiscardsThePreviousCompositeAndWaitsForCurrentImage() {
    toFocused()
    val old = c.sceneRevision
    c.reset(t)
    c.onSceneResult(old, true, true, t)
    assertFalse(c.checks(sig(),t).uploaded)
    assertFalse(c.checks(sig(),t).composited)
    assertNotNull(c.photoNotReadyReason())
  }

  @Test fun coldStartStaysScanningUntilSurfaceReady() {
    surface = false; run(5_000); assertEquals(VState.SCANNING, c.state)
    surface = true; step(); assertEquals(VState.SETTLING, c.state)
  }

  @Test fun surfaceLossResetsReadinessAndRejectsOldScene() {
    toFocused(); val rev = c.sceneRevision
    surface = false; step(); assertEquals(VState.SCANNING, c.state); assertTrue(c.sceneRevision > rev)
    surface = true; c.onSceneResult(rev, true, true, t); assertEquals(VState.SCANNING, c.state)
  }

  @Test fun happyPathReachesFocusedOnlyThroughEveryState() {
    val seen = ArrayList<VState>()
    fun note() { if (seen.lastOrNull() != c.state) seen += c.state }
    step(); note(); run(2_100); note()
    c.onSceneResult(c.sceneRevision, true, true, t); note(); glReady(); run(400); note(); run(8_100); note()
    assertEquals(listOf(VState.SETTLING, VState.PREPARING, VState.VALIDATING, VState.REVEALING, VState.FOCUSED), seen)
    assertNull(c.photoNotReadyReason())
  }

  @Test fun photoNotReadyUntilFocused() {
    toPreparing(); assertNotNull(c.photoNotReadyReason())
    c.onSceneResult(c.sceneRevision, true, true, t); glReady(); run(400); assertEquals(VState.REVEALING, c.state)
    assertNotNull(c.photoNotReadyReason())
  }

  @Test fun movementDuringSettlingResetsWindow() {
    step(); run(1_500); motion = 2f; step(); assertEquals(VState.SCANNING, c.state)
    motion = 0f; run(1_500); assertEquals("window restarted from zero", VState.SETTLING, c.state)
    run(700); assertEquals(VState.PREPARING, c.state)
  }

  @Test fun hysteresisBetweenThresholdsHoldsState() {
    step(); assertEquals(VState.SETTLING, c.state)
    motion = 0.8f; run(1_000); assertEquals("0.8 is below the moving threshold: still", VState.SETTLING, c.state)
    motion = 1.5f; step(); assertEquals(VState.SCANNING, c.state)
    motion = 0.8f; run(3_000); assertEquals("0.8 is above the still threshold: stays moving", VState.SCANNING, c.state)
    motion = 0.3f; run(1_000); assertEquals(VState.SETTLING, c.state)
  }

  @Test fun conjunctiveGateEveryCheckBlocksReveal() {
    toPreparing(); c.onSceneResult(c.sceneRevision, true, true, t)
    val rev = c.sceneRevision
    // upload without composite
    uploaded = rev; composite = -1; run(600); assertEquals(VState.VALIDATING, c.state)
    // composite without upload
    uploaded = -1; composite = rev; run(600); assertEquals(VState.VALIDATING, c.state)
    // both, but for an old revision
    uploaded = rev - 1; composite = rev - 1; run(600); assertEquals(VState.VALIDATING, c.state)
    // both, alignment lost
    uploaded = rev; composite = rev; align = 1.5f; step(); assertEquals("alignment loss invalidates", VState.SCANNING, c.state)
  }

  @Test fun checksReportEachConjunct() {
    toPreparing(); val rev = c.sceneRevision
    c.onSceneResult(rev, true, true, t)
    uploaded = rev
    val k = c.checks(sig(), t)
    assertTrue(k.surface && k.stable && k.candidate && k.valid && k.uploaded && k.aligned)
    assertFalse(k.composited); assertFalse(k.allPass)
    composite = rev; assertTrue(c.checks(sig(), t).allPass)
  }

  @Test fun staleSceneResultIsRejected() {
    toPreparing(); val old = c.sceneRevision
    motion = 2f; run(300); assertEquals(VState.SCANNING, c.state) // invalidated: rev bumped
    assertTrue(c.sceneRevision > old); assertTrue(old in host.cancels)
    c.onSceneResult(old, true, true, t)
    assertEquals(VState.SCANNING, c.state)
    // and one that arrives after re-preparing for a newer revision
    motion = 0f; run(3_500); assertEquals(VState.PREPARING, c.state)
    val fresh = c.sceneRevision; c.onSceneResult(old, true, true, t)
    assertEquals(VState.PREPARING, c.state); assertEquals(fresh, c.sceneRevision)
  }

  @Test fun disturbanceWhileFocusedReacquiresThenScans() {
    toFocused(); val rev = c.sceneRevision
    tilt = 30f; step(100); assertEquals("debounce: one tick is not enough", VState.FOCUSED, c.state)
    run(200); assertEquals(VState.REACQUIRING, c.state); assertTrue(c.sceneRevision > rev)
    val o = RevealMath.sample(c.snap, t); assertEquals(0.60f, o.scale, 1e-3f) // starts from the revealed look
    motion = 2f; run(400); assertEquals(VState.SCANNING, c.state)
    assertNotNull(c.photoNotReadyReason())
  }

  @Test fun movingSubjectOnlyDoesNotInvalidate() {
    toFocused()
    // the analyzer downweights the centre: a walking person produces ~0 normalised motion
    motion = 0.2f; run(5_000); assertEquals(VState.FOCUSED, c.state)
  }

  @Test fun smallShakeBelowThresholdKeepsFocus() {
    toFocused(); motion = 0.9f; run(2_000); assertEquals(VState.FOCUSED, c.state)
  }

  @Test fun invalidCandidateRetriesThenFallsBack() {
    toPreparing()
    c.onSceneResult(c.sceneRevision, true, false, t); assertEquals(VState.PREPARING, c.state); assertEquals(1, host.requests.size - 1)
    c.onSceneResult(c.sceneRevision, true, false, t); assertEquals(VState.PREPARING, c.state)
    c.onSceneResult(c.sceneRevision, true, false, t); assertEquals(VState.FALLBACK, c.state)
    assertNotNull(c.statusText()); assertNotNull(c.photoNotReadyReason())
    // user retry -> scanning with fresh revision
    val r = c.sceneRevision; c.retry(t); assertEquals(VState.SCANNING, c.state); assertTrue(c.sceneRevision > r)
  }

  @Test fun prepTimeoutFallsBackAndNonLocalPrimaryTriesLocal() {
    val h2 = FakeHost(); val c2 = ViewfinderCoordinator(VConfig(primaryIsLocal = false, prepTimeoutMs = 5_000), h2)
    var tt = 0L; fun go(ms: Long) { var e = 0L; while (e < ms) { tt += 100; c2.update(tt, Signals(true, 0f, 0f, -1, -1, -1)); e += 100 } }
    go(2_300); assertEquals(VState.PREPARING, c2.state)
    go(5_200); assertEquals(VState.FALLBACK, c2.state)
    assertEquals(true, h2.requests.last().second) // local surround requested
    c2.onSceneResult(c2.sceneRevision, true, true, tt); assertEquals(VState.VALIDATING, c2.state)
  }

  @Test fun gpuFailureRejectsCandidate() {
    toPreparing(); c.onSceneResult(c.sceneRevision, true, true, t); failed = c.sceneRevision; step()
    assertEquals(VState.PREPARING, c.state) // retried within budget
  }

  @Test fun configChangeInvalidatesVisibleScene() {
    toFocused(); val r = c.sceneRevision
    c.configChanged(t, VConfig(finalScale = 0.5f)); assertEquals(VState.REACQUIRING, c.state); assertTrue(c.sceneRevision > r)
  }

  // ---- reveal curve math -------------------------------------------------------------

  @Test fun scaleIsLogInterpolatedAndMonotonic() {
    assertEquals(1f, RevealMath.scale(0f, 0.6f), 1e-6f)
    assertEquals(0.6f, RevealMath.scale(1f, 0.6f), 1e-6f)
    // e(0.5) = 0.5 -> geometric mean of 1.0 and 0.6, not the arithmetic 0.8
    assertEquals(exp(0.5 * ln(0.6)).toFloat(), RevealMath.scale(0.5f, 0.6f), 1e-5f)
    var prev = 2f
    for (i in 0..100) { val s = RevealMath.scale(i / 100f, 0.6f); assertTrue(s <= prev + 1e-6f); prev = s }
  }

  @Test fun defocusCurveHoldsThenEasesOut() {
    assertEquals(1f, RevealMath.defocus(0f), 1e-6f); assertEquals(1f, RevealMath.defocus(0.10f), 1e-6f)
    assertEquals(0f, RevealMath.defocus(0.85f), 1e-6f); assertEquals(0f, RevealMath.defocus(1f), 1e-6f)
    assertEquals(0.5f, RevealMath.defocus(0.475f), 1e-4f)
  }

  @Test fun opticsFollowStateAndClampConfig() {
    val t0 = Timeline(revealStartMs = 1000, revealMs = 8000, finalScale = 0.6f)
    assertEquals(Optics(1f, 1f), RevealMath.sample(Snap(VState.SCANNING, 1, t0), 5000))
    val mid = RevealMath.sample(Snap(VState.REVEALING, 1, t0), 5000)
    assertTrue(mid.scale < 1f && mid.scale > 0.6f && mid.defocus in 0f..1f)
    assertEquals(Optics(0.6f, 0f), RevealMath.sample(Snap(VState.FOCUSED, 1, t0), 99999))
    assertEquals(120L, VConfig(reacquireMs = 10).reacqMs); assertEquals(250L, VConfig(reacquireMs = 900).reacqMs)
    assertEquals(0.45f, VConfig(finalScale = 0.1f).scale, 0f); assertEquals(0.85f, VConfig(finalScale = 2f).scale, 0f)
    val re = Timeline(reacqStartMs = 0, reacqMs = 200, reacqFromScale = 0.6f, reacqFromDefocus = 0f)
    assertEquals(Optics(1f, 1f), RevealMath.sample(Snap(VState.REACQUIRING, 1, re), 200))
    assertTrue(abs(RevealMath.sample(Snap(VState.REACQUIRING, 1, re), 0).defocus) < 1e-6f)
  }
}

class FrameDiffTest {
  private val w = 24; private val h = 42
  private fun grid(f: (Int, Int) -> Int) = ByteArray(w * h) { f(it % w, it / w).toByte() }

  @Test fun movingSubjectInCentreScoresFarBelowEdgeMotion() {
    val base = grid { x, y -> (x * 7 + y * 3) % 200 }
    val centre = grid { x, y -> if (FrameDiff.weight(x, y, w, h) < 1f) 255 - (x * 7 + y * 3) % 200 else (x * 7 + y * 3) % 200 }
    val edge = grid { x, y -> if (FrameDiff.weight(x, y, w, h) >= 1f && x < 6) 255 - (x * 7 + y * 3) % 200 else (x * 7 + y * 3) % 200 }
    val sc = FrameDiff.score(base, centre, w, h); val se = FrameDiff.score(base, edge, w, h)
    assertTrue("centre $sc edge $se", se > sc * 3)
    assertTrue(sc < StabilityAnalyzer.BG_THR * 3)
  }

  @Test fun uniformBrightnessShiftIsNotMotion() {
    val a = grid { x, y -> (x * 7 + y * 3) % 150 }
    val b = grid { x, y -> (x * 7 + y * 3) % 150 + 40 }
    assertEquals(0f, FrameDiff.score(a, b, w, h), 1e-3f)
  }
}

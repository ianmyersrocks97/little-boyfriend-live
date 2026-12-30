package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PerspectiveCacheTest {
  @Test fun cacheDropsTheLastPoseOnSourceSilence() {
    val frames = FrameMetadataRing()
    val c = SurfaceCache()
    assertTrue(frames.prepare(shot(1),0,true))
    val m = frames.consume(1,0)!!
    assertTrue(c.beginFrame(m.sessionEpoch,m.tracking))
    ins(c,0,pose(),m.depthTimestampNs)
    assertEquals(1,c.count)
    assertFalse(c.beginFrame(m.sessionEpoch,frames.current(m,500_000_000) != null))
    assertEquals(0,c.count)
  }

  private val MS = 1_000_000L
  private fun pose(yawDeg: Float = 0f, x: Float = 0f, y: Float = 0f, z: Float = 0f) = PerspPose.yawPose(Math.toRadians(yawDeg.toDouble()).toFloat(), x, y, z)
  private fun ins(c: SurfaceCache, t: Long, m: FloatArray, ts: Long) = c.insert(t * MS, m, ts, 100f, 100f, 72f, 128f)

  // ---- keyframe trigger thresholds + rate limit
  @Test fun triggerThresholdsAndRateLimit() {
    val c = SurfaceCache(); val a = pose()
    assertTrue(c.shouldInsert(0, a, 1, 0f)); ins(c, 0, a, 1)
    assertFalse("rate limit: nothing within 400 ms even after a big move", c.shouldInsert(300 * MS, pose(x = 1f), 2, 0f))
    assertFalse("no move, no rotation, no gain", c.shouldInsert(500 * MS, a, 2, 0f))
    assertFalse("4 cm is below 5 cm", c.shouldInsert(500 * MS, pose(x = 0.04f), 2, 0f))
    assertTrue("5 cm moves", c.shouldInsert(500 * MS, pose(x = 0.051f), 2, 0f))
    assertFalse("2.5 deg is below 3 deg", c.shouldInsert(500 * MS, pose(yawDeg = 2.5f), 2, 0f))
    assertTrue("3 deg rotates", c.shouldInsert(500 * MS, pose(yawDeg = 3.2f), 2, 0f))
    assertFalse("coverage gain 5 points is not enough", c.shouldInsert(500 * MS, a, 2, 0.05f))
    assertTrue("coverage gain 10 points inserts", c.shouldInsert(500 * MS, a, 2, 0.10f))
  }

  @Test fun atMostThreePerSecond() {
    val c = SurfaceCache(); var n = 0
    for (i in 0 until 40) { // 100 ms ticks for 4 s, always a 10 cm step + a fresh timestamp
      val m = pose(x = i * 0.1f); val t = i * 100L
      if (c.shouldInsert(t * MS, m, 1000L + i, 0f)) { ins(c, t, m, 1000L + i); n++ }
    }
    assertTrue("inserted $n in 4 s", n <= 3 * 4)
    assertTrue(n >= 8) // and the trigger is not starved
  }

  // ---- dedupe
  @Test fun sameDepthTimestampTwiceMakesOneInsertion() {
    val c = SurfaceCache()
    assertTrue(c.shouldInsert(0, pose(), 77, 0f)); ins(c, 0, pose(), 77)
    assertFalse("repeated depth timestamp, even moved and after the interval", c.shouldInsert(2000 * MS, pose(x = 1f), 77, 0f))
    assertFalse("0 = no depth timestamp", c.shouldInsert(2000 * MS, pose(x = 1f), 0, 0f))
    assertTrue(c.shouldInsert(2000 * MS, pose(x = 1f), 78, 0f))
    assertEquals(1, c.insertions)
  }

  @Test fun agreementPassOncePerDepthTimestamp() {
    val c = SurfaceCache()
    assertFalse(c.agreementDue(0, 0))
    assertTrue(c.agreementDue(5, 0)); c.markAgreement(5, 0)
    assertFalse("same timestamp", c.agreementDue(5, 500 * MS))
    assertFalse("new timestamp but inside the 100 ms gap (10 Hz cap)", c.agreementDue(6, 50 * MS))
    assertTrue(c.agreementDue(6, 150 * MS))
  }

  // ---- TTL / eviction order
  @Test fun ttlExpiresByAge() {
    val c = SurfaceCache(); ins(c, 0, pose(), 1)
    c.expire(2900 * MS, pose(), null); assertEquals(1, c.count)
    c.expire(3100 * MS, pose(), null); assertEquals(0, c.count)
  }

  @Test fun distanceFromPivotEvicts() {
    val c = SurfaceCache()
    ins(c, 0, pose(x = 0f, z = 0f), 1); ins(c, 10, pose(x = 4f, z = 0f), 2)
    val cur = pose(); val pivotCam = floatArrayOf(0f, 0f, -1f) // pivot 1 m ahead of the current camera, world (0,0,-1)
    c.expire(100 * MS, cur, pivotCam)
    assertEquals("keyframe camera 4.1 m from the pivot is dropped, the 1 m one stays", 1, c.count)
    assertTrue(c.slots[0].used); assertFalse(c.slots[1].used)
  }

  @Test fun fullCacheEvictsLowAgreementThenOldest() {
    val c = SurfaceCache(4)
    for (i in 0 until 4) ins(c, i * 500L, pose(x = i * 0.2f), 10L + i)
    assertEquals(4, c.count)
    c.slots[2].aliveFrac = 0.2f
    assertEquals("lowest agreement goes first", 2, ins(c, 2500, pose(x = 2f), 99))
    c.slots[2].aliveFrac = 1f
    assertEquals("else the oldest", 0, ins(c, 3000, pose(x = 3f), 100))
    assertEquals(4, c.count)
  }

  @Test fun motionMuteEndsWhenTheCacheEmpties() {
    val c = SurfaceCache(); val i = ins(c, 0, pose(), 1); c.applyStats(i, 0.5f, 0.9f, 0f)
    c.applyMotion(0.5f, 0.3f, 1); assertTrue(c.suppressed)
    c.expire(5000 * MS, pose(), null); assertEquals(0, c.count); assertFalse("must not stay muted forever", c.suppressed)
    assertTrue(c.shouldInsert(5000 * MS, pose(x = 1f), 9, 0f))
  }

  @Test fun mostlyInvalidatedKeyframeIsEvictedAfterItWasChecked() {
    val c = SurfaceCache(); val i = ins(c, 0, pose(), 1)
    c.applyStats(i, 0f, 0.02f, 0f); assertTrue("obs = 1: not judged yet", c.slots[i].used)
    c.observed(i, 200 * MS); c.applyStats(i, 0f, 0.02f, 0.5f); assertFalse(c.slots[i].used)
  }

  // ---- memory cap
  @Test fun memoryCapMath() {
    val d = IntArray(2)
    CacheBudget.keyDims(1080, 1920, d); assertEquals(144, d[0]); assertEquals(256, d[1])
    CacheBudget.keyDims(1920, 1080, d); assertEquals(256, d[0]); assertEquals(144, d[1])
    val slots = CacheBudget.maxSlots(144, 256, 64, 114)
    assertEquals(CacheConst.SLOTS, slots)
    val total = CacheBudget.totalBytes(slots, 144, 256, 64, 114)
    assertTrue("total $total <= 32 MB", total <= CacheConst.HARD_CAP_BYTES)
    assertTrue("and well under it: ${total / 1e6} MB", total < 6_000_000L)
    // a absurdly large keyframe is cut to what fits, never above the cap
    val big = CacheBudget.maxSlots(1500, 1500, 64, 114)
    assertTrue(big in 0..1); assertTrue(CacheBudget.totalBytes(big, 1500, 1500, 64, 114) <= CacheConst.HARD_CAP_BYTES)
    assertEquals(0, CacheBudget.maxSlots(2500, 2500, 64, 114))
  }

  // ---- epoch / tracking reset
  @Test fun epochChangeAndTrackingLossClearEverything() {
    val c = SurfaceCache()
    assertTrue(c.beginFrame(1, true)); ins(c, 0, pose(), 1); ins(c, 500, pose(x = 1f), 2)
    assertTrue(c.beginFrame(1, true)); assertEquals(2, c.count)
    assertTrue(c.beginFrame(2, true)); assertEquals("new epoch (reset / camera switch / pause-resume)", 0, c.count)
    ins(c, 5000, pose(), 3)
    assertFalse(c.beginFrame(2, false)); assertEquals("tracking lost", 0, c.count)
    // the dedupe memory is cleared too: the same timestamp may start a new epoch
    assertTrue(c.beginFrame(3, true)); assertTrue(c.shouldInsert(9000 * MS, pose(), 3, 0f))
  }

  // ---- agreement bookkeeping
  @Test fun agreementRule() {
    assertEquals(Agreement.AGREE, Agreement.classify(2.0f, 2.04f))
    assertEquals("5% of 2 m = 0.1 m", Agreement.AGREE, Agreement.classify(2.0f, 2.09f))
    assertEquals("current farther than expected: the surface is gone", Agreement.VIOLATE, Agreement.classify(2.0f, 2.4f))
    assertEquals("current nearer: only occluded, NOT invalidated (static disocclusion fill depends on it)", Agreement.OCCLUDED, Agreement.classify(2.0f, 1.2f))
    assertEquals(Agreement.NONE, Agreement.classify(2.0f, Float.NaN)); assertEquals(Agreement.NONE, Agreement.classify(0.05f, 1f))
    assertEquals(0.05f, Agreement.tolerance(0.5f), 1e-6f)              // floor
    assertEquals(0.05f * 2f, Agreement.tolerance(2f), 1e-6f)           // 5% z
    assertTrue("1.5 code steps dominate far away", Agreement.tolerance(6f) > 0.05f * 6f)
  }

  @Test fun observationsAreSpacedAndCountedOnce() {
    val c = SurfaceCache(); val i = ins(c, 0, pose(), 1)
    assertFalse("inside the 100 ms gap", c.canObserve(i, 50 * MS))
    assertTrue(c.canObserve(i, 150 * MS)); c.observed(i, 150 * MS)
    assertEquals(2, c.slots[i].obs)
    assertFalse(c.canObserve(i, 200 * MS)); assertTrue(c.canObserve(i, 260 * MS))
  }

  @Test fun pixelsDrawnOnlyAfterConfirmation() {
    val c = SurfaceCache(); val i = ins(c, 0, pose(), 1)
    assertFalse("a single observation draws nothing", c.eligible(i))
    c.applyStats(i, 0.004f, 0.9f, 0f); assertFalse(c.eligible(i))
    c.applyStats(i, 0.20f, 0.9f, 0f); assertTrue(c.eligible(i))
    assertEquals(2, CacheConst.OBS_REQUIRED)
  }

  @Test fun motionGateDisablesCacheContributions() {
    assertFalse(CacheMotion.suppressed(0.5f, 0.05f, 2))
    assertTrue("30% of compared pixels violate free space", CacheMotion.suppressed(0.5f, 0.15f, 2))
    assertFalse("not enough compared pixels to judge", CacheMotion.suppressed(0.01f, 0.01f, 2))
    val c = SurfaceCache(); val i = ins(c, 0, pose(), 1); c.applyStats(i, 0.5f, 0.9f, 0f)
    val out = IntArray(CacheConst.SLOTS)
    assertEquals(1, c.order(100 * MS, pose(), out))
    c.applyMotion(0.5f, 0.2f, 1); assertTrue(c.suppressed)
    assertFalse("no insertion while suppressed", c.shouldInsert(2000 * MS, pose(x = 1f), 9, 0f))
    c.applyMotion(0.5f, 0.01f, 1); assertFalse(c.suppressed)
  }

  @Test fun renderOrderNewestAndMostCompatibleFirst() {
    val c = SurfaceCache()
    val old = ins(c, 0, pose(), 1); val newFar = ins(c, 2000, pose(x = 1f), 2); val newNear = ins(c, 2000, pose(x = 0.05f), 3)
    for (i in intArrayOf(old, newFar, newNear)) c.applyStats(i, 0.5f, 0.9f, 0f)
    val out = IntArray(CacheConst.SLOTS)
    assertEquals(3, c.order(2100 * MS, pose(), out))
    assertEquals(newNear, out[0]); assertEquals(old, out[1]); assertEquals(newFar, out[2])
  }

  // ---- pose math used by the GPU passes
  @Test fun relativePoseMapsKeyframePointsIntoTheCurrentCamera() {
    val cur = pose(20f, 0.3f, 0.1f, -0.2f); val key = pose(-15f, 1.1f, 0.4f, 0.6f)
    val rel = FloatArray(16); CachePose.relative(cur, key, rel)
    val p = floatArrayOf(0.2f, -0.4f, -1.5f)
    val w = PerspPose.toWorld(key, p)
    val o = FloatArray(3); VirtualCamera.apply(rel, p[0], p[1], p[2], o)
    val viaCur = PerspPose.toWorld(cur, o)
    for (a in 0..2) assertEquals(w[a], viaCur[a], 1e-4f)
    val id = FloatArray(16); CachePose.relative(cur, cur, id)
    for (i in 0 until 16) assertEquals(if (i % 5 == 0) 1f else 0f, id[i], 1e-5f)
    val m = FloatArray(16); CachePose.mul(rel, id, m); for (i in 0 until 16) assertEquals(rel[i], m[i], 1e-5f)
    assertEquals(35f, CachePose.rotationDeg(cur, key), 0.05f)
  }

  // ---- ladder Q3 + controller cap
  @Test fun q3TierFailureOrder() {
    val q = QualityLadder(budgetMs = 8f, cooldownMs = 4000)
    assertEquals(Quality.Q2, q.quality); assertFalse(q.cacheOn)
    q.setCache(true)
    assertEquals(Quality.Q3, q.quality); assertTrue(q.cacheOn); assertEquals(128, q.grid)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1000, false))
    assertEquals("cache off first: live mesh, same grid", Quality.Q2, q.quality); assertEquals(128, q.grid); assertFalse(q.cacheOn)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1100, false)); assertEquals(96, q.grid)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1200, false)); assertEquals(64, q.grid)
    repeat(12) { q.record(12f) }; assertTrue(q.tick(1300, false)); assertEquals("then depth-only", Quality.Q1, q.quality); assertFalse(q.meshOn)
  }

  @Test fun q3StepsBackUpOnlyAfterCooldownAndHeadroom() {
    val q = QualityLadder(budgetMs = 8f, cooldownMs = 4000); q.setCache(true)
    repeat(12) { q.record(12f) }; q.tick(0, false); assertFalse(q.cacheOn)
    repeat(12) { q.record(2f) }
    assertFalse(q.tick(3000, false)); assertFalse(q.cacheOn)          // < 3-5 s cooldown
    assertTrue(q.tick(4100, false)); assertTrue(q.cacheOn); assertEquals(Quality.Q3, q.quality)
  }

  @Test fun thermalDropsQ3ToQ1AndTogglingTheFlagNeverBypassesIt() {
    val q = QualityLadder(); q.setCache(true)
    assertTrue(q.tick(1000, true)); assertEquals(Quality.Q1, q.quality); assertFalse(q.cacheOn)
    q.setCache(false); assertEquals("flag off while hot: still Q1", Quality.Q1, q.quality)
    q.setCache(true); assertEquals(Quality.Q1, q.quality)
    val r = QualityLadder(); r.setCache(true); r.setCache(false); assertEquals(Quality.Q2, r.quality); assertEquals(128, r.grid)
  }

  @Test fun flagOffLadderIsExactlyTheOldOne() {
    val q = QualityLadder()
    assertFalse(q.cacheTier); assertEquals(Quality.Q2, q.quality); assertEquals(128, q.grid); assertTrue(q.meshOn)
  }

  @Test fun cacheRaisesTheGeometricCapOnlyThroughCombinedCoverage() {
    val live = VirtualCamera(); val withCache = VirtualCamera(CacheConst.CACHE_TRANSLATION_CAP)
    assertEquals(8.6f, live.maxLiftDeg, 0.05f); assertEquals(14.36f, withCache.maxLiftDeg, 0.05f)
    // live-only coverage collapses past 8.6 deg; with the cache the same pose passes: the controller reaches the policy lift (12 deg)
    class Probe(val f: (Float) -> Float) : CoverageProbe { override fun coverage(liftDeg: Float) = f(liftDeg); override fun centralOk() = true }
    fun settle(cap: Float, p: Probe): Float { val c = LiftController(); var t = 0L; repeat(60) { c.update(t, true, 12f, cap, p); t += 100 }; return c.applied }
    assertEquals(8.6f, settle(live.maxLiftDeg, Probe { 1f }), 0.1f)
    assertEquals(12f, settle(withCache.maxLiftDeg, Probe { 1f }), 0.1f)
    val cacheFailsBeyond = Probe { if (it > 8.6f) 0.6f else 1f }       // combined coverage fails the enter/stay thresholds above the old cap
    val applied = settle(withCache.maxLiftDeg, cacheFailsBeyond)
    assertTrue("falls back below the old cap (applied $applied)", applied <= 8.6f + 0.05f)
    for (pitch in 0..60) { val l = minOf(PitchPolicy.liftDeg(pitch.toFloat()), withCache.maxLiftDeg); assertTrue(l == 0f || pitch + l <= PitchPolicy.MAX_TOTAL_DEG + 0.01f) } // 52 deg cap stands
  }

  // ---- GLSL twin
  @Test fun agreeShaderCarriesTheSameConstants() {
    val f = listOf("src/main/assets/shaders/perspective_agree.frag", "app/src/main/assets/shaders/perspective_agree.frag").map(::File).first { it.exists() }
    val t = f.readText()
    assertTrue(t.contains("max(max(0.05, 0.05 * zc), 0.023 * zc * zc)"))   // Agreement.tolerance
    assertTrue(t.contains("d > tol")); assertTrue(t.contains("d < -tol"))
    assertEquals(85, CacheConst.STEP_8)
  }
}

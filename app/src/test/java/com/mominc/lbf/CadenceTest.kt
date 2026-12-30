package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CadenceTest {
  @Test fun cadenceSlotCannotBorrowAnOlderPoseAfterTextureReuse() {
    val refs = PoseMetadata(3)
    val a = shot(40)
    refs.store(8,a)
    repeat(50) { assertTrue(refs[8] === a) } // material-only rerenders
    refs.store(11,shot(90))
    assertTrue(refs[8] == null)
    assertEquals(90L,refs[11]!!.timestampNs)
    refs.store(14,null)
    assertTrue(refs[14] == null && refs[11] == null)
  }

  private val S = 1_000_000_000L

  /** Feed camera frames at [inFps] (+ jitter) for [seconds]; return unique images per aligned second. */
  private fun run(unique: Float, inFps: Double, seconds: Int, jitterMs: Double = 0.0, seed: Int = 1): Pair<List<Int>, Cadence> {
    val c = Cadence().apply { uniqueFps = unique }
    val rnd = Random(seed)
    val t0 = 5 * S
    val perSecond = IntArray(seconds)
    var i = 0L
    while (true) {
      val ideal = t0 + (i * S / inFps).toLong()
      val t = ideal + ((rnd.nextDouble() * 2 - 1) * jitterMs * 1e6).toLong()
      val sec = ((ideal - t0) / S).toInt()
      if (sec >= seconds) break
      if (c.tick(t)) perSecond[sec]++
      i++
    }
    return perSecond.toList() to c
  }

  @Test fun uniqueImagesPerSecondAt30fpsInput() {
    for ((u, want) in listOf(0f to 30, 20f to 20, 15f to 15, 12f to 12, 10f to 10, 8f to 8)) {
      val (secs, c) = run(u, 30.0, 120)
      secs.drop(1).forEach { assertTrue("u=$u got $it", it in want - 1..want + 1) }
      assertEquals("u=$u total", want * 120.0, secs.sum().toDouble(), 2.0)
      assertEquals("u=$u misses", 0L, c.misses)
    }
  }

  @Test fun uniqueImagesPerSecondAt60fpsInput() {
    for ((u, want) in listOf(20f to 20, 15f to 15, 12f to 12, 10f to 10)) {
      val (secs, _) = run(u, 60.0, 60)
      assertEquals("u=$u", want * 60.0, secs.sum().toDouble(), 2.0)
    }
  }

  /** The old "time since last render" throttle dropped 15 → 10 under jitter; the slot clock must not. */
  @Test fun jitterDoesNotDropCadence() {
    val (secs, c) = run(15f, 30.0, 300, jitterMs = 4.0, seed = 7)
    assertEquals(15.0 * 300, secs.sum().toDouble(), 3.0)
    assertEquals(0L, c.misses)
  }

  @Test fun fifteenHoldsTwoTwoTwo() {
    val c = Cadence().apply { uniqueFps = 15f }
    val pattern = (0 until 30).map { c.tick(S + it * S / 30) }
    assertEquals(List(15) { listOf(true, false) }.flatten(), pattern)
  }

  @Test fun missedDeadlineJumpsAheadWithoutBacklog() {
    val c = Cadence().apply { uniqueFps = 10f }
    assertTrue(c.tick(S))                 // slot 0
    assertTrue(c.tick(S + S / 2))         // 500 ms stall -> slot 5, single refresh, no burst
    assertEquals(4L, c.misses)
    assertTrue(!c.tick(S + S / 2 + S / 30)) // next tick same slot: hold
  }

  @Test fun duplicateDrawIsDetected() {
    val c = Cadence()
    c.tick(S)
    assertTrue(c.isDuplicate(S + 1_000_000))
    assertTrue(!c.isDuplicate(S + S / 30))
  }

  @Test fun presetChangeRebasesImmediately() {
    val c = Cadence().apply { uniqueFps = 10f }
    c.tick(S); c.tick(S + S / 30)
    c.uniqueFps = 15f
    assertTrue(c.tick(S + 2 * S / 30)) // new cadence starts with a fresh image
  }
}

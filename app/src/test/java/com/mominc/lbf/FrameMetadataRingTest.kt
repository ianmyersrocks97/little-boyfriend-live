package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

internal fun shot(ts: Long, epoch: Int = 0, age: Float = 1f) = FrameMeta(
  ts, epoch, 720, 1280, 900f, 906f, 310f, 670f,
  FloatArray(16) { if (it % 5 == 0) 1f else 0f }, floatArrayOf(0f,1f,0f),
  true, true, age, ts
)

class FrameMetadataRingTest {
  @Test fun delayedCallbackCannotInvalidateAnAlreadyPreparedNewerFrame() {
    val frames = FrameMetadataRing()
    assertFalse(frames.prepare(shot(1,age=201f),1,true))
    val next = shot(2)
    assertTrue(frames.prepare(next,2,true))
    assertNull(frames.consume(1,3))
    assertSame(next,frames.consume(2,4))
    val third = shot(3)
    assertTrue(frames.prepare(third,5,true))
    assertNull(frames.consume(2,6))
    assertNull(frames.current(next,6))
    assertSame(third,frames.consume(3,7))
  }

  @Test fun zeroDuplicateLateMissingAndFailedBuffersNeverBorrowAnotherPose() {
    val frames = FrameMetadataRing(2)
    assertFalse(frames.prepare(shot(0),0,true))
    assertFalse(frames.prepare(shot(1),1,false))
    assertNull(frames.consume(1,1))
    val a = shot(2)
    assertTrue(frames.prepare(a,2,true))
    assertSame(a,frames.consume(2,2))
    assertNull(frames.consume(2,3))
    assertNull(frames.current(a,3))
    assertFalse(frames.prepare(shot(2),4,true))
    assertFalse(frames.prepare(shot(1),5,true))
    assertTrue(frames.prepare(shot(3),6,true))
    assertNull(frames.consume(4,6)) // no proximity guessing
    val b = shot(5)
    assertTrue(frames.prepare(b,8,true))
    frames.failed(b)
    assertNull(frames.consume(5,9))
    for (ts in 6L..9L) assertTrue(frames.prepare(shot(ts),ts,true))
    assertEquals(9,frames.consume(9,9)!!.timestampNs)
    assertNull(frames.consume(8,10))
    for (ts in 10L..12L) assertTrue(frames.prepare(shot(ts),ts,true))
    assertNull(frames.consume(10,12)) // bounded slots
  }

  @Test fun twoSecondHoldStaysExactUntilTheSourceHasBeenSilentForHalfASecond() {
    val frames = FrameMetadataRing()
    val held = shot(1,age=200f)
    assertTrue(frames.prepare(held,0,true))
    assertSame(held,frames.consume(1,0))
    val textures = PoseMetadata(8)
    textures.store(0,held)
    for (i in 1L..60L) {
      val now = i * 33_333_334
      val next = shot(i+1)
      assertTrue(frames.prepare(next,now,true))
      assertSame(next,frames.consume(i+1,now))
      assertSame(held,frames.current(textures[0],now))
    }
    val end = 60L * 33_333_334
    assertSame(held,frames.current(held,end+499_999_999))
    assertNull(frames.current(held,end+500_000_000))
    assertTrue(frames.prepare(shot(62),end+500_000_000,true))
    assertNull(frames.current(held,end+500_000_001))
  }

  @Test fun staleAgeTrackingLossAndEpochHandoffInvalidateAllRetainedReferences() {
    for (invalid in listOf(shot(2,age=201f),shot(2,age=Float.NaN),
        shot(2).copy(tracking=false),shot(2).copy(depthLive=false))) {
      val frames = FrameMetadataRing()
      val a = shot(1)
      assertTrue(frames.prepare(a,1,true))
      assertSame(a,frames.consume(1,1))
      assertFalse(frames.prepare(invalid,2,true))
      assertNull(frames.current(a,2))
      val b = shot(3)
      assertTrue(frames.prepare(b,3,true))
      assertSame(b,frames.consume(3,3))
      assertNull(frames.current(a,3))
      frames.reset(1)
      assertNull(frames.current(b,4))
      assertFalse(frames.prepare(shot(4),4,true))
      val next = shot(1,1)
      assertTrue(frames.prepare(next,5,true))
      assertSame(next,frames.consume(1,5))
    }
  }
}

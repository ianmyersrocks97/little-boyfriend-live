package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumSpeedTest {
  @Test fun albumNameAccepted() {
    assertEquals("Little  Bf".replace("  ", " "), AlbumNames.validate("  Little   Bf "))
    assertEquals("Ünï 2026", AlbumNames.validate("Ünï 2026"))
  }

  @Test fun albumNameRejected() {
    for (bad in listOf("", "   ", "a/b", "a\\b", "..", "a..b", ".hidden", "x:y", "q?", "a".repeat(41), "ctl\u0001x")) {
      assertNull("'$bad'", runCatching { AlbumNames.validate(bad) }.getOrNull())
    }
    assertEquals("Pictures/LittleBoyfriend/A B/", AlbumNames.photoDir("A B"))
    assertEquals("Movies/LittleBoyfriend/A B/", AlbumNames.videoDir("A B"))
  }

  @Test fun speedTimelineMapsBothTracksIdentically() {
    // 60 s recording: 1.0 -> 60, 1.25 -> 48, 1.5 -> 40, 2.0 -> 30
    for ((s, want) in listOf(1f to 60_000L, 1.25f to 48_000L, 1.5f to 40_000L, 2f to 30_000L)) {
      assertEquals(want, SpeedMap.expectedMs(60_000, s))
      assertEquals(want * 1000, SpeedMap.outUs(60_000_000, 0, s))
      assertTrue(SpeedMap.withinTolerance(want + 150, 60_000, s))
      assertFalse(SpeedMap.withinTolerance(want + 250, 60_000, s))
    }
    // shared origin: track offset is respected (audio starting 40 ms late stays 40/S late)
    assertEquals(26_667L, SpeedMap.outUs(1_040_000, 1_000_000, 1.5f))
    assertEquals("1.25x", SpeedMap.label(1.25f)); assertEquals("1.5x", SpeedMap.label(1.5f)); assertEquals("2x", SpeedMap.label(2f))
  }

  @Test fun tenHzPosesAreThreeOutputFramesEach() {
    // plan §5.1: at 10 Hz / 30 fps every accepted pose is shown for 3 output frames, 15 unique/s at 1.5x
    val c = Cadence().apply { uniqueFps = 10f }
    val t0 = 7_000_000_000L
    val runs = ArrayList<Int>(); var run = 0
    for (i in 0 until 300) { if (c.tick(t0 + i * 33_333_333L)) { if (run > 0) runs += run; run = 1 } else run++ }
    assertTrue(runs.drop(1).all { it == 3 })
  }
}

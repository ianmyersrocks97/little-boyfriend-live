package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePaletteTest {
  @Test fun paletteIsDefaultPlusEightHues() {
    assertEquals(9, FramePalette.SIZE)
    assertEquals(FramePalette.DEFAULT_METAL, FramePalette.METAL[0])
    assertEquals(HSL0, FramePalette.METAL[1] and 0xFFFFFF) // hue 0 @65%/40% = #a82424
  }
  private val HSL0 = 0xA82424

  @Test fun nextWrapsAndNormalises() {
    var i = 0
    repeat(FramePalette.SIZE) { i = FramePalette.next(i) }
    assertEquals(0, i)
    assertEquals(FramePalette.SIZE - 1, FramePalette.next(-2))
    assertEquals(3, FramePalette.clamp(3 + 5 * FramePalette.SIZE))
  }

  @Test fun stripModeCyclesAndWraps() {
    var m = StripMode.COACH
    val seen = ArrayList<StripMode>()
    repeat(4) { seen += m; m = FramePalette.nextStrip(m) }
    assertEquals(listOf(StripMode.COACH, StripMode.TINTED, StripMode.OFF, StripMode.COACH), seen)
  }

  @Test fun stripColourByMode() {
    assertNull(FramePalette.stripColor(3, StripMode.OFF))
    assertEquals(FramePalette.DEFAULT_STRIP, FramePalette.stripColor(3, StripMode.COACH))
    assertEquals(FramePalette.DEFAULT_STRIP, FramePalette.stripColor(0, StripMode.TINTED))
    assertTrue(FramePalette.stripColor(1, StripMode.TINTED) != FramePalette.DEFAULT_STRIP)
  }

  @Test fun coachFormulas() {
    val seq = FramePalette.stripSeq(0xFFB026FF.toInt())
    assertEquals(0xFFB026FF.toInt(), seq[0]); assertEquals(seq[0], seq[2])
    assertEquals(0xFF460F66.toInt(), seq[1]) // 40% of each channel
    val sh = FramePalette.shades(0xFF4D3D4F.toInt())
    assertEquals(0xFF918792.toInt(), sh[0]) // 62% pm + 38% white
    assertTrue((sh[1] shr 16 and 255) < 0x4D && (sh[3] shr 16 and 255) > 0x4D)
  }
}

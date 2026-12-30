package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialColorTest {
  @Test fun frameColorsRemainIndependentOfLookFavorites() {
    for ((id,palette) in MaterialColor.PALETTES) {
      val i = MaterialColor.clamp(id,palette.size - 1)
      assertTrue(MaterialColor.prefKey(id) !in listOf("favoriteMaterials","materialId","verifiedSurfaceDetail"))
      assertEquals(i,MaterialColor.clamp(id,i))
    }
  }

  @Test fun everyFrameHasOriginalFirstAndFourToFiveAlternatives() {
    for (id in listOf("dollhouse", "birdhouse", "mason_jar", "cardboard_box")) {
      val p = MaterialColor.PALETTES.getValue(id)
      assertEquals(id, 0, p[0]); assertTrue(id, p.size in 5..6); assertEquals(p.size, p.toSet().size)
    }
  }

  @Test fun indexCyclesWrapsAndNormalisesPerFrame() {
    var i = 0
    repeat(MaterialColor.size("dollhouse")) { i = MaterialColor.next("dollhouse", i) }
    assertEquals(0, i)                                           // full cycle returns to original
    assertEquals(MaterialColor.size("birdhouse") - 1, MaterialColor.clamp("birdhouse", -1))
    assertEquals(1, MaterialColor.size("not_a_frame")); assertEquals(0, MaterialColor.next("not_a_frame", 0))
    assertTrue(MaterialColor.prefKey("a") != MaterialColor.prefKey("b"))   // independent persisted slot per frame
  }

  @Test fun recolorKeepsShadingAlphaAndMask() {
    val target = 0x2BB5A8
    val px = 0x80C03060.toInt()                                   // alpha 0x80
    val ref = Look.luma709(0xC0 / 255f, 0x30 / 255f, 0x60 / 255f)
    assertEquals(0x80000000.toInt() or target, MaterialColor.recolor(px, 1f, ref, target))        // pixel at reference luma == target colour, alpha kept
    assertEquals(px, MaterialColor.recolor(px, 0f, ref, target))                                    // outside the mask: untouched
    val dark = MaterialColor.recolor(0xFF301018.toInt(), 1f, ref, target); val light = MaterialColor.recolor(0xFFE0A0B0.toInt(), 1f, ref, target)
    fun y(c: Int) = Look.luma709((c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)
    assertTrue(y(dark) < y(MaterialColor.recolor(px, 1f, ref, target)) && y(MaterialColor.recolor(px, 1f, ref, target)) < y(light)) // shading order preserved
    val half = MaterialColor.recolor(0xFF000000.toInt() or 0xC03060, .5f, ref, target)
    assertTrue((half shr 16 and 255) in 0x2B..0xC0)                                                // partial mask blends
  }
}

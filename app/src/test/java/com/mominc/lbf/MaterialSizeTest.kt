package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

/** LB 0.16.0 plan section 3: Material Size maths + shipped registry wiring. */
class MaterialSizeTest {
  @Test fun sizeChangesUseUniformsOnTheSamePreparedLook() {
    val m = Material("test","Test","ship",listOf(MaterialPass("x.glsl",1f)),emptyList())
    var reads = 0
    val f = MaterialFiles.read(m) { reads++; "void main(){}" }
    val fragment = f.fragments.single()
    repeat(50) {
      val size = MaterialSize.fromT(it / 49f)
      assertTrue(size in .25f..4f)
      assertSame(fragment,f.fragments.single())
    }
    assertEquals(2,reads)
  }

  @Test fun logMapIsTwoToFourTMinusTwo() {
    assertEquals(0.25f, MaterialSize.fromT(0f), 1e-6f); assertEquals(1f, MaterialSize.fromT(.5f), 1e-6f); assertEquals(4f, MaterialSize.fromT(1f), 1e-6f)
    assertEquals(0.5f, MaterialSize.fromT(.25f), 1e-6f); assertEquals(2f, MaterialSize.fromT(.75f), 1e-6f)
    for (s in listOf(0.25f, 0.5f, 1f, 2f, 4f, 1.37f)) assertEquals(s, MaterialSize.fromT(MaterialSize.toT(s)), 1e-4f)
  }
  @Test fun clampAndLabel() {
    assertEquals(0.25f, MaterialSize.clamp(0f)); assertEquals(4f, MaterialSize.clamp(99f)); assertEquals(1f, MaterialSize.clamp(Float.NaN))
    assertEquals("Material Size: 1.00x", MaterialSize.label(1f)); assertEquals("Material Size: 0.25x", MaterialSize.label(0.1f))
  }
  @Test fun hiddenForOriginalOnly() { assertFalse(MaterialSize.applies("original")); assertTrue(MaterialSize.applies("knit")) }
  @Test fun prefKeyIsShared() { assertEquals("matSize", MaterialSize.PREF) }

  @Test fun digitalMosaicCellScalesBothAxesAndKeepsOneX() {
    assertEquals(MaterialGrid.cellPx(8, 720), MaterialGrid.cellPx(8, 720, 1f)); assertEquals(MaterialGrid.cellPx(12, 720), MaterialGrid.cellPx(12, 720, 1f))
    assertEquals(21, MaterialGrid.cellPx(8, 720, 4f)); assertEquals(32, MaterialGrid.cellPx(12, 720, 4f))   // 8x12 at 1080 = 5x8 at 720 -> x4
    assertEquals(4, MaterialGrid.cellPx(8, 720, .25f))                       // 4 px floor
    assertTrue(MaterialGrid.cellPx(12, 720, 4f) <= 96)                        // 96 px cap at 720
    assertTrue(MaterialGrid.cellPx(12, 1080, 4f) > MaterialGrid.cellPx(8, 1080, 4f)) // glyph aspect kept
  }

  @Test fun everyShippedLookHasASizeUnit() {
    val dir = java.io.File("src/main/assets/shaders/material")
    val lib = MaterialRegistry.parse(java.io.File(dir, "materials.json").readText())
    val laneB = setOf("watercolor", "knit", "corduroy", "cardboard")   // lane B shaders read uMatSize themselves
    for (m in lib.materials.filter { !it.isOriginal && it.id !in laneB }) {
      if (m.cell != null) continue   // Digital Mosaic: size drives the cell/grid uniforms from the renderer
      val frags = (m.passes.map { it.frag } + listOfNotNull(m.surface)).map { java.io.File(dir, it).readText() }
      assertTrue("${m.id} has no uMatSize consumer", frags.any { it.contains("uMatSize") })
    }
  }
}

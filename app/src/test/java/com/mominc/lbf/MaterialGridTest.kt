package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test

/** Cell materials (Digital Mosaic): registry parse + grid maths shared with the web harness. */
class MaterialGridTest {
  @Test fun allSizeChangesKeepCoverageAtEverySupportedShortSide() {
    for (width in listOf(540,720,1080)) for (size in listOf(.25f,1f,4f)) {
      val cell = MaterialGrid.cellPx(18,width,size)
      val count = MaterialGrid.count(width,cell)
      assertTrue(count*cell >= width && (count-1)*cell < width)
    }
  }

  @Test fun parsesCellAndGridFlag() {
    val m = MaterialRegistry.parse("""{"schema":1,"materials":[{"id":"x","name":"X","status":"ship","cell":[8,12],
      "passes":[{"frag":"a.glsl","grid":true},{"frag":"b.glsl","scale":0.5}]},
      {"id":"bad","status":"ship","cell":[8],"passes":[{"frag":"a"}]},{"id":"zero","status":"ship","cell":[0,12],"passes":[{"frag":"a"}]}]}""").materials
    assertEquals(8 to 12, m[0].cell)
    assertEquals(listOf(MaterialPass("a.glsl", 1f, true), MaterialPass("b.glsl", 0.5f, false)), m[0].passes)
    assertNull(m[1].cell); assertNull(m[2].cell)
  }

  @Test fun cellPxScalesWithShortEdgeAndFloorsAtFour() {
    assertEquals(8, MaterialGrid.cellPx(8, 1080)); assertEquals(12, MaterialGrid.cellPx(12, 1080))
    assertEquals(5, MaterialGrid.cellPx(8, 720)); assertEquals(8, MaterialGrid.cellPx(12, 720))
    assertEquals(4, MaterialGrid.cellPx(8, 360)); assertEquals(4, MaterialGrid.cellPx(12, 100))
  }

  @Test fun gridCountCoversWithPartialLastCell() {
    assertEquals(135, MaterialGrid.count(1080, 8)); assertEquals(160, MaterialGrid.count(1920, 12))   // plan: 135 x 160 cells at 1080x1920
    assertEquals(144, MaterialGrid.count(720, 5)); assertEquals(160, MaterialGrid.count(1280, 8))
    assertEquals(3, MaterialGrid.count(11, 4)); assertEquals(1, MaterialGrid.count(1, 4))
  }

  @Test fun atlasTexturesAreNamedAtlasPrefix() {
    assertTrue(MaterialGrid.isAtlas("textures/atlas_ascii.png")); assertTrue(MaterialGrid.isAtlas("atlas_x.png"))
    assertFalse(MaterialGrid.isAtlas("textures/paper_tooth.png")); assertFalse(MaterialGrid.isAtlas("textures/my_atlas_ascii.png"))
  }

  @Test fun shippedDigitalMosaicIsRegistered() {
    val lib = MaterialRegistry.parse(java.io.File("src/main/assets/shaders/material/materials.json").readText())
    val m = lib.resolve("ascii_mosaic", false)
    assertEquals("Digital Mosaic", m.name); assertEquals(8 to 12, m.cell)
    assertEquals(listOf(true, true, false), m.passes.map { it.grid })
    assertEquals(listOf("textures/atlas_ascii.png"), m.textures)
    for (p in m.passes) assertTrue(p.frag, java.io.File("src/main/assets/shaders/material/${p.frag}").isFile)
    assertTrue(java.io.File("src/main/assets/shaders/material/${m.textures[0]}").isFile)
  }
}

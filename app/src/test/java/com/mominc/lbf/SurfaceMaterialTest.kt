package com.mominc.lbf

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SurfaceMaterialTest {
  @Test fun lowTextureUnitsAndMissingVariantLeaveScreenShaderIntact() {
    assertFalse(MaterialRenderer.supportsSurface(8))
    assertFalse(MaterialRenderer.supportsSurface(9))
    assertTrue(MaterialRenderer.supportsSurface(10))
    val m = Material("x","X","ship",listOf(MaterialPass("ok.glsl",1f)),emptyList(),surface="absent.glsl")
    val files = MaterialFiles.read(m) { if (it.endsWith("absent.glsl")) error("missing") else "void main(){}" }
    assertNull(files.surface)
    assertEquals(1,files.fragments.size)
  }

  @Test fun materialSwitchKeepsHeldIntrinsicsAcrossLaterCameraMotion() {
    val refs = PoseMetadata(3)
    refs.store(0,shot(1))
    refs.store(1,shot(2).copy(fx=1110f,cx=440f))
    repeat(50) {
      val surface = SurfaceMath.fromMeta(refs[0]!!,7,360,640,1.2f)!!
      assertEquals(450f,surface.fx,1e-3f)
      assertEquals(155f,surface.cx,1e-3f)
    }
  }

  private val dir = File("src/main/assets/shaders/material")
  private val lib get() = MaterialRegistry.parse(File(dir, "materials.json").readText()).materials

  // 0.11.0 grey-noise bug class: two samplers on one texture unit. uDepth must sit past every pass and texture unit any material can bind.
  @Test fun depthUnitNeverCollidesWithAnyPassOrTextureUnit() {
    val worst = MaterialRenderer.unitsUsed(passes = 6, textures = 4) // more than any shipped look: passes use units 1..4, textures 5..8
    assertFalse(worst.contains(MaterialRenderer.DEPTH_UNIT))
    assertTrue(MaterialRenderer.DEPTH_UNIT > MaterialRenderer.TEX_UNIT0 + 3 && MaterialRenderer.DEPTH_UNIT > MaterialRenderer.PASS_UNIT0 + 3)
    for (m in lib) {
      val used = MaterialRenderer.unitsUsed(m.passes.size, m.textures.size)
      assertEquals(m.id, used.size, used.toSet().size) // no unit twice inside one material
      assertFalse(m.id, used.contains(MaterialRenderer.DEPTH_UNIT))
    }
    assertEquals(MaterialRenderer.DEPTH_UNIT + 1, MaterialRenderer.SURFACE_UNITS)
  }

  @Test fun surfaceLibDecodeIsTheDepthCodecGlsl() {
    val s = File(dir, "surface.glsl").readText().replace("\r\n", "\n")
    assertTrue(s.contains(DepthCodec.GLSL.trim().replace("\r\n", "\n")))
    for (u in listOf("uniform sampler2D uDepth;", "uniform vec4 uK;", "uniform vec2 uDepthSize;")) assertTrue(u, s.contains(u))
  }

  @Test fun surfaceVariantsAreWellFormed() {
    val withSurface = lib.filter { it.surface != null }
    assertTrue(withSurface.map { it.id }.containsAll(listOf("toy_bricks", "cross_stitch", "crosshatch_ink", "knit", "felt", "mosaic_tiles", "burlap", "corduroy", "embroidery", "crochet", "cardboard")))
    for (m in withSurface) {
      val f = File(dir, m.surface!!)
      assertTrue(m.id, f.exists())
      val t = f.readText()
      assertTrue(m.id, t.contains("const vec2 SCELL") && t.contains("const float SREL") && t.contains("vec3 look("))
      assertFalse(m.id + " must not redeclare the decoder", t.contains("float lbfDepth"))
      assertEquals(m.id, 1f, m.passes.last().scale, 0f)   // surface variant replaces the last, full-size pass
      assertTrue(m.id, m.passes.size - 1 <= 4 && m.textures.size <= 3)
    }
    // dual (new) looks: their only pass is the surface shader itself, flagged surf
    for (id in listOf("burlap", "corduroy", "embroidery", "crochet", "cardboard")) {
      val m = lib.first { it.id == id }
      // corduroy / cardboard (LB 0.16 synthesis) carry footprint prefilter passes before the surf pass
      assertEquals(MaterialPass("$id.glsl", 1f, false, true), m.passes.last())
      assertTrue(id, m.passes.dropLast(1).all { it.frag.startsWith(if (id == "corduroy") "cord_pre" else "card_pre") })
      assertEquals("ship", m.status)
    }
  }

  @Test fun legacyAssemblyUnchangedAndSurfaceAssemblyOrdered() {
    assertEquals("precision mediump float;\nCOMMON\nPASS", MaterialShaderSource.fragment("COMMON", "PASS"))
    val on = MaterialShaderSource.surfaceFragment("COMMON", "LIB", "PASS", "MAIN", true)
    assertEquals("precision mediump float;\n#define LBF_SURFACE 1\nCOMMON\nLIB\nPASS\nMAIN", on)
    assertTrue(MaterialShaderSource.surfaceFragment("C", "L", "P", "M", false).contains("#define LBF_SURFACE 0\n"))
    // legacy materials never mention the surface switch: they cannot change with the flag
    for (m in lib.filter { it.surface == null || it.passes.none { p -> p.surf } }) for (p in m.passes.filter { !it.surf }) assertFalse(p.frag, File(dir, p.frag).readText().contains("LBF_SURFACE"))
  }

  @Test fun upInCameraIsTheInverseRotation() {
    val ident = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }
    assertArrayEquals(floatArrayOf(0f, 1f, 0f), SurfaceMath.upInCamera(ident, floatArrayOf(0f, 1f, 0f)), 1e-6f)
    // camera pitched down 30 deg about x: camera y axis in world = (0, c, -s), z axis = (0, s, c) (column-major c2w)
    val c = Math.cos(Math.toRadians(30.0)).toFloat(); val s = Math.sin(Math.toRadians(30.0)).toFloat()
    val m = floatArrayOf(1f, 0f, 0f, 0f, 0f, c, -s, 0f, 0f, s, c, 0f, 0f, 0f, 0f, 1f)
    assertArrayEquals(floatArrayOf(0f, c, s), SurfaceMath.upInCamera(m, floatArrayOf(0f, 1f, 0f)), 1e-6f)
    assertArrayEquals(floatArrayOf(0f, 1f, 0f), SurfaceMath.upInCamera(FloatArray(4), floatArrayOf(0f, 1f, 0f)), 0f)
    assertArrayEquals(floatArrayOf(0f, 1f, 0f), SurfaceMath.upInCamera(ident, floatArrayOf(0f, 0f, 0f)), 0f)
  }

  @Test fun focusDepthIsClampedAndDefaulted() {
    assertEquals(1.5f, SurfaceMath.focusDepth(Float.NaN), 0f)
    assertEquals(0.6f, SurfaceMath.focusDepth(0.2f), 0f)
    assertEquals(3.5f, SurfaceMath.focusDepth(7f), 0f)
    assertEquals(2.0f, SurfaceMath.focusDepth(2f), 0f)
  }

  @Test fun fromMetaRescalesIntrinsicsAndRejectsBadOnes() {
    val ident = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }
    fun meta(fx: Float) = FrameMeta(0, 0, 720, 1280, fx, fx, 360f, 640f, ident, floatArrayOf(0f, 1f, 0f), true, true, 0f)
    val si = SurfaceMath.fromMeta(meta(1152f), 7, 360, 640, 1.2f)!!
    assertEquals(576f, si.fx, 1e-3f); assertEquals(180f, si.cx, 1e-3f); assertEquals(320f, si.cy, 1e-3f); assertEquals(1.2f, si.focusM, 0f)
    assertNull(SurfaceMath.fromMeta(meta(0f), 7, 360, 640, 1f))
    assertNull(SurfaceMath.fromMeta(meta(Float.NaN), 7, 360, 640, 1f))
  }
}

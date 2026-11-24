package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameMathTest {
  // dollhouse-like layout: neutral view u0..u1 at 1.04 overscan, 9:16 window
  private val u0 = 0.10f; private val u1 = 0.90f
  private val vw = u1 - u0; private val vh = 1f / FrameMath.OVERSCAN
  private val cx = (u0 + u1) / 2

  @Test fun softClampNeverReachesLimit() {
    for (x in listOf(-1e9f, -100f, -3f, -0.5f, 0f, 0.5f, 3f, 100f, 1e9f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
      val y = FrameMath.softClamp(x, 0.1f)
      assertTrue("x=$x y=$y", !y.isNaN() && y >= -0.1f && y <= 0.1f)
    }
    assertEquals(0.01f, FrameMath.softClamp(0.01f, 0.1f), 1e-3f)   // ~linear near zero
  }

  @Test fun uvStaysInsideTextureForAnyPoseAndMovement() {
    val rx = FrameMath.reserve(cx, vw); val ry = FrameMath.reserve(0.5f, vh)
    assertEquals(0.1f, rx, 1e-5f)
    var n = 0
    for (yaw in listOf(-1e6f, -3f, -1.5f, -1f, 0f, 0.3f, 1.5f, 3f, 1e6f)) for (pitch in listOf(-1e6f, -1.5f, 0f, 1.5f, 1e6f)) for (move in listOf(0f, 1f, 1.5f)) {
      val sx = FrameMath.shift(yaw, rx, move, FrameMath.SIGN_X); val sy = FrameMath.shift(pitch, ry, move, FrameMath.SIGN_Y)
      for (o in listOf(0f, 0.25f, 0.5f, 1f)) {
        val fu = FrameMath.uv(o, cx, vw, sx); val fv = FrameMath.uv(o, 0.5f, vh, sy)
        assertTrue("fu=$fu", fu in 0f..1f); assertTrue("fv=$fv", fv in 0f..1f); n++
      }
    }
    assertTrue(n > 100)
  }

  @Test fun neutralPoseIsCentred() {
    assertEquals(cx, FrameMath.uv(0.5f, cx, vw, FrameMath.shift(0f, 0.1f, 1f, 1f)), 1e-6f)
  }

  @Test fun tiltRightRevealsRightSideTiltUpRevealsTop() {
    assertTrue(FrameMath.shift(1f, 0.1f, 1f, FrameMath.SIGN_X) > 0f)    // +yaw: frame viewport moves right
    assertTrue(FrameMath.shift(1f, 0.02f, 1f, FrameMath.SIGN_Y) < 0f)   // +pitch (up): viewport moves toward v = 0 (top)
  }

  @Test fun noReserveMeansNoShift() {
    assertEquals(0f, FrameMath.shift(1.5f, 0f, 1.5f, 1f), 0f)
    assertEquals(0f, FrameMath.reserve(0.5f, 1.2f), 0f)
  }

  @Test fun zoomMapsRevealProgress() {
    val fs = 0.6f
    assertEquals(0f, FrameMath.progress(1f, fs), 1e-6f)
    assertEquals(1f, FrameMath.progress(fs, fs), 1e-6f)
    assertEquals(1.08f, FrameMath.sceneZoom(1f, fs), 1e-6f)
    assertEquals(1.0f, FrameMath.sceneZoom(fs, fs), 1e-6f)
    assertEquals(1.04f, FrameMath.sceneZoom(0.8f, fs), 1e-5f)
    assertEquals(1.08f, FrameMath.sceneZoom(5f, fs), 1e-6f)       // clamped
    assertEquals(1.0f, FrameMath.sceneZoom(0.1f, fs), 1e-6f)
    assertEquals(1.0f, FrameMath.sceneZoom(1f, 1f), 1e-6f)        // degenerate final scale
  }

  @Test fun smoothingConvergesAndNeverOvershoots() {
    var x = 0f
    repeat(200) { x = FrameMath.smooth(x, 1f, 0.016f, 0.08f); assertTrue(x in 0f..1f) }
    assertEquals(1f, x, 1e-3f)
    assertEquals(0.5f, FrameMath.smooth(0.5f, 1f, 0f, 0.08f), 0f)
  }

  @Test fun prefsKeysArePerFrameAndResetIsExact() {
    assertEquals("ft.dollhouse.hue", FrameTune.key("dollhouse", "hue"))
    assertEquals(FrameTune.FIELDS.size, FrameTune.keys("mason_jar").toSet().size)
    assertTrue(FrameTune.keys("mason_jar").intersect(FrameTune.keys("dollhouse").toSet()).isEmpty())
    val store = HashMap<String, Float>()
    val t = FrameTune(0.3f, 0.4f, 90f, 1.5f, 0.2f, 0.5f, 1.2f)
    t.saveTo("birdhouse") { k, v -> store[k] = v }
    FrameTune().saveTo("dollhouse") { k, v -> store[k] = v }
    assertEquals(t, FrameTune.loadFrom("birdhouse") { k, d -> store[k] ?: d })
    FrameTune.keys("birdhouse").forEach { store.remove(it) }                      // "Reset this frame"
    assertEquals(FrameTune(), FrameTune.loadFrom("birdhouse") { k, d -> store[k] ?: d })
    assertTrue(store.keys.all { it.startsWith("ft.dollhouse.") })                 // other frame untouched
  }

  @Test fun loadClampsBadValues() {
    val t = FrameTune.loadFrom("x") { k, _ -> if (k.endsWith("hue")) 999f else if (k.endsWith("sat")) Float.NaN else -5f }
    assertEquals(180f, t.hue, 0f); assertEquals(1f, t.sat, 0f); assertEquals(0f, t.outerBlur, 0f); assertEquals(-0.5f, t.light, 0f)
  }

  @Test fun photoStylesHaveAssetIdsAndProceduralOnesDoNot() {
    assertEquals(listOf("dollhouse", "birdhouse", "mason_jar", "cardboard_box"), SceneStyle.PICKER.take(4).map { it.frameId })
    assertTrue(SceneStyle.PICKER.drop(4).all { it.frameId == null })
    assertEquals(SceneStyle.values().toSet(), SceneStyle.PICKER.toSet())
  }
}

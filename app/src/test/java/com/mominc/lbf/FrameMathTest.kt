package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameMathTest {
  @Test fun overlayUvUsesTheExactRimOrWallAnchor() {
    assertEquals(.5f, FrameMath.overlayUv(.5f,.5f,.8f,.5f,1f,0f),.00001f)
    assertEquals(.5f+(.465f+(.22f-.5f)/1.1f-.5f)*.85f+.032f,
      FrameMath.overlayUv(.22f,.5f,.85f,.465f,1.1f,.032f),.00001f)
    assertEquals(0,FrameMath.arDisplayTurn(90))
    assertEquals(2,FrameMath.arDisplayTurn(270))
  }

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
  }

  @Test fun zoomOutCurve() {
    val fs = 0.6f; val ms = 1.7f
    assertEquals(ms, FrameMath.revealZoom(1f, fs, ms), 1e-5f)
    assertEquals(1f, FrameMath.revealZoom(fs, fs, ms), 1e-6f)
    assertEquals(ms, FrameMath.revealZoom(5f, fs, ms), 1e-5f)          // clamped
    assertEquals(1f, FrameMath.revealZoom(0.1f, fs, ms), 1e-6f)
    assertEquals(1f, FrameMath.revealZoom(1f, 1f, ms), 1e-6f)          // degenerate final scale
    assertEquals(1f, FrameMath.revealZoom(1f, fs, 1f), 1e-6f)
    var prev = Float.MAX_VALUE
    for (i in 0..40) { val m = FrameMath.revealZoom(1f - i * (1f - fs) / 40f, fs, ms); assertTrue(m <= prev + 1e-6f); prev = m }
  }

  @Test fun zoomCentreRunsFromApertureToScreenCentre() {
    assertEquals(0.5f, FrameMath.zoomCentre(1f, 1.7f, 0.43f), 1e-6f)
    assertEquals(0.43f, FrameMath.zoomCentre(1.7f, 1.7f, 0.43f), 1e-6f)
    assertEquals(0.5f, FrameMath.zoomCentre(1f, 1f, 0.43f), 1e-6f)     // degenerate mStart
  }

  @Test fun apertureCoversScreenAtStartForEveryFrame() {
    // cx, cy, rx, ry, u0, u1 from assets/frames/*/layout.json
    val L = listOf(
      floatArrayOf(0.48937f, 0.50141f, 0.35866f, 0.33709f, 0.09248f, 0.90752f),
      floatArrayOf(0.5f, 0.55568f, 0.43199f, 0.3068f, 0.11547f, 0.88453f),
      floatArrayOf(0.4915f, 0.54155f, 0.39798f, 0.38703f, 0.1057f, 0.8943f),
      floatArrayOf(0.49734f, 0.54608f, 0.48778f, 0.37845f, 0.10398f, 0.89602f))
    for (l in L) {
      val fvx = l[5] - l[4]; val fvy = 1f / FrameMath.OVERSCAN
      val ms = FrameMath.revealZoomStart(l[2], l[3], fvx, fvy)
      assertTrue(ms in 1f..3f)
      val ox = 0.5f + (l[0] - (l[4] + l[5]) / 2) / fvx; val oy = 0.5f + (l[1] - 0.5f) / fvy
      val cx = FrameMath.zoomCentre(ms, ms, ox); val cy = FrameMath.zoomCentre(ms, ms, oy)
      for (sx in listOf(0f, 1f)) for (sy in listOf(0f, 1f)) {
        val px = cx + (sx - 0.5f) / ms; val py = cy + (sy - 0.5f) / ms
        val ad = maxOf(Math.abs((px - ox) * fvx / l[2]), Math.abs((py - oy) * fvy / l[3]))
        assertTrue("corner $sx,$sy ad=$ad", ad < 1.0)
      }
    }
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

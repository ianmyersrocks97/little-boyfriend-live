package com.mominc.lbf

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerspectiveMathTest {
  @Test fun landmarkAndPrincipalPointAxesAtAllDisplayTurns() {
    val cx=112f
    val cy=145f
    for ((i,axis) in listOf(floatArrayOf(2f,0f,0f,2f),floatArrayOf(0f,2f,-2f,0f),
      floatArrayOf(-2f,0f,0f,-2f),floatArrayOf(0f,-2f,2f,0f)).withIndex()) {
      val intrinsics=ArFraming.intrinsicsInOutput(221f,217f,cx,cy,cx+axis[0],cy+axis[1],cx+axis[2],cy+axis[3],1280f)
      assertEquals(if (i%2==0) 442f else 434f,intrinsics[0],.00001f)
      assertEquals(if (i%2==0) 434f else 442f,intrinsics[1],.00001f)
      assertEquals(cx,intrinsics[2],.00001f)
      assertEquals(1280f-cy,intrinsics[3],.00001f)
    }
  }

  // ---- DepthCodec
  @Test fun codecRoundTripWithinQuantisation() {
    var z = 0.3f
    while (z < 7.9f) {
      val c = DepthCodec.encode(z)
      assertTrue("code $c for $z", c in 1..254)
      val back = DepthCodec.decode(c)
      // half a code step in inverse depth: 3.875/253/2
      assertEquals("z=$z", 1f / z, 1f / back, 0.0077f)
      z += 0.137f
    }
  }

  @Test fun codecInvalid() {
    for (z in floatArrayOf(0f, -1f, 0.1f, 8.5f, Float.NaN)) assertEquals(0, DepthCodec.encode(z))
    assertTrue(DepthCodec.decode(0).isNaN()); assertTrue(DepthCodec.decode(255).isNaN())
    assertEquals(1, DepthCodec.encode(DepthCodec.FAR_M)); assertEquals(254, DepthCodec.encode(DepthCodec.NEAR_M))
    // monotonic: nearer -> larger code
    assertTrue(DepthCodec.encode(1f) > DepthCodec.encode(2f))
  }

  @Test fun glslConstantsMatchKotlin() {
    val g = DepthCodec.GLSL
    val m = Regex("""0\.125 \+ \(c - 1\.0\) / (\d+\.\d+) \* \((\d+\.\d+) - 0\.125\)""").find(g) ?: error("GLSL decode line changed")
    assertEquals(253f, m.groupValues[1].toFloat(), 0f)
    assertEquals(1f / DepthCodec.NEAR_M, m.groupValues[2].toFloat(), 0f)
    assertEquals(1f / DepthCodec.FAR_M, 0.125f, 0f)
    // evaluate the GLSL formula for every code and compare to decode()
    for (c in 1..254) {
      val glsl = 1f / (0.125f + (c - 1f) / 253f * (4.0f - 0.125f))
      assertEquals(DepthCodec.decode(c), glsl, 1e-4f)
    }
  }

  // ---- framing / intrinsics
  /** ARCore-like mapping: sensor image iw x ih (landscape, y down) rotated 90 CW and centre-cropped to a ow x oh portrait view. */
  private fun mapCw(iw: Float, ih: Float, ow: Float, oh: Float): (Float, Float) -> Pair<Float, Float> {
    val s = maxOf(ow / ih, oh / iw)               // cover
    val offX = (ih * s - ow) / 2; val offY = (iw * s - oh) / 2
    return { x, y -> Pair((ih - y) * s - offX, x * s - offY) }
  }

  private fun check(iw: Float, ih: Float, fx: Float, fy: Float, cxI: Float, cyI: Float, ow: Float, oh: Float) {
    val map = mapCw(iw, ih, ow, oh)
    val p0 = map(cxI, cyI); val px = map(cxI + 1, cyI); val py = map(cxI, cyI + 1)
    val k = ArFraming.intrinsicsInOutput(fx, fy, p0.first, p0.second, px.first, px.second, py.first, py.second, oh)
    val s = maxOf(ow / ih, oh / iw)
    assertEquals(fy * s, k[0], 1e-3f * k[0]); assertEquals(fx * s, k[1], 1e-3f * k[1])
    assertEquals(p0.first, k[2], 1e-3f); assertEquals(oh - p0.second, k[3], 1e-3f)
    // project a sensor-camera point both ways. Sensor cam: x right, y down. Output cam (GL): X = -Ydown, Y = -Xright (90 CW).
    val bx = 0.31f; val by = -0.22f; val bz = 2.5f
    val ix = cxI + fx * bx / bz; val iy = cyI + fy * by / bz
    val view = map(ix, iy)
    val u = k[2] + k[0] * (-by) / bz; val v = k[3] + k[1] * (-bx) / bz
    assertEquals(view.first, u, 1e-2f); assertEquals(oh - view.second, v, 1e-2f)
  }

  @Test fun intrinsicsExactFit16x9() = check(1920f, 1080f, 1500f, 1500f, 960f, 540f, 1080f, 1920f)
  @Test fun intrinsicsCrop4x3() = check(1600f, 1200f, 1300f, 1310f, 805f, 590f, 1080f, 1920f)
  @Test fun intrinsicsLowRes720() = check(640f, 480f, 520f, 520f, 321f, 238f, 720f, 1280f)

  @Test fun configPick() {
    assertEquals(1, ArConfigPick.index(intArrayOf(640, 1280, 1920, 3840), 1280))
    assertEquals(2, ArConfigPick.index(intArrayOf(640, 1280, 1920), 1600)) // tie -> larger
    assertEquals(-1, ArConfigPick.index(intArrayOf(), 1920))
  }

  @Test fun blitEncodeGlslIsTheCodecTwin() {
    val g = ArCoreSource.ENCODE_GLSL
    val r = Regex("""z < (\d+\.\d+) \|\| z > (\d+\.\d+)""").find(g) ?: error("range line changed")
    assertEquals(DepthCodec.NEAR_M, r.groupValues[1].toFloat(), 0f); assertEquals(DepthCodec.FAR_M, r.groupValues[2].toFloat(), 0f)
    assertTrue(g.contains("(1.0 / z - 0.125) / (4.0 - 0.125)") && g.contains("253.0") && g.contains("/ 255.0"))
    var z = 0.26f
    while (z < 7.9f) { // same arithmetic as the shader
      val t = ((1f / z - 0.125f) / (4.0f - 0.125f)).coerceIn(0f, 1f)
      assertEquals("z=$z", DepthCodec.encode(z), 1 + Math.floor((t * 253f + 0.5f).toDouble()).toInt())
      z += 0.11f
    }
  }

  // ---- pose convention
  private fun meta(m: FloatArray, up: FloatArray = floatArrayOf(0f, 1f, 0f)) =
    FrameMeta(0, 0, 1080, 1920, 1500f, 1500f, 540f, 960f, m, up, true, true, 0f)

  @Test fun poseForwardAndUnproject() {
    val id = meta(PerspPose.yawPose(0f, 1f, 2f, 3f))
    assertEquals(-1f, PerspPose.forward(id.cameraToWorld)[2], 1e-6f)
    val p = PerspPose.unproject(id, 540f, 960f, 2f) // principal point, 2 m ahead
    assertEquals(1f, p[0], 1e-5f); assertEquals(2f, p[1], 1e-5f); assertEquals(1f, p[2], 1e-5f)
    // pixel right of centre / above centre lands at +x / +y in the camera (GL: x right, y up, GL origin bottom-left)
    val r = PerspPose.cameraPoint(id, 540f + 750f, 960f + 300f, 2f)
    assertEquals(1f, r[0], 1e-5f); assertEquals(0.4f, r[1], 1e-5f); assertEquals(-2f, r[2], 0f)
    val yaw = meta(PerspPose.yawPose((PI / 2).toFloat(), 1f, 2f, 3f)) // +90 deg about Y: forward -Z -> -X
    val q = PerspPose.unproject(yaw, 540f, 960f, 2f)
    assertEquals(-1f, q[0], 1e-5f); assertEquals(2f, q[1], 1e-5f); assertEquals(3f, q[2], 1e-5f)
  }

  @Test fun pitchSignAgainstGravity() {
    val level = meta(PerspPose.yawPose(0f, 0f, 0f, 0f))
    assertEquals(0f, PerspPose.pitchDownDeg(level), 1e-4f)
    val down = meta(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f)) // forward = (0,-1,0)
    assertEquals(90f, PerspPose.pitchDownDeg(down), 1e-3f)
    val upLook = meta(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 0f, 1f)) // forward = (0,1,0)
    assertEquals(-90f, PerspPose.pitchDownDeg(upLook), 1e-3f)
  }

  // ---- staleness
  @Test fun staleness() {
    assertEquals(0f, DepthStaleness.ageMs(5_000_000_000, 5_000_000_000), 0f)
    assertEquals(150f, DepthStaleness.ageMs(5_150_000_000, 5_000_000_000), 1e-3f)
    assertFalse(DepthStaleness.isStale(199f)); assertTrue(DepthStaleness.isStale(201f)); assertTrue(DepthStaleness.isStale(-250f))
    assertTrue(DepthStaleness.isStale(Float.NaN))
  }

  // ---- depth plane stride
  @Test fun depthPlaneHandlesRowStride() {
    val w = 3; val h = 2; val stride = 10 // 4 bytes of padding per row
    val src = ByteBuffer.allocate(stride * h)
    for (y in 0 until h) for (x in 0 until w) { val mm = 1000 * (y + 1) + x * 300; src.put(y * stride + x * 2, (mm and 255).toByte()); src.put(y * stride + x * 2 + 1, (mm shr 8).toByte()) }
    src.put(6, 99); src.put(7, 99) // padding must not leak
    val dst = ByteBuffer.allocate(w * h * 2)
    DepthPlane.pack(src, w, h, stride, 2, dst)
    assertEquals(w * h * 2, dst.remaining())
    for (y in 0 until h) for (x in 0 until w) {
      val i = (y * w + x) * 2
      assertEquals(1000 * (y + 1) + x * 300, DepthPlane.mm(dst.get(i).toInt(), dst.get(i + 1).toInt()))
    }
  }

  // ---- quality hysteresis
  @Test fun qualityStepsUpOnlyAfterHold() {
    val q = QualityController()
    var t = 0L
    assertEquals(Quality.Q0, q.update(t, true, true, true, 0))
    t += 2900; assertEquals(Quality.Q0, q.update(t, true, true, true, 0))
    t += 200; assertEquals(Quality.Q1, q.update(t, true, true, true, 0))
  }

  @Test fun qualityStepsDownImmediatelyAndRestartsTimer() {
    val q = QualityController()
    q.update(0, true, true, true, 0); q.update(3000, true, true, true, 0)
    assertEquals(Quality.Q1, q.tier)
    assertEquals(Quality.Q0, q.update(3010, true, false, true, 0)) // tracking lost
    assertEquals(Quality.Q0, q.update(3020, true, true, true, 0))
    assertEquals(Quality.Q0, q.update(5900, true, true, true, 0))   // < 3 s since it came back
    assertEquals(Quality.Q1, q.update(6030, true, true, true, 0))
  }

  @Test fun qualityGates() {
    val q = QualityController()
    assertEquals(Quality.Q0, q.wanted(false, true, true, 0))
    assertEquals(Quality.Q0, q.wanted(true, true, false, 0))
    assertEquals(Quality.Q0, q.wanted(true, true, true, QualityController.THERMAL_SEVERE))
    assertEquals(Quality.Q1, q.wanted(true, true, true, QualityController.THERMAL_SEVERE - 1))
    q.update(0, true, true, true, 0); q.update(3000, true, true, true, 0)
    assertEquals(Quality.Q0, q.update(3001, true, true, true, 3)) // thermal drops at once
    assertEquals(Quality.Q0, q.update(3002, false, true, true, 0)) // flag off
  }

  // ---- focus
  @Test fun focusMedianIgnoresOutliersAndInvalid() {
    val n = 40
    val codes = IntArray(n) { DepthCodec.encode(2f) }
    codes[0] = 255; codes[1] = 0; codes[2] = DepthCodec.encode(0.5f); codes[3] = DepthCodec.encode(7f)
    val sel = BooleanArray(n) { true }
    val inv = FocusTracker.medianInv(codes, sel, 0.15f)
    assertEquals(0.5f, inv, 0.01f)
    // mostly invalid band -> no estimate
    val bad = IntArray(n) { 255 }; bad[5] = DepthCodec.encode(1f)
    assertTrue(FocusTracker.medianInv(bad, sel, 0.15f).isNaN())
  }

  @Test fun focusSmoothsAndHolds() {
    val ft = FocusTracker()
    val sel = BooleanArray(20) { true }
    val a = IntArray(20) { DepthCodec.encode(1f) }; val b = IntArray(20) { DepthCodec.encode(4f) }
    assertEquals(1f, ft.update(0, a, sel), 0.02f)
    val mid = ft.update(100, b, sel)
    assertTrue("partial move $mid", mid > 0.3f && mid < 0.95f)
    val none = IntArray(20) { 255 }
    assertFalse(ft.update(600, none, sel).isNaN())   // held
    assertTrue(ft.update(2000, none, sel).isNaN())   // dropped after hold
  }

  @Test fun bandMaskHorizontalBand() {
    val m = FocusBand.mask(8, 16, 0.5f, 0.2f, 0f, 9f / 16f)
    // grid row j: GL bottom -> top; band is centred at uv.y .5 with half-width .1 => rows with |uy-.5|<=.1
    for (j in 0 until 16) for (i in 0 until 8) {
      val uy = 1f - (j + 0.5f) / 16
      assertEquals(abs(uy - 0.5f) <= 0.1f, m[j * 8 + i])
    }
    assertTrue(m.any { it }); assertFalse(m.all { it })
  }

  @Test fun fadeRamp() {
    assertEquals(0f, DepthFade.mix(100, -1), 0f)
    assertEquals(0f, DepthFade.mix(1000, 1000), 0f)
    assertEquals(0.5f, DepthFade.mix(1150, 1000), 1e-6f)
    assertEquals(1f, DepthFade.mix(2000, 1000), 0f)
  }
}

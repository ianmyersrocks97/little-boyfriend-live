package com.mominc.lbf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class PerspectiveMeshMathTest {
  private val up = floatArrayOf(0f, 1f, 0f)

  /** Camera at (0, camY, 0) looking down by [pitchDeg] (yaw 0, roll [rollDeg]); column-major OpenGL camera-to-world. */
  private fun pose(pitchDeg: Float, rollDeg: Float = 0f, camY: Float = 0f): FloatArray {
    val p = Math.toRadians(pitchDeg.toDouble()); val sp = sin(p).toFloat(); val cp = cos(p).toFloat()
    val x = floatArrayOf(1f, 0f, 0f); val y = floatArrayOf(0f, cp, -sp); val z = floatArrayOf(0f, sp, cp)
    val r = Math.toRadians(rollDeg.toDouble()); val sr = sin(r).toFloat(); val cr = cos(r).toFloat()
    val xr = FloatArray(3) { x[it] * cr + y[it] * sr }; val yr = FloatArray(3) { -x[it] * sr + y[it] * cr }
    return floatArrayOf(xr[0], xr[1], xr[2], 0f, yr[0], yr[1], yr[2], 0f, z[0], z[1], z[2], 0f, 0f, camY, 0f, 1f)
  }

  // ---- PitchPolicy
  @Test fun pitchSignFlatPhoneAndHorizon() {
    // phone flat, back camera facing the floor: forward = -up, camera z axis = +up
    val flat = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f)
    assertEquals(90f, PitchPolicy.pitchDeg(flat, up), 1e-3f)
    assertEquals(0f, PitchPolicy.pitchDeg(pose(0f), up), 1e-3f)
    assertEquals(30f, PitchPolicy.pitchDeg(pose(30f), up), 1e-3f)
    assertEquals(-20f, PitchPolicy.pitchDeg(pose(-20f), up), 1e-3f) // looking up is negative
    assertEquals(30f, PitchPolicy.pitchDeg(pose(30f, rollDeg = 25f), up), 1e-3f) // roll does not change pitch
  }

  @Test fun liftTableRangesAndZeros() {
    assertEquals(0f, PitchPolicy.liftDeg(-15f), 0f)
    assertEquals(0f, PitchPolicy.liftDeg(0f), 0f)
    assertEquals(0f, PitchPolicy.liftDeg(60f), 0f); assertEquals(0f, PitchPolicy.liftDeg(75f), 0f)
    for (p in listOf(4f, 10f, 15f)) assertTrue("0-15 @$p", PitchPolicy.liftDeg(p) in 5f..8f)
    for (p in listOf(15f, 20f, 25f, 30f)) assertTrue("15-30 @$p", PitchPolicy.liftDeg(p) in 8f..15f)
    for (p in listOf(30f, 37f, 45f)) assertTrue("30-45 @$p", PitchPolicy.liftDeg(p) in 5f..12f)
    for (p in listOf(45f, 50f, 55f, 59f)) assertTrue("45-60 @$p", PitchPolicy.liftDeg(p) in 0f..5f)
  }

  @Test fun liftCurveIsContinuousAndCapped() {
    var last = PitchPolicy.liftDeg(-30f)
    var p = -30f
    while (p <= 90f) {
      val l = PitchPolicy.liftDeg(p)
      assertTrue("jump at $p: $last -> $l", abs(l - last) < 0.03f)
      assertTrue("pitch+lift cap at $p", p + l <= PitchPolicy.MAX_TOTAL_DEG + 1e-3f || l == 0f)
      assertTrue(l >= 0f)
      last = l; p += 0.01f
    }
    assertEquals(0f, PitchPolicy.liftDeg(55f), 0f) // already past the 52 deg cap: keep the real angle, no lift
    assertEquals(0f, PitchPolicy.liftDeg(Float.NaN), 0f)
  }

  // ---- PivotEstimator
  private fun codes(w: Int, h: Int, f: (Int, Int) -> Int): ByteArray {
    val a = ByteArray(w * h * 4); for (y in 0 until h) for (x in 0 until w) a[(y * w + x) * 4 + 3] = f(x, y).toByte(); return a
  }

  @Test fun pivotMedianIgnoresOutliersAndOutsideCentre() {
    val c = DepthCodec.encode(1.0f)
    val p = PivotEstimator()
    // central half = 1.0 m, with 20% outliers at 4 m; borders at 2 m (must be ignored)
    val a = codes(32, 32) { x, y -> if (x in 8 until 24 && y in 8 until 24) (if ((x + y) % 5 == 0) DepthCodec.encode(4f) else c) else DepthCodec.encode(2f) }
    assertTrue(p.update(a, 32, 32))
    assertEquals(DepthCodec.decode(c), p.depth, 1e-4f)
  }

  @Test fun pivotInvalidWhenTooFewValid() {
    val p = PivotEstimator()
    assertTrue(p.update(codes(32, 32) { _, _ -> DepthCodec.encode(1f) }, 32, 32))
    assertTrue(!p.update(codes(32, 32) { x, y -> if (x == 16 && y < 8) 100 else 255 }, 32, 32)) // 255 = legacy "no depth"
    assertTrue(p.depth.isNaN())
    assertTrue(!p.update(codes(32, 32) { _, _ -> 0 }, 32, 32))
  }

  // ---- VirtualCamera
  private val fx = 900f; private val fy = 900f; private val cx = 360f; private val cy = 640f

  private fun solve(pitch: Float, lift: Float, roll: Float = 0f, z: Float = 0.7f, out: FloatArray = FloatArray(16)): Pair<Float, FloatArray> {
    val c2w = pose(pitch, roll)
    val up2 = FloatArray(3); VirtualCamera.upInCamera(c2w, up, up2)
    val pv = FloatArray(3); VirtualCamera.pivotPoint(z, 720, 1280, fx, fy, cx, cy, pv)
    return VirtualCamera().solve(lift, pv, up2, out) to out
  }

  /** Virtual camera centre in source camera space: c'_i = -sum_j R[i][j] t_j, R[i][j] = M[j][i]. */
  private fun centre(m: FloatArray) = FloatArray(3) { i -> -(m[i * 4] * m[12] + m[i * 4 + 1] * m[13] + m[i * 4 + 2] * m[14]) }

  @Test fun identityAtZeroLift() {
    val (a, m) = solve(30f, 0f)
    assertEquals(0f, a, 0f)
    val id = FloatArray(16).also { VirtualCamera.identity(it) }
    for (i in 0 until 16) assertEquals(id[i], m[i], 0f)
  }

  @Test fun cameraMovesUpAndLooksDownMore() {
    for (roll in listOf(0f, 20f, -35f)) for (pitch in listOf(5f, 30f, 45f)) {
      val c2w = pose(pitch, roll, camY = 1f)
      val (a, m) = solve(pitch, 6f, roll)
      assertEquals(6f, a, 1e-4f)
      val c = centre(m)
      // to world: R_c2w * c'  (rotation part only; translation is the same camera origin)
      val dy = c2w[1] * c[0] + c2w[5] * c[1] + c2w[9] * c[2]
      assertTrue("camera rises (pitch $pitch roll $roll): dy=$dy", dy > 0.005f)
      // virtual forward = -(virtual z axis); virtual axes in source space: v_k[i] = M[k][i] = m[i*4+k]
      val fwdSrc = FloatArray(3) { -m[it * 4 + 2] }
      val fwdWorldY = c2w[1] * fwdSrc[0] + c2w[5] * fwdSrc[1] + c2w[9] * fwdSrc[2]
      val virtPitch = Math.toDegrees(Math.asin((-fwdWorldY).toDouble())).toFloat()
      assertEquals("looks down by the lift (pitch $pitch roll $roll)", pitch + 6f, virtPitch, 0.05f)
    }
  }

  @Test fun pivotKeepsItsPixelAndDepth() {
    for (pitch in listOf(10f, 30f, 50f)) {
      val (_, m) = solve(pitch, 7f, z = 0.9f)
      val pv = FloatArray(3); VirtualCamera.pivotPoint(0.9f, 720, 1280, fx, fy, cx, cy, pv)
      val o = FloatArray(3); VirtualCamera.apply(m, pv[0], pv[1], pv[2], o)
      assertEquals(pv[0], o[0], 1e-4f); assertEquals(pv[1], o[1], 1e-4f); assertEquals(pv[2], o[2], 1e-4f)
      val u0 = fx * pv[0] / -pv[2] + cx; val u1 = fx * o[0] / -o[2] + cx
      val v0 = fy * pv[1] / -pv[2] + cy; val v1 = fy * o[1] / -o[2] + cy
      assertEquals(u0, u1, 1e-2f); assertEquals(v0, v1, 1e-2f)
    }
  }

  @Test fun differentialParallaxAwayFromPivot() {
    // a point 20 cm nearer than the pivot moves on screen; the pivot does not
    val (_, m) = solve(30f, 8f)
    val near = floatArrayOf(0f, 0f, -0.5f); val o = FloatArray(3)
    VirtualCamera.apply(m, near[0], near[1], near[2], o)
    val shift = abs(fy * o[1] / -o[2] - fy * near[1] / -near[2])
    assertTrue("shift $shift px", shift > 20f)
  }

  @Test fun translationCapLimitsAngle() {
    val cam = VirtualCamera(0.15f)
    assertEquals(8.6f, cam.maxLiftDeg, 0.05f)
    val (a, m) = solve(20f, 30f) // ask for far more than the cap
    assertEquals(cam.maxLiftDeg, a, 1e-3f)
    val c = centre(m); val d = 0.7f
    assertTrue(sqrt(c[0] * c[0] + c[1] * c[1] + c[2] * c[2]) <= 0.15f * d + 1e-4f)
  }

  @Test fun degenerateAxisIsIdentity() {
    val m = FloatArray(16); val pv = floatArrayOf(0f, 0f, -0.7f)
    assertEquals(0f, VirtualCamera().solve(8f, pv, floatArrayOf(0f, 0f, 1f), m), 0f) // looking straight down
    assertEquals(1f, m[0], 0f); assertEquals(0f, m[12], 0f)
  }

  // ---- MeshGrid
  @Test fun gridIsAspectCorrectAndIndicesInRange() {
    val d = IntArray(2)
    MeshGrid.dims(128, 1080, 1920, d); assertEquals(72, d[0]); assertEquals(128, d[1])
    MeshGrid.dims(96, 1920, 1080, d); assertEquals(96, d[0]); assertEquals(54, d[1])
    MeshGrid.dims(160, 100, 100, d); assertEquals(160, d[0]); assertEquals(160, d[1])
    for (lv in MeshGrid.LEVELS) {
      MeshGrid.dims(lv, 720, 1280, d)
      val idx = MeshGrid.indices(d[0], d[1])
      assertEquals((d[0] - 1) * (d[1] - 1) * 6, idx.size)
      assertTrue(d[0] * d[1] <= 65535)
      assertTrue(idx.all { (it.toInt() and 0xFFFF) < d[0] * d[1] })
    }
  }

  // ---- shaders = the assets the Kotlin loader and the WebGL harness both use; keep them in step with the contract
  @Test fun shaderCodecMatchesContract() {
    val dir = File("src/main/assets/shaders")
    val vert = File(dir, "perspective_mesh.vert").readText().replace("\r\n", "\n")
    val frag = File(dir, "perspective_mesh.frag").readText()
    assertTrue("decode block", vert.contains(DepthCodec.GLSL.trim()))
    assertEquals(0.25f, DepthCodec.NEAR_M, 0f); assertEquals(8f, DepthCodec.FAR_M, 0f)
    for (s in listOf("z < 0.25", "z > 8.0", "0.125", "4.0", "253.0", "254.0")) assertTrue("encode twin: $s", frag.contains(s))
    for (n in listOf("perspective_quad.vert", "perspective_fill.frag", "perspective_probe.frag")) assertTrue(n, File(dir, n).isFile)
    assertTrue(vert.contains("0.08") && vert.count { it == '0' } > 0) // discontinuity rule constants
    assertTrue(vert.contains("max(max(0.08, 0.08 * min(z, zn)), 0.023 * max(z, zn) * max(z, zn))"))
  }
}

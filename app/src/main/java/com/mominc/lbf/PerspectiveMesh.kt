package com.mominc.lbf

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure geometry for the depth mesh / virtual lift (spec sections 5 and 6). No Android/GL imports: unit tested on the JVM.
 * Conventions: OpenGL camera (x right, y up, -z forward); matrices column-major 4x4 (GL uniform layout).
 */

/** Normalised aperture rect, origin bottom-left like GL texture coords (0,0)-(1,1) = full frame. */
data class Aperture(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
  companion object { val FULL = Aperture(0f, 0f, 1f, 1f) }
}

/** Reusable grid topology: aspect-correct, longest side = [longest] vertices. */
object MeshGrid {
  val LEVELS = intArrayOf(64, 96, 128, 160)

  /** (nx, ny) vertex counts; the short side keeps the image aspect, min 2. */
  fun dims(longest: Int, w: Int, h: Int, out: IntArray) {
    val l = longest.coerceAtLeast(2)
    if (w >= h) { out[0] = l; out[1] = max(2, (l.toFloat() * h / w).roundToInt()) }
    else { out[1] = l; out[0] = max(2, (l.toFloat() * w / h).roundToInt()) }
  }

  /** Two triangles per cell, UNSIGNED_SHORT indices (max 160x160 = 25600 vertices), one fixed diagonal. */
  fun indices(nx: Int, ny: Int): ShortArray {
    val idx = ShortArray((nx - 1) * (ny - 1) * 6)
    var k = 0
    for (j in 0 until ny - 1) for (i in 0 until nx - 1) {
      val a = j * nx + i; val b = a + 1; val c = a + nx; val d = c + 1
      idx[k++] = a.toShort(); idx[k++] = b.toShort(); idx[k++] = c.toShort()
      idx[k++] = b.toShort(); idx[k++] = d.toShort(); idx[k++] = c.toShort()
    }
    return idx
  }
}

/**
 * Physical downward pitch + the lift table of spec 3B as one continuous piecewise-linear curve.
 * Anchors (pitch deg -> max extra lift deg), each inside the spec's range for the span it ends:
 *   0->0, 3->6 (short ramp so "looking up = 0" and "0-15 = 5-8" meet without a jump), 15->8, 22->12 (peak of 15-30 = 8-15),
 *   30->10 (30-45 = 5-12), 45->5, 60->0 (45-60 = 0-5). Above 60 or below 0: 0. Total pitch+lift capped at 52 deg.
 */
object PitchPolicy {
  const val MAX_TOTAL_DEG = 52f
  val PITCH = floatArrayOf(0f, 3f, 15f, 22f, 30f, 45f, 60f)
  val LIFT = floatArrayOf(0f, 6f, 8f, 12f, 10f, 5f, 0f)

  /**
   * asin(dot(forward, -up)) in degrees. forward = -(z axis of cameraToWorld), so dot(forward, -up) = dot(zAxis, up).
   * Positive = looking down. A phone lying flat with the back camera facing the floor reads +90.
   */
  fun pitchDeg(c2w: FloatArray, up: FloatArray): Float {
    val d = c2w[8] * up[0] + c2w[9] * up[1] + c2w[10] * up[2]
    return Math.toDegrees(asin(d.coerceIn(-1f, 1f).toDouble())).toFloat()
  }

  fun liftDeg(pitch: Float): Float {
    if (pitch.isNaN() || pitch <= PITCH[0] || pitch >= PITCH[PITCH.size - 1]) return 0f
    var i = 1
    while (pitch > PITCH[i]) i++
    val t = (pitch - PITCH[i - 1]) / (PITCH[i] - PITCH[i - 1])
    val l = LIFT[i - 1] + t * (LIFT[i] - LIFT[i - 1])
    return min(l, max(0f, MAX_TOTAL_DEG - pitch))
  }
}

/** Robust pivot depth: median of valid depth codes in the central half of a small alpha readback, lightly smoothed. */
class PivotEstimator(private val minSamples: Int = 24, private val minFraction: Float = 0.3f, private val smooth: Float = 0.35f) {
  private val hist = IntArray(256)
  /** Smoothed pivot depth in metres, NaN when invalid. */
  var depth = Float.NaN
    private set
  val valid get() = !depth.isNaN()
  /** Share of valid depth samples in the central half of the last readback (Phase 5 keyframe "coverage improved" cue). */
  var fraction = 0f
    private set

  fun reset() { depth = Float.NaN }

  /** [rgba] = w*h*4 bytes, depth code in the alpha byte. Returns validity. */
  fun update(rgba: ByteArray, w: Int, h: Int): Boolean {
    java.util.Arrays.fill(hist, 0)
    var n = 0; var total = 0
    for (y in h / 4 until h - h / 4) for (x in w / 4 until w - w / 4) {
      total++
      val c = rgba[(y * w + x) * 4 + 3].toInt() and 255
      if (c in 1..254) { hist[c]++; n++ }
    }
    fraction = if (total == 0) 0f else n.toFloat() / total
    if (n < minSamples || n < minFraction * total) { depth = Float.NaN; return false }
    val half = (n + 1) / 2
    var acc = 0; var med = 1
    for (c in 1..254) { acc += hist[c]; if (acc >= half) { med = c; break } }
    val z = DepthCodec.decode(med)
    depth = if (depth.isNaN() || abs(z - depth) > 0.3f * depth) z else depth + (z - depth) * smooth
    return true
  }
}

/**
 * Orbit of the source camera about the pivot, about the camera's horizontal axis (perpendicular to forward and world up),
 * camera moves UP and looks down more; look-at stays on the pivot; intrinsics are untouched (the stage reuses them: no zoom pumping).
 * Everything is expressed in SOURCE camera space, so only the up vector in camera space and the pivot point are needed.
 */
class VirtualCamera(val translationCap: Float = 0.15f) {
  /** |translation| = 2 d sin(theta/2) <= cap * d  ->  theta <= 2 asin(cap/2) (about 8.6 deg for 0.15). */
  val maxLiftDeg: Float get() = Math.toDegrees(2.0 * asin((translationCap / 2f).coerceIn(0f, 1f).toDouble())).toFloat()

  /**
   * [pivot] = pivot point in source camera space, [upCam] = world up in source camera space (unit).
   * Writes the source->virtual camera-space matrix to [out] (column-major) and returns the lift actually applied in degrees
   * (0 + identity when the angle is ~0, the axis is degenerate, or the pivot sits on the axis).
   */
  fun solve(liftDeg: Float, pivot: FloatArray, upCam: FloatArray, out: FloatArray): Float {
    identity(out)
    val th = Math.toRadians(min(liftDeg, maxLiftDeg).toDouble())
    if (th < 1e-4) return 0f
    // axis a = forward x up with forward = (0,0,-1) in camera space -> (uy, -ux, 0)
    var ax = upCam[1]; var ay = -upCam[0]; val n = hypot(ax, ay)
    if (n < 1e-3f) return 0f
    ax /= n; ay /= n
    val px = pivot[0]; val py = pivot[1]; val pz = pivot[2]
    // d(up . c')/d(psi) = -up . (a x p), with c' = p - R(psi) p. Pick the sign of psi so the camera rises.
    val crossX = ay * pz; val crossY = -ax * pz; val crossZ = ax * py - ay * px
    val rise = upCam[0] * crossX + upCam[1] * crossY + upCam[2] * crossZ
    if (abs(rise) < 1e-6f) return 0f
    val psi = if (rise > 0f) -th else th
    val c = cos(psi).toFloat(); val s = sin(psi).toFloat(); val k = 1f - c
    // Rodrigues about a = (ax, ay, 0)
    val r00 = c + k * ax * ax; val r01 = k * ax * ay; val r02 = s * ay
    val r10 = k * ax * ay; val r11 = c + k * ay * ay; val r12 = -s * ax
    val r20 = -s * ay; val r21 = s * ax; val r22 = c
    // virtual camera centre c' = p - R p ; src->virtual: P_v = R^T (P_s - c')
    val cx = px - (r00 * px + r01 * py + r02 * pz)
    val cy = py - (r10 * px + r11 * py + r12 * pz)
    val cz = pz - (r20 * px + r21 * py + r22 * pz)
    // column-major out[col*4+row]; linear part R^T has M[row][col] = R[col][row]
    out[0] = r00; out[1] = r01; out[2] = r02
    out[4] = r10; out[5] = r11; out[6] = r12
    out[8] = r20; out[9] = r21; out[10] = r22
    out[12] = -(r00 * cx + r10 * cy + r20 * cz)
    out[13] = -(r01 * cx + r11 * cy + r21 * cz)
    out[14] = -(r02 * cx + r12 * cy + r22 * cz)
    return Math.toDegrees(th).toFloat()
  }

  companion object {
    fun identity(m: FloatArray) { java.util.Arrays.fill(m, 0f); m[0] = 1f; m[5] = 1f; m[10] = 1f; m[15] = 1f }

    /** World up in source camera space: R^T up, R = rotation of cameraToWorld. */
    fun upInCamera(c2w: FloatArray, up: FloatArray, out: FloatArray) {
      out[0] = c2w[0] * up[0] + c2w[1] * up[1] + c2w[2] * up[2]
      out[1] = c2w[4] * up[0] + c2w[5] * up[1] + c2w[6] * up[2]
      out[2] = c2w[8] * up[0] + c2w[9] * up[1] + c2w[10] * up[2]
    }

    /** Pivot = ray through the frame centre at depth [z] (optical-axis metres), camera space, intrinsics in pixels. */
    fun pivotPoint(z: Float, w: Int, h: Int, fx: Float, fy: Float, cx: Float, cy: Float, out: FloatArray) {
      out[0] = (w * 0.5f - cx) * z / fx; out[1] = (h * 0.5f - cy) * z / fy; out[2] = -z
    }

    /** Apply a column-major 4x4 to a point. */
    fun apply(m: FloatArray, x: Float, y: Float, z: Float, out: FloatArray) {
      out[0] = m[0] * x + m[4] * y + m[8] * z + m[12]
      out[1] = m[1] * x + m[5] * y + m[9] * z + m[13]
      out[2] = m[2] * x + m[6] * y + m[10] * z + m[14]
    }
  }
}

/**
 * Centre crop that hides the frame-edge strip a lifted view can never fill (the virtual camera moves, so some rays leave the source frame).
 * The source frame is mapped onto the fronto plane at the pivot depth, projected with the virtual camera [m] (source->virtual, VirtualCamera.solve),
 * and the smallest zoom Z >= 1 is returned for which the zoomed output frame lies inside that quad (bisection). maxZoom when the quad degenerates.
 * Port: tools/perspective-harness/harness.html cropZoom. ponytail: fronto plane at the pivot, so nearer objects can still reveal a thin extra strip (the coverage gate catches it).
 */
object CropZoom {
  const val MAX_ZOOM = 1.5f
  private val cu = floatArrayOf(0f, 1f, 1f, 0f)
  private val cv = floatArrayOf(0f, 0f, 1f, 1f)

  fun solve(m: FloatArray, pivotZ: Float, w: Int, h: Int, fx: Float, fy: Float, cx: Float, cy: Float, maxZoom: Float = MAX_ZOOM): Float {
    if (pivotZ.isNaN() || pivotZ <= 0f) return 1f
    val qx = FloatArray(4); val qy = FloatArray(4)
    for (i in 0 until 4) {
      val u = cu[i] * w; val v = cv[i] * h
      val x = (u - cx) * pivotZ / fx; val y = (v - cy) * pivotZ / fy; val z = -pivotZ
      val px = m[0] * x + m[4] * y + m[8] * z + m[12]
      val py = m[1] * x + m[5] * y + m[9] * z + m[13]
      val pz = m[2] * x + m[6] * y + m[10] * z + m[14]
      if (-pz < 0.1f) return maxZoom
      qx[i] = fx * px / -pz + cx; qy[i] = fy * py / -pz + cy
    }
    fun inside(x: Float, y: Float): Boolean {
      var sg = 0
      for (i in 0 until 4) {
        val j = (i + 1) % 4
        val cr = (qx[j] - qx[i]) * (y - qy[i]) - (qy[j] - qy[i]) * (x - qx[i])
        if (abs(cr) < 1e-9f) continue
        val s = if (cr > 0f) 1 else -1
        if (sg == 0) sg = s else if (s != sg) return false
      }
      return true
    }
    fun ok(z: Float): Boolean {
      for (i in 0 until 4) if (!inside(cx + (cu[i] * w - cx) / z, cy + (cv[i] * h - cy) / z)) return false
      return true
    }
    if (ok(1f)) return 1f
    if (!ok(maxZoom)) return maxZoom
    var lo = 1f; var hi = maxZoom
    repeat(14) { val mid = (lo + hi) / 2f; if (ok(mid)) hi = mid else lo = mid }
    return min(maxZoom, hi * 1.01f)
  }
}

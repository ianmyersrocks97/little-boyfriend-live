package com.mominc.lbf

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure (no Android) math for the Miniature Perspective Engine, kept out of the GL/ARCore classes so JVM tests cover it.
 * Contract: Perspective.kt. Decisions: docs/PERSPECTIVE_DECISIONS.md.
 */

/** How ARCore's session framing maps into MiniatureFilter's OUTPUT texture (portrait, GL bottom-left origin). */
object ArFraming {
  /**
   * Intrinsics of the camera image the encoder sees. The ARCore camera image (landscape, top-left origin) is
   * rotated/centre-cropped into the portrait output by ARCore itself (setDisplayGeometry ROTATION_0 + [outH]-high viewport).
   * Instead of assuming rotation direction or crop we ask ARCore where three image points land
   * (Frame.transformCoordinates2d IMAGE_PIXELS -> VIEW): the principal point p0 and one pixel step along image x (px) and y (py).
   * The map is an axis permutation (+-) times a uniform scale, so intrinsics follow directly.
   * Returns [fx, fy, cx, cy] in output pixels; cy measured from the BOTTOM (GL). Focals are positive (camera axes come from the pose).
   */
  fun intrinsicsInOutput(
    fx: Float, fy: Float,
    p0x: Float, p0y: Float, pxx: Float, pxy: Float, pyx: Float, pyy: Float,
    outH: Float,
  ): FloatArray {
    val m00 = pxx - p0x; val m10 = pxy - p0y; val m01 = pyx - p0x; val m11 = pyy - p0y
    val swap = abs(m01) > abs(m00) // image y drives output x (90/270 deg rotation)
    val ofx = if (swap) abs(m01) * fy else abs(m00) * fx
    val ofy = if (swap) abs(m10) * fx else abs(m11) * fy
    return floatArrayOf(ofx, ofy, p0x, outH - p0y)
  }
}

/** ARCore CameraConfig choice: index whose longest texture side is closest to the encoder's long side (ties: the larger), -1 if none. */
object ArConfigPick {
  fun index(longSides: IntArray, target: Int): Int {
    var best = -1
    for (i in longSides.indices) {
      val d = abs(longSides[i] - target)
      if (best < 0 || d < abs(longSides[best] - target) || (d == abs(longSides[best] - target) && longSides[i] > longSides[best])) best = i
    }
    return best
  }
}

/** Camera-pose convention helpers for FrameMeta.cameraToWorld (column-major, OpenGL camera: x right, y up, -z forward). */
object PerspPose {
  fun forward(m: FloatArray) = floatArrayOf(-m[8], -m[9], -m[10])
  fun position(m: FloatArray) = floatArrayOf(m[12], m[13], m[14])

  /** Output pixel (u right, v up from bottom) at optical-axis depth [z] metres -> camera-space GL point. */
  fun cameraPoint(meta: FrameMeta, u: Float, v: Float, z: Float) =
    floatArrayOf((u - meta.cx) * z / meta.fx, (v - meta.cy) * z / meta.fy, -z)

  fun toWorld(m: FloatArray, p: FloatArray) = floatArrayOf(
    m[0] * p[0] + m[4] * p[1] + m[8] * p[2] + m[12],
    m[1] * p[0] + m[5] * p[1] + m[9] * p[2] + m[13],
    m[2] * p[0] + m[6] * p[1] + m[10] * p[2] + m[14],
  )

  fun unproject(meta: FrameMeta, u: Float, v: Float, z: Float) = toWorld(meta.cameraToWorld, cameraPoint(meta, u, v, z))

  /** Physical downward pitch in degrees (plan 3A): asin(dot(forward, -up)). */
  fun pitchDownDeg(meta: FrameMeta): Float {
    val f = forward(meta.cameraToWorld); val u = meta.upWorld
    val d = (-(f[0] * u[0] + f[1] * u[1] + f[2] * u[2])).coerceIn(-1f, 1f)
    return Math.toDegrees(asin(d.toDouble())).toFloat()
  }

  /** Column-major 4x4 from a rotation about Y (yaw, radians) + translation; used by tests and as a reference for ARCore's Pose.toMatrix layout. */
  fun yawPose(yaw: Float, x: Float, y: Float, z: Float): FloatArray {
    val c = cos(yaw); val s = sin(yaw)
    return floatArrayOf(c, 0f, -s, 0f, 0f, 1f, 0f, 0f, s, 0f, c, 0f, x, y, z, 1f)
  }
}

/** Depth freshness (plan 1A: 100-200 ms budget for non-reprojected observations). */
object DepthStaleness {
  const val MAX_AGE_MS = 200f
  fun ageMs(frameTimestampNs: Long, depthTimestampNs: Long) = (frameTimestampNs - depthTimestampNs) / 1e6f
  fun isStale(ageMs: Float) = ageMs.isNaN() || abs(ageMs) > MAX_AGE_MS
}

/** ARCore depth image (uint16 mm, possibly row padded) -> tightly packed little-endian bytes for a LUMINANCE_ALPHA upload (L = low, A = high). */
object DepthPlane {
  fun pack(src: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int, dst: ByteBuffer) {
    require(pixelStride == 2) { "depth16 pixelStride $pixelStride" }
    dst.clear()
    val base = src.position()
    val row = ByteArray(w * 2)
    for (y in 0 until h) {
      src.position(base + y * rowStride)
      src.get(row, 0, w * 2)
      dst.put(row)
    }
    src.position(base)
    dst.flip()
  }
  /** CPU twin of the blit shader decode: millimetres from the two bytes (0 = invalid). */
  fun mm(lo: Int, hi: Int) = (hi and 255) * 256 + (lo and 255)
}

/** Q0/Q1 controller (plan 9). Up needs UP_HOLD_MS of continuous "can go up"; down is immediate. Pure: caller supplies time. */
class QualityController(private val upHoldMs: Long = UP_HOLD_MS) {
  var tier = Quality.Q0; private set
  private var upSince = -1L

  fun wanted(flagOn: Boolean, tracking: Boolean, depthLive: Boolean, thermal: Int) =
    if (!flagOn || !tracking || !depthLive || thermal >= THERMAL_SEVERE) Quality.Q0 else Quality.Q1

  fun update(nowMs: Long, flagOn: Boolean, tracking: Boolean, depthLive: Boolean, thermal: Int): Quality {
    val want = wanted(flagOn, tracking, depthLive, thermal)
    if (want.ordinal <= tier.ordinal) { tier = want; upSince = -1; return tier }
    if (upSince < 0) upSince = nowMs
    if (nowMs - upSince >= upHoldMs) { tier = Quality.values()[tier.ordinal + 1]; upSince = -1 }
    return tier
  }

  fun reset() { tier = Quality.Q0; upSince = -1 }

  companion object {
    const val UP_HOLD_MS = 3000L
    /** android.os.PowerManager.THERMAL_STATUS_SEVERE (kept literal so this stays JVM-testable). */
    const val THERMAL_SEVERE = 3
  }
}

/** Focal-band membership on a coarse grid, mirroring COMPOSITE_FRAG's band maths (uv.y = 0 at the TOP; grid row 0 = GL bottom). */
object FocusBand {
  fun mask(gw: Int, gh: Int, focusY: Float, width: Float, angleRad: Float, aspect: Float,
           out: BooleanArray = BooleanArray(gw * gh)): BooleanArray {
    require(out.size == gw * gh)
    for (j in 0 until gh) for (i in 0 until gw) {
      val ux = (i + 0.5f) / gw; val uy = 1f - (j + 0.5f) / gh
      val px = (ux - 0.5f) * aspect; val py = uy - focusY
      val d = px * -sin(angleRad) + py * cos(angleRad)
      out[j * gw + i] = abs(d) <= width * 0.5f
    }
    return out
  }
}

/** Robust focus depth: median inverse depth (1/m) of valid codes inside the band, then a ~200 ms smoothing; holds briefly through gaps. */
class FocusTracker(private val tauMs: Float = 200f, private val holdMs: Long = 1000L) {
  var invFocus = Float.NaN; private set
  private var scratch = FloatArray(0)
  private var lastGoodMs = 0L
  private var lastMs = -1L

  fun update(nowMs: Long, codes: IntArray, selected: BooleanArray, minValidFrac: Float = 0.15f): Float {
    if (scratch.size < codes.size) scratch = FloatArray(codes.size)
    val m = medianInv(codes, selected, minValidFrac, scratch)
    val dt = if (lastMs < 0) 0f else (nowMs - lastMs).toFloat()
    lastMs = nowMs
    if (!m.isNaN()) {
      invFocus = if (invFocus.isNaN()) m else invFocus + (m - invFocus) * (1f - exp(-dt / tauMs))
      lastGoodMs = nowMs
    } else if (!invFocus.isNaN() && nowMs - lastGoodMs > holdMs) invFocus = Float.NaN
    return invFocus
  }

  fun reset() { invFocus = Float.NaN; lastMs = -1L }

  companion object {
    fun medianInv(codes: IntArray, selected: BooleanArray, minValidFrac: Float,
                  scratch: FloatArray = FloatArray(codes.size)): Float {
      var count = 0
      var sel = 0
      for (i in codes.indices) if (selected[i]) {
        sel++
        val z = DepthCodec.decode(codes[i])
        if (!z.isNaN()) scratch[count++] = 1f / z
      }
      if (sel == 0 || count < 4 || count < sel * minValidFrac) return Float.NaN
      java.util.Arrays.sort(scratch, 0, count)
      return scratch[count / 2]
    }
  }
}

/** Fade-in of depth effects over [FADE_MS] after depth first goes live (never blocks the glass reveal). */
object DepthFade {
  const val FADE_MS = 300f
  fun mix(nowMs: Long, liveSinceMs: Long): Float = if (liveSinceMs < 0) 0f else ((nowMs - liveSinceMs) / FADE_MS).coerceIn(0f, 1f)
}

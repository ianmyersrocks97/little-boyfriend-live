package com.mominc.lbf

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * LB 0.16.0 top-down view (docs/LB016_PLAN.md section 5.3 / 5.4). Pure Kotlin, no Android: unit tested on the JVM.
 * Two independent facts: [requested] (the user's intent, only a tap changes it) and viewReady (stable for 1500 ms AND geometry eligible).
 * Fed by the GL thread ([update], once per fresh pose) and the UI thread ([tap], [setSupport], [setEngine]); every entry point is synchronized.
 * All times are the camera's monotonic frame timestamps (ns), never wall clock or render-frame counts.
 */
enum class TdState { UNSUPPORTED, OFF, SCANNING, STABILIZING, READY, ACTIVE, REACQUIRING }

object TopDownConst {
  /** Max ADDED downward virtual elevation, degrees. */
  const val MAX_LIFT_DEG = 15f
  /** VirtualCamera translation cap (fraction of pivot distance) that allows exactly [MAX_LIFT_DEG]: 2 sin(7.5 deg). */
  val CAP = (2.0 * Math.sin(Math.toRadians(MAX_LIFT_DEG / 2.0))).toFloat()
}

/** One timestamped pose + geometry report. [generation] is the controller generation the geometry was built under (stale = ignored for eligibility). */
class TdSample(
  val tNs: Long,
  /** Camera-to-world rotation quaternion x,y,z,w. */
  val qx: Float, val qy: Float, val qz: Float, val qw: Float,
  /** Camera position in world metres; NaN = translation not reliable. */
  val px: Float = Float.NaN, val py: Float = Float.NaN, val pz: Float = Float.NaN,
  val tracking: Boolean,
  val depthAgeMs: Float,
  /** Valid-depth share of the scene ROI, 0..1. */
  val depthFraction: Float,
  /** Reprojection quality at the correction this view needs, 0..1 (best passing candidate lift / wanted lift; 1 when no lift is needed). */
  val reproj: Float,
  val generation: Int,
)

object Quat {
  /** Rotation angle between two unit quaternions, degrees (sign-agnostic, no Euler wraparound). */
  fun angleDeg(ax: Float, ay: Float, az: Float, aw: Float, bx: Float, by: Float, bz: Float, bw: Float): Float {
    val d = abs(ax.toDouble() * bx + ay.toDouble() * by + az.toDouble() * bz + aw.toDouble() * bw).coerceAtMost(1.0)
    return Math.toDegrees(2.0 * atan2(sqrt(max(0.0, 1.0 - d * d)), d)).toFloat()
  }

  /** Rotation part of a column-major camera-to-world 4x4 -> unit quaternion (x,y,z,w) into [out]. */
  fun fromMatrix(m: FloatArray, out: FloatArray) {
    val m00 = m[0]; val m10 = m[1]; val m20 = m[2]; val m01 = m[4]; val m11 = m[5]; val m21 = m[6]; val m02 = m[8]; val m12 = m[9]; val m22 = m[10]
    val tr = m00 + m11 + m22
    val x: Float; val y: Float; val z: Float; val w: Float
    if (tr > 0f) { val s = sqrt(tr + 1f) * 2f; w = 0.25f * s; x = (m21 - m12) / s; y = (m02 - m20) / s; z = (m10 - m01) / s }
    else if (m00 > m11 && m00 > m22) { val s = sqrt(1f + m00 - m11 - m22) * 2f; w = (m21 - m12) / s; x = 0.25f * s; y = (m01 + m10) / s; z = (m02 + m20) / s }
    else if (m11 > m22) { val s = sqrt(1f + m11 - m00 - m22) * 2f; w = (m02 - m20) / s; x = (m01 + m10) / s; y = 0.25f * s; z = (m12 + m21) / s }
    else { val s = sqrt(1f + m22 - m00 - m11) * 2f; w = (m10 - m01) / s; x = (m02 + m20) / s; y = (m12 + m21) / s; z = 0.25f * s }
    val n = sqrt(x * x + y * y + z * z + w * w).let { if (it < 1e-6f) 1f else it }
    out[0] = x / n; out[1] = y / n; out[2] = z / n; out[3] = w / n
  }
}

/** Top-down lift policy: how much of the 15 degrees is allowed at a given physical pitch (positive = phone already looks down). */
object TopDownPolicy {
  /** 0 when looking up (< -5), full 15 from 3 deg, eased to 0 at 60 deg (already top-down); pitch + lift also stays <= 52. */
  fun liftDeg(pitchDeg: Float): Float {
    if (pitchDeg.isNaN()) return 0f
    val up = ((pitchDeg + 5f) / 8f).coerceIn(0f, 1f)
    val down = (1f - ((pitchDeg - 15f) / 45f).coerceIn(0f, 1f))
    return min(TopDownConst.MAX_LIFT_DEG * min(up, down), max(0f, PitchPolicy.MAX_TOTAL_DEG - pitchDeg))
  }
}

class TopDownController(
  val stableMs: Long = 1500L,
  private val calmDegPerSec: Float = 2f,
  private val moveDegPerSec: Float = 5f,
  private val moveSustainMs: Long = 100L,
  private val shiftDeg: Float = 2f,
  private val windowDeg: Float = 1.5f,
  private val shiftMeters: Float = 0.03f,
  private val maxDepthAgeMs: Float = 250f,
  private val enterDepth: Float = 0.70f, private val stayDepth: Float = 0.60f,
  private val enterReproj: Float = 0.60f, private val stayReproj: Float = 0.50f,
  private val ineligibleGraceMs: Long = 250L,
) {
  @Volatile var onFirstReady: (() -> Unit)? = null

  // ---- public state (read from any thread)
  @get:Synchronized var state = TdState.OFF; private set
  /** User intent. Only [tap] / [cancel] / [setEngine](false) / [setSupport](false) change it. */
  @get:Synchronized var requested = false; private set
  /** Geometry/stability currently good enough to start (or restart) the corrected view. */
  @get:Synchronized var viewReady = false; private set
  /** Bumped whenever the old centre/geometry becomes invalid. Results tagged with an older value are ignored. */
  @get:Synchronized var generation = 0; private set
  /** Bumped on every commit of a centre (tap activation and each automatic recenter); the stage re-latches its pivot on change. */
  @get:Synchronized var anchorSerial = 0; private set
  /** Automatic recentres committed while active (a first tap activation does not count). */
  @get:Synchronized var recenters = 0; private set
  @get:Synchronized var reason = ""; private set
  @get:Synchronized val progress: Float get() = if (state == TdState.UNSUPPORTED || state == TdState.OFF || state == TdState.SCANNING) 0f else min(1f, stableMsNow.toFloat() / stableMs)
  @get:Synchronized val stableMsNow: Long get() = if (winStart < 0 || lastT < 0) 0L else (lastT - winStart) / 1_000_000L
  /** Last measured angular speed, deg/s (debug). */
  @get:Synchronized var speedDps = 0f; private set
  /** True while the corrected view should be applied (ACTIVE). During REACQUIRING the stage eases the stale correction out. */
  @get:Synchronized val applyView: Boolean get() = state == TdState.ACTIVE

  private var supported = true
  private var engineOn = false
  private var centerValid = false
  private var firstReadyFired = false
  private var eligible = false
  private var ineligibleSince = -1L
  private var lastT = -1L
  // stable window
  private var winStart = -1L
  private var wrx = 1f; private var wry = 0f; private var wrz = 0f; private var wrw = 0f      // window reference (first sample) quaternion
  private var wpx = Float.NaN; private var wpy = Float.NaN; private var wpz = Float.NaN
  private var sx = 0.0; private var sy = 0.0; private var sz = 0.0; private var sw = 0.0; private var sn = 0 // quaternion sum (robust mean pose)
  // speed measurement
  private var srT = -1L; private var srx = 0f; private var sry = 0f; private var srz = 0f; private var srw = 1f
  // centre
  private var ax = 0f; private var ay = 0f; private var az = 0f; private var aw = 1f
  private var apx = Float.NaN; private var apy = Float.NaN; private var apz = Float.NaN
  private var meanQ = floatArrayOf(0f, 0f, 0f, 1f)
  private var meanSet = false

  @Synchronized fun setSupport(ok: Boolean, why: String = "") {
    supported = ok; reason = if (ok) "" else why
    if (!ok) { clearIntent(); state = TdState.UNSUPPORTED } else if (state == TdState.UNSUPPORTED) state = if (engineOn) TdState.SCANNING else TdState.OFF
  }

  /** Depth engine (ARCore camera + mesh stage) on/off. Off drops the intent and every window. */
  @Synchronized fun setEngine(on: Boolean) {
    if (on == engineOn) return
    engineOn = on
    viewReady = false  // a cold source cannot inherit a previous pose's readiness
    resetWindow(); eligible = false; ineligibleSince = -1L; lastT = -1L; srT = -1L; firstReadyFired = false
    clearIntent()
    if (supported) state = if (on) TdState.SCANNING else TdState.OFF
  }

  /** User tap. Returns true when it changed anything. Off always works at once; on only when [viewReady]. */
  @Synchronized fun tap(): Boolean {
    if (!supported || !engineOn) return false
    if (requested) { clearIntent(); generation++; firstReadyFired = false; recompute(); return true }
    if (!viewReady) return false
    requested = true; generation++; commit(first = true); recompute(); return true
  }

  /** Immediate, silent cancel (recording started, source switched ...). */
  @Synchronized fun cancel() { if (requested) { clearIntent(); generation++ }; recompute() }

  @Synchronized fun update(s: TdSample) {
    if (!supported || !engineOn) return
    if (lastT >= 0 && s.tNs < lastT) return                  // non-monotonic: never go back in time
    lastT = s.tNs
    // ---- angular speed = net rotation over >= moveSustainMs spans (per-sample differences and 10 Hz hand tremor are noise; a real move is >= 5 deg/s over 100 ms)
    if (srT < 0) { srT = s.tNs; srx = s.qx; sry = s.qy; srz = s.qz; srw = s.qw }
    else if (s.tNs - srT >= moveSustainMs * 1_000_000L) {
      val a = Quat.angleDeg(srx, sry, srz, srw, s.qx, s.qy, s.qz, s.qw)
      speedDps = a / ((s.tNs - srT) / 1e9f)
      srT = s.tNs; srx = s.qx; sry = s.qy; srz = s.qz; srw = s.qw
    }
    val fastSustained = speedDps >= moveDegPerSec      // already a >= moveSustainMs measurement

    // ---- stable window with hysteresis: enter at <= calm speed, stay through tremor until a real move or drift past the window bound
    if (winStart >= 0) {
      val dev = Quat.angleDeg(wrx, wry, wrz, wrw, s.qx, s.qy, s.qz, s.qw)
      val shifted = !wpx.isNaN() && !s.px.isNaN() && dist(wpx, wpy, wpz, s.px, s.py, s.pz) >= shiftMeters
      if (fastSustained || dev > windowDeg || shifted || !s.tracking) resetWindow()
    }
    if (winStart < 0 && s.tracking && speedDps <= calmDegPerSec && !fastSustained) startWindow(s)
    if (winStart >= 0) addToWindow(s)

    // ---- geometry eligibility (hysteresis; a result from an obsolete generation is not evidence)
    val fresh = s.generation == generation
    val dOk = s.depthFraction >= (if (eligible) stayDepth else enterDepth)
    val rOk = s.reproj >= (if (eligible) stayReproj else enterReproj)
    val nowEligible = fresh && s.tracking && !s.depthAgeMs.isNaN() && s.depthAgeMs <= maxDepthAgeMs && dOk && rOk
    if (nowEligible) { eligible = true; ineligibleSince = -1L }
    else if (fresh) { eligible = false; if (ineligibleSince < 0) ineligibleSince = s.tNs }   // stale-generation frames neither prove nor disprove

    val stableNow = stableMsNow >= stableMs
    viewReady = stableNow && eligible

    // ---- active intent: one invalidation per movement episode, one commit when a stable eligible window completes
    if (requested) {
      if (centerValid) {
        val movedFromCenter = Quat.angleDeg(ax, ay, az, aw, s.qx, s.qy, s.qz, s.qw) >= shiftDeg ||
          (!apx.isNaN() && !s.px.isNaN() && dist(apx, apy, apz, s.px, s.py, s.pz) >= shiftMeters)
        val lostGeometry = ineligibleSince >= 0 && (s.tNs - ineligibleSince) / 1_000_000L >= ineligibleGraceMs
        if (fastSustained || movedFromCenter || lostGeometry) { centerValid = false; generation++ }  // once: REACQUIRING keeps centerValid false
      } else if (viewReady) { commit(first = false); recenters++ }
    }
    recompute()
  }

  // ---------------------------------------------------------------- internals
  private fun clearIntent() { requested = false; centerValid = false }

  private fun startWindow(s: TdSample) {
    winStart = s.tNs; wrx = s.qx; wry = s.qy; wrz = s.qz; wrw = s.qw; wpx = s.px; wpy = s.py; wpz = s.pz
    sx = 0.0; sy = 0.0; sz = 0.0; sw = 0.0; sn = 0
  }
  private fun addToWindow(s: TdSample) {
    val sg = if (wrx * s.qx + wry * s.qy + wrz * s.qz + wrw * s.qw < 0f) -1.0 else 1.0
    sx += sg * s.qx; sy += sg * s.qy; sz += sg * s.qz; sw += sg * s.qw; sn++
  }
  private fun resetWindow() { winStart = -1L; sn = 0; meanSet = false }

  /** Latch the centre = robust (window-averaged) pose. */
  private fun commit(first: Boolean) {
    if (sn > 0) {
      val n = sqrt(sx * sx + sy * sy + sz * sz + sw * sw).let { if (it < 1e-9) 1.0 else it }
      ax = (sx / n).toFloat(); ay = (sy / n).toFloat(); az = (sz / n).toFloat(); aw = (sw / n).toFloat()
    } else { ax = wrx; ay = wry; az = wrz; aw = wrw }
    apx = wpx; apy = wpy; apz = wpz
    centerValid = true; anchorSerial++
  }

  private fun recompute() {
    if (!supported) { state = TdState.UNSUPPORTED; viewReady = false; return }
    if (!engineOn) { state = TdState.OFF; viewReady = false; return }
    val stableNow = stableMsNow >= stableMs
    if (!stableNow || !eligible) viewReady = false
    state = when {
      requested && centerValid -> TdState.ACTIVE
      requested -> TdState.REACQUIRING
      viewReady -> TdState.READY
      winStart >= 0 -> TdState.STABILIZING
      else -> TdState.SCANNING
    }
    if (state == TdState.READY && !firstReadyFired) { firstReadyFired = true; onFirstReady?.invoke() }
  }

  private fun dist(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): Float {
    val dx = ax - bx; val dy = ay - by; val dz = az - bz
    return sqrt(dx * dx + dy * dy + dz * dz)
  }

  /** One-line debug record (no camera data): the fields of plan 5.1 item 2 that the controller owns. */
  @Synchronized fun debugLine(): String =
    "state=$state requested=$requested ready=$viewReady gen=$generation anchor=$anchorSerial recenters=$recenters stableMs=$stableMsNow speed=${"%.1f".format(speedDps)}dps eligible=$eligible" +
      if (reason.isNotEmpty()) " reason=$reason" else ""

  companion object {
    /** Euler-free pitch/roll/yaw of a camera-to-world quaternion for the debug log only, degrees. */
    fun ypr(x: Float, y: Float, z: Float, w: Float): FloatArray {
      val sinp = 2.0 * (w * x - y * z)
      val pitch = if (abs(sinp) >= 1) Math.copySign(90.0, sinp) else Math.toDegrees(asin(sinp))
      val yaw = Math.toDegrees(atan2(2.0 * (w * y + x * z), 1.0 - 2.0 * (x * x + y * y)))
      val roll = Math.toDegrees(atan2(2.0 * (w * z + x * y), 1.0 - 2.0 * (x * x + z * z)))
      return floatArrayOf(pitch.toFloat(), roll.toFloat(), yaw.toFloat())
    }
  }
}

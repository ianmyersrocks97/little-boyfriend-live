package com.mominc.lbf

import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Phase 5 bookkeeping (docs/MINIATURE_PERSPECTIVE_PLAN.md section 8): a bounded rolling KEYFRAME cache. Pure Kotlin, no GL, no
 * allocation after construction; PerspectiveStage owns the textures and runs the GPU passes this class schedules.
 * Decisions + ceilings: docs/PERSPECTIVE_DECISIONS.md "Phase 5". UNVERIFIED on a device.
 */
object CacheConst {
  const val SLOTS = 8
  const val TTL_MS = 3000L
  const val MIN_INTERVAL_MS = 400L           // <= 2.5 insertions / s (plan: 1-3 per second)
  const val MOVE_M = 0.05f                   // plan 5-10 cm
  const val ROT_DEG = 3f                     // plan 3-5 deg
  const val COVERAGE_GAIN = 0.10f            // "coverage improved": central valid share up >= 10 points since the last keyframe
  const val RADIUS_M = 2.5f                  // keyframe camera farther than this from the pivot is evicted (plan 2-3 m)
  /** Observations (capture = 1) before a keyframe pixel may be drawn. Plan 2-3; 2 = confirmed by >= 1 later independent observation. */
  const val OBS_REQUIRED = 2
  const val OBS_GAP_MS = 100L                // two agreement passes on one keyframe must be this far apart
  const val MIN_ALIVE = 0.05f                // keyframe with < 5% usable pixels (rest invalid / invalidated) is evicted
  const val MIN_CONFIRMED = 0.01f            // keyframe is drawn only when >= 1% of its pixels are confirmed
  const val MOTION_SHARE = 0.25f             // > 25% of compared pixels violated free space -> no cache this frame
  const val MOTION_MIN_COMPARED = 0.03f      // ... but only with at least 3% of the keyframe pixels compared
  const val KEY_LONGEST = 256                // keyframe texture longest side, px
  const val STEP_8 = 85                      // mask.r gains 85/255 per confirmation (up to 3)
  const val STAT_CELLS = 8                   // stats reduction: 8x8 cells per slot
  const val HARD_CAP_BYTES = 32L * 1024 * 1024
  /** Cap on translation for the virtual camera when the cache backs the lift (0.15 without the cache). */
  const val CACHE_TRANSLATION_CAP = 0.25f
}

/** Per-pixel agreement rule, twin of perspective_agree.frag (keep in sync; a unit test greps the shader for the constants). */
object Agreement {
  const val NONE = 0       // no evidence: nothing to compare / not in view / current depth invalid
  const val AGREE = 1      // surfaces coincide: +1 confirmation
  const val VIOLATE = 2    // the current view sees THROUGH the keyframe surface (current farther): the surface is gone -> invalidate
  const val OCCLUDED = 3   // current surface is NEARER: the keyframe point is merely hidden (static occlusion): keep, no evidence

  /** max(0.05 m, 5% z, 1.5 inverse-depth code steps) with one code step ~= 0.0153 z^2. */
  fun tolerance(z: Float) = max(max(0.05f, 0.05f * z), 0.023f * z * z)

  /** [zKeyInCur] = keyframe surface depth along the current optical axis, [zCur] = current depth there (NaN/<=0 = invalid). */
  fun classify(zKeyInCur: Float, zCur: Float): Int {
    if (zKeyInCur.isNaN() || zKeyInCur < 0.1f || zCur.isNaN() || zCur <= 0f) return NONE
    val tol = tolerance(zKeyInCur)
    val d = zCur - zKeyInCur
    return if (d > tol) VIOLATE else if (d < -tol) OCCLUDED else AGREE
  }
}

/** Rigid-pose helpers on column-major 4x4 camera-to-world matrices. No allocation. */
object CachePose {
  /** out = inverse(cur) * key: keyframe camera space -> current camera space (rigid matrices only). */
  fun relative(cur: FloatArray, key: FloatArray, out: FloatArray) {
    val tx = key[12] - cur[12]; val ty = key[13] - cur[13]; val tz = key[14] - cur[14]
    for (c in 0..2) {
      for (r in 0..2) out[c * 4 + r] = cur[r * 4] * key[c * 4] + cur[r * 4 + 1] * key[c * 4 + 1] + cur[r * 4 + 2] * key[c * 4 + 2]
      out[c * 4 + 3] = 0f
    }
    for (r in 0..2) out[12 + r] = cur[r * 4] * tx + cur[r * 4 + 1] * ty + cur[r * 4 + 2] * tz
    out[15] = 1f
  }

  /** out = a * b (column-major 4x4; `out` must not alias a or b). */
  fun mul(a: FloatArray, b: FloatArray, out: FloatArray) {
    for (c in 0..3) for (r in 0..3) {
      var s = 0f
      for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
      out[c * 4 + r] = s
    }
  }

  fun distance(a: FloatArray, b: FloatArray): Float {
    val dx = a[12] - b[12]; val dy = a[13] - b[13]; val dz = a[14] - b[14]
    return sqrt(dx * dx + dy * dy + dz * dz)
  }

  /** Angle between the two camera orientations, degrees. */
  fun rotationDeg(a: FloatArray, b: FloatArray): Float {
    var tr = 0f
    for (i in 0..2) for (j in 0..2) tr += a[i * 4 + j] * b[i * 4 + j] // trace(Ra^T Rb)
    return Math.toDegrees(acos(((tr - 1f) * 0.5f).coerceIn(-1f, 1f).toDouble())).toFloat()
  }
}

/** Memory budget math (plan: 32 MB hard cap for the cache INCLUDING keyframe textures and metadata). */
object CacheBudget {
  private const val META_BYTES = 256L
  /** (kw, kh) for a source w x h: longest side [CacheConst.KEY_LONGEST], aspect kept. */
  fun keyDims(w: Int, h: Int, out: IntArray) {
    if (w >= h) { out[0] = CacheConst.KEY_LONGEST; out[1] = max(2, Math.round(CacheConst.KEY_LONGEST.toFloat() * h / w)) }
    else { out[1] = CacheConst.KEY_LONGEST; out[0] = max(2, Math.round(CacheConst.KEY_LONGEST.toFloat() * w / h)) }
  }
  /** Keyframe RGBA + two ping-pong mask RGBA + metadata. */
  fun slotBytes(kw: Int, kh: Int) = kw.toLong() * kh * 4L * 3L + META_BYTES
  /** Stats target + the three small probe targets (64 x lowH: colour+16-bit depth, colour+depth, colour). */
  fun fixedBytes(lowW: Int, lowH: Int) = CacheConst.STAT_CELLS.toLong() * CacheConst.SLOTS * CacheConst.STAT_CELLS * 4L + lowW.toLong() * lowH * (6L + 6L + 4L)
  fun totalBytes(slots: Int, kw: Int, kh: Int, lowW: Int, lowH: Int) = fixedBytes(lowW, lowH) + slots * slotBytes(kw, kh)
  /** Largest slot count <= [CacheConst.SLOTS] that keeps the total under the hard cap. */
  fun maxSlots(kw: Int, kh: Int, lowW: Int, lowH: Int): Int =
    min(CacheConst.SLOTS.toLong(), (CacheConst.HARD_CAP_BYTES - fixedBytes(lowW, lowH)) / slotBytes(kw, kh)).toInt().coerceAtLeast(0)
}

/** Motion gate: free-space violations as a share of compared pixels (twin of plan 5B "large motion share -> no cache"). */
object CacheMotion {
  fun suppressed(compared: Float, violated: Float, slots: Int): Boolean =
    slots > 0 && compared >= CacheConst.MOTION_MIN_COMPARED * slots && violated > CacheConst.MOTION_SHARE * compared
}

class KeyframeSlot {
  var used = false
  var tsNs = 0L
  var lastObsNs = 0L
  var depthTsNs = 0L
  /** Independent observations so far (capture = 1, each counted agreement pass +1). */
  var obs = 0
  val c2w = FloatArray(16)
  /** Intrinsics in keyframe pixels. */
  var fx = 0f; var fy = 0f; var cx = 0f; var cy = 0f
  var confirmedFrac = 0f
  var aliveFrac = 1f
  /** Free-space violations in the last pass, share of the keyframe. */
  var violatedFrac = 0f
}

/**
 * Slot bookkeeping: insertion trigger + rate limit + dedupe, TTL / distance / epoch / low-agreement eviction, render order.
 * Timestamps are ns (FrameMeta.timestampNs). One insertion and one agreement pass per fresh depth timestamp.
 */
class SurfaceCache(val maxSlots: Int = CacheConst.SLOTS) {
  val slots = Array(maxSlots) { KeyframeSlot() }
  private var epoch = Int.MIN_VALUE
  private var lastInsertNs = Long.MIN_VALUE / 2
  private var lastInsertDepthTs = 0L
  private var lastAgreeDepthTs = 0L
  private var lastAgreeNs = Long.MIN_VALUE / 2
  private val lastKeyC2w = FloatArray(16)
  private var haveLastKey = false
  private var lastKeyFrac = 0f
    private val costs = FloatArray(maxSlots)
  /** Set by [applyMotion]: no keyframe is drawn or inserted while true. */
  var suppressed = false; private set
  var insertions = 0; private set
  var evictions = 0; private set

  val count: Int get() { var n = 0; for (s in slots) if (s.used) n++; return n }
  fun eligible(i: Int) = slots[i].used && slots[i].confirmedFrac >= CacheConst.MIN_CONFIRMED
  val eligibleCount: Int get() { var n = 0; for (i in slots.indices) if (eligible(i)) n++; return n }
  /** Mean confirmed share of the live keyframes (diag "conf%"). */
  val meanConfirmed: Float get() { var s = 0f; var n = 0; for (k in slots) if (k.used) { s += k.confirmedFrac; n++ }; return if (n == 0) 0f else s / n }

  fun clear() {
    for (s in slots) s.used = false
    haveLastKey = false; lastInsertNs = Long.MIN_VALUE / 2; lastInsertDepthTs = 0L; lastAgreeDepthTs = 0L; lastAgreeNs = Long.MIN_VALUE / 2; lastKeyFrac = 0f; suppressed = false
  }

  /** Epoch change (tracking reset / camera switch / pause-resume) or lost tracking clears everything. Returns true when the cache is usable. */
  fun beginFrame(sessionEpoch: Int, tracking: Boolean): Boolean {
    if (sessionEpoch != epoch) { epoch = sessionEpoch; clear() }
    if (!tracking) { clear(); return false }
    return true
  }

  /** Drop keyframes older than the TTL or whose camera is farther than the radius from the pivot ([pivotCam] in current camera space, or null). */
  fun expire(nowNs: Long, curC2w: FloatArray, pivotCam: FloatArray?, ttlMs: Long = CacheConst.TTL_MS) {
    var px = 0f; var py = 0f; var pz = 0f
    if (pivotCam != null) {
      px = curC2w[0] * pivotCam[0] + curC2w[4] * pivotCam[1] + curC2w[8] * pivotCam[2] + curC2w[12]
      py = curC2w[1] * pivotCam[0] + curC2w[5] * pivotCam[1] + curC2w[9] * pivotCam[2] + curC2w[13]
      pz = curC2w[2] * pivotCam[0] + curC2w[6] * pivotCam[1] + curC2w[10] * pivotCam[2] + curC2w[14]
    }
    for (s in slots) {
      if (!s.used) continue
      var drop = nowNs - s.tsNs > ttlMs * 1_000_000L || nowNs < s.tsNs
      if (!drop && pivotCam != null) {
        val dx = s.c2w[12] - px; val dy = s.c2w[13] - py; val dz = s.c2w[14] - pz
        drop = dx * dx + dy * dy + dz * dz > CacheConst.RADIUS_M * CacheConst.RADIUS_M
      }
      if (drop) { s.used = false; evictions++ }
    }
    if (count == 0) suppressed = false // nothing left to judge motion from: do not stay muted forever
  }

  /**
   * Insertion trigger. false for no/unchanged depth timestamp (dedupe), while suppressed by motion, inside the rate limit, or when the
   * camera has not moved enough. [coverageGain] = current valid share minus the share at the last keyframe (0 when unknown).
   */
  fun shouldInsert(nowNs: Long, c2w: FloatArray, depthTsNs: Long, coverageGain: Float): Boolean {
    if (suppressed || depthTsNs == 0L || depthTsNs == lastInsertDepthTs) return false
    if (nowNs - lastInsertNs < CacheConst.MIN_INTERVAL_MS * 1_000_000L) return false
    if (!haveLastKey) return true
    return CachePose.distance(c2w, lastKeyC2w) >= CacheConst.MOVE_M || CachePose.rotationDeg(c2w, lastKeyC2w) >= CacheConst.ROT_DEG ||
      coverageGain >= CacheConst.COVERAGE_GAIN
  }

  /** Takes a slot (free one, else the least useful: lowest alive share, then oldest) and returns its index. */
  fun insert(nowNs: Long, c2w: FloatArray, depthTsNs: Long, fx: Float, fy: Float, cx: Float, cy: Float, validFrac: Float = 0f): Int {
    var pick = -1
    for (i in slots.indices) if (!slots[i].used) { pick = i; break }
    if (pick < 0) {
      var low = -1; var old = 0
      for (i in slots.indices) {
        if (slots[i].aliveFrac < 0.5f && (low < 0 || slots[i].aliveFrac < slots[low].aliveFrac)) low = i
        if (slots[i].tsNs < slots[old].tsNs) old = i
      }
      pick = if (low >= 0) low else old // lowest agreement first, else the oldest
      evictions++
    }
    val s = slots[pick]
    s.used = true; s.tsNs = nowNs; s.lastObsNs = nowNs; s.depthTsNs = depthTsNs; s.obs = 1
    System.arraycopy(c2w, 0, s.c2w, 0, 16)
    s.fx = fx; s.fy = fy; s.cx = cx; s.cy = cy
    s.confirmedFrac = 0f; s.aliveFrac = 1f; s.violatedFrac = 0f
    System.arraycopy(c2w, 0, lastKeyC2w, 0, 16)
    haveLastKey = true; lastInsertNs = nowNs; lastInsertDepthTs = depthTsNs; lastKeyFrac = validFrac
    insertions++
    return pick
  }

  val lastKeyValidFrac: Float get() = lastKeyFrac

  /** An agreement pass is due only on a NEW depth timestamp (never twice for one) and at most every [CacheConst.OBS_GAP_MS] (<= 10 Hz: bounds passes and the 2 KB stats readback). */
  fun agreementDue(depthTsNs: Long, nowNs: Long) = depthTsNs != 0L && depthTsNs != lastAgreeDepthTs && nowNs - lastAgreeNs >= CacheConst.OBS_GAP_MS * 1_000_000L
  fun markAgreement(depthTsNs: Long, nowNs: Long) { lastAgreeDepthTs = depthTsNs; lastAgreeNs = nowNs }

  /** A pass may count as an independent observation for slot [i] only [CacheConst.OBS_GAP_MS] after its last one. */
  fun canObserve(i: Int, nowNs: Long) = slots[i].used && nowNs - slots[i].lastObsNs >= CacheConst.OBS_GAP_MS * 1_000_000L
  fun observed(i: Int, nowNs: Long) { slots[i].obs++; slots[i].lastObsNs = nowNs }

  /** Per-slot result of the GPU stats reduction; evicts keyframes that are mostly invalidated. */
  fun applyStats(i: Int, confirmed: Float, alive: Float, violated: Float) {
    val s = slots[i]
    s.confirmedFrac = confirmed; s.aliveFrac = alive; s.violatedFrac = violated
    if (s.obs >= 2 && alive < CacheConst.MIN_ALIVE) { s.used = false; evictions++ }
  }

  fun applyMotion(compared: Float, violated: Float, passedSlots: Int) { suppressed = CacheMotion.suppressed(compared, violated, passedSlots) }

  /**
   * Eligible slots sorted best first into [out] (count returned): newest and most viewpoint-compatible (small pose delta to the CURRENT
   * camera) first. Cost = age/TTL + rotation/20 deg + distance/0.3 m. Insertion sort, no allocation.
   */
  fun order(nowNs: Long, curC2w: FloatArray, out: IntArray): Int {
    var n = 0
    for (i in slots.indices) {
      if (!eligible(i)) continue
      val s = slots[i]
      val c = (nowNs - s.tsNs) / (CacheConst.TTL_MS * 1e6f) + CachePose.rotationDeg(curC2w, s.c2w) / 20f + CachePose.distance(curC2w, s.c2w) / 0.3f
      var j = n
      while (j > 0 && costs[j - 1] > c) { costs[j] = costs[j - 1]; out[j] = out[j - 1]; j-- }
      costs[j] = c; out[j] = i; n++
    }
    return n
  }
}

package com.mominc.lbf

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Coverage metering on a small RGBA readback (valid = alpha byte > 0). Pure Kotlin, preallocated.
 * Mirrors the GPU tiny-hole fill first (an invalid cell with >= 5 of 8 valid neighbours counts as valid) so thin silhouette gaps
 * from the edge rule do not read as holes; larger holes stay holes. Then:
 *  - [fraction] = valid share of cells inside the aperture,
 *  - [centralOk] = largest 4-connected FAT invalid blob (core cells: all 4 neighbours invalid) inside the central half of the aperture <= 1% of that region.
 * ponytail: the fill is judged at ~64 px, so "tiny" = specks and 1 low-res px lines (~6 px at full res); calibrate on device.
 */
class CoverageMeter(maxCells: Int) {
  private val valid = BooleanArray(maxCells)
  private val seen = BooleanArray(maxCells)
  private val stack = IntArray(maxCells)
  var fraction = 0f; private set
  var centralHoleCells = 0; private set
  var centralCells = 0; private set
  val centralOk get() = centralHoleCells <= max(1, (centralCells * 0.01f).toInt())

  fun measure(rgba: ByteArray, w: Int, h: Int, ap: Aperture): Float {
    require(w * h <= valid.size)
    val n = w * h
    for (i in 0 until n) valid[i] = (rgba[i * 4 + 3].toInt() and 255) > 0
    System.arraycopy(valid, 0, seen, 0, n) // snapshot: the fill reads the original mask
    for (y in 0 until h) for (x in 0 until w) {
      val i = y * w + x
      if (seen[i]) continue
      var c = 0
      for (dy in -1..1) for (dx in -1..1) {
        if (dx == 0 && dy == 0) continue
        val xx = x + dx; val yy = y + dy
        if (xx in 0 until w && yy in 0 until h && seen[yy * w + xx]) c++
      }
      if (c >= 5) valid[i] = true
    }
    val x0 = (ap.x0 * w).toInt().coerceIn(0, w - 1); val x1 = max(x0 + 1, Math.ceil((ap.x1 * w).toDouble()).toInt().coerceIn(1, w))
    val y0 = (ap.y0 * h).toInt().coerceIn(0, h - 1); val y1 = max(y0 + 1, Math.ceil((ap.y1 * h).toDouble()).toInt().coerceIn(1, h))
    var inside = 0; var ok = 0
    for (y in y0 until y1) for (x in x0 until x1) { inside++; if (valid[y * w + x]) ok++ }
    fraction = if (inside == 0) 0f else ok.toFloat() / inside
    // central half of the aperture
    val cw = x1 - x0; val ch = y1 - y0
    val cx0 = x0 + cw / 4; val cx1 = max(cx0 + 1, x1 - cw / 4); val cy0 = y0 + ch / 4; val cy1 = max(cy0 + 1, y1 - ch / 4)
    java.util.Arrays.fill(seen, 0, n, false)
    centralCells = (cx1 - cx0) * (cy1 - cy0); centralHoleCells = 0
    // A hole only counts when it is FAT: a "core" invalid cell has all four neighbours invalid too, so the thin (1-2 cell) halo the edge rule
    // leaves around every foreground silhouette (always present, also at lift 0) is not a central hole; a compact gap (>= 3 cells wide) is.
    fun core(x: Int, y: Int): Boolean =
      x > 0 && y > 0 && x < w - 1 && y < h - 1 && !valid[y * w + x] && !valid[y * w + x - 1] && !valid[y * w + x + 1] && !valid[(y - 1) * w + x] && !valid[(y + 1) * w + x]
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val s = y * w + x
      if (seen[s] || !core(x, y)) continue
      var sp = 0; var size = 0
      stack[sp++] = s; seen[s] = true
      while (sp > 0) {
        val c = stack[--sp]; size++
        val px = c % w; val py = c / w
        if (px > cx0 && !seen[c - 1] && core(px - 1, py)) { seen[c - 1] = true; stack[sp++] = c - 1 }
        if (px < cx1 - 1 && !seen[c + 1] && core(px + 1, py)) { seen[c + 1] = true; stack[sp++] = c + 1 }
        if (py > cy0 && !seen[c - w] && core(px, py - 1)) { seen[c - w] = true; stack[sp++] = c - w }
        if (py < cy1 - 1 && !seen[c + w] && core(px, py + 1)) { seen[c + w] = true; stack[sp++] = c + w }
      }
      if (size > centralHoleCells) centralHoleCells = size
    }
    return fraction
  }
}

/** Renders a candidate lift at low res and reports coverage. [centralOk] refers to the last [coverage] call. */
interface CoverageProbe {
  fun coverage(liftDeg: Float): Float
  fun centralOk(): Boolean
}

/**
 * Spec 3C controller. desired = min(policy, geometric cap); at most [MULT].size low-res candidate probes per update
 * (largest first, stops at the first pass); a candidate passes at >= [enter] coverage (>= [stay] when it does not exceed the
 * lift that passed last time) and no large central hole. Smoothing is ~[smoothMs] time constant, but safety wins:
 * if the best passing candidate is below the applied lift the applied lift snaps down immediately. Unsafe state snaps to 0.
 */
class LiftController(var smoothMs: Float = 200f, val enter: Float = 0.98f, val stay: Float = 0.95f) {
  var desired = 0f; private set
  var target = 0f; private set
  var applied = 0f; private set
  var probes = 0; private set
  private var lastMs = -1L

  fun reset() { desired = 0f; target = 0f; applied = 0f; probes = 0; lastMs = -1L }

  /** Real output failed its coverage check after rendering: drop to 0 now (the next update re-qualifies at the enter threshold). */
  fun panic() { target = 0f; applied = 0f }

  /** [safe] = tracking && pivot valid && !thermal && stage enabled. Returns the lift to render, degrees. */
  fun update(nowMs: Long, safe: Boolean, policyDeg: Float, capDeg: Float, probe: CoverageProbe): Float {
    val dt = if (lastMs < 0) 0L else (nowMs - lastMs).coerceIn(0L, 1000L)
    lastMs = nowMs
    probes = 0
    if (!safe) { desired = 0f; target = 0f; applied = 0f; return 0f }
    desired = max(0f, min(policyDeg, capDeg))
    val prevTarget = target
    var t = 0f
    if (desired >= MIN_LIFT) {
      for (m in MULT) {
        val c = desired * m
        if (c < MIN_LIFT) break
        val cov = probe.coverage(c); probes++
        val need = if (c <= prevTarget + 1e-3f) stay else enter
        if (cov >= need && probe.centralOk()) { t = c; break }
      }
    }
    target = t
    val limited = desired >= MIN_LIFT && t < desired - 1e-4f
    applied = if (limited && applied > t) t else applied + (t - applied) * (1f - exp(-dt / smoothMs))
    if (applied < MIN_LIFT && t < MIN_LIFT) applied = 0f
    return applied
  }

  companion object {
    val MULT = floatArrayOf(1f, 0.6f, 0.3f)
    const val MIN_LIFT = 0.05f
  }
}

/**
 * Quality ladder (spec 9). Levels 0..grids-1 = Q2 (mesh + lift) at 128/96/64 grid; last level = Q1 (stage off).
 * With [cacheTier] (PerspectiveFlags.surfaceCache) one level is added on top: Q3 = Q2 at the best grid + keyframe cache, so the
 * failure order is cache off -> live mesh (grid shrinks) -> Q1 depth-only; the stage drops to the legacy camera below Q1.
 * Steps down immediately on thermal (straight to Q1) or when stage p95 over the last [WINDOW] samples exceeds [budgetMs];
 * steps up one level after [cooldownMs] (3-5 s per spec) without trouble and (when it can be measured) p95 <= 0.6 x budget.
 * ponytail: CPU-side ms incl. one sync readback; no GPU timer queries.
 */
class QualityLadder(var budgetMs: Float = 8f, val cooldownMs: Long = 4000L, val grids: IntArray = intArrayOf(128, 96, 64)) {
  var level = 0; private set
  /** True when the Q3 (cache) tier exists above Q2. Toggle with [setCache]. */
  var cacheTier = false; private set
  private val q1 get() = grids.size + (if (cacheTier) 1 else 0)
  val quality get() = if (level >= q1) Quality.Q1 else if (cacheTier && level == 0) Quality.Q3 else Quality.Q2
  val cacheOn get() = cacheTier && level == 0
  val grid get() = grids[(level - (if (cacheTier) 1 else 0)).coerceIn(0, grids.size - 1)]
  val meshOn get() = level < q1

  /** Add/remove the Q3 tier. Enabling starts at Q3 (the ladder demotes it on trouble); a ladder already at Q1 stays at Q1. */
  fun setCache(on: Boolean) {
    if (on == cacheTier) return
    val wasQ1 = level >= q1
    cacheTier = on
    level = if (wasQ1) q1 else if (on) 0 else max(0, level - 1)
    clear()
  }
  private val ring = FloatArray(WINDOW); private val scratch = FloatArray(WINDOW)
  private var count = 0; private var head = 0
  private var changedAt = Long.MIN_VALUE / 2
  var p95 = 0f; private set

  fun record(ms: Float) { ring[head] = ms; head = (head + 1) % WINDOW; if (count < WINDOW) count++ }

  private fun clear() { count = 0; head = 0; p95 = 0f }

  private fun computeP95() {
    System.arraycopy(ring, 0, scratch, 0, count)
    java.util.Arrays.sort(scratch, 0, count)
    p95 = scratch[min(count - 1, (count * 0.95f).toInt())]
  }

  /** Call once per stage update. Returns true when the level changed. */
  fun tick(nowMs: Long, thermal: Boolean): Boolean {
    if (thermal) {
      val changed = level != q1
      level = q1; changedAt = nowMs; clear()
      return changed
    }
    if (count >= MIN_SAMPLES) {
      computeP95()
      if (p95 > budgetMs && level < q1) { level++; changedAt = nowMs; clear(); return true }
    }
    if (level > 0 && nowMs - changedAt >= cooldownMs && (level >= q1 || (count >= MIN_SAMPLES && p95 <= budgetMs * 0.6f))) {
      level--; changedAt = nowMs; clear(); return true
    }
    return false
  }

  companion object { const val WINDOW = 32; const val MIN_SAMPLES = 12 }
}

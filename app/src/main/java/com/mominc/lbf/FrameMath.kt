package com.mominc.lbf

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/** Pure photo-frame math (no GL / Android) so it can be unit tested. See docs/FRAMES_CONTRACT.md. */
object FrameMath {
  const val OVERSCAN = 1.04f
  /** Scene-only zoom at the start of the reveal (settles to 1.0). */
  const val ZOOM_START = 1.08f
  /** Phone tilted right (yaw +) reveals more of the frame's RIGHT side: the frame viewport moves right in frame uv. Single knob. */
  const val SIGN_X = 1f
  /** Pitch + = aimed up reveals more of the frame's TOP; frame uv is top-down so that is a negative shift. Single knob. */
  const val SIGN_Y = -1f
  /** Soft clamp stops just short of the full reserve so float rounding can never touch the texture edge. */
  private const val RESERVE_USE = 0.99f

  /** tanh-like soft clamp: ~linear near 0, never reaches +-[limit]. */
  fun softClamp(x: Float, limit: Float): Float {
    if (limit <= 0f || x.isNaN()) return 0f
    return limit * tanh((x / limit).toDouble()).toFloat()
  }

  /** Free texture room each side of a viewport of [size] centred at [c] (0..1 axis). */
  fun reserve(c: Float, size: Float) = max(0f, min(c - size / 2, 1f - c - size / 2))

  /** Parallax shift for one axis. [poseN] = pose angle / safe angle (roughly -1.5..1.5, any value is safe). */
  fun shift(poseN: Float, reserve: Float, move: Float, sign: Float) = softClamp(sign * poseN * reserve * move, reserve * RESERVE_USE)

  /** Frame uv for an output coordinate [o] (0..1, y down) on one axis. */
  fun uv(o: Float, c: Float, size: Float, shift: Float) = c + (o - 0.5f) * size + shift

  /** Reveal progress 0 (frosted start, scale 1) .. 1 (focused, scale = finalScale). */
  fun progress(scale: Float, finalScale: Float): Float {
    val span = 1f - finalScale
    if (span < 1e-4f) return 1f
    return 1f - ((scale - finalScale) / span).coerceIn(0f, 1f)
  }

  /** z = mix(1.08, 1.0, progress). */
  fun sceneZoom(scale: Float, finalScale: Float): Float = ZOOM_START + (1f - ZOOM_START) * progress(scale, finalScale)

  /** One-pole smoothing step. */
  fun smooth(cur: Float, target: Float, dtSec: Float, tauSec: Float): Float =
    cur + (target - cur) * (1f - exp(-dtSec.coerceAtLeast(0f) / tauSec))
}

/** Per-frame live tuning values (Settings > Scene > Frame). Persisted in SharedPreferences keyed by frame id. */
data class FrameTune(
  val outerBlur: Float = 0.75f, val edgeBlur: Float = 0.2f,
  val hue: Float = 0f, val sat: Float = 1f, val light: Float = 0f, val tint: Float = 1f,
  val move: Float = 1f,
) {
  fun saveTo(id: String, put: (String, Float) -> Unit) {
    put(key(id, "outerBlur"), outerBlur); put(key(id, "edgeBlur"), edgeBlur); put(key(id, "hue"), hue)
    put(key(id, "sat"), sat); put(key(id, "light"), light); put(key(id, "tint"), tint); put(key(id, "move"), move)
  }

  companion object {
    val FIELDS = listOf("outerBlur", "edgeBlur", "hue", "sat", "light", "tint", "move")
    fun key(id: String, field: String) = "ft.$id.$field"
    /** Every pref key owned by [id]; "Reset this frame" removes exactly these. */
    fun keys(id: String) = FIELDS.map { key(id, it) }
    fun loadFrom(id: String, get: (String, Float) -> Float): FrameTune {
      val d = FrameTune()
      fun f(n: String, def: Float, lo: Float, hi: Float) = get(key(id, n), def).let { if (it.isNaN()) def else it.coerceIn(lo, hi) }
      return FrameTune(f("outerBlur", d.outerBlur, 0f, 1f), f("edgeBlur", d.edgeBlur, 0f, 1f), f("hue", d.hue, -180f, 180f),
        f("sat", d.sat, 0f, 2f), f("light", d.light, -0.5f, 0.5f), f("tint", d.tint, 0f, 1f), f("move", d.move, 0f, 1.5f))
    }
  }
}

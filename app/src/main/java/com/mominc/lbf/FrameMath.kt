package com.mominc.lbf

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/** Pure photo-frame math (no GL / Android) so it can be unit tested. See docs/FRAMES_CONTRACT.md. */
object FrameMath {
  const val OVERSCAN = 1.04f
  const val PORTRAIT_ENCODER_DEGREES = 90

  /** An encoder selects portrait by rotating the buffer once. A forced display or
   * letterboxed SurfaceView does not change the camera-buffer basis. */
  fun arDisplayTurn(encoderDegrees: Int): Int = when (encoderDegrees) {
    90 -> 0
    270 -> 2
    else -> error("Expected a portrait encoder")
  }


  /** The final shader samples the frame and the recessed wall with distinct zooms. */
  fun overlayUv(o: Float, center: Float, span: Float, anchor: Float, zoom: Float, shift: Float) =
    uv(anchor + (o - .5f) / zoom, center, span, shift)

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

  /** Magnification at reveal start so the aperture ellipse (half-extents rx,ry in frame uv; fvx,fvy = frame view size) covers the whole screen, with 5% margin. */
  fun revealZoomStart(rx: Float, ry: Float, fvx: Float, fvy: Float): Float {
    val ex = rx / fvx; val ey = ry / fvy
    if (ex <= 0f || ey <= 0f) return 1f
    // aperture half-extents are its bounding box (the openings are near-rectangular): cover the screen box, a hair over.
    return (1.03f * 0.5f * max(1f / ex, 1f / ey)).coerceIn(1f, 3f)
  }

  /** Zoom-out magnification: same log-lerp + smoothstep curve as the original reveal (RevealMath.scale). mStart at scale 1, 1 at [finalScale]. */
  fun revealZoom(scale: Float, finalScale: Float, mStart: Float): Float {
    if (finalScale >= 0.999f || finalScale <= 0f || mStart <= 1f) return 1f
    val e = (ln(scale.coerceIn(1e-4f, 1f)) / ln(finalScale)).coerceIn(0f, 1f)
    return exp((1f - e) * ln(mStart))
  }

  /** Zoom centre on one axis (output space, top-down): screen centre at m = 1, aperture centre [oAp] at [mStart]. */
  fun zoomCentre(m: Float, mStart: Float, oAp: Float): Float {
    val t = if (mStart - 1f < 1e-4f) 0f else ((m - 1f) / (mStart - 1f)).coerceIn(0f, 1f)
    return 0.5f + (oAp - 0.5f) * t
  }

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

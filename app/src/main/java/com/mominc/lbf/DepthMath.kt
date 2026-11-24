package com.mominc.lbf

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** One layer's zoom: [start]..[end] multiplier on its neutral transform, begins after [delayMs], takes [durMs]. */
data class Layer(val start: Float, val end: Float, val delayMs: Float, val durMs: Float)

/**
 * Miniature depth tunables (docs/MINIATURE_DEPTH_HANDOFF.md 1.3 / 2.2). Pixel values are at 720 short side.
 * Distances (wall depth, falloffs) are fractions of the aperture short side.
 */
data class DepthParams(
  val rimStart: Float = 1.10f, val camStart: Float = 1.45f, val camDelayMs: Float = 100f, val camDurMs: Float = 850f,
  val wallDepth: Float = 0.07f, val edgeBlurPx: Float = 18f, val edgeFall: Float = 0.10f,
  val contact: Float = 0.50f, val contactFall: Float = 0.045f, val vignette: Float = 0.40f, val vignetteFall: Float = 0.20f,
  val rimDefocusPx: Float = 6f,
) {
  val rim get() = Layer(rimStart, 1f, 0f, 480f)
  /** Wall always starts at least 6% above the rim so its outer edge stays hidden under the rim's. */
  val wall get() = Layer(max(1.16f, rimStart + 0.06f), 1f, 30f, 570f)
  val cam get() = Layer(camStart, 1f, camDelayMs, camDurMs)
  val blur get() = Layer(DepthMath.BLUR_START_PX, 0f, 180f, 750f)

  fun saveTo(put: (String, Float) -> Unit) {
    put("dp.rimStart", rimStart); put("dp.camStart", camStart); put("dp.camDelayMs", camDelayMs); put("dp.camDurMs", camDurMs)
    put("dp.wallDepth", wallDepth); put("dp.edgeBlurPx", edgeBlurPx); put("dp.contact", contact); put("dp.vignette", vignette); put("dp.rimDefocusPx", rimDefocusPx)
  }

  companion object {
    fun loadFrom(get: (String, Float) -> Float): DepthParams {
      val d = DepthParams()
      fun f(k: String, def: Float, lo: Float, hi: Float) = get("dp.$k", def).let { if (it.isNaN()) def else it.coerceIn(lo, hi) }
      return d.copy(rimStart = f("rimStart", d.rimStart, 1f, 1.25f), camStart = f("camStart", d.camStart, 1f, 1.8f),
        camDelayMs = f("camDelayMs", d.camDelayMs, 0f, 300f), camDurMs = f("camDurMs", d.camDurMs, 300f, 1600f),
        wallDepth = f("wallDepth", d.wallDepth, 0f, 0.15f), edgeBlurPx = f("edgeBlurPx", d.edgeBlurPx, 0f, 48f),
        contact = f("contact", d.contact, 0f, 0.85f), vignette = f("vignette", d.vignette, 0f, 0.75f),
        rimDefocusPx = f("rimDefocusPx", d.rimDefocusPx, 0f, 24f))
    }
  }
}

/** Pure depth math (no GL / Android); mirrored in FINAL_FRAG so it can be unit tested. */
object DepthMath {
  const val BLUR_START_PX = 34f
  /** Max artificial travel as a fraction of the aperture width (handoff 1.4: +-2..4%). */
  const val PARALLAX_CAP = 0.03f
  const val RESP_RIM = 1.00f
  const val RESP_WALL = 0.60f
  const val RESP_CAM = 0.20f
  /** Pose smoothing time constant (handoff: ~100 ms). */
  const val PARALLAX_TAU = 0.10f
  /** SDF texture range: +-SDF_RANGE frame widths map to 0..1 (prep_frames.py writes the same). */
  const val SDF_RANGE = 0.20f

  fun easeOutCubic(u: Float): Float { val k = 1f - u.coerceIn(0f, 1f); return 1f - k * k * k }
  fun progress(l: Layer, elapsedMs: Float) = if (l.durMs <= 0f) 1f else ((elapsedMs - l.delayMs) / l.durMs).coerceIn(0f, 1f)
  fun value(l: Layer, elapsedMs: Float) = l.start + (l.end - l.start) * easeOutCubic(progress(l, elapsedMs))
  /** Time after readiness at which every layer has settled. */
  fun totalMs(p: DepthParams) = listOf(p.rim, p.wall, p.cam, p.blur).maxOf { it.delayMs + it.durMs }

  /** Smallest camera scale that keeps the sample window inside the picture for the synthetic camera travel (output uv). */
  fun cameraCover(travel: Float) = 1f / (1f - 2f * travel.coerceIn(0f, 0.2f))
  /** Max synthetic camera travel (output uv) for an aperture [apW] wide (output uv). */
  fun camTravel(apW: Float) = PARALLAX_CAP * RESP_CAM * apW
  /** Zoom about a fixed anchor [a] (output space) expressed as the `Cz` of `p = Cz + (o - 0.5) / m`. */
  fun anchorCentre(m: Float, a: Float) = a * (1f - 1f / m) + 0.5f / m

  /** Wall pose shift: follows the rim at [RESP_WALL] but never lags it by more than [cap] (keeps the wall hidden under the rim, no gaps). */
  fun wallShift(rimShift: Float, cap: Float): Float {
    val rel = ((1f - RESP_WALL) * rimShift).coerceIn(-cap, cap)
    return rimShift - rel
  }
  /** Synthetic camera displacement (output uv) for a rim displacement [rimDisp]: [RESP_CAM] of it, soft-capped at [travel]. */
  fun camShift(rimDisp: Float, travel: Float) = FrameMath.softClamp(RESP_CAM * rimDisp, travel)

  /** Shader blur-level selector for a gaussian sigma in output px (levels 0..4). */
  fun sigmaToF(sigmaPx: Float) = if (sigmaPx < 6.4f) sigmaPx / 6.4f else min(4f, 1f + (ln(sigmaPx / 6.4f) / ln(2f)))

  // ---- SDF -> shading. [d] = signed distance inside the visible inner edge, in aperture-short-side units (>0 inside).
  private fun smoothstep(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
  fun edgeWeight(d: Float, fall: Float) = 1f - smoothstep(0f, fall, d)
  fun contactShadow(d: Float, strength: Float, fall: Float) = strength * exp(-max(d, 0f) / fall)
  fun vignette(d: Float, strength: Float, fall: Float) = strength * (1f - smoothstep(0f, fall, d))
  fun transmission(d: Float, p: DepthParams, reveal: Float = 1f) =
    ((1f - reveal * contactShadow(d, p.contact, p.contactFall)) * (1f - reveal * vignette(d, p.vignette, p.vignetteFall))).coerceIn(0f, 1f)
  /** Shadow/wall-reveal multiplier over the zoom (handoff 2.2: ~0.8 -> 1.0, never removed). */
  fun revealMul(wallProgress: Float) = 0.8f + 0.2f * easeOutCubic(wallProgress)
  /** Camera inner-edge blur sigma (output px) at depth [d]; [pxScale] = render short side / 720. */
  fun edgeSigmaPx(d: Float, p: DepthParams, pxScale: Float) = 0.5f * p.edgeBlurPx * pxScale * edgeWeight(d, p.edgeFall)
  /** Rim near-lip blend toward the pre-blurred frame (0..1) for a defocus of [px] at 720, [fvx] = frame view width in frame uv. */
  fun rimBlend(px: Float, fvx: Float) = (px * fvx / (0.016f * 720f)).coerceIn(0f, 1f)
}

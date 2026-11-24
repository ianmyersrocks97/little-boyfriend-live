package com.mominc.lbf

import kotlin.math.abs
import kotlin.math.roundToInt

/** Light-strip modes for the strip button (cycles in this order). */
enum class StripMode { COACH, TINTED, OFF }

/**
 * Coach MYR5 frame colour logic, pure (no android.*) so it is unit-tested.
 * Ported from portal-look.mjs / portal.css / pod/console-instruments.mjs (docs/COACH_REUSE_MAP.md §3-§5):
 *  - metal shades from one colour: mh=62% pm + white, md=75% pm + black, mx=55% pm + black, me=90% pm + white
 *  - strip sequence from one colour c: [c, 60% toward black, c, 55% toward white]
 *  - the only enumerated Coach palette is the 24-step hue knob hsl(i*15deg, 65%, L), L=40% metal, 60% glow.
 */
object FramePalette {
  const val DEFAULT_METAL = 0xFF4D3D4F.toInt()
  const val DEFAULT_STRIP = 0xFFB026FF.toInt()

  /** Every 3rd of the 24 knob steps (8 evenly spaced hues). Entry 0 of [METAL] is Coach's own default plum. */
  val HUE_STEPS = IntArray(8) { it * 3 }
  val METAL: IntArray = intArrayOf(DEFAULT_METAL) + IntArray(HUE_STEPS.size) { hsl(HUE_STEPS[it] * 15f, .65f, .40f) }
  val SIZE get() = METAL.size

  /** Wraps (Coach's knob clamps; the Android button wraps). Out-of-range / negative input is normalised. */
  fun next(i: Int) = Math.floorMod(i + 1, SIZE)
  fun clamp(i: Int) = Math.floorMod(i, SIZE)
  fun nextStrip(m: StripMode) = StripMode.values()[(m.ordinal + 1) % StripMode.values().size]

  /** Strip colour in [StripMode.TINTED]: Coach's glow lightness for the same hue; default plum keeps Coach's purple. */
  fun tintedStrip(metalIdx: Int): Int =
    if (clamp(metalIdx) == 0) DEFAULT_STRIP else hsl(HUE_STEPS[clamp(metalIdx) - 1] * 15f, .65f, .60f)

  /** Colour the strip actually uses, or null when OFF. */
  fun stripColor(metalIdx: Int, mode: StripMode): Int? = when (mode) {
    StripMode.OFF -> null
    StripMode.COACH -> DEFAULT_STRIP
    StripMode.TINTED -> tintedStrip(metalIdx)
  }

  /** mh, md, mx, me (opaque ARGB). */
  fun shades(pm: Int) = intArrayOf(mix(pm, .38f, 0xFFFFFF), mix(pm, .25f, 0x000000), mix(pm, .45f, 0x000000), mix(pm, .10f, 0xFFFFFF))

  /** 4-colour loop: bright, dim, bright, pale. */
  fun stripSeq(c: Int) = intArrayOf(c, mix(c, .6f, 0x000000), c, mix(c, .55f, 0xFFFFFF))

  /** Channel-wise blend of [c] toward [to] by t (CSS color-mix equivalent), opaque result. */
  fun mix(c: Int, t: Float, to: Int): Int {
    fun ch(sh: Int) = (((c shr sh) and 255) * (1 - t) + ((to shr sh) and 255) * t).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
  }

  fun hsl(hDeg: Float, s: Float, l: Float): Int {
    val c = (1 - abs(2 * l - 1)) * s
    val hp = ((hDeg % 360f) + 360f) % 360f / 60f
    val x = c * (1 - abs(hp % 2 - 1))
    val (r1, g1, b1) = when (hp.toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
    val m = l - c / 2
    fun q(v: Float) = ((v + m) * 255).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (q(r1) shl 16) or (q(g1) shl 8) or q(b1)
  }
}

package com.mominc.lbf

/**
 * Build D: per-frame material colours. Index 0 = original art (no change); the rest are mid-tone targets for the shipped
 * material mask (mask.png R = sharp, G = blurred). Pure Kotlin so the maths is unit-tested; [PhotoFrameSource] applies it to the bitmaps.
 */
object MaterialColor {
  val PALETTES: Map<String, IntArray> = mapOf(
    "dollhouse" to intArrayOf(0, 0x2BB5A8, 0x9A6BD6, 0x4D9BE6, 0xF2C230, 0xD83A3A),       // pink plastic: teal, lilac, sky, sunny, red
    "birdhouse" to intArrayOf(0, 0x5A3A22, 0xC88A3C, 0x3F7A4A, 0x2F4F85, 0xB8AE9C),       // wood: walnut, honey, green paint, navy paint, whitewash
    "mason_jar" to intArrayOf(0, 0x3E6FC0, 0x4FA05A, 0xE6B93A, 0x8A5CC0, 0x4A4A4A),       // gingham: blue, green, yellow, purple, charcoal
    "cardboard_box" to intArrayOf(0, 0xC0392B, 0x2F6FC0, 0xE8C020, 0x2E9A55, 0x2A2A2A),    // duct tape: red, blue, yellow, green, black
  )
  fun size(id: String) = PALETTES[id]?.size ?: 1
  fun clamp(id: String, i: Int) = Math.floorMod(i, size(id))
  fun next(id: String, i: Int) = clamp(id, i + 1)
  fun label(id: String, i: Int) = if (clamp(id, i) == 0) "Original" else "${clamp(id, i)}/${size(id) - 1}"
  fun prefKey(id: String) = "matIdx.$id"

  fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

  /**
   * One pixel: shading = Y / [refLuma], out = target * shading (a pixel at the region's mean luma becomes exactly [target]);
   * overflow above 1 spills into the other channels (specular goes white, not flat). Blended by mask [m]. Alpha untouched. rgb 0..255.
   */
  fun recolor(rgb: Int, m: Float, refLuma: Float, target: Int): Int {
    if (m <= 0f) return rgb
    val r = (rgb shr 16 and 255) / 255f; val g = (rgb shr 8 and 255) / 255f; val b = (rgb and 255) / 255f
    val k = luma(r, g, b) / maxOf(refLuma, 1e-3f)
    val t = floatArrayOf((target shr 16 and 255) / 255f * k, (target shr 8 and 255) / 255f * k, (target and 255) / 255f * k)
    val over = maxOf(0f, t.max() - 1f) * 0.5f
    val src = floatArrayOf(r, g, b)
    fun ch(i: Int, sh: Int) = ((src[i] + ((t[i] + over).coerceIn(0f, 1f) - src[i]) * m.coerceAtMost(1f)) * 255f + 0.5f).toInt().coerceIn(0, 255) shl sh
    return (rgb and 0xFF000000.toInt()) or ch(0, 16) or ch(1, 8) or ch(2, 0)
  }
}

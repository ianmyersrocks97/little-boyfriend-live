package com.mominc.lbf

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Integer pixel rect, right/bottom exclusive. No android.graphics so it runs in JVM unit tests. */
data class PxRect(val l: Int, val t: Int, val r: Int, val b: Int) {
  val w get() = r - l
  val h get() = b - t
  fun contains(x: Int, y: Int) = x in l until r && y in t until b
}

/**
 * Pure pixel logic for local surround generation (PLAN_V3 phase 2). Everything works on ARGB IntArrays / NCHW byte arrays.
 * Invariant (source preservation): no model-produced pixel may land inside the live aperture; [punchHole] guarantees it at the end,
 * [restoreKnown] guarantees the model cannot drift the reference we fed it.
 */
object LocalGenMath {
  /** Live aperture in a w*h plate, same geometry as [SceneGeometry.hole] but integer. Rounded outward so the hole is never under-covered. */
  fun holePx(w: Int, h: Int, finalScale: Float): PxRect {
    val cy = SceneGeometry.centerY(finalScale)
    val hw = w * finalScale; val hh = h * finalScale
    val l = (w * SceneGeometry.CX - hw / 2).toInt()
    val t = (h * cy - hh / 2).toInt()
    val r = kotlin.math.ceil(w * SceneGeometry.CX + hw / 2.0).toInt()
    val b = kotlin.math.ceil(h * cy + hh / 2.0).toInt()
    return PxRect(l.coerceIn(0, w), t.coerceIn(0, h), r.coerceIn(0, w), b.coerceIn(0, h))
  }

  /** MI-GAN mask convention: 255 = known/keep (the aperture), 0 = generate (everything else). */
  fun buildMask(w: Int, h: Int, hole: PxRect): ByteArray {
    val m = ByteArray(w * h)
    for (y in hole.t until hole.b) for (x in hole.l until hole.r) m[y * w + x] = 0xFF.toByte()
    return m
  }

  /** Canvas with the (already hole-sized) reference pasted in the aperture and neutral grey elsewhere. Opaque ARGB. */
  fun buildCanvas(w: Int, h: Int, hole: PxRect, ref: IntArray): IntArray {
    require(ref.size == hole.w * hole.h) { "reference must be hole-sized" }
    val c = IntArray(w * h) { GREY }
    for (y in 0 until hole.h) for (x in 0 until hole.w) c[(hole.t + y) * w + hole.l + x] = ref[y * hole.w + x] or (0xFF shl 24)
    return c
  }

  /** ARGB -> planar RGB bytes (NCHW, N=1). */
  fun toNchw(argb: IntArray, w: Int, h: Int): ByteArray {
    val n = w * h; val o = ByteArray(3 * n)
    for (i in 0 until n) { val p = argb[i]; o[i] = (p shr 16).toByte(); o[n + i] = (p shr 8).toByte(); o[2 * n + i] = p.toByte() }
    return o
  }

  fun fromNchw(rgb: ByteArray, w: Int, h: Int): IntArray {
    val n = w * h
    return IntArray(n) { i -> (0xFF shl 24) or ((rgb[i].toInt() and 255) shl 16) or ((rgb[n + i].toInt() and 255) shl 8) or (rgb[2 * n + i].toInt() and 255) }
  }

  /** Put the known pixels back exactly (the model may re-encode them slightly). Mutates [out]. */
  fun restoreKnown(out: IntArray, canvas: IntArray, mask: ByteArray) {
    for (i in out.indices) if (mask[i] == 0xFF.toByte()) out[i] = canvas[i]
  }

  /**
   * Final plate: opaque surround, fully transparent (0x00000000) inside the aperture so the live camera always comes from the
   * current accepted pose, never from the model or the frozen reference. Mutates [plate].
   */
  fun punchHole(plate: IntArray, w: Int, hole: PxRect) {
    for (i in plate.indices) {
      val x = i % w; val y = i / w
      plate[i] = if (hole.contains(x, y)) 0 else plate[i] or (0xFF shl 24)
    }
  }

  /** Alpha-over of the plate onto a live frame of the same size; what the GL compositor does at the hole (test aid). */
  fun overLive(plate: IntArray, live: IntArray): IntArray = IntArray(plate.size) { if ((plate[it] ushr 24) == 0) live[it] else plate[it] }

  /** Bilinear resize of opaque ARGB. */
  fun resize(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int): IntArray {
    if (sw == dw && sh == dh) return src.copyOf()
    val o = IntArray(dw * dh)
    for (y in 0 until dh) {
      val fy = ((y + 0.5f) * sh / dh - 0.5f).coerceIn(0f, sh - 1f); val y0 = fy.toInt(); val y1 = min(y0 + 1, sh - 1); val ty = fy - y0
      for (x in 0 until dw) {
        val fx = ((x + 0.5f) * sw / dw - 0.5f).coerceIn(0f, sw - 1f); val x0 = fx.toInt(); val x1 = min(x0 + 1, sw - 1); val tx = fx - x0
        var out = 0xFF shl 24
        for (sh8 in intArrayOf(16, 8, 0)) {
          fun ch(xx: Int, yy: Int) = (src[yy * sw + xx] shr sh8) and 255
          val v = (ch(x0, y0) * (1 - tx) + ch(x1, y0) * tx) * (1 - ty) + (ch(x0, y1) * (1 - tx) + ch(x1, y1) * tx) * ty
          out = out or (v.roundToInt().coerceIn(0, 255) shl sh8)
        }
        o[y * dw + x] = out
      }
    }
    return o
  }

  /** Separable box blur (two passes ~ gentle gaussian) on opaque ARGB, edge-clamped. */
  fun blur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
    if (radius <= 0) return src.copyOf()
    var a = src; repeat(2) { a = boxPass(boxPass(a, w, h, radius, true), w, h, radius, false) }
    return a
  }

  private fun boxPass(src: IntArray, w: Int, h: Int, r: Int, horiz: Boolean): IntArray {
    val o = IntArray(src.size)
    val len = if (horiz) w else h; val lines = if (horiz) h else w
    for (ln in 0 until lines) for (i in 0 until len) {
      var sr = 0; var sg = 0; var sb = 0; var n = 0
      for (k in max(0, i - r)..min(len - 1, i + r)) {
        val p = if (horiz) src[ln * w + k] else src[k * w + ln]
        sr += (p shr 16) and 255; sg += (p shr 8) and 255; sb += p and 255; n++
      }
      val px = (0xFF shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
      if (horiz) o[ln * w + i] = px else o[i * w + ln] = px
    }
    return o
  }

  const val GREY = 0xFF808080.toInt()
}

package com.mominc.lbf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * One bottom-rail action drawn with canvas primitives (no icon assets). Tap target is the whole cell (>= 48dp).
 * Icons: frame colour = swatch disc, strip = three LED bars, photo = shutter, record = red dot / stop square + REC clock,
 * gallery = 2x2 tiles, gear = cog.
 */
class RailButton(ctx: Context, val kind: Kind, var label: String) : View(ctx) {
  enum class Kind { COLOR, STRIP, PHOTO, RECORD, GALLERY, GEAR }

  var swatch = FramePalette.DEFAULT_METAL
  var stripColor: Int? = FramePalette.DEFAULT_STRIP
  var recording = false
  /** Photo only: false = dimmed "still focusing". */
  var ready = true

  private val d = resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG)
  private val ink = 0xFFF4E8DD.toInt()

  init {
    isClickable = true; isFocusable = true
    minimumWidth = (48 * d).toInt(); minimumHeight = (48 * d).toInt()
  }

  override fun onMeasure(w: Int, h: Int) {
    val ms = (48 * d).toInt()
    setMeasuredDimension(resolveSize(ms, w), resolveSize(ms, h))
  }

  override fun onDraw(c: Canvas) {
    val w = width.toFloat(); val h = height.toFloat()
    val gear = kind == Kind.GEAR
    // recessed cell
    val cell = RectF(w * .5f - min(w * .46f, 30 * d), if (gear) 0f else 4 * d, w * .5f + min(w * .46f, 30 * d), h - if (gear) 0f else 4 * d)
    if (gear) cell.set(w * .1f, h * .1f, w * .9f, h * .9f)
    val alpha = if (kind == Kind.PHOTO && !ready) .45f else 1f
    p.style = Paint.Style.FILL; p.color = if (isPressed) 0xCC2A1F30.toInt() else 0x990E0A12.toInt()
    c.drawRoundRect(cell, 10 * d, 10 * d, p)
    p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = 0x55BBA4B3; c.drawRoundRect(cell, 10 * d, 10 * d, p)
    p.style = Paint.Style.FILL
    val cx = cell.centerX()
    val cy = if (gear || label.isEmpty()) cell.centerY() else cell.top + cell.height() * .38f
    val r = 12 * d
    p.alpha = 255
    when (kind) {
      Kind.COLOR -> {
        p.color = swatch; c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = ink; c.drawCircle(cx, cy, r, p); p.style = Paint.Style.FILL
      }
      Kind.STRIP -> {
        val col = stripColor
        for (i in -1..1) {
          p.color = col ?: 0xFF6D5A6B.toInt()
          p.alpha = if (col == null) 120 else (140 + (i + 1) * 57)
          c.drawRoundRect(cx - r, cy + i * 7 * d - 2 * d, cx + r, cy + i * 7 * d + 2 * d, 2 * d, 2 * d, p)
        }
        p.alpha = 255
        if (col == null) { p.color = ink; p.strokeWidth = 2 * d; c.drawLine(cx - r, cy + r, cx + r, cy - r, p) }
      }
      Kind.PHOTO -> {
        p.alpha = (255 * alpha).toInt(); p.color = ink
        p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.FILL; c.drawCircle(cx, cy, r - 6 * d, p)
      }
      Kind.RECORD -> {
        p.color = 0xFFE53935.toInt()
        if (recording) {
          // pulsing REC dot + stop square; invalidate while recording so it breathes
          val pulse = .55f + .45f * (.5f + .5f * sin(SystemClock.uptimeMillis() / 220.0)).toFloat()
          p.alpha = (255 * pulse).toInt(); c.drawCircle(cx - r - 2 * d, cy - r + 2 * d, 4 * d, p); p.alpha = 255
          c.drawRoundRect(cx - r * .8f, cy - r * .8f, cx + r * .8f, cy + r * .8f, 3 * d, 3 * d, p)
          postInvalidateOnAnimation()
        } else c.drawCircle(cx, cy, r, p)
      }
      Kind.GALLERY -> {
        p.color = ink
        val t = r * .85f; val g = 3 * d
        for (ix in 0..1) for (iy in 0..1) {
          val x0 = if (ix == 0) cx - g / 2 - t else cx + g / 2
          val y0 = if (iy == 0) cy - g / 2 - t else cy + g / 2
          c.drawRoundRect(x0, y0, x0 + t, y0 + t, 2 * d, 2 * d, p)
        }
      }
      Kind.GEAR -> {
        p.color = ink
        for (i in 0 until 8) {
          val a = Math.toRadians(i * 45.0)
          val tx = cx + cos(a).toFloat() * r * 1.05f; val ty = cy + sin(a).toFloat() * r * 1.05f
          c.save(); c.rotate(i * 45f, tx, ty)
          c.drawRoundRect(tx - 2.5f * d, ty - 3.5f * d, tx + 2.5f * d, ty + 3.5f * d, d, d, p); c.restore()
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = 4 * d; c.drawCircle(cx, cy, r * .62f, p); p.style = Paint.Style.FILL
      }
    }
    if (label.isNotEmpty() && !gear) {
      p.color = if (kind == Kind.RECORD && recording) 0xFFFF8A80.toInt() else ink
      p.alpha = (255 * alpha).toInt()
      p.textSize = 10.5f * d; p.textAlign = Paint.Align.CENTER
      c.drawText(label, cx, cell.bottom - 7 * d, p)
      p.alpha = 255
    }
  }

  override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }
}

package com.mominc.lbf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.core.view.ViewCompat

/**
 * On-screen "Top-down view" button (plan 5.3): an overhead-view icon (the scene seen from above, camera arrow dropping onto it) inside a progress ring.
 * Draws only; all logic is [TopDownController]. [render] maps a state to the look. Android UI only, not unit tested; checked on the phone (docs/PERSPECTIVE_DEVICE_TESTS.md).
 */
class TopDownButton(ctx: Context) : View(ctx) {
  private val d = resources.displayMetrics.density
  private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND }
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
  private val box = RectF()
  private var state = TdState.OFF
  private var progress = 0f

  init {
    contentDescription = "Top-down view"
    isClickable = true; isFocusable = true
    render(TdState.OFF, 0f, "")
  }

  /** [why] = short reason / hint, exposed as the accessibility state description (and used by the host for toasts). */
  fun render(s: TdState, p: Float, why: String) {
    if (s == state && p == progress) { ViewCompat.setStateDescription(this, describe(s, why)); return }
    state = s; progress = p
    ViewCompat.setStateDescription(this, describe(s, why))
    invalidate()
  }

  private fun describe(s: TdState, why: String) = when (s) {
    TdState.UNSUPPORTED -> "unavailable" + if (why.isNotEmpty()) ": $why" else ""
    TdState.OFF -> "off, tap to start the depth camera"
    TdState.SCANNING -> "scanning, hold still"
    TdState.STABILIZING -> "hold still, ${(progress * 100).toInt()} percent"
    TdState.READY -> "ready, tap to start"
    TdState.ACTIVE -> "on, tap to turn off"
    TdState.REACQUIRING -> "re-centering, hold still"
  }

  /** Short haptic for the first readiness (the system setting still decides whether it is felt). */
  fun buzz() { performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP) }

  override fun onDraw(c: Canvas) {
    val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2; val cy = h / 2
    val r = minOf(w, h) / 2 - 3f * d
    val active = state == TdState.ACTIVE
    val bright = state == TdState.READY || active || state == TdState.REACQUIRING
    val accent = 0xFFFFC857.toInt()
    val dim = state == TdState.UNSUPPORTED
    // disc
    fill.color = if (active) 0xFFFFC857.toInt() else 0xCC14121A.toInt()
    fill.alpha = if (dim) 120 else if (state == TdState.OFF) 170 else 255
    c.drawCircle(cx, cy, r, fill)
    // ring: faint track + progress arc (full when READY / ACTIVE)
    ring.color = 0x55FFFFFF; ring.alpha = if (dim) 40 else 90
    c.drawCircle(cx, cy, r, ring)
    val sweep = when (state) { TdState.READY, TdState.ACTIVE -> 360f; TdState.STABILIZING, TdState.REACQUIRING -> 360f * progress.coerceIn(0f, 1f); else -> 0f }
    if (sweep > 0f) {
      ring.color = if (active) 0xFF14121A.toInt() else accent; ring.alpha = 255
      box.set(cx - r, cy - r, cx + r, cy + r)
      c.drawArc(box, -90f, sweep, false, ring)
    }
    // icon: scene from above (rounded square + object dot) with the camera arrow dropping in from the top edge
    ink.color = if (active) 0xFF14121A.toInt() else if (bright) accent else 0xFFFFFFFF.toInt()
    ink.alpha = if (dim) 90 else if (state == TdState.OFF || state == TdState.SCANNING || state == TdState.STABILIZING) 170 else 255
    val s = r * 0.52f
    box.set(cx - s, cy - s * 0.55f, cx + s, cy + s * 1.0f)
    c.drawRoundRect(box, 3f * d, 3f * d, ink)
    fill.color = ink.color; fill.alpha = ink.alpha
    c.drawCircle(cx, cy + s * 0.22f, 2.4f * d, fill)
    val ay = cy - s * 0.95f
    c.drawLine(cx, ay, cx, cy - s * 0.2f, ink)
    c.drawLine(cx - 4f * d, cy - s * 0.2f - 4f * d, cx, cy - s * 0.2f, ink)
    c.drawLine(cx + 4f * d, cy - s * 0.2f - 4f * d, cx, cy - s * 0.2f, ink)
  }
}

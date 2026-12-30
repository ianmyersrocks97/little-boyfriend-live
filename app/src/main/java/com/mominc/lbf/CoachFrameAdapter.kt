package com.mominc.lbf

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Thin Android port of the Coach MYR5 housing (docs/COACH_REUSE_MAP.md): brushed-metal rail, 8 hex bolts, four recessed LED
 * channels with the 9000 ms linear 4-colour strip loop, inner aura. Nameplate dropped (MOM Inc. branding, not wanted here).
 *
 * Layout: [window] is the 9:16 camera aperture (same aspect as the encoder, so preview == output framing); metal fills everything
 * outside it, including the dock below that carries the five rail actions. The frame, rail and gear are plain views over the
 * preview surface: they never enter the encoder. Colour/strip changes only repaint this view (no camera/exposure/recording touch).
 */
class CoachFrameAdapter(ctx: Context) : FrameLayout(ctx) {
  /** Host adds preview surface / guides / placeholder / status here. */
  val window = FrameLayout(ctx).apply { clipChildren = true }
  private val housing = Housing(ctx)
  val colorBtn = RailButton(ctx, RailButton.Kind.COLOR, "Frame")
  val stripBtn = RailButton(ctx, RailButton.Kind.STRIP, "Strip")
  val photoBtn = RailButton(ctx, RailButton.Kind.PHOTO, "Photo")
  val recBtn = RailButton(ctx, RailButton.Kind.RECORD, "Record")
  val galleryBtn = RailButton(ctx, RailButton.Kind.GALLERY, "Gallery")
  val gearBtn = RailButton(ctx, RailButton.Kind.GEAR, "")
  /** LB 0.16.0 Top-down view button: lower-left corner of the picture window, mirror of the gear, above the rail (never in the settings panel). */
  val topDownBtn = TopDownButton(ctx)
  private val rail = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }

  private var insetTop = 0
  private var insetBottom = 0
  private val d = resources.displayMetrics.density
  private fun dp(v: Float) = v * d
  private val railPx get() = dp(RAIL_DP)

  init {
    setBackgroundColor(Color.BLACK)
    gearBtn.contentDescription = "Settings"
    addView(window); addView(housing)
    for (b in listOf(colorBtn, stripBtn, photoBtn, recBtn, galleryBtn)) rail.addView(b, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    addView(rail); addView(gearBtn); addView(topDownBtn)
  }

  fun setInsets(top: Int, bottom: Int) { insetTop = top; insetBottom = bottom; requestLayout() }

  /** Pref-driven look. Never restarts anything but the strip animator. */
  fun setLook(metalIdx: Int, strip: StripMode) {
    housing.setLook(metalIdx, strip)
    colorBtn.swatch = FramePalette.METAL[FramePalette.clamp(metalIdx)]
    colorBtn.contentDescription = "Frame colour ${FramePalette.clamp(metalIdx) + 1} of ${FramePalette.SIZE}, tap for next, long press to change frame"
    stripBtn.stripColor = FramePalette.stripColor(metalIdx, strip)
    stripBtn.label = when (strip) { StripMode.COACH -> "Strip"; StripMode.TINTED -> "Strip tint"; StripMode.OFF -> "Strip off" }
    stripBtn.contentDescription = "Light strip: " + when (strip) {
      StripMode.COACH -> "on"; StripMode.TINTED -> "matches frame colour"; StripMode.OFF -> "off"
    } + ", tap to change, long-press for looks"
    colorBtn.invalidate(); stripBtn.invalidate()
  }

  fun setRecording(on: Boolean, elapsedSec: Int) {
    recBtn.recording = on
    recBtn.label = if (on) "REC %d:%02d".format(elapsedSec / 60, elapsedSec % 60) else "Record"
    recBtn.contentDescription = if (on) "Stop recording, $elapsedSec seconds elapsed" else "Start recording"
    recBtn.invalidate()
  }

  fun setPhotoReady(ready: Boolean) {
    if (photoBtn.ready == ready) return
    photoBtn.ready = ready
    photoBtn.contentDescription = if (ready) "Take photo" else "Photo, not ready, camera is still focusing"
    photoBtn.invalidate()
  }

  /** Clean mode: hide frame metal, rail and gear (window keeps its size, so the picture does not move). */
  fun setChromeVisible(v: Boolean) { val vis = if (v) VISIBLE else GONE; housing.visibility = vis; rail.visibility = vis; gearBtn.visibility = vis; topDownBtn.visibility = vis }

  /** Pause the strip loop (onPause / hidden); resumes with the strip mode. */
  fun setAnimating(on: Boolean) = housing.setAnimating(on)

  /** Surface and operator guides share this same local, already inset rectangle. */
  internal fun previewWindow(mapping: FrameMapping) = mapping.window(window.width,window.height)

  override fun onMeasure(wSpec: Int, hSpec: Int) {
    val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
    setMeasuredDimension(w, h)
    val g = geometry(w, h)
    fun ex(v: Float) = MeasureSpec.makeMeasureSpec(v.toInt(), MeasureSpec.EXACTLY)
    window.measure(ex(g.win.width()), ex(g.win.height()))
    housing.measure(ex(w.toFloat()), ex(h.toFloat()))
    rail.measure(ex(g.dock.width()), ex(g.dock.height()))
    gearBtn.measure(ex(dp(GEAR_DP)), ex(dp(GEAR_DP)))
    topDownBtn.measure(ex(dp(TOPDOWN_DP)), ex(dp(TOPDOWN_DP)))
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val g = geometry(r - l, b - t)
    window.layout(g.win.left.toInt(), g.win.top.toInt(), g.win.right.toInt(), g.win.bottom.toInt())
    housing.layout(0, 0, r - l, b - t)
    housing.setGeometry(g.win, railPx, dp(WIN_RADIUS_DP))
    rail.layout(g.dock.left.toInt(), g.dock.top.toInt(), g.dock.right.toInt(), g.dock.bottom.toInt())
    val gs = dp(GEAR_DP).toInt()
    val gx = (g.win.right - gs - dp(4f)).toInt()
    val gy = (g.win.bottom - gs - dp(4f)).toInt()
    gearBtn.layout(gx, gy, gx + gs, gy + gs)
    val ts = dp(TOPDOWN_DP).toInt()
    val tx = (g.win.left + dp(8f)).toInt(); val ty = (g.win.bottom - ts - dp(8f)).toInt()
    topDownBtn.layout(tx, ty, tx + ts, ty + ts)
  }

  private class Geo(val win: RectF, val dock: RectF)

  private fun geometry(w: Int, h: Int): Geo {
    val r = railPx
    val top = insetTop + r
    val availW = w - 2 * r
    val availH = h - top - r - dp(DOCK_MIN_DP) - insetBottom
    val ww = min(availW, availH * 9f / 16f).coerceAtLeast(1f)
    val wh = ww * 16f / 9f
    val left = (w - ww) / 2f
    val win = RectF(left, top, left + ww, top + wh)
    val dockTop = win.bottom + r
    val dockBottom = (h - insetBottom).toFloat()
    val dh = min(dp(DOCK_MAX_DP), dockBottom - dockTop).coerceAtLeast(dp(DOCK_MIN_DP))
    val spare = ((dockBottom - dockTop - dh) / 2f).coerceAtLeast(0f)
    return Geo(win, RectF(r, dockBottom - dh - spare, w - r, dockBottom - spare))
  }

  // ---------------------------------------------------------------------------------------------- housing drawing
  private class Housing(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    private var win = RectF()
    private var rail = 0f
    private var radius = 0f
    private var metal = FramePalette.DEFAULT_METAL
    private var strip: Int? = FramePalette.DEFAULT_STRIP
    private var phase = 0f
    private var wantAnim = true
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = ENERGY_MS; interpolator = LinearInterpolator(); repeatCount = ValueAnimator.INFINITE
      addUpdateListener { phase = it.animatedFraction; invalidateChannels() }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain: BitmapShader = run {
      // Coach: 3px-gap vertical stripes (#ffffff06) every 4px + horizontal (#00000010) every 3px -> 12x6 repeat cell
      val bm = Bitmap.createBitmap(12, 6, Bitmap.Config.ARGB_8888)
      for (x in 0 until 12) for (y in 0 until 6) {
        var c = 0
        if (x % 4 == 3) c = 0x06FFFFFF
        if (y % 3 == 2) c = 0x10000000
        bm.setPixel(x, y, c)
      }
      BitmapShader(bm, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private var metalShader: Shader? = null
    private val channels = Array(4) { Channel() }

    private class Channel { val r = RectF(); var shader: LinearGradient? = null; val m = Matrix() }

    fun setLook(metalIdx: Int, mode: StripMode) {
      metal = FramePalette.METAL[FramePalette.clamp(metalIdx)]
      strip = FramePalette.stripColor(metalIdx, mode)
      rebuild(); updateAnim(); invalidate()
    }

    fun setAnimating(on: Boolean) { wantAnim = on; updateAnim() }

    fun setGeometry(w: RectF, r: Float, rad: Float) { win = RectF(w); rail = r; radius = rad; rebuild(); invalidate() }

    private fun updateAnim() {
      val run = wantAnim && strip != null && isAttachedToWindow && visibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()
      if (run) { if (!anim.isStarted) anim.start() else if (anim.isPaused) anim.resume() }
      else if (anim.isRunning) anim.pause()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateAnim() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(v: View, vis: Int) { super.onVisibilityChanged(v, vis); updateAnim() }

    private fun rebuild() {
      if (width == 0) return
      val sh = FramePalette.shades(metal)
      // CSS linear-gradient(160deg, mh, pm 26%, md 52%, mx 78%, me): angle measured clockwise from "up".
      val a = Math.toRadians(160.0)
      val dx = sin(a).toFloat(); val dy = -cos(a).toFloat()
      val len = abs(width * dx) + abs(height * dy)
      val cx = width / 2f; val cy = height / 2f
      metalShader = LinearGradient(cx - dx * len / 2, cy - dy * len / 2, cx + dx * len / 2, cy + dy * len / 2,
        intArrayOf(sh[0], metal, sh[1], sh[2], sh[3]), floatArrayOf(0f, .26f, .52f, .78f, 1f), Shader.TileMode.CLAMP)
      val box = RectF(win).apply { inset(-rail / 2, -rail / 2) }
      val th = dp(2f); val per = dp(STRIP_PX)
      val seq = FramePalette.stripSeq(strip ?: FramePalette.DEFAULT_STRIP)
      val pos = floatArrayOf(0f, .25f, .25f, .5f, .5f, .75f, .75f, 1f)
      val cols = IntArray(8) { seq[it / 2] }
      channels[0].r.set(box.left, box.top - th, box.right, box.top + th)
      channels[1].r.set(box.right - th, box.top, box.right + th, box.bottom)
      channels[2].r.set(box.left, box.bottom - th, box.right, box.bottom + th)
      channels[3].r.set(box.left - th, box.top, box.left + th, box.bottom)
      for (i in 0..3) channels[i].shader =
        if (i % 2 == 0) LinearGradient(0f, 0f, per, 0f, cols, pos, Shader.TileMode.REPEAT)
        else LinearGradient(0f, 0f, 0f, per, cols, pos, Shader.TileMode.REPEAT)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { rebuild() }

    private fun invalidateChannels() {
      if (strip == null) return
      val r = Rect()
      for (c in channels) { c.r.roundOut(r); r.inset(-4, -4); invalidate(r) }
    }

    override fun onDraw(canvas: Canvas) {
      if (win.isEmpty) return
      val w = width.toFloat(); val h = height.toFloat()
      val outer = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(0f, 0f, w, h, Path.Direction.CW); addRoundRect(win, radius, radius, Path.Direction.CW)
      }
      paint.reset(); paint.isAntiAlias = true
      paint.shader = metalShader; canvas.drawPath(outer, paint)
      paint.shader = grain; canvas.drawPath(outer, paint); paint.shader = null

      // lip: dark seam + back-lit bevel line on the rail's inner edge (portal.css .portal-frame:after)
      paint.style = Paint.Style.STROKE
      paint.color = 0xFF0E0A12.toInt(); paint.strokeWidth = dp(1.2f)
      canvas.drawRoundRect(RectF(win).apply { inset(-dp(.6f), -dp(.6f)) }, radius, radius, paint)
      paint.color = 0x55BBA4B3; paint.strokeWidth = dp(1.5f)
      canvas.drawRoundRect(RectF(win).apply { inset(-dp(1.9f), -dp(1.9f)) }, radius, radius, paint)
      paint.color = 0x99E6D2DA.toInt(); paint.strokeWidth = dp(1f)
      canvas.drawLine(0f, dp(.5f), w, dp(.5f), paint)
      paint.style = Paint.Style.FILL

      // inner shadows falling onto the picture (preview only; never encoded)
      canvas.save()
      canvas.clipPath(Path().apply { addRoundRect(win, radius, radius, Path.Direction.CW) })
      edge(canvas, win.left, win.top, win.right, win.top + dp(10f), true, 0xBB000000.toInt(), true)
      edge(canvas, win.left, win.bottom - dp(6f), win.right, win.bottom, false, 0x77000000, true)
      edge(canvas, win.left, win.top, win.left + dp(8f), win.bottom, true, 0x77000000, false)
      edge(canvas, win.right - dp(6f), win.top, win.right, win.bottom, false, 0x66000000, false)
      strip?.let { aura(canvas, it) }
      // preview-only glass sheen, top-left. Not part of the encoded picture.
      paint.shader = LinearGradient(win.left, win.top, win.left + win.width() * .55f, win.top + win.height() * .30f,
        0x1FFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
      canvas.drawRect(win, paint); paint.shader = null
      canvas.restore()

      if (strip != null) {
        val per = dp(STRIP_PX)
        for ((i, c) in channels.withIndex()) {
          paint.color = 0xFF0D0A12.toInt()
          canvas.drawRoundRect(c.r, dp(2f), dp(2f), paint)
          // top +X, right +Y, bottom -X, left -Y: reads as a clockwise flow
          val dir = if (i < 2) 1f else -1f
          val off = dir * phase * per
          c.m.setTranslate(if (i % 2 == 0) off else 0f, if (i % 2 == 1) off else 0f)
          c.shader!!.setLocalMatrix(c.m)
          paint.shader = c.shader; paint.alpha = (255 * STRIP_ALPHA).toInt()
          canvas.drawRoundRect(c.r, dp(2f), dp(2f), paint)
          paint.shader = null; paint.alpha = 255
        }
      }
      bolts(canvas)
    }

    private fun edge(c: Canvas, l: Float, t: Float, r: Float, b: Float, startDark: Boolean, argb: Int, vertical: Boolean) {
      val clear = argb and 0x00FFFFFF
      val x1 = if (vertical) 0f else r; val y1 = if (vertical) b else 0f
      val x0 = if (vertical) 0f else l; val y0 = if (vertical) t else 0f
      paint.shader = LinearGradient(x0, y0, x1, y1, if (startDark) argb else clear, if (startDark) clear else argb, Shader.TileMode.CLAMP)
      c.drawRect(l, t, r, b, paint); paint.shader = null
    }

    /** Coach standalone aura: 2px edge line + 48px feather, peak 30%, strip colour, overall .95. */
    private fun aura(c: Canvas, col: Int) {
      val ft = dp(48f); val ln = dp(2f)
      fun a(f: Float) = (col and 0x00FFFFFF) or ((255 * .95f * f).toInt() shl 24)
      val cols = intArrayOf(a(.30f), a(.30f * .35f), a(.30f * .08f), a(0f))
      val pos = floatArrayOf(0f, .30f, .65f, 1f)
      fun band(x0: Float, y0: Float, x1: Float, y1: Float, l: Float, t: Float, r: Float, b: Float) {
        paint.shader = LinearGradient(x0, y0, x1, y1, cols, pos, Shader.TileMode.CLAMP); c.drawRect(l, t, r, b, paint)
        paint.shader = LinearGradient(x0, y0, x1, y1, intArrayOf(a(1f), a(0f)), floatArrayOf(0f, ln / ft), Shader.TileMode.CLAMP); c.drawRect(l, t, r, b, paint)
        paint.shader = null
      }
      band(0f, win.top, 0f, win.top + ft, win.left, win.top, win.right, win.top + ft)
      band(0f, win.bottom, 0f, win.bottom - ft, win.left, win.bottom - ft, win.right, win.bottom)
      band(win.left, 0f, win.left + ft, 0f, win.left, win.top, win.left + ft, win.bottom)
      band(win.right, 0f, win.right - ft, 0f, win.right - ft, win.top, win.right, win.bottom)
    }

    private fun bolts(c: Canvas) {
      val s = dp(10f)
      for ((fx, fy) in BOLTS) {
        val cx = win.left + fx * (win.width() + rail) - rail / 2
        val cy = win.top + fy * (win.height() + rail) - rail / 2
        paint.shader = null; paint.color = 0x99000000.toInt(); c.drawCircle(cx, cy + dp(1f), s / 2, paint)
        paint.shader = RadialGradient(cx, cy - s * .1f, s / 2, intArrayOf(0xFF3A2D3E.toInt(), 0xFF150F19.toInt()), floatArrayOf(0f, .7f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, s / 2, paint)
        // hex head inset 1px; polygon from portal.css: (25%,6%) (75%,6%) (100%,50%) (75%,94%) (25%,94%) (0,50%)
        val hs = s - dp(2f); val ox = cx - hs / 2; val oy = cy - hs / 2
        val p = Path().apply {
          moveTo(ox + .25f * hs, oy + .06f * hs); lineTo(ox + .75f * hs, oy + .06f * hs); lineTo(ox + hs, oy + .5f * hs)
          lineTo(ox + .75f * hs, oy + .94f * hs); lineTo(ox + .25f * hs, oy + .94f * hs); lineTo(ox, oy + .5f * hs); close()
        }
        paint.shader = RadialGradient(ox + .34f * hs, oy + .28f * hs, hs * .85f,
          intArrayOf(0xFFF4E8DD.toInt(), 0xFFBCA6B2.toInt(), 0xFF6D5A6B.toInt(), 0xFF3A2D3E.toInt()), floatArrayOf(0f, .32f, .68f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(p, paint); paint.shader = null
      }
    }
  }

  companion object {
    const val RAIL_DP = 15f
    const val WIN_RADIUS_DP = 4f
    const val DOCK_MIN_DP = 76f
    const val DOCK_MAX_DP = 84f
    const val GEAR_DP = 48f
    const val TOPDOWN_DP = 56f
    /** Coach ENERGY: one cycle 360 px, 9000 ms linear loop. */
    const val STRIP_PX = 360f
    const val ENERGY_MS = 9000L
    const val STRIP_ALPHA = .86f
    private val BOLTS = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f, 0f to .33f, 0f to .67f, 1f to .33f, 1f to .67f)
  }
}

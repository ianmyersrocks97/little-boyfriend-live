package com.mominc.lbf

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.random.Random

/** Procedural styles first (their ordinal seeds the speckle), then photo frames ([frameId] = assets/frames/<id>). */
enum class SceneStyle(val label: String, val frameId: String? = null) {
  CARDBOARD("Cardboard box (drawn)"), DOLLHOUSE("Dollhouse cutaway (drawn)"),
  PHOTO_DOLLHOUSE("Pink dollhouse", "dollhouse"), PHOTO_BIRDHOUSE("Birdhouse", "birdhouse"),
  PHOTO_JAR("Mason jar", "mason_jar"), PHOTO_BOX("Cardboard box", "cardboard_box");

  companion object {
    /** Picker order: the four photo frames first. */
    val PICKER = listOf(PHOTO_DOLLHOUSE, PHOTO_BIRDHOUSE, PHOTO_JAR, PHOTO_BOX, CARDBOARD, DOLLHOUSE)
  }
}

/** Shared by the surround renderer and the glass shader: where the live rectangle sits in scene coordinates (top-down, 0..1). */
object SceneGeometry {
  const val CX = 0.5f
  /** More of the added space goes to the foreground (below) and sides: the live rect sits a little above centre. */
  fun centerY(finalScale: Float) = 0.5f - 0.10f * (1f - finalScale)
  /** Live rect in surround-bitmap pixels. Width and height both scale by [finalScale] (linear size, plan 9.1). */
  fun hole(w: Int, h: Int, finalScale: Float) =
    RectF(w * (CX - finalScale / 2), h * (centerY(finalScale) - finalScale / 2), w * (CX + finalScale / 2), h * (centerY(finalScale) + finalScale / 2))
}

class SceneRequest(val revision: Long, val style: SceneStyle, val finalScale: Float)

/**
 * A prepared surround: ARGB (premultiplied) bitmap in scene coordinates, alpha 0 inside the live-rect hole so the camera interior
 * always comes from the current accepted pose and no frozen reference pixel can ghost through. A thin rim/contact shadow overlaps the
 * hole edge to hide the seam. [local] = produced on-device (procedural/cached).
 */
class SceneAsset(val revision: Long, val bitmap: Bitmap, val style: SceneStyle, val finalScale: Float, val local: Boolean, val frame: FrameSet? = null) {
  /** Drop the bitmap unless it belongs to a cached [FrameSet]. */
  fun release() { if (frame == null) bitmap.recycle() }

  /** Photo frames: aperture centre transparent, image corners/edges opaque. */
  private fun validateFrame(f: FrameSet): Boolean {
    val b = f.frame; val w = b.width; val h = b.height; val l = f.layout
    if (!b.hasAlpha()) return false
    fun a(x: Float, y: Float) = Color.alpha(b.getPixel(x.toInt().coerceIn(0, w - 1), y.toInt().coerceIn(0, h - 1)))
    return a(l.cx * w, l.cy * h) == 0 && listOf(2f to 2f, w - 3f to 2f, 2f to h - 3f, w - 3f to h - 3f, w / 2f to 2f, w / 2f to h - 3f, 2f to h / 2f, w - 3f to h / 2f)
      .all { (x, y) -> a(x, y) == 255 }
  }

  /** Centre-hole validity mask: hole interior transparent, border region opaque. Cheap, bounded; not semantic verification. */
  fun validate(): Boolean {
    frame?.let { return validateFrame(it) }
    val w = bitmap.width; val h = bitmap.height
    val hole = SceneGeometry.hole(w, h, finalScale)
    fun a(x: Float, y: Float) = Color.alpha(bitmap.getPixel(x.toInt().coerceIn(0, w - 1), y.toInt().coerceIn(0, h - 1)))
    val inset = max(w, h) * 0.02f
    val insideOk = listOf(hole.centerX() to hole.centerY(), hole.left + inset to hole.top + inset, hole.right - inset to hole.bottom - inset,
      hole.left + inset to hole.bottom - inset, hole.right - inset to hole.top + inset).all { (x, y) -> a(x, y) == 0 }
    val outsideOk = listOf(2f to 2f, w - 3f to 2f, 2f to h - 3f, w - 3f to h - 3f, w / 2f to 2f, w / 2f to h - 3f,
      hole.left - inset to hole.centerY(), hole.right + inset to hole.centerY(), hole.centerX() to hole.top - inset, hole.centerX() to hole.bottom + inset)
      .all { (x, y) -> a(x, y) == 255 }
    return insideOk && outsideOk
  }
}

sealed class SceneResult {
  class Ready(val asset: SceneAsset) : SceneResult()
  class Failed(val reason: String) : SceneResult()
}

fun interface Cancelable { fun cancel() }

/**
 * Plug-in point for surround sources. Gate C ships [ProceduralSceneSource]; Gate D's generation client implements this same
 * interface (one-shot request, cancellation, stale-result rejection by revision) without touching the coordinator or GL.
 * [prepare] must call [done] exactly once on the main thread unless cancelled.
 */
interface SceneSource {
  fun prepare(req: SceneRequest, local: Boolean, done: (SceneResult) -> Unit): Cancelable
}

/** Offline cardboard-box and dollhouse-cutaway surrounds, drawn once per scene on a worker thread. */
class ProceduralSceneSource : SceneSource {
  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "scene-gen").apply { isDaemon = true } }
  private val main = Handler(Looper.getMainLooper())

  override fun prepare(req: SceneRequest, local: Boolean, done: (SceneResult) -> Unit): Cancelable {
    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    io.execute {
      val res = try {
        val bmp = render(req.style, req.finalScale)
        SceneResult.Ready(SceneAsset(req.revision, bmp, req.style, req.finalScale, local = true))
      } catch (e: Throwable) { SceneResult.Failed("Scene render failed: ${e.javaClass.simpleName}") }
      if (cancelled.get()) { (res as? SceneResult.Ready)?.asset?.bitmap?.recycle() } else main.post { if (!cancelled.get()) done(res) else (res as? SceneResult.Ready)?.asset?.bitmap?.recycle() }
    }
    return Cancelable { cancelled.set(true) }
  }

  private class Pal(
    val wallL: Int, val wallR: Int, val floor: Int, val top: Int, val edge: Int, val edgeShade: Int,
    val bgTop: Int, val bgBottom: Int, val cardboard: Boolean,
  )

  companion object {
    const val W = 720
    const val H = 1280
    private val CARD = Pal(0xFFB88B58.toInt(), 0xFF9D7447.toInt(), 0xFFC49A66.toInt(), 0xFF8F6A40.toInt(), 0xFFE2C08C.toInt(), 0xFFB48A56.toInt(),
      0xFF5A4A3C.toInt(), 0xFF2F2620.toInt(), true)
    private val DOLL = Pal(0xFFE8C4D0.toInt(), 0xFFD7B0BF.toInt(), 0xFFA0693A.toInt(), 0xFFF2EBE0.toInt(), 0xFFF6F1E8.toInt(), 0xFFCFC6B6.toInt(),
      0xFF9DB4C6.toInt(), 0xFF5F8A4B.toInt(), false)

    /** The only entry point the tests/GL need: bitmap in scene coordinates with the live-rect hole punched out. */
    fun render(style: SceneStyle, finalScale: Float): Bitmap {
      val pal = if (style == SceneStyle.CARDBOARD) CARD else DOLL
      val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
      val c = Canvas(bmp)
      val p = Paint(Paint.ANTI_ALIAS_FLAG)
      val rnd = Random(style.ordinal * 7919 + 13)
      val hole = SceneGeometry.hole(W, H, finalScale)
      val mx = W * 0.035f; val my = H * 0.022f
      val outer = RectF(mx, my, W - mx, H - my)

      // supporting surface / backdrop, contact shadow of the box on it
      p.shader = LinearGradient(0f, 0f, 0f, H.toFloat(), pal.bgTop, pal.bgBottom, Shader.TileMode.CLAMP); c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p); p.shader = null
      speckle(c, p, rnd, RectF(0f, 0f, W.toFloat(), H.toFloat()), 900, 0x14FFFFFF, 0x18000000)
      p.color = 0x99000000.toInt(); p.maskFilter = BlurMaskFilter(W * 0.02f, BlurMaskFilter.Blur.NORMAL)
      c.drawRect(RectF(outer).apply { offset(0f, H * 0.006f); inset(-W * 0.004f, -W * 0.004f) }, p); p.maskFilter = null

      // box interior: four one-point-perspective panels between the outer rim and the hole (the back wall)
      fun poly(vararg pts: Float): Path = Path().apply { moveTo(pts[0], pts[1]); for (i in 2 until pts.size step 2) lineTo(pts[i], pts[i + 1]); close() }
      val left = poly(outer.left, outer.top, hole.left, hole.top, hole.left, hole.bottom, outer.left, outer.bottom)
      val right = poly(outer.right, outer.top, hole.right, hole.top, hole.right, hole.bottom, outer.right, outer.bottom)
      val floor = poly(outer.left, outer.bottom, hole.left, hole.bottom, hole.right, hole.bottom, outer.right, outer.bottom)
      val top = poly(outer.left, outer.top, hole.left, hole.top, hole.right, hole.top, outer.right, outer.top)
      val back = RectF(hole)
      p.color = pal.wallL; c.drawPath(left, p); p.color = pal.wallR; c.drawPath(right, p)
      p.color = pal.floor; c.drawPath(floor, p); p.color = pal.top; c.drawPath(top, p)
      p.color = mixc(pal.wallL, pal.wallR); c.drawRect(back, p)

      // surface detail per panel (clipped)
      fun clipped(path: Path, body: () -> Unit) { c.save(); c.clipPath(path); body(); c.restore() }
      p.style = Paint.Style.STROKE
      if (pal.cardboard) {
        // corrugation on the walls (lines converging on the hole), tape on the floor, fold lines on the top flaps
        p.strokeWidth = 2f; p.color = 0x22000000
        clipped(left) { for (i in 0..40) { val t = i / 40f; c.drawLine(outer.left, lerp(outer.top, outer.bottom, t), hole.left, lerp(hole.top, hole.bottom, t), p) } }
        clipped(right) { for (i in 0..40) { val t = i / 40f; c.drawLine(outer.right, lerp(outer.top, outer.bottom, t), hole.right, lerp(hole.top, hole.bottom, t), p) } }
        clipped(top) { p.color = 0x30000000; p.strokeWidth = 3f
          c.drawLine((outer.left + outer.right) / 2, outer.top, (hole.left + hole.right) / 2, hole.top, p) }
        clipped(floor) {
          p.style = Paint.Style.FILL; p.color = 0x99D9C58E.toInt()
          c.drawPath(poly(lerp(outer.left, outer.right, .44f), outer.bottom, lerp(hole.left, hole.right, .44f), hole.bottom,
            lerp(hole.left, hole.right, .56f), hole.bottom, lerp(outer.left, outer.right, .56f), outer.bottom), p)
          p.style = Paint.Style.STROKE
        }
      } else {
        // wallpaper stripes, wood planks, ceiling beams
        p.strokeWidth = W * 0.012f; p.color = 0x30B04A6E
        clipped(left) { var x = outer.left; var s = W * 0.05f; while (x < hole.left) { c.drawLine(x, outer.top, x, outer.bottom, p); x += s; s *= .86f } }
        clipped(right) { var x = outer.right; var s = W * 0.05f; while (x > hole.right) { c.drawLine(x, outer.top, x, outer.bottom, p); x -= s; s *= .86f } }
        p.strokeWidth = 3f; p.color = 0x66302010
        clipped(floor) { for (i in 0..16) { val t = i / 16f; c.drawLine(lerp(outer.left, outer.right, t), outer.bottom, lerp(hole.left, hole.right, t), hole.bottom, p) } }
        p.strokeWidth = W * 0.01f; p.color = 0x55806040
        clipped(top) { for (i in 1..3) { val t = i / 4f; c.drawLine(lerp(outer.left, outer.right, t), outer.top, lerp(hole.left, hole.right, t), hole.top, p) } }
      }
      p.style = Paint.Style.FILL
      for (path in listOf(left, right, floor, top)) clipped(path) { speckle(c, p, rnd, RectF(0f, 0f, W.toFloat(), H.toFloat()), 700, 0x18FFFFFF, 0x22000000) }

      // depth: panels darken toward the back wall
      shade(c, p, left, outer.left, hole.left, true); shade(c, p, right, outer.right, hole.right, true)
      shade(c, p, top, outer.top, hole.top, false); shade(c, p, floor, outer.bottom, hole.bottom, false)

      // stamped text on the cardboard floor / a rug on the dollhouse floor
      c.save(); c.clipPath(floor)
      if (pal.cardboard) {
        p.color = 0x55702A18; p.textSize = W * 0.055f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        c.drawText("THIS SIDE UP", W / 2f, (hole.bottom + outer.bottom) / 2 + p.textSize * .3f, p)
        p.isFakeBoldText = false
      } else {
        p.color = 0x66B04A6E
        c.drawRoundRect(RectF(W * .22f, hole.bottom + H * .025f, W * .78f, outer.bottom - H * .035f), 18f, 18f, p)
      }
      c.restore()

      // cut-edge thickness around the outer rim: visible material thickness (corrugated for cardboard)
      val th = W * (if (pal.cardboard) 0.022f else 0.030f)
      val ring = Path().apply { fillType = Path.FillType.EVEN_ODD; addRect(outer, Path.Direction.CW); addRect(RectF(outer).apply { inset(th, th) }, Path.Direction.CW) }
      p.color = pal.edge; c.drawPath(ring, p)
      p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = pal.edgeShade
      clipped(ring) {
        if (pal.cardboard) { var x = outer.left; while (x < outer.right) { c.drawLine(x, outer.top, x + th, outer.top + th, p); c.drawLine(x, outer.bottom - th, x + th, outer.bottom, p); x += th * .8f }
          var y = outer.top; while (y < outer.bottom) { c.drawLine(outer.left, y, outer.left + th, y + th, p); c.drawLine(outer.right - th, y, outer.right, y + th, p); y += th * .8f } }
        else { p.strokeWidth = 3f; c.drawRect(RectF(outer).apply { inset(th / 2, th / 2) }, p) }
      }
      p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = 0x66000000; c.drawRect(outer, p); p.style = Paint.Style.FILL

      // punch the live-rect hole (transparent: the camera interior is drawn live), then lay the rim/contact shadow over its edge
      p.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR); c.drawRect(hole, p); p.xfermode = null
      val rim = W * 0.012f
      p.style = Paint.Style.STROKE; p.strokeWidth = rim * 2; p.maskFilter = BlurMaskFilter(rim * .7f, BlurMaskFilter.Blur.NORMAL)
      p.color = 0x88000000.toInt(); c.save(); c.clipRect(RectF(hole).apply { inset(-rim * 2, -rim * 2) }); c.drawRect(hole, p); c.restore()
      p.maskFilter = null; p.style = Paint.Style.FILL
      // keep the hole interior (beyond the rim) fully transparent even after the blurred stroke
      p.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR); c.drawRect(RectF(hole).apply { inset(rim * 2.2f, rim * 2.2f) }, p); p.xfermode = null
      return bmp
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun mixc(a: Int, b: Int) = Color.rgb((Color.red(a) + Color.red(b)) / 2, (Color.green(a) + Color.green(b)) / 2, (Color.blue(a) + Color.blue(b)) / 2)

    private fun speckle(c: Canvas, p: Paint, rnd: Random, r: RectF, n: Int, light: Int, dark: Int) {
      repeat(n) {
        p.color = if (rnd.nextBoolean()) light else dark
        val x = r.left + rnd.nextFloat() * r.width(); val y = r.top + rnd.nextFloat() * r.height()
        val s = 1f + rnd.nextFloat() * 2.5f
        c.drawRect(x, y, x + s, y + s, p)
      }
    }

    /** Darken a panel toward the hole (from [from] at the outer rim to [to] at the back wall). */
    private fun shade(c: Canvas, p: Paint, path: Path, from: Float, to: Float, horizontal: Boolean) {
      c.save(); c.clipPath(path)
      p.shader = if (horizontal) LinearGradient(from, 0f, to, 0f, 0x00000000, 0x66000000, Shader.TileMode.CLAMP)
      else LinearGradient(0f, from, 0f, to, 0x00000000, 0x55000000, Shader.TileMode.CLAMP)
      c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p); p.shader = null
      c.restore()
    }
  }
}

package com.mominc.lbf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** layout.json of a frame (all normalised to frame.webp, y down). */
class FrameLayout(
  val id: String, val w: Int, val h: Int,
  val cx: Float, val cy: Float, val rx: Float, val ry: Float,
  val u0: Float, val u1: Float,
)

/** Decoded frame assets. Owned by [PhotoFrameSource]'s cache: never recycled by GL, so a rescan can reuse it. */
/** [sdf] = optional 1/4-res aperture signed-distance + normal (prep_frames.py); null disables the depth layers for this frame. */
class FrameSet(val id: String, val frame: Bitmap, val blur: Bitmap, val mask: Bitmap, val layout: FrameLayout, val sdf: Bitmap? = null)

/**
 * Photo-frame surround: app/src/main/assets/frames/<id>/{frame.webp, blur.webp, mask.png, layout.json}.
 * Decodes on a worker thread (never the GL thread) and keeps the last [CACHE] decoded sets, so rescanning the same frame is instant.
 */
class PhotoFrameSource(private val ctx: Context) : SceneSource {
  private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "frame-decode").apply { isDaemon = true } }
  private val main = Handler(Looper.getMainLooper())
  private val cache = object : LinkedHashMap<String, FrameSet>(4, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FrameSet>?) = size > CACHE
  }

  override fun prepare(req: SceneRequest, local: Boolean, done: (SceneResult) -> Unit): Cancelable {
    val cancelled = AtomicBoolean(false)
    val id = req.style.frameId
    io.execute {
      val res = try {
        if (id == null) SceneResult.Failed("Not a photo frame style")
        else {
          val set = synchronized(cache) { cache[id] } ?: load(id).also { synchronized(cache) { cache[id] = it } }
          SceneResult.Ready(SceneAsset(req.revision, set.frame, req.style, req.finalScale, local = true, frame = set))
        }
      } catch (e: Throwable) { SceneResult.Failed("Frame load failed: ${e.javaClass.simpleName} ${e.message ?: ""}".trim()) }
      main.post { if (!cancelled.get()) done(res) }
    }
    return Cancelable { cancelled.set(true) }
  }

  private fun load(id: String): FrameSet {
    val dir = "frames/$id"
    fun bmp(name: String, premul: Boolean): Bitmap = ctx.assets.open("$dir/$name").use {
      BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = premul })
    } ?: error("decode $name")
    val j = JSONObject(ctx.assets.open("$dir/layout.json").bufferedReader().use { it.readText() })
    val ap = j.getJSONObject("aperture"); val nu = j.getJSONObject("neutral")
    val layout = FrameLayout(id, j.getInt("w"), j.getInt("h"), ap.getDouble("cx").toFloat(), ap.getDouble("cy").toFloat(),
      ap.getDouble("rx").toFloat(), ap.getDouble("ry").toFloat(), nu.getDouble("u0").toFloat(), nu.getDouble("u1").toFloat())
    val frame = bmp("frame.webp", true); val blur = bmp("blur.webp", true); val mask = bmp("mask.png", false)
    check(blur.width == frame.width && blur.height == frame.height && mask.width == frame.width && mask.height == frame.height) { "size mismatch" }
    val sdf = runCatching { bmp("sdf.png", false) }.getOrNull()
    return FrameSet(id, frame, blur, mask, layout, sdf)
  }

  companion object { private const val CACHE = 2 }
}

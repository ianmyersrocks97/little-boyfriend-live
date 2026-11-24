package com.mominc.lbf

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Memory Universe (docs/MEMORY_UNIVERSE.md): the Coach XP flight scene over the album, in a plain WebView.
 * Origin https://lbf.universe/ is served from [WebViewClient.shouldInterceptRequest]; everything else is a 404.
 * Only opaque slot numbers cross into JS (catalog + thumbs by slot); no URI, filename or path is exposed or logged.
 */
class MemoryUniverseOverlay(
  private val act: Activity,
  private val repo: AlbumRepository,
  /** Tap on a panel: host shows the viewer for this item. */
  private val onOpenItem: (AlbumRepository.Item) -> Unit,
) : FrameLayout(act) {
  private val main = Handler(Looper.getMainLooper())
  private val prefs = act.getSharedPreferences("lbf_universe", Context.MODE_PRIVATE)
  private val slots = UniverseSlots(prefs.getString("slots", null))
  @Volatile private var bySlot: Map<Int, AlbumRepository.Item> = emptyMap()
  private val thumbPool = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, LinkedBlockingQueue())
  private val pending = ConcurrentHashMap.newKeySet<Future<*>>()
  private val thumbs = LruCache<String, ByteArray>(160)
  private var web: WebView? = null
  private var pageUp = false

  /** Host hook (register/unregister a back callback). */
  var onVisibility: ((Boolean) -> Unit)? = null
  val isOpen get() = visibility == View.VISIBLE

  init { setBackgroundColor(Color.BLACK); isClickable = true; visibility = View.GONE; SafeInsets.pad(this) }

  private inner class Bridge {
    @JavascriptInterface fun open(slot: Int) { main.post { bySlot[slot]?.let(onOpenItem) } }
    @JavascriptInterface fun back() { main.post { hide() } }
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun ensureWeb(): WebView = web ?: WebView(act).also { w ->
    w.setBackgroundColor(Color.BLACK)
    w.settings.apply {
      javaScriptEnabled = true
      allowFileAccess = false; allowContentAccess = false
      domStorageEnabled = false; databaseEnabled = false
      cacheMode = WebSettings.LOAD_NO_CACHE
      setSupportMultipleWindows(false); setGeolocationEnabled(false)
      mediaPlaybackRequiresUserGesture = true
    }
    w.isVerticalScrollBarEnabled = false; w.isHorizontalScrollBarEnabled = false
    w.overScrollMode = View.OVER_SCROLL_NEVER
    w.addJavascriptInterface(Bridge(), "LBF")
    w.webViewClient = object : WebViewClient() {
      override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse = serve(r)
      override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = true
      override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { main.post { teardownWeb(); hide() }; return true }
    }
    addView(w, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    web = w
  }

  private fun teardownWeb() { web?.let { removeView(it); it.destroy() }; web = null; pageUp = false }

  fun show() {
    val w = ensureWeb()
    visibility = View.VISIBLE; bringToFront(); w.onResume(); w.resumeTimers()
    if (pageUp) w.evaluateJavascript("window.universeShow&&window.universeShow()", null)
    else { pageUp = true; w.loadUrl("$ORIGIN/index.html") }
    onVisibility?.invoke(true)
  }

  /** Destroys nothing: pause the page, cancel thumbnail work. */
  fun hide() {
    cancelThumbs(); thumbs.evictAll()
    web?.onPause()
    visibility = View.GONE
    onVisibility?.invoke(false)
  }

  /** Viewer is up over the universe (or an Activity pause): stop rAF and work, keep pose. */
  fun pauseWeb() { cancelThumbs(); web?.onPause() }
  fun resumeWeb(reload: Boolean) { if (!isOpen) return; web?.onResume(); if (reload) web?.evaluateJavascript("window.universeReload&&window.universeReload()", null) }

  /** Host back handling: true = consumed. */
  fun onBack(): Boolean = if (isOpen) { hide(); true } else false

  private fun cancelThumbs() { thumbPool.queue.clear(); pending.forEach { it.cancel(true) }; pending.clear() }

  // ------------------------------------------------------------------ the one origin

  private fun serve(r: WebResourceRequest): WebResourceResponse {
    val u = r.url
    if (r.method != "GET" || u.scheme != "https" || u.host != HOST || u.port != -1) return notFound()
    val path = u.path ?: "/"
    return try {
      when {
        path == "/catalog.json" -> bytes("application/json", catalog().toByteArray())
        path.startsWith("/thumb/") -> thumb(path.removePrefix("/thumb/").toIntOrNull(), u.getQueryParameter("s")?.toIntOrNull() ?: 256)
        else -> asset(path)
      }
    } catch (e: Exception) { notFound() } // never log: messages can carry uris
  }

  @Synchronized private fun catalog(): String {
    val items = repo.list()
    if (slots.assign(items.map { it.id to it.addedS })) prefs.edit().putString("slots", slots.serialize()).apply()
    val m = HashMap<Int, AlbumRepository.Item>()
    val entries = items.mapNotNull { it ->
      val s = slots.slotOf(it.id) ?: return@mapNotNull null
      m[s] = it
      UniverseCatalog.Entry(s, it.video, it.w, it.h, it.durMs, it.addedS)
    }
    bySlot = m
    return UniverseCatalog.json(repo.albumName, slots.maxSlot, entries)
  }

  private fun thumb(slot: Int?, sizeRaw: Int): WebResourceResponse {
    val item = slot?.let { bySlot[it] } ?: return notFound()
    val s = sizeRaw.coerceIn(64, 1024)
    val key = "$slot/$s"
    thumbs.get(key)?.let { return bytes("image/jpeg", it) }
    val f = thumbPool.submit<ByteArray?> {
      val b = act.contentResolver.loadThumbnail(item.uri, Size(s, s), null)
      ByteArrayOutputStream().use { o -> b.compress(Bitmap.CompressFormat.JPEG, 82, o); b.recycle(); o.toByteArray() }
    }
    pending.add(f)
    val out = try { f.get(15, TimeUnit.SECONDS) } catch (e: Exception) { f.cancel(true); null } finally { pending.remove(f) }
    if (out == null) return notFound()
    thumbs.put(key, out)
    return bytes("image/jpeg", out)
  }

  private fun asset(path: String): WebResourceResponse {
    val rel = if (path == "/") "index.html" else path.removePrefix("/")
    if (!SAFE.matches(rel) || rel.contains("..")) return notFound()
    val mime = when (rel.substringAfterLast('.', "")) {
      "html" -> "text/html"; "mjs", "js" -> "text/javascript"; "css" -> "text/css"; "png" -> "image/png"; else -> return notFound()
    }
    return WebResourceResponse(mime, "utf-8", 200, "OK", HEADERS, act.assets.open("universe/$rel"))
  }

  private fun bytes(mime: String, b: ByteArray) = WebResourceResponse(mime, "utf-8", 200, "OK", HEADERS, ByteArrayInputStream(b))
  private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)))

  companion object {
    const val HOST = "lbf.universe"
    const val ORIGIN = "https://lbf.universe"
    private val SAFE = Regex("[A-Za-z0-9_./-]+")
    private val HEADERS = mapOf("Cache-Control" to "no-store")
  }
}

package com.mominc.lbf

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Settings > Scene model picker. PROCEDURAL = the original [ProceduralSceneSource]. */
enum class SceneModel(val label: String) { SMALL("Small"), LARGE("Large"), PROCEDURAL("Procedural") }

/** Masked inpainting backend. [run] gets planar RGB uint8 + mask (255 = keep) and returns planar RGB uint8 of the same size. */
interface InpaintEngine {
  fun run(image: ByteArray, mask: ByteArray, w: Int, h: Int): ByteArray
  /** Abort a running [run] (it then throws). Safe from any thread. */
  fun cancel()
}

/** MI-GAN ONNX pipeline (`image` uint8 NCHW, `mask` uint8 N1HW -> `result` uint8 NCHW). Session is created lazily and kept. */
class OrtMiganEngine(private val model: File) : InpaintEngine {
  private val env = OrtEnvironment.getEnvironment()
  private var session: OrtSession? = null
  @Volatile private var opts: OrtSession.RunOptions? = null

  override fun run(image: ByteArray, mask: ByteArray, w: Int, h: Int): ByteArray {
    val s = session ?: env.createSession(model.absolutePath, OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }).also { session = it }
    fun direct(b: ByteArray) = ByteBuffer.allocateDirect(b.size).apply { put(b); rewind() }
    val ro = OrtSession.RunOptions().also { opts = it }
    var out = ByteArray(0)
    OnnxTensor.createTensor(env, direct(image), longArrayOf(1, 3, h.toLong(), w.toLong()), OnnxJavaType.UINT8).use { ti ->
      OnnxTensor.createTensor(env, direct(mask), longArrayOf(1, 1, h.toLong(), w.toLong()), OnnxJavaType.UINT8).use { tm ->
        s.run(mapOf("image" to ti, "mask" to tm), ro).use { res ->
          val bb = (res[0] as OnnxTensor).byteBuffer
          out = ByteArray(bb.remaining()).also { bb.get(it) }
        }
      }
    }
    return out
  }

  override fun cancel() { opts?.setTerminate(true) }
}

/** SD 1.5 inpainting int8 is download-only in 0.5.0: the pipeline (tokenizer, UNet loop, VAE) is not written yet, so this always fails over to procedural. */
class Sd15InpaintEngine : InpaintEngine {
  override fun run(image: ByteArray, mask: ByteArray, w: Int, h: Int): ByteArray =
    throw UnsupportedOperationException("SD 1.5 inpaint pipeline not implemented (see docs/PLAN_V3_LOCAL_GEN_AR.md)")
  override fun cancel() {}
}

/**
 * PLAN_V3 phase 2 / PLAN_V2 Gate D: surround from a local inpainting model.
 * Reference = sharp pre-glass camera frame (via [captureReference], ARGB) pasted into the live aperture of a small canvas,
 * mask 255 = aperture, model outpaints the rest, gentle blur, then the aperture is punched transparent at full plate resolution so
 * no model pixel can ever reach the live area. Runs on a worker thread; [timeoutMs] (keep below the coordinator's prepTimeoutMs)
 * or any error falls back to [fallback] (procedural). One result via [done] on the main thread unless cancelled.
 */
class LocalGenSceneSource(
  private val engine: () -> InpaintEngine?,
  private val captureReference: ((IntArray?, Int, Int) -> Unit) -> Unit,
  private val fallback: SceneSource,
  private val genW: Int, private val genH: Int,
  private val timeoutMs: Long = 30_000,
) : SceneSource {
  private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "scene-localgen").apply { isDaemon = true } }
  private val main = Handler(Looper.getMainLooper())

  override fun prepare(req: SceneRequest, local: Boolean, done: (SceneResult) -> Unit): Cancelable {
    if (local) return fallback.prepare(req, true, done)       // coordinator already gave up on the primary
    val cancelled = AtomicBoolean(false); val settled = AtomicBoolean(false)
    val sub = AtomicReference<Cancelable?>(null)
    val engRef = AtomicReference<InpaintEngine?>(null)
    fun deliver(r: SceneResult) { if (settled.compareAndSet(false, true) && !cancelled.get()) main.post { if (!cancelled.get()) done(r) } }
    fun failOver(why: String) {
      if (!settled.compareAndSet(false, true) || cancelled.get()) return
      android.util.Log.w("LBFLocalGen", "falling back to procedural: $why")
      main.post { if (!cancelled.get()) sub.set(fallback.prepare(req, true, done)) }
    }
    val timeout = Runnable { engRef.get()?.cancel(); failOver("timeout ${timeoutMs}ms") }
    val cancelable = Cancelable { cancelled.set(true); main.removeCallbacks(timeout); engRef.get()?.cancel(); sub.get()?.cancel() }
    main.postDelayed(timeout, timeoutMs)
    exec.execute {                                            // engine() may hash a 27 MB file: never on main
      val e = try { engine() } catch (t: Throwable) { null }
      if (e == null) { main.removeCallbacks(timeout); failOver("model not installed"); return@execute }
      engRef.set(e)
      captureReference { ref, rw, rh ->
        if (ref == null) { main.removeCallbacks(timeout); failOver("no reference frame"); return@captureReference }
        exec.execute {
          try {
            val bmp = generate(e, ref, rw, rh, req.finalScale) { cancelled.get() || settled.get() }
            main.removeCallbacks(timeout)
            if (bmp == null) failOver("cancelled/stale") else deliver(SceneResult.Ready(SceneAsset(req.revision, bmp, req.style, req.finalScale, local = true)))
          } catch (t: Throwable) { main.removeCallbacks(timeout); failOver(t.toString()) }
        }
      }
    }
    return cancelable
  }

  /** @return a plate (W*H, aperture transparent) or null if [abort] became true. */
  private fun generate(e: InpaintEngine, ref: IntArray, rw: Int, rh: Int, scale: Float, abort: () -> Boolean): Bitmap? {
    val pw = ProceduralSceneSource.W; val ph = ProceduralSceneSource.H
    val hole = LocalGenMath.holePx(genW, genH, scale)
    val canvas = LocalGenMath.buildCanvas(genW, genH, hole, LocalGenMath.resize(ref, rw, rh, hole.w, hole.h))
    val mask = LocalGenMath.buildMask(genW, genH, hole)
    val raw = e.run(LocalGenMath.toNchw(canvas, genW, genH), mask, genW, genH)
    if (abort()) return null
    require(raw.size == 3 * genW * genH) { "unexpected model output size ${raw.size}" }
    val out = LocalGenMath.fromNchw(raw, genW, genH)
    LocalGenMath.restoreKnown(out, canvas, mask)
    val big = LocalGenMath.resize(LocalGenMath.blur(out, genW, genH, BLUR_RADIUS), genW, genH, pw, ph)
    LocalGenMath.punchHole(big, pw, LocalGenMath.holePx(pw, ph, scale))
    if (abort()) return null
    return Bitmap.createBitmap(big, pw, ph, Bitmap.Config.ARGB_8888)
  }

  companion object {
    /** Blur radius in generation pixels (two box passes each way): gentle, the glass already defocuses. */
    const val BLUR_RADIUS = 3
  }
}

/**
 * Owns model files in the app's files dir and the on-demand download (single flight, off the main thread). UI reads [status].
 * Wi-Fi-only specs refuse on a metered/cellular network.
 */
class ModelManager(private val ctx: Context) {
  private val dir = File(ctx.filesDir, "models")
  private val dl = ModelDownloader(dir)
  private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "model-dl").apply { isDaemon = true } }
  @Volatile private var active: ModelSpec? = null
  @Volatile private var progress = 0L
  @Volatile private var lastError: String? = null
  private val verified = HashSet<String>()

  val downloading get() = active != null
  fun installed(s: ModelSpec) = dl.isInstalled(s)
  /** Installed model file, hash-checked once per process. */
  fun readyFile(s: ModelSpec): File? =
    if (dl.isInstalled(s) && (s.id in verified || dl.verify(s).also { if (it) verified += s.id })) dl.file(s) else null

  fun status(s: ModelSpec): String = when {
    active?.id == s.id -> "Downloading ${progress / 1_000_000} / ${s.bytes / 1_000_000} MB"
    installed(s) -> "Installed"
    dl.partialBytes(s) > 0 -> "Paused at ${dl.partialBytes(s) / 1_000_000} MB" + (lastError?.let { " ($it)" } ?: "")
    else -> "Not downloaded" + (lastError?.let { " ($it)" } ?: "")
  }

  fun unmetered(): Boolean {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  /** Start or resume. [onEnd] runs on the main thread. */
  fun download(s: ModelSpec, onEnd: () -> Unit) {
    if (active != null) return
    if (s.wifiOnly && !unmetered()) { lastError = "needs Wi-Fi"; onEnd(); return }
    active = s; lastError = null; progress = dl.partialBytes(s)
    exec.execute {
      val r = dl.download(s) { d, _ -> progress = d }
      lastError = when (r) { is DownloadResult.Failed -> r.reason; DownloadResult.Cancelled -> "cancelled"; else -> null }
      active = null
      Handler(Looper.getMainLooper()).post(onEnd)
    }
  }

  fun cancel() = dl.cancel()
}

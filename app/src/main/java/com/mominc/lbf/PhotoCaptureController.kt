package com.mominc.lbf

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.pedro.library.view.TakePhotoCallback
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Final-composite still (plan v2 §4.1). UI-agnostic: any button calls [capture].
 *
 * Path: RootEncoder `takePhoto` re-draws the encoder-size composite (stage 1 + stage 2 filters) on the GL thread and
 * reads it back; that callback runs on the GL thread, so the recipe/frame id read there are the SAME tick as the
 * pixels (fenced). JPEG encode + MediaStore publish happen on a worker. Dimensions are the real readback size
 * (encoder profile, NOT sensor resolution).
 *
 * @param grab starts a RootEncoder photo grab, e.g. `{ stream.getGlInterface().takePhoto(it) }`
 * @param readiness null = ready, else the user-facing reason capture is refused (Gate C's reveal state machine plugs in here)
 */
class PhotoCaptureController(
  private val grab: (TakePhotoCallback) -> Unit,
  private val stage1: MiniatureFilter,
  private val finish: FinishFilter,
  private val repo: AlbumRepository,
  private val readiness: () -> String? = { null },
) {
  data class Result(val ok: Boolean, val message: String, val width: Int = 0, val height: Int = 0, val frameId: Long = 0)

  private val main = Handler(Looper.getMainLooper())
  private val io = Executors.newSingleThreadExecutor()
  private var seq = 0
  @Volatile private var inFlight = 0 // seq of the live request, 0 = none

  @Volatile private var closed = false

  /** Drop callbacks for retired GL owners. Work already being written can finish safely. */
  @Synchronized fun close() {
    closed = true
    inFlight = 0
    main.removeCallbacksAndMessages(null)
    io.shutdown()
  }

  /** Always answers on the main thread unless the camera owner was retired. */
  fun capture(done: (Result) -> Unit) {
    if (closed) return
    readiness()?.let { return done(Result(false, it)) }
    if (inFlight != 0) return done(Result(false, "Photo already in progress"))
    val id = ++seq; inFlight = id
    // If the GL loop isn't producing frames (preview stopped), the grab never fires: don't hang the button.
    main.postDelayed({
      val timedOut = synchronized(this) {
        if (!closed && inFlight == id) { inFlight = 0; true } else false
      }
      if (timedOut) done(Result(false, "No frame available (camera not running)"))
    }, 3000)
    try {
      grab(TakePhotoCallback { bmp -> onGrab(id, bmp, done) })
    } catch (e: Exception) {
      inFlight = 0; done(Result(false, "Photo failed: ${e.javaClass.simpleName}"))
    }
  }

  /** GL thread. */
  @Synchronized private fun onGrab(id: Int, bmp: Bitmap?, done: (Result) -> Unit) {
    if (closed || inFlight != id) { bmp?.recycle(); return } // timed out already
    val frame = stage1.frameId; val seed = finish.seed
    val recipe = finish.params
    // A captured frame is now owned by IO. Do not time out and answer twice.
    inFlight = -id
    if (bmp == null) {
      main.post { if (!closed && inFlight == -id) { inFlight = 0; done(Result(false, "Photo failed: empty frame")) } }
      return
    }
    io.execute {
      val r = try {
        val bos = ByteArrayOutputStream(512 * 1024)
        check(bmp.compress(Bitmap.CompressFormat.JPEG, 95, bos)) { "JPEG encode failed" }
        val name = "LBF_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        repo.publishPhoto(bos.toByteArray(), name, "LBF frame=$frame seed=${"%.3f".format(seed)} cadence=${recipe[Look.idx("cadence")]}")
        Result(true, "Photo saved ${bmp.width}×${bmp.height} → ${AlbumNames.photoDir(repo.albumName)}", bmp.width, bmp.height, frame)
      } catch (e: Exception) {
        Result(false, "Photo not saved (${e.javaClass.simpleName}: ${e.message})")
      } finally { bmp.recycle() }
      main.post { if (!closed && inFlight == -id) { inFlight = 0; done(r) } }
    }
  }
}

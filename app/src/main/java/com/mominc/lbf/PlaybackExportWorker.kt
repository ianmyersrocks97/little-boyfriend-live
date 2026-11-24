package com.mominc.lbf

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToLong

/** Saved-speed timeline (plan v2 §5.2). t_out = (t_in - origin) / S, same origin and S for BOTH tracks. */
object SpeedMap {
  fun outUs(tInUs: Long, originUs: Long, speed: Float): Long = ((tInUs - originUs) / speed.toDouble()).roundToLong()
  fun expectedMs(inMs: Long, speed: Float): Long = (inMs / speed.toDouble()).roundToLong()
  /** Plan acceptance: finished duration within 0.2 s of input/speed. */
  fun withinTolerance(actualMs: Long, inMs: Long, speed: Float, tolMs: Long = 200) = abs(actualMs - expectedMs(inMs, speed)) <= tolMs
  fun label(speed: Float) = if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${"%.2f".format(speed).trimEnd('0')}x"
}

/**
 * After a recording stops: optionally retime the master with ONE Media3 Transformer job, then publish to the album.
 * UI-agnostic: [enqueue] from any button/stop handler, results on the main thread.
 *
 * Retime = video SpeedChangeEffect(S) + FrameDropEffect(30 fps) + audio SonicAudioProcessor speed=S, pitch=1
 * (pitch preserved, so the Miniature Voice pitch baked into the master is NOT multiplied again; the pinned
 * Media3 1.8.0 has no EditedMediaItem.setSpeed, so this is the only retiming applied).
 * The master stays on disk until the final file is published; on export failure the MASTER is published instead.
 * A `<master>.job` sidecar lets [recover] redo interrupted work after process death.
 */
class PlaybackExportWorker(context: Context, private val repo: AlbumRepository) {
  private val ctx = context.applicationContext
  private val main = Handler(Looper.getMainLooper())
  private val io = Executors.newSingleThreadExecutor()
  private val queue = ArrayDeque<Job>()
  private var active: Job? = null

  data class Outcome(val ok: Boolean, val message: String)
  private class Job(val master: File, val speed: Float, val bitrate: Int, val done: (Outcome) -> Unit)

  val busy: Boolean get() = active != null || queue.isNotEmpty()

  /** Main thread. Takes ownership of [master] (an app-private mp4). */
  fun enqueue(master: File, speed: Float, bitrate: Int, done: (Outcome) -> Unit) {
    if (speed != 1f) runCatching { sidecar(master).writeText("$speed $bitrate") }
    queue.addLast(Job(master, speed, bitrate, done)); pump()
  }

  /** Main thread, at launch while not recording: re-run masters left behind by a crash/low storage/failed publish. */
  fun recover(recDir: File, skip: File? = null) {
    recDir.listFiles { f -> f.extension == "mp4" && f != skip }?.forEach { f ->
      if (queue.any { it.master == f } || active?.master == f) return@forEach
      val (s, b) = runCatching { sidecar(f).readText().trim().split(" ").let { it[0].toFloat() to it[1].toInt() } }.getOrDefault(1f to 2_500_000)
      queue.addLast(Job(f, s, b) { r -> if (!r.ok) android.util.Log.w("LBFExport", "recover: ${r.message}") })
    }
    pump()
  }

  private fun sidecar(m: File) = File(m.path + ".job")

  private fun pump() {
    if (active != null) return
    val j = queue.removeFirstOrNull() ?: return
    active = j
    if (j.speed == 1f) io.execute { finish(j, j.master, "Saved") } else startTransform(j)
  }

  private fun startTransform(j: Job) {
    val out = File(ctx.cacheDir, "export_${j.master.name}")
    out.delete()
    try {
      val sonic = SonicAudioProcessor().apply { setSpeed(j.speed); setPitch(1f) }
      val edited = EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(j.master)))
        .setEffects(Effects(listOf(sonic), listOf(SpeedChangeEffect(j.speed), FrameDropEffect.createDefaultFrameDropEffect(30f))))
        .build()
      val enc = DefaultEncoderFactory.Builder(ctx)
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(j.bitrate).build()).build()
      val t = Transformer.Builder(ctx).setVideoMimeType(MimeTypes.VIDEO_H264).setEncoderFactory(enc)
        .addListener(object : Transformer.Listener {
          override fun onCompleted(composition: Composition, r: ExportResult) {
            io.execute {
              val tag = SpeedMap.label(j.speed)
              val base = j.master.nameWithoutExtension
              finish(j, out, "Saved $tag (${r.durationMs / 1000.0} s)", "${base}_$tag.mp4")
            }
          }
          override fun onError(composition: Composition, r: ExportResult, e: ExportException) {
            out.delete()
            // Keep the master: publish it as-is so nothing is lost, tell the user.
            io.execute { finish(j, j.master, "Speed export failed (${e.errorCodeName}); saved original instead", fallback = true) }
          }
        }).build()
      t.start(edited, out.absolutePath) // Transformer needs a Looper thread: we're on main
    } catch (e: Exception) {
      out.delete()
      io.execute { finish(j, j.master, "Speed export failed (${e.javaClass.simpleName}); saved original instead", fallback = true) }
    }
  }

  /** io thread: publish [file], then delete working files only after a successful publish. */
  private fun finish(j: Job, file: File, okMsg: String, displayName: String = file.name, fallback: Boolean = false) {
    val r = try {
      repo.publishVideo(file, displayName)
      if (file != j.master) file.delete()
      j.master.delete(); sidecar(j.master).delete()
      Outcome(!fallback, okMsg)
    } catch (e: Exception) {
      if (file != j.master) file.delete()
      // master + sidecar stay in app storage; recover() retries at next launch
      Outcome(false, "Couldn't save to gallery (${e.javaClass.simpleName}); kept in app storage and will retry")
    }
    main.post { active = null; j.done(r); pump() }
  }
}

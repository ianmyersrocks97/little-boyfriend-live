package com.mominc.lbf

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A downloadable model. [url] null = not published/pinned yet (download refuses). */
data class ModelSpec(val id: String, val label: String, val url: String?, val sha256: String, val bytes: Long, val wifiOnly: Boolean) {
  val fileName get() = "$id.onnx"
}

object Models {
  /** MI-GAN 512 Places2 ONNX pipeline (MIT). Pinned to an HF commit; see docs/THIRD_PARTY_NOTICES.md. */
  val SMALL = ModelSpec(
    "migan-pipeline-v2", "Small (MI-GAN, 27 MB)",
    "https://huggingface.co/andraniksargsyan/migan/resolve/406830d0fa60666da0071c342ad2fbc8f30c5c64/migan_pipeline_v2.onnx",
    "6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b", 28_079_181L, wifiOnly = false,
  )
  /** SD 1.5 inpainting int8: no vetted public file yet (see docs/PLAN_V3_LOCAL_GEN_AR.md "Spike findings"), so url/sha stay empty until one is pinned. */
  val LARGE = ModelSpec("sd15-inpaint-int8", "Large (SD 1.5 inpaint, ~1 GB)", null, "", 1_000_000_000L, wifiOnly = true)
}

class HttpResponse(val code: Int, val body: InputStream?, val close: () -> Unit = {})

/** Transport seam so the resume/verify logic is testable without a network. */
fun interface Transport { fun open(url: String, from: Long): HttpResponse }

class HttpTransport : Transport {
  override fun open(url: String, from: Long): HttpResponse {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 15_000; c.readTimeout = 20_000
    if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
    val code = c.responseCode
    return HttpResponse(code, if (code in 200..299) c.inputStream else null) { c.disconnect() }
  }
}

sealed class DownloadResult {
  object Done : DownloadResult()
  object Cancelled : DownloadResult()
  class Failed(val reason: String, val retryable: Boolean) : DownloadResult()
}

/**
 * Resumable, SHA-256-verified download into [dir]. Bytes land in `<file>.part`; a retry sends `Range: bytes=N-` and appends on 206,
 * restarts on 200. The final file only appears (atomic rename) after the checksum matches; a bad checksum deletes the part.
 * Blocking: call from a worker thread. [cancel] stops it cleanly and keeps the part for a later resume.
 */
class ModelDownloader(private val dir: File, private val transport: Transport = HttpTransport()) {
  @Volatile private var cancelled = false
  fun cancel() { cancelled = true }

  fun file(spec: ModelSpec) = File(dir, spec.fileName)
  private fun part(spec: ModelSpec) = File(dir, spec.fileName + ".part")
  fun partialBytes(spec: ModelSpec) = part(spec).let { if (it.exists()) it.length() else 0L }
  /** Present and the right size. Hash was verified when it was installed; [verify] re-checks it. */
  fun isInstalled(spec: ModelSpec) = file(spec).let { it.isFile && it.length() == spec.bytes }
  fun verify(spec: ModelSpec) = isInstalled(spec) && sha256(file(spec)).equals(spec.sha256, ignoreCase = true)

  fun download(spec: ModelSpec, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }): DownloadResult {
    val url = spec.url ?: return DownloadResult.Failed("${spec.label}: no pinned download URL yet", false)
    if (spec.sha256.isEmpty()) return DownloadResult.Failed("${spec.label}: no pinned checksum", false)
    cancelled = false
    dir.mkdirs()
    if (verify(spec)) return DownloadResult.Done
    val part = part(spec)
    var from = if (part.exists()) part.length() else 0L
    if (from > spec.bytes) { part.delete(); from = 0 }
    if (from < spec.bytes) {
      val r = try { transport.open(url, from) } catch (e: Exception) { return DownloadResult.Failed("network: ${e.message}", true) }
      try {
        when {
          r.code == 206 -> {}                                   // resuming
          r.code == 200 -> { from = 0; part.delete() }          // server ignored Range: restart
          else -> return DownloadResult.Failed("HTTP ${r.code}", r.code >= 500 || r.code == 429)
        }
        val body = r.body ?: return DownloadResult.Failed("empty body", true)
        val buf = ByteArray(64 * 1024); var done = from
        try {
          java.io.FileOutputStream(part, true).use { out ->
            while (true) {
              if (cancelled) return DownloadResult.Cancelled
              val n = body.read(buf); if (n < 0) break
              out.write(buf, 0, n); done += n; onProgress(done, spec.bytes)
              if (done > spec.bytes) { out.close(); part.delete(); return DownloadResult.Failed("larger than expected", false) }
            }
          }
        } catch (e: Exception) { return DownloadResult.Failed("interrupted at $done: ${e.message}", true) }
      } finally { r.close() }
    }
    if (part.length() != spec.bytes) return DownloadResult.Failed("incomplete (${part.length()}/${spec.bytes})", true)
    if (!sha256(part).equals(spec.sha256, ignoreCase = true)) { part.delete(); return DownloadResult.Failed("checksum mismatch, partial file discarded", true) }
    val dst = file(spec); dst.delete()
    if (!part.renameTo(dst)) return DownloadResult.Failed("could not move into place", false)
    onProgress(spec.bytes, spec.bytes)
    return DownloadResult.Done
  }

  companion object {
    fun sha256(f: File): String {
      val md = MessageDigest.getInstance("SHA-256")
      f.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
      return md.digest().joinToString("") { "%02x".format(it) }
    }
    fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
  }
}

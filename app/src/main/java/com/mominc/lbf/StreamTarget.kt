package com.mominc.lbf

import java.net.URI

/** Server URL + key, composed only in memory. Never log [full]; log [redacted]. */
class StreamTarget private constructor(val full: String, val host: String) {
  val redacted get() = "rtmp(s)://$host/…"
  override fun toString() = redacted

  companion object {
    /** Throws IllegalArgumentException with a user-safe message (no key echoed). */
    fun parse(server: String, key: String): StreamTarget {
      val s = server.trim()
      val k = key.trim()
      val uri = runCatching { URI(s) }.getOrNull() ?: throw IllegalArgumentException("Server URL is not valid")
      val scheme = uri.scheme?.lowercase()
      require(scheme == "rtmps" || scheme == "rtmp") { "Server must start with rtmps:// (or rtmp:// if your endpoint requires it)" }
      val host = uri.host ?: throw IllegalArgumentException("Server URL has no host")
      require(k.isNotEmpty()) { "Stream key is empty" }
      require(k.none { it.isWhitespace() }) { "Stream key contains spaces" }
      return StreamTarget(s.trimEnd('/') + "/" + k, host)
    }

    /** Bounded reconnect plan: 1, 2, 4, 8, 15 s (+ up to 20% jitter), then give up. */
    val BACKOFF_S = intArrayOf(1, 2, 4, 8, 15)
    fun backoffMs(attempt: Int, jitter: Double): Long? =
      BACKOFF_S.getOrNull(attempt)?.let { (it * 1000 * (1 + 0.2 * jitter.coerceIn(0.0, 1.0))).toLong() }
  }
}

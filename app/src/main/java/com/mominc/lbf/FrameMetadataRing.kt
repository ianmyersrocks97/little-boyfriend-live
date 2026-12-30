package com.mominc.lbf

/**
 * A colour buffer may be held for two seconds. Its depth age is measured at capture,
 * while silence is measured from the newest source frame on the monotonic clock.
 * This join is only opted into by a diagnostic launch until a device proves the
 * SurfaceTexture timestamp path. EGL calls must never hold this monitor.
 */
internal class FrameMetadataRing(capacity: Int = 8) {
  init { require(capacity in 1..32) }
  private val slots = arrayOfNulls<FrameMeta>(capacity)
  private var next = 0
  private var epoch = 0
  private var offered = 0L
  private var taken = 0L
  private var through = 0L
  private var lastArrival = Long.MIN_VALUE

  @Synchronized fun reset(newEpoch: Int) {
    slots.fill(null)
    next = 0
    epoch = newEpoch
    offered = 0
    taken = 0
    through = 0
    lastArrival = Long.MIN_VALUE
  }

  private fun invalidate() {
    through = offered
    slots.fill(null)
    lastArrival = Long.MIN_VALUE
  }

  /** Call after eglPresentationTimeANDROID succeeds and before eglSwapBuffers. */
  @Synchronized fun prepare(frame: FrameMeta, nowNs: Long, stamped: Boolean): Boolean {
    if (frame.sessionEpoch != epoch) return false
    val ts = frame.timestampNs
    if (!stamped || ts <= offered || !frame.tracking || !frame.depthLive ||
        DepthStaleness.isStale(frame.depthAgeMs)) {
      offered = maxOf(offered, ts)
      invalidate()
      return false
    }
    if (lastArrival != Long.MIN_VALUE && nowNs - lastArrival !in 0 until SILENCE) invalidate()
    offered = ts
    lastArrival = nowNs
    slots[next] = frame
    next = (next + 1) % slots.size
    return true
  }

  @Synchronized fun failed(frame: FrameMeta) {
    if (frame.sessionEpoch == epoch && offered == frame.timestampNs) invalidate()
  }

  /** No nearest-neighbour substitution. A repeated or reordered buffer is ambiguous. */
  @Synchronized fun consume(ts: Long) = consume(ts, System.nanoTime())

  @Synchronized fun consume(ts: Long, nowNs: Long): FrameMeta? {
    if (lastArrival == Long.MIN_VALUE || nowNs - lastArrival !in 0 until SILENCE) {
      invalidate()
      return null
    }
    if (ts <= taken || ts <= through) {
      // The producer can be ahead of this late callback. Do not poison newer slots.
      through = maxOf(through, taken)
      return null
    }
    for (i in slots.indices) {
      val m = slots[i] ?: continue
      if (m.timestampNs == ts) {
        slots[i] = null
        taken = ts
        return m
      }
    }
    through = maxOf(through, taken)
    return null
  }

  @Synchronized fun current(held: FrameMeta?) = current(held, System.nanoTime())

  /** Retained poses outlive the eight handoff slots, but never an invalidation. */
  @Synchronized fun current(held: FrameMeta?, nowNs: Long): FrameMeta? =
    held?.takeIf { it.sessionEpoch == epoch && it.timestampNs > through &&
        it.timestampNs <= taken && lastArrival != Long.MIN_VALUE && nowNs - lastArrival in 0 until SILENCE }

  companion object { private const val SILENCE = 500_000_000L }
}

/** One metadata reference per cadence texture. Reusing a texture also replaces its identity. */
internal class PoseMetadata(size: Int) {
  private val ids = LongArray(size) { -1L }
  private val meta = arrayOfNulls<FrameMeta>(size)
  fun store(id: Long, frame: FrameMeta?) {
    val i = (id % ids.size).toInt()
    ids[i] = id
    meta[i] = frame
  }
  operator fun get(id: Long): FrameMeta? {
    if (id < 0) return null
    val i = (id % ids.size).toInt()
    return if (ids[i] == id) meta[i] else null
  }
}

/** Null means no acquisition. Zero means this call uploaded the current image but no stamp was supplied. */
internal class DepthEvidence {
  var imageNs = 0L
    private set
  private var latest = 0L
  fun reset() { imageNs = 0L; latest = 0L }
  fun age(frameNs: Long, uploadedNs: Long?, tracking: Boolean): Float {
    if (!tracking || frameNs <= latest || frameNs <= 0 || (uploadedNs != null && uploadedNs < 0L)) {
      imageNs = 0L
      latest = maxOf(latest, frameNs)
      return Float.NaN
    }
    latest = frameNs
    if (uploadedNs != null) {
      imageNs = uploadedNs
      if (uploadedNs == 0L) return 0f
    }
    return if (imageNs > 0L) DepthStaleness.ageMs(frameNs, imageNs) else Float.NaN
  }
}

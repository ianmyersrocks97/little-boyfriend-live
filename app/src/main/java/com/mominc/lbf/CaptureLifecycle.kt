package com.mominc.lbf

import android.os.PowerManager

/**
 * Main-thread camera ownership across Activity recreation. A successor can request
 * the camera immediately but waits for explicit GL and source release by its predecessor.
 */
internal class CameraOwners {
  private var current: Any? = null
  private val pending = linkedMapOf<Any, () -> Unit>()

  fun request(owner: Any, open: () -> Unit) {
    if (current === owner) return
    if (current == null) {
      current = owner
      open()
    } else pending[owner] = open
  }

  fun cancel(owner: Any) { pending.remove(owner) }

  fun released(owner: Any) {
    if (owner !== current) return
    current = null
    val next = pending.entries.firstOrNull() ?: return
    val token = next.key
    val start = next.value
    pending.remove(token)
    request(token, start)
  }
}

/** Only the main thread changes state. Cross-thread events carry the epoch they were created in. */
internal class CaptureLifecycle(
  private val owners: CameraOwners,
  private val open: (Long) -> Unit,
  private val stop: (onReleased: () -> Unit) -> Unit
) {
  private enum class State { IDLE, WAITING, OPEN, CLOSING }
  private var state = State.IDLE
  private var wantsCamera = false
  private var serial = 0L
  var epoch = 0L
    private set
  val active get() = state == State.OPEN
  fun accepts(id: Long) = active && id == epoch

  fun update(foreground: Boolean, permitted: Boolean, surface: Boolean, output: Boolean = false) {
    // Losing just the preview must never interrupt an intentional foreground recording.
    wantsCamera = foreground && permitted && (surface || (active && output))
    if (!wantsCamera) close() else acquire()
  }

  fun restart() {
    if (active) close()
  }

  private fun acquire() {
    if (!wantsCamera || state != State.IDLE) return
    state = State.WAITING
    owners.request(this) {
      state = State.OPEN
      epoch = ++serial
      open(epoch)
    }
  }

  private fun close() {
    when (state) {
      State.WAITING -> { owners.cancel(this); state = State.IDLE }
      State.OPEN -> {
        state = State.CLOSING
        val owner = epoch
        stop {
          if (state == State.CLOSING && owner == epoch) {
            state = State.IDLE
            owners.released(this)
            acquire()
          }
        }
      }
      State.CLOSING, State.IDLE -> Unit
    }
  }
}

/** Keep the same camera degradation thresholds for both the owner and presenter. */
internal class CaptureHeat(status: Int) {
  val warm = status >= PowerManager.THERMAL_STATUS_MODERATE
  val severe = status >= PowerManager.THERMAL_STATUS_SEVERE
  val critical = status >= PowerManager.THERMAL_STATUS_CRITICAL
}

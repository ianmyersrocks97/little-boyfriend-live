package com.mominc.lbf

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Pure background frame-difference on tiny luma grids. Centre region is downweighted so a moving person does not read as camera motion. */
object FrameDiff {
  /** Weight of the (elliptical) centre region where the subject usually stands. */
  const val CENTRE_WEIGHT = 0.08f

  fun weight(x: Int, y: Int, w: Int, h: Int): Float {
    val nx = (x + .5f) / w - .5f; val ny = (y + .5f) / h - .5f
    val e = (nx / .30f) * (nx / .30f) + (ny / .33f) * (ny / .33f)
    return if (e < 1f) CENTRE_WEIGHT else 1f
  }

  /**
   * Weighted mean absolute luma change in 0..1 after removing each frame's own weighted mean (so auto-exposure / lighting
   * level shifts do not count as motion). Same-size grids only; otherwise 0.
   */
  fun score(a: ByteArray, b: ByteArray, w: Int, h: Int): Float {
    if (a.size != w * h || b.size != w * h) return 0f
    var sw = 0f; var ma = 0f; var mb = 0f
    for (y in 0 until h) for (x in 0 until w) { val k = weight(x, y, w, h); val i = y * w + x; sw += k; ma += k * (a[i].toInt() and 255); mb += k * (b[i].toInt() and 255) }
    ma /= sw; mb /= sw
    var s = 0f
    for (y in 0 until h) for (x in 0 until w) {
      val i = y * w + x
      s += weight(x, y, w, h) * abs(((a[i].toInt() and 255) - ma) - ((b[i].toInt() and 255) - mb))
    }
    return s / sw / 255f
  }
}

/**
 * Camera-motion estimate for the readiness gate: gyroscope rate + accelerometer jerk + low-res background frame difference.
 * Output [motion] is normalised so 1.0 == "moved"; [alignment] is background drift since [captureReference], 1.0 == budget.
 * Threshold constants are starting values for device tuning (plan 9.4), not measured results.
 */
class StabilityAnalyzer(ctx: Context) : SensorEventListener {
  private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
  @Volatile private var gyro = 0f
  @Volatile private var accel = 0f
  @Volatile private var bg = 0f
  @Volatile private var drift = 0f
  private var accLow = 9.81f
  private var prev: ByteArray? = null
  @Volatile private var ref: ByteArray? = null
  @Volatile private var wantRef = false

  val motion: Float get() = max(gyro / GYRO_THR, max(accel / ACCEL_THR, bg / BG_THR))
  val alignment: Float get() = if (ref == null) 0f else drift / DRIFT_BUDGET

  fun start() {
    sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
  }

  fun stop() { sm.unregisterListener(this); gyro = 0f; accel = 0f; bg = 0f; prev = null }

  /** The next sampled frame becomes the alignment reference (called when a scene build starts). */
  fun captureReference() { wantRef = true; ref = null; drift = 0f }

  fun clearReference() { wantRef = false; ref = null; drift = 0f }

  /** GL thread, ~8 Hz, tiny luma grid. */
  fun onSample(luma: ByteArray, w: Int, h: Int) {
    prev?.let { bg = FrameDiff.score(it, luma, w, h) }
    prev = luma
    if (wantRef) { ref = luma; wantRef = false }
    ref?.let { drift = FrameDiff.score(it, luma, w, h) }
  }

  override fun onSensorChanged(e: SensorEvent) {
    when (e.sensor.type) {
      Sensor.TYPE_GYROSCOPE -> { val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]); gyro += EMA * (m - gyro) }
      Sensor.TYPE_ACCELEROMETER -> {
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        accLow += 0.05f * (m - accLow)           // slow gravity/handheld baseline; the residual is jerk
        accel += EMA * (abs(m - accLow) - accel)
      }
    }
  }

  override fun onAccuracyChanged(s: Sensor?, a: Int) {}

  companion object {
    const val GYRO_THR = 0.20f       // rad/s
    const val ACCEL_THR = 0.80f      // m/s^2 high-passed
    const val BG_THR = 0.035f        // weighted mean luma change between ~8 Hz samples
    const val DRIFT_BUDGET = 0.07f   // background change vs the scene's source frame
    private const val EMA = 0.25f
  }
}

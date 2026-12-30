package com.mominc.lbf

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Top-left unit UVs. Both filter shaders convert GL's bottom-up texture origin once. */
internal data class FrameMapping(
  val width: Int,
  val height: Int,
  val centerX: Float = .5f,
  val centerY: Float = .5f,
  val zoom: Float = 1f,
  val radial: Float = 0f,
  val aperture: Aperture? = null,
) {
  companion object {
    fun surround(w: Int, h: Int, scale: Float, anchorY: Float, radial: Float) =
      FrameMapping(w,h,.5f,.5f+(.5f-anchorY)/scale,scale,radial)
  }

  fun interface Aperture { fun contains(u: Float, v: Float): Boolean }
  val aspect = width.toFloat() / height
  private val limit = .25f * (1f + aspect * aspect)
  private val base = 1f - radial * limit
  private val valid = width > 0 && height > 0 && zoom > 0f && zoom.isFinite() &&
      radial >= 0f && base >= .5f && centerX.isFinite() && centerY.isFinite()

  private fun visible(u: Float, v: Float) = u in 0f..1f && v in 0f..1f && aperture?.contains(u, v) != false

  /** COMPOSE_FRAG maps a tap into the held image, including any pose-dependent camera shift. */
  fun toLive(u: Float, v: Float, out: FloatArray): Boolean {
    if (!valid || !visible(u,v)) return false
    val x = u - .5f
    val y = v - .5f
    val factor = (base + radial * (x * x * aspect * aspect + y * y)) / zoom
    out[0] = centerX + x * factor
    out[1] = centerY + y * factor
    // The inverse of a point on the source edge can round a few ulps past it.
    if (out[0] !in -.000001f..1.000001f || out[1] !in -.000001f..1.000001f) return false
    out[0] = out[0].coerceIn(0f,1f)
    out[1] = out[1].coerceIn(0f,1f)
    return true
  }

  /** Invert only the radial term. The checked positive derivative permits bounded Newton steps. */
  fun toOutput(x: Float, y: Float, out: FloatArray): Boolean {
    if (!valid || x !in 0f..1f || y !in 0f..1f) return false
    val dx = (x - centerX) * zoom
    val dy = (y - centerY) * zoom
    val r2 = dx * dx * aspect * aspect + dy * dy
    if (r2 > limit + 1e-6f) return false
    val k = radial * r2
    var t = 1f
    if (radial > 0f) repeat(5) {
      val kt = k * t * t
      t -= (t * (base + kt) - 1f) / (base + 3f * kt)
    }
    if (abs(t * (base + k * t * t) - 1f) > .00001f) return false
    out[0] = .5f + dx * t
    out[1] = .5f + dy * t
    return visible(out[0], out[1])
  }

  /** Find the band centre whose signed distance from a dragged point is zero. */
  fun focusAt(u: Float, v: Float, angle: Float, out: FloatArray): Float? {
    if (!toLive(u,v,out)) return null
    val dy = cos(angle)
    if (abs(dy) < .001f) return null // moving focusY cannot steer a vertical band
    return (out[1] - (out[0] - .5f) * aspect * sin(angle) / dy).coerceIn(0f,1f)
  }

  /** RootEncoder's Adjust viewport. Preview and encoder already share the upright filter FBO. */
  data class Basis(
    val generation: Long, val lens: String, val sensorOrientation: Int?, val displayRotation: Int?,
    val bufferWidth: Int, val bufferHeight: Int, val encoderRotation: Int, val mirror: Boolean,
    val textureTransform: List<Float>, val window: Window,
  )

  data class Window(val left: Float, val top: Float, val width: Float, val height: Float) {
    fun toOutput(x: Float, y: Float, out: FloatArray): Boolean {
      if (width <= 0 || height <= 0) return false
      out[0] = (x - left) / width
      out[1] = (y - top) / height
      return out[0] in 0f..1f && out[1] in 0f..1f
    }
  }

  fun window(viewWidth: Int, viewHeight: Int, fill: Boolean = false): Window {
    val x = viewWidth.toFloat() / width
    val y = viewHeight.toFloat() / height
    val scale = if (fill) max(x,y) else min(x,y)
    val w = width * scale
    val h = height * scale
    return Window((viewWidth-w)/2, (viewHeight-h)/2,w,h)
  }

  /** The upright sensor chart is a fixture coordinate space. Never rotate an already oriented GL frame. */
  data class Sensor(val w: Int, val h: Int, val rotation: Int, val mirror: Boolean) {
    init { require(w > 0 && h > 0 && rotation in listOf(0,90,180,270)) }
    fun intoFrame(dx: Float, dy: Float, mapping: FrameMapping, out: FloatArray): Boolean {
      if (dx !in 0f..1f || dy !in 0f..1f) return false
      val mx = when (rotation) { 0 -> dx; 90 -> 1-dy; 180 -> 1-dx; else -> dy }
      val my = when (rotation) { 0 -> dy; 90 -> dx; 180 -> 1-dy; else -> 1-dx }
      val a = if (rotation % 180 == 0) w.toFloat()/h else h.toFloat()/w
      val cx = if (mirror) 1-mx else mx
      out[0] = .5f + (cx-.5f)*max(1f,a/mapping.aspect)
      out[1] = .5f + (my-.5f)*max(1f,mapping.aspect/a)
      return out[0] in 0f..1f && out[1] in 0f..1f
    }
  }
}

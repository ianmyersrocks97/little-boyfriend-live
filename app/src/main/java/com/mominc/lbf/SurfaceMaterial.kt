package com.mominc.lbf

/**
 * Phase 4 surface inputs for material shaders (docs/MATERIALS_CONTRACT.md section 5). Pure maths, unit-tested; MaterialRenderer binds it.
 * [depthTex] = the held texture whose ALPHA carries the DepthCodec code. Intrinsics are in pixels of that texture (GL bottom-left origin).
 */
class SurfaceInput(
  val depthTex: Int, val w: Int, val h: Int,
  val fx: Float, val fy: Float, val cx: Float, val cy: Float,
  /** World up expressed in the camera frame (unit). */
  val up: FloatArray,
  /** Focus depth in metres (pattern scale anchor), already clamped by [SurfaceMath.focusDepth]. */
  val focusM: Float,
)

object SurfaceMath {
  /** Camera-space gravity-up: R^T * upWorld, R = upper 3x3 of the column-major camera-to-world. Falls back to +y on a degenerate input. */
  fun upInCamera(c2w: FloatArray, upWorld: FloatArray): FloatArray {
    if (c2w.size < 16 || upWorld.size < 3) return floatArrayOf(0f, 1f, 0f)
    val o = FloatArray(3) { i -> c2w[i * 4] * upWorld[0] + c2w[i * 4 + 1] * upWorld[1] + c2w[i * 4 + 2] * upWorld[2] }
    val n = Math.sqrt((o[0] * o[0] + o[1] * o[1] + o[2] * o[2]).toDouble()).toFloat()
    return if (n < 1e-3f || n.isNaN()) floatArrayOf(0f, 1f, 0f) else floatArrayOf(o[0] / n, o[1] / n, o[2] / n)
  }

  /** Pattern scale anchor: tracked focus depth, clamped so a far focus never blows near cells up; unknown = 1.5 m. */
  fun focusDepth(focusM: Float) = if (focusM.isNaN() || focusM <= 0f) 1.5f else focusM.coerceIn(0.6f, 3.5f)

  /** Intrinsics rescaled from the meta's output size to the held texture size (identical in practice; guards a mid-flight resize). */
  fun fromMeta(m: FrameMeta, depthTex: Int, w: Int, h: Int, focusM: Float): SurfaceInput? {
    if (m.outW <= 0 || m.outH <= 0 || !(m.fx > 1f) || !(m.fy > 1f) || m.fx.isNaN() || m.fy.isNaN()) return null
    val sx = w.toFloat() / m.outW; val sy = h.toFloat() / m.outH
    return SurfaceInput(depthTex, w, h, m.fx * sx, m.fy * sy, m.cx * sx, m.cy * sy, upInCamera(m.cameraToWorld, m.upWorld), focusDepth(focusM))
  }
}

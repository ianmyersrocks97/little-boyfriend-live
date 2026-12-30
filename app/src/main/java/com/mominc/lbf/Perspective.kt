package com.mominc.lbf

import kotlin.math.roundToInt

/**
 * Miniature Perspective Engine shared contract (docs/MINIATURE_PERSPECTIVE_PLAN.md, decisions in docs/PERSPECTIVE_DECISIONS.md).
 * Both lanes (camera/depth G0-G1, mesh/lift G2-G3) build against this file; change it only with a note in the decisions doc.
 *
 * Depth transport: the ARCore video source writes 8-bit inverse depth into the ALPHA channel of every RGB frame it
 * hands RootEncoder. RootEncoder's camera shader passes alpha through, so depth arrives in [MiniatureFilter]'s input
 * already aligned (same rotate/crop) and latched with its RGB frame (ring buffer, stop-motion hold) for free.
 * Legacy Camera2 frames have alpha = 1.0 (code 255) = "no depth" everywhere, so the old path needs no flag check.
 * Anything downstream of MiniatureFilter must see alpha = 1 (GlassFilter/FinishFilter already write 1.0).
 */
object PerspectiveFlags {
  /** Top-level kill switch (pref "miniaturePerspective"). OFF = original Camera2Source path, no ARCore, no depth work. */
  @Volatile var enabled = false
  // Developer phase flags (plan section 3). Only read when [enabled].
  @Volatile var depthFocus = true
  @Volatile var depthMesh = false
  @Volatile var virtualLift = false
  @Volatile var surfaceMaterials = false
  @Volatile var surfaceCache = false
  @Volatile var debugView = DebugView.OFF
  /** LB 0.16.0 top-down button: the controller the stage reports to and obeys. Null = no button path (stage behaves as before). */
  @Volatile var topDown: TopDownController? = null
  /** Opt-in Diag log (tag LBF-TD): states and numbers only, never camera frames. */
  @Volatile var debugLog = false
  /** Bumped when a new top-down centre is committed; the depth-focus tracker restarts from the new centre's depth. */
  @Volatile var focusEpoch = 0
  /** The mesh stage runs when the Diag depth-mesh toggle is on OR the top-down controller exists (the engine itself is gated by [enabled]). */
  val meshOn: Boolean get() = depthMesh || topDown != null
}

enum class DebugView { OFF, DEPTH, VALIDITY, NORMALS, COVERAGE }

/** Quality ladder (plan section 9). Q0 = original camera + filters, no depth processing. */
enum class Quality { Q0, Q1, Q2, Q3 }

/**
 * 8-bit inverse-depth code. 1..254 = valid, 0 and 255 = invalid/unknown (255 = legacy camera alpha 1.0).
 * Inverse depth spends the codes where the eye sees parallax: step ~1.5 cm at 1 m, ~6 cm at 2 m, ~24 cm at 4 m.
 * ponytail: 8 bits in alpha; move depth to a side R16 texture if mesh terracing shows on device.
 * GLSL twin: [GLSL] (keep in sync; unit test checks the constants).
 */
object DepthCodec {
  const val NEAR_M = 0.25f
  const val FAR_M = 8.0f
  private const val INV_NEAR = 1f / NEAR_M
  private const val INV_FAR = 1f / FAR_M

  /** Meters -> code 1..254, or 0 for invalid (<= 0, NaN, outside range). */
  fun encode(zMeters: Float): Int {
    if (zMeters.isNaN() || zMeters < NEAR_M || zMeters > FAR_M) return 0
    val t = (1f / zMeters - INV_FAR) / (INV_NEAR - INV_FAR) // 0 far .. 1 near
    return 1 + (t * 253f).roundToInt().coerceIn(0, 253)
  }

  /** Code -> meters, NaN when invalid. */
  fun decode(code: Int): Float {
    if (code !in 1..254) return Float.NaN
    val inv = INV_FAR + (code - 1) / 253f * (INV_NEAR - INV_FAR)
    return 1f / inv
  }

  /** Paste into any shader that reads depth from alpha. a = texture alpha 0..1. Returns meters, or -1.0 when invalid. */
  const val GLSL = """
float lbfDepth(float a) {
  float c = floor(a * 255.0 + 0.5);
  if (c < 0.5 || c > 254.5) return -1.0;
  float inv = 0.125 + (c - 1.0) / 253.0 * (4.0 - 0.125);
  return 1.0 / inv;
}
"""
}

/**
 * Per-frame camera metadata published by the ARCore source (latest-only mailbox; the GL thread reads the newest).
 * Intrinsics are already expressed in MiniatureFilter's OUTPUT texture space (pixels of the portrait width x height
 * texture it receives, origin bottom-left like GL texture coords), so the mesh lane never needs RootEncoder's
 * rotate/crop. Pose is ARCore world (y up, meters). Camera frame here = OpenGL camera (x right, y up, -z forward).
 */
data class FrameMeta(
  val timestampNs: Long,
  val sessionEpoch: Int,
  val outW: Int, val outH: Int,
  val fx: Float, val fy: Float, val cx: Float, val cy: Float,
  /** Column-major 4x4 camera-to-world (OpenGL camera convention). */
  val cameraToWorld: FloatArray,
  /** World up unit vector (gravity opposite), world frame. */
  val upWorld: FloatArray,
  val tracking: Boolean,
  /** Valid alpha on this capture, independent of any later display hold. */
  val depthLive: Boolean,
  /** Age of the depth observation behind this frame's alpha, ms (ARCore depth timestamp vs frame timestamp). */
  val depthAgeMs: Float,
  /**
   * ARCore depth Image timestamp (ns) behind this frame's alpha; 0 = none/unknown. Phase 5 only: the surface cache inserts
   * keyframes / counts agreement only when this CHANGES (repeated or reprojected depth is not fresh evidence).
   */
  val depthTimestampNs: Long = 0L,
)

/** Latest remains the default until fresh depth through the encoder has been measured on a device. */
object FrameMetaBox {
  @Volatile var latest: FrameMeta? = null
  /** Bump on camera reconfiguration / tracking reset; consumers drop cached geometry when it changes. */
  @Volatile var epoch = 0
  @Volatile internal var verifyFrames = false
  internal val frames = FrameMetadataRing()
  fun reset() { epoch++; frames.reset(epoch); latest = null }
}

/**
 * Hook between the held pose and the material stage inside [MiniatureFilter]:
 * held RGB+depth texture -> (virtual-camera reprojection) -> material -> depth-aware tilt-shift.
 * Called on the GL thread only when a fresh pose is rendered. Return [srcTex] unchanged to pass through.
 * The returned texture keeps the depth-in-alpha convention (corrected depth, 0 where the virtual view has no coverage).
 */
interface SceneStage {
  fun init(width: Int, height: Int)
  fun process(srcTex: Int, width: Int, height: Int, meta: FrameMeta?): Int
  /** Fraction 0..1 of valid pixels inside the visible aperture after the last [process] (1 when passed through). */
  val coverage: Float
  fun release()
  /** The GL context was replaced: forget GL names WITHOUT deleting them (the new context may have reissued them). */
  fun contextLost() {}
}

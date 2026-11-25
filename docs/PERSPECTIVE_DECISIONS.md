# Miniature Perspective Engine: decisions

Spec: docs/MINIATURE_PERSPECTIVE_PLAN.md (Ian, 25 Nov 2026, immutable). Contract: app/src/main/java/com/mominc/lbf/Perspective.kt.
Base: w/ascii-mosaic @ 04b503f (= live 0.13.0). Branch w/perspective.

## Phase 0 findings (from source, no device)
- Camera: RootEncoder 2.8.1 `GenericStream` + `Camera2Source` (Camera2Source is final; `VideoSource` is the public extension point:
  `create/start(SurfaceTexture)/stop/release/isRunning/getOrientationConfig`). `GenericStream.changeVideoSource` swaps sources.
- Renderer: RootEncoder GL thread, GLES2/GLSL ES 1.00 filters: MiniatureFilter (held pose: ring, material, tilt-shift)
  -> GlassFilter (scene/frame composite, reveal, every tick) -> FinishFilter (grade, grain, last). Preview, photo
  (`takePhoto`) and encoder all read the same filter output, so parity comes for free if new work lives in these filters.
- RootEncoder `camera_fragment.glsl` = `texture2D(sCamera, v)`: alpha passes through into MiniatureFilter's input.
  GlassFilter and FinishFilter write alpha 1.0.
- Front camera, zoom, AE lock, AF toggle, lantern exist only on Camera2Source.

## D1 Camera ownership: ARCore-owned session behind the kill switch (plan's preferred option)
`ArCoreSource : VideoSource` runs its own ARCore Session on a private EGL thread, draws the ARCore camera texture into
RootEncoder's SurfaceTexture. Kill switch OFF (default) = Camera2Source exactly as before; ARCore classes never touched.
Front camera / unsupported / ARCore missing / any session error -> swap back to Camera2Source (`changeVideoSource`).
SharedCamera rejected for now: active ARCore restricts setRepeatingRequest and RootEncoder owns the Camera2 session.
Device gate: UNVERIFIED until Ian's Pixel 10 run.

## D2 Depth travels in the frame's alpha channel (8-bit inverse depth, DepthCodec)
Replaces the plan's FrameSynchronizer + DepthPacket texture pairing: depth is aligned (same rotate/crop/scale as RGB)
and latched with its RGB frame through the tempo ring and stop-motion hold by construction. Legacy frames carry code
255 = invalid, so the original path is untouched. Ceiling: 8-bit quantisation (24 cm steps at 4 m) and bilinear
blending of codes at invalid borders (1-2 px). Upgrade path: side R16 texture keyed by frame. Pose/intrinsics (low
rate, smoothed) go through the FrameMetaBox mailbox.

## Routing
Ruflo hooks_model-route -> sonnet (confidence 0.50, default heuristic); hooks_route no match. Used Sonnet workers
(Ian's tier rule: Opus conducts, Sonnet engine).

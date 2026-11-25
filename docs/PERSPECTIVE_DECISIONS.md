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

## Phase 0/1 build notes (camera/depth lane, 25 Nov)
No change to Perspective.kt (contract untouched).

### D3 Framing: ArCoreSource renders the UPRIGHT PORTRAIT picture itself
Read from the RootEncoder 2.8.1 bytecode: Camera2 buffers reach CameraRender already in natural orientation because Camera2's
SurfaceTexture transform matrix carries the sensor rotation; in portrait CameraRender's own rotation is 0 (forceOrientation NONE ->
display rotation 0 -> 90 -> 90-90 = 0) and it draws the full quad into the portrait FBO. A window-surface producer has no such
transform, so ArCoreSource sets the SurfaceTexture buffer size to portrait (min x max of the encoder size), tells ARCore
`setDisplayGeometry(ROTATION_0, w, h)` and draws the OES camera texture with `transformCoordinates2d(NDC -> TEXTURE_NORMALIZED)`
(ARCore does rotate + centre-crop). Same VideoSource default OrientationConfig as Camera2Source. Pose = `camera.displayOrientedPose`
(ROTATION_0 = the portrait camera, GL convention). Intrinsics: `textureIntrinsics` mapped through
`transformCoordinates2d(TEXTURE_TEXELS -> VIEW)` for the principal point and two unit steps, so rotation direction and crop never
have to be assumed (ArFraming.intrinsicsInOutput, unit-tested with CW rotation + cover crop at 3 aspect ratios).
Depth texture uses the same TEXTURE_NORMALIZED coordinates as the camera texture (hello_ar_java convention).
UNVERIFIED on device: that depth and camera coordinates really coincide on the Pixel 10 (this is exactly what DEBUG DEPTH is for).

### D4 Depth transport details
uint16 mm -> LUMINANCE_ALPHA (r = low byte, a = high byte), NEAREST. Blit shader: 3x3 depth-similarity-weighted bilinear
(tolerance 5% z + 3 cm, 4th-power falloff) so no smoothing across jumps; pixel valid only if >= 50% of its bilinear footprint
has depth (holes are never filled). No temporal filter: ARCore AUTOMATIC full depth is already temporally smoothed. Staleness:
|frame ts - depth ts| > 200 ms or no depth yet -> code 255. NotYetAvailableException keeps the last upload; the age rule decides.
Held texture alpha is read for depth; the material stage gets an OPAQUE copy (some materials feed alpha into later passes, and
bilateral passes would blur the code). Ring copy and `copy` keep alpha (RGBA FBOs, no blending anywhere in RootEncoder's render
classes per bytecode); MiniatureFilter output alpha is 1 on every path (OPAQUE_FRAG for bypass/neutral when the flag is on; the
original copy program is used when it is off, so the OFF path is byte-for-byte the old one).

### D5 Quality + restraint
Q0 = original composite program, untouched. Q1 = COMPOSITE_DEPTH_FRAG. Up needs 3 s of continuous "can go up", down is immediate
(thermal >= SEVERE, tracking lost, depth stale/missing, no new FrameMeta for 0.5 s, flag off). Fade-in 300 ms after depth first
goes live; the glass reveal never waits on depth. Crease thresholds scale with one 8-bit inverse-depth step so quantisation
terraces are not read as creases (see docs/evidence/perspective, ramp check). Normal term is +-2% at most; crease max ~22%.
All constants are private in MiniatureFilter (DEPTH_K 1.2, DEPTH_SHADE 0.18, TAP_PX 8, depth weight 0.7 vs band 0.3).
Ceiling: 8-bit inverse depth is coarse beyond ~3 m (q = 1.5% of z per metre); upgrade path = side R16 texture keyed by frame.

## Integration (25 Nov, conductor)
- Lanes merged: w/perspective (G0/G1) + w/perspective-mesh (G2/G3). Lane B's math file renamed PerspectiveMesh.kt (both lanes created PerspectiveMath.kt).
- Contract change: SceneStage.contextLost() (default no-op). MiniatureFilter no longer inits the stage in initGlFilter, so flag OFF
  allocates nothing; a replaced context forgets stage GL names instead of deleting ids the new context may have reissued.
- Mesh edge rule also ignores steps <= 1.5 8-bit code steps (0.023 z^2), so far scenes don't shatter into holes on quantisation.
- Stage holes that the 3x3 fill can't close keep alpha 0 (invalid) but take the original camera pixel, never black.
- Aperture for coverage = full frame (stricter than the container interior). Feed GlassFilter's hole box if lift is too shy.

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

## Phase 4: geometry-aware materials + textile pack (branch w/perspective-mat, base a5d594d)
Name mapping (the plan never saw this code): Brick = Toy Bricks, Cross-hatching = Crosshatch Ink, Pencil = Pencil (graphite, NOT touched), Quilted = no such look,
so Cross-Stitch is the quilted/stitched textile (padded cells + grooves added). Knitted / Wool Felt / Mosaic got surface variants instead of duplicates.
- **Legacy exact.** No existing shader file, parameter or the legacy assembly changed. A surface variant replaces only the LAST pass (`"surface"` in materials.json) and is
  chosen only when `PerspectiveFlags.enabled && surfaceMaterials` and depth is live (`surfLive`: tier >= Q1 + fresh depth, independent of depthFocus). Otherwise the registry
  runs today's shaders byte-for-byte. Proof: tools/materials/surface_proof.mjs renders all 19 pre-existing looks x 6 fixtures with the base commit's shaders and this tree's: 114/114 FNV-identical.
- **uDepth unit 9** (`MaterialRenderer.DEPTH_UNIT`), past pass units 1..4 and texture units 5..8, so the 0.11.0 collision class cannot recur (`unitsUsed` + test). Needs 10 units:
  checked once per load (GL_MAX_TEXTURE_IMAGE_UNITS), else surface mapping stays off. Colour input is still the opaque copy; uDepth is the held texture (alpha = code).
- **Mapping.** surface.glsl: decode (text-identical to DepthCodec.GLSL, tested), camera-space unprojection, normal from 4 neighbours at 7 ref px only where valid and smooth (tolerance = tilt of a ~74 deg
  surface + two 8-bit steps), confidence = facing ratio, `pow(|N|,4)+eps` normalised triplanar weights over a GRAVITY-aligned frame (uUp from FrameMeta). Only the dominant projection is evaluated; the second
  only inside the blend band (max 3 look evaluations, only where conf is partial). Low confidence fades to the legacy screen-space grid in the same shader. No look triplicates its fetches.
- **Scale.** World cell size = legacy ref-px size at the focus depth (uZf = tracked focus, clamped 0.6..3.5 m, default 1.5), clamped to x0.5..x2.5 of the legacy on-screen size by proportionality
  to z, so far surfaces degrade smoothly to screen scale (no moire) and near ones never balloon. Measured on a fronto wall at the focus depth: on-screen period 0.92..1.0 of legacy (integer-lag autocorrelation).
- **Dual shaders** (new looks): `"surf": true` pass flag = assembled with surface.glsl + surface_main.glsl and `LBF_SURFACE 0`, so each new look also works in screen space for everyone. One small
  `look()` per look; surface_main.glsl owns the driver (no giant branching uber-shader: one file per look).
- **Relief** is a lit height-gradient normal term (light upper left), SREL 0.30..0.55, not mesh displacement; detail fades (`fd`) once a cell is under ~2-3 px.
- Pencil: not retuned, no depth-aware stroke direction (risk to its look). Crosshatch: hatch layers are laid in the surface plane (stable projected anchors, angle kept on the surface); tone-adaptive direction was skipped.
- ponytail ceilings: camera-space mapping per frame, no world anchoring (cameraToWorld is available in FrameMeta; add a uniform to anchor static scenes later); 8-bit depth terraces limit normals beyond ~3 m
  (they fade to screen space); the surface variant compiles lazily on the first live-depth pose (one hitch, failure keeps the legacy shader and never disables the look); hard projection switch makes a ~1 px
  mip seam inside the blend band.
- Device behaviour UNVERIFIED. All pixel evidence is SwiftShader/WebGL on synthetic fixtures; timings are CPU wall time, not a phone GPU. Evidence: docs/evidence/perspective-materials/.

## Phase 5: bounded keyframe surface cache (branch w/perspective-cache, flag `PerspectiveFlags.surfaceCache`, default OFF)
Everything below is UNVERIFIED on a device: JVM unit tests (PerspectiveCacheTest) and the swiftshader WebGL harness (docs/evidence/perspective-cache/)
only. Synthetic numbers prove only what the ray-cast scenes contain.

### D6 Contract addition: `FrameMeta.depthTimestampNs: Long = 0`
ARCore depth Image timestamp (0 = none/unknown). ArCoreSource fills it from `img.timestamp` and keeps the last value across `NotYetAvailableException`,
so repeated depth repeats the timestamp. The cache inserts a keyframe / counts agreement only when it CHANGES. Default 0 keeps every existing caller compiling.
Caveat: ARCore's dense (AUTOMATIC) depth image is stamped with the frame it was produced for, so on device the stamp may change every frame even though the
measurement is smoothed/interpolated. Independence is therefore also enforced by time (>= 100 ms between counted observations per keyframe and between agreement passes).

### D7 Representation: rolling KEYFRAME cache drawn with the existing depth mesh (plan 5A "equivalently measured lightweight mesh")
No voxel-hash/surfels: a keyframe is a 144 x 256 RGBA texture (RGB + 8-bit depth code in alpha, copied from the held frame by one quad pass; depth point-sampled so codes
never blend), its camera-to-world pose, intrinsics scaled to the small size, timestamp and a per-pixel mask texture (r = confirmations, g = dead). At render each
keyframe is meshed on the same 128 grid, unprojected with its own intrinsics and projected into the current virtual camera with the live mesh's intrinsics (no zoom
pumping). Pure bookkeeping (trigger, rate limit, dedupe, TTL, eviction, order, memory math, motion gate) is `PerspectiveCache.kt` (no GL, unit tested); the GL passes are in PerspectiveStage.

### Flow per fresh pose (all bounded, nothing allocates per frame)
1. `beginFrame`: new `sessionEpoch` (tracking reset / camera switch / pause-resume) or `tracking == false` -> clear everything. `expire`: age > 3 s or keyframe camera > 2.5 m from the pivot.
2. ONE agreement pass (only on a new depth timestamp, at most every 100 ms): each keyframe pixel is reprojected into the CURRENT camera and compared with the current depth
   (`perspective_agree.frag`, Kotlin twin `Agreement`). Tolerance max(0.05 m, 5% z, 1.5 code steps). Agree -> +1 confirmation. A 2 KB stats readback gives confirmed / alive / violated shares per keyframe.
3. At most ONE insertion (>= 5 cm or >= 3 deg since the last keyframe, or central valid share +10 points; >= 400 ms apart; never twice for one depth timestamp; never while motion-muted).
   Insertion happens after the agreement pass, so a keyframe never confirms itself.
4. Draw: live mesh + tiny-hole fill exactly as before. Then up to 8 keyframe meshes (best first: newest / smallest pose delta; a 1 cm per rank depth bias makes later keyframes win only when clearly nearer,
   no averaging) are drawn into the spare mesh target with depth test, and every fragment is DROPPED where the live result is already valid. A composite pass writes only those cache pixels over the live result.
   So the cache never draws over, in front of or through a live pixel. Coverage debug view: live green / cache blue / hole red (validity view: cache counts as green).
5. Controller: the candidate probe is live OR cache at 64 px (union pass, one readback), so `LiftController` sees COMBINED coverage with the same enter/stay thresholds.
   While the cache backs the view (flag on, Q3, not muted, >= 1 confirmed keyframe) the stage uses `VirtualCamera(0.25)` (max 14.3 deg) instead of 0.15 (8.6 deg); the candidate must still pass
   98% / 95% combined coverage and no central hole, otherwise the controller falls back below the old cap. Pitch + lift <= 52 deg unchanged.
6. Ladder: `QualityLadder.setCache(true)` adds Q3 above Q2. Step down on thermal or p95 over budget: Q3 -> Q2 (cache off, live mesh) -> Q2 96 -> 64 -> Q1 depth-only -> (stage off) legacy camera.
   Step up one tier per 4 s cooldown with headroom. Thermal goes straight to Q1; toggling the flag never lifts a ladder that sits at Q1. The cache is cleared whenever the tier is not Q3.
7. Any cache GL failure disables the cache only (`cache ... broken: <why>` in Diag) and the live mesh continues. Flag off frees all cache GL objects.

### Constants (CacheConst) and ceilings
| Item | Value | Plan range |
|---|---|---|
| slots | 8 | 4-8 |
| TTL | 3000 ms | 2-5 s |
| insertion | >= 5 cm / >= 3 deg / +10 pt central coverage; >= 400 ms apart | 5-10 cm, 3-5 deg, 1-3 per s |
| observations before a pixel is drawn | 2 (capture + 1 later agreement) | 2-3 |
| distance eviction | keyframe camera > 2.5 m from pivot | 2-3 m |
| motion gate | > 25% of compared pixels violate free space (with >= 3% of the keyframe compared) -> no cache draw/insert | e.g. 25% |
| keyframe size | 144 x 256 at 1080 x 1920 (longest side 256) | |
| memory | 3.5 MiB total at 1080 x 1920 (8 x (keyframe + 2 mask RGBA + 256 B meta) + stats + 3 probe targets); hard cap 32 MiB asserted in `initCacheSizing` and on every slot allocation, slot count shrinks to fit | <= 32 MB |

Deliberate departures / ceilings:
- **A NEARER current surface does not invalidate a keyframe pixel.** The plan text says "nearer or farther". Reprojected into the current view, the exact pixels a disocclusion fill needs
  (table behind a box) lie BEHIND the live box, i.e. the current surface is nearer; invalidating them would delete the whole benefit. Only a FARTHER current surface (free-space violation: the view sees through
  where the keyframe saw a surface) kills a pixel, permanently. Nearer = occluded = no evidence.
- Consequence: a stale object that is hidden from the current source view cannot be disproved by that frame. It is disproved by the next pose that sees its old place (harness (b) models this with
  two more poses) and in the worst case lives until the 3 s TTL. Stale pixels can only ever show inside live-invalid pixels.
- Dense (smoothed) depth only, no raw depth/confidence channel: confirmations are depth agreement, not independent sensor measurements.
- No surfel merging / normals / voxel weights: a keyframe is either drawn or not; incompatible keyframes are never blended (nearest wins, earlier rank wins ties).
- Keyframe resolution (one texel = 7.5 px at 1080 x 1920) plus the mesh edge rule leave a one-grid-cell halo at depth edges; where the box moved since the keyframe the halo shows the old table instead of the box edge (harness: ~9% of cache-filled pixels).
- Agreement + stats readback <= 10 Hz (one 2 KB readback), probe union adds one readback per candidate (same count as before); diag `fill%` is measured every 16th frame (one extra 64 px readback).
- Keyframe insertion "coverage improved" uses the central valid share from the pivot readback, so it only fires while `virtualLift` is on.

### Harness (tools/perspective-harness, swiftshader/ANGLE WebGL1; evidence in docs/evidence/perspective-cache/)
Existing 41 mesh checks unchanged and passing; 15 cache checks added. Static scene (raised/sideways keyframes, then the low source view, lift 8 deg): combined coverage 93.08% -> 98.91% (live-only vs live+cache at the same virtual pose),
13,428 cache-filled pixels, same colour as ray-cast truth within one 5 px grid cell (MAE 3.4, 3.7% over 40), 0 live pixels changed, 0 stale box pixels, a keyframe with one observation draws nothing, probe union within 2 points of the full render.
Moving box (keyframes saw it 0.27 m farther back): 2176 ghost pixels with rejection OFF (control), 0 with rejection; the large-motion case trips the 25% gate (61% of compared pixels violated).
Epoch/TTL/eviction/dedupe/rate limits are Kotlin unit tests (the harness only mirrors "dropped keyframes draw nothing").
Not covered: depth noise and holes, real ARCore pose drift, thermals/timing (p95 unmeasured), the Kotlin GL passes themselves (only their shaders run in the harness), anything on a Pixel 10. Gate 5 therefore stays UNVERIFIED;
the flag stays OFF until a device run shows gain without ghosts.

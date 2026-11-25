# Little Boyfriend — Miniature Perspective Engine
## Android implementation handoff · Phases 1–5

**Date:** 25 November 2026  
**Audience:** Little Boyfriend coding agent  
**Scope:** Extend the existing working camera application; do not rebuild it.  
**Goal:** Make ordinary forward-facing footage feel like a view down into a handcrafted miniature container, using on-device depth, a limited virtual camera lift, geometry-aware textiles, and short-term scene reconstruction.

---

## 1. Product requirements

The current camera, stop-motion cadence, materials, transitions, photo/video capture and container frames are working well. Preserve them. The brick, quilted and cross-hatching effects are particularly successful and are visual regression references. Do not retune the pencil exposure in this task unless a regression is introduced by the depth pipeline.

The new feature should work automatically: when the phone is held at a low angle, raise the apparent viewpoint only as far as reliable scene geometry allows. When the phone already looks downward, reduce or eliminate the correction. Make the existing dollhouse, birdhouse, mason-jar and cardboard-box framing appear to contain the miniature scene rather than simply surround a flat image. Preserve all existing frame colors, light-strip controls, crop and interface behavior. No new visible calibration or customization controls are required; debug controls may exist in developer builds.

**Required behavior:**

- Completely on-device; no cloud inference, network dependency or automatic image upload.
- Automatic depth-enhanced focus, contact shading and conservative elevation of the virtual camera.
- Maintain the existing material/color/exposure controls and stop-motion cadence, including the successful 8 FPS mode.
- Smooth tracking internally at camera rate, independently of the displayed stop-motion rate.
- Reuse the existing curved-glass blur/focus-reveal transition to hide initial geometry acquisition; never leave the user stuck on a loading screen.
- Preview, still photos and recorded video use the same final scene composition, respecting existing output/UI policies.
- Reliable fallback to the current camera on unsupported hardware, poor tracking, low confidence, low light, thermal pressure or camera session errors.
- Never invent large missing surfaces or pretend a true overhead view is possible from one front-facing image. A limited, convincing correction is preferable to a stronger unstable one.

**Explicitly out of scope:** Gaussian splatting training/rendering, generative fill, full-room scanning, internet models, redesigned UI, new gallery, changes to audio, and a replacement camera app. Add the new textiles specified in Phase 4 only after the existing materials pass regression tests.

## 2. Phase 0 — Inspect, baseline and protect the existing build

Do this before modifying production code. The current checkout and implementation language/renderer have not been inspected by the author of this handoff. Resolve them from the repository; all module names below describe responsibilities, not known filenames.

1. Identify the actual app checkout, branch, current release commit, build command, camera API (CameraX/Camera2/other), render backend, shader framework, frame pacing, capture/recording paths and existing transition/compositor architecture.
2. Build and install the unchanged APK on the target Pixel 10 (confirm actual model). Record the baseline on identical scenes at the existing 8 FPS setting and normal/default cadence. Capture a reference clip and still for every material and frame.
3. Measure camera frame throughput, renderer p50/p95, dropped frames, memory, temperature/thermal status, session startup, and recording audio/video sync. Capture at least one 15-minute run.
4. Create a dedicated feature branch from the verified working commit. Keep existing dirty work intact. Add one top-level `miniaturePerspectiveEnabled` kill switch; OFF must run the original path without any depth or AR overhead. Use developer-only phase flags and a debug overlay; do not alter existing public UI.
5. Build a narrow camera/depth integration spike first. Verify the current renderer and encoder can coexist with ARCore and all required camera controls on physical hardware. Do not assume CameraX and an independent ARCore session can open the same camera simultaneously. Do not replace the existing camera pipeline without an explicit compatibility finding and a migration checkpoint.

### Camera ownership decision gate

Preferred: one ARCore-owned rear-camera session supplies the RGB texture, pose and depth; route the texture into the existing compositor through a small adapter if compatible. A separate legacy path remains available and releases camera ownership before switching sessions. Preserve normal camera features in the adapter, or do not enable it by default.

Alternative: Camera2 shared-camera integration following Google's `SharedCamera` sample, only if tested with Depth enabled on the actual target. SharedCamera prevents ARCore from using a dedicated hardware depth sensor, and active ARCore restricts Camera2 `setRepeatingRequest`; depth availability, controls, capture surfaces and recording must all be tested. Do not assume it is a drop-in CameraX extension.

If either integration compromises baseline functionality, keep legacy camera ownership and first ship a depth-provider abstraction with an optional on-device monocular-depth provider. A small licensed, quantized model may support Phase 1 and conservative Phase 2/3 tests, but relative depth is not metric depth and must not silently enter metric world fusion. Without stable pose/scale, Phase 5 remains disabled. Model inclusion requires license review and target-device profiling; do not add a model just to complete a checklist.

ARCore is optional, not required for installation. Check services/install availability, rear-camera depth support and tracking at runtime. Handle permission denial, pause/resume, orientation changes, camera disconnect and loss of tracking; release images and camera resources. If a camera mode change is required, do it atomically, with a legacy fallback.

**Gate 0:** unchanged release reproducible; baseline clips and measurements stored; feature flag OFF verified; camera/depth compatibility decision documented. If the hardware is unavailable, report the physical-device gate as unverified rather than passing it.

## 3. Architecture and data contracts

Implement using the project's existing language, renderer, threading, build system and dependency conventions. Prefer GPU texture reuse; avoid bitmap allocations, per-frame CPU RGB readbacks and unnecessary engine migration.

```text
Existing rear camera / selected capture adapter
  ├─ RGB texture + timestamp + intrinsics + pose
  ├─ Dense depth + raw depth/confidence (if available)
  └─ Orientation / gravity / tracking state
                 |
          FrameSynchronizer
                 |
          DepthProvider + DepthQuality
                 |
      DepthMesh + short-term SurfaceCache
                 |
      VirtualCamera + coverage/quality guard
                 |
      Scene RGB + corrected depth + normals + valid mask
                 |
      Material shaders / miniature lighting / focus blur
                 |
      Existing stop-motion sample-and-hold
                 |
      Existing container mask / foreground walls / UI compositor
                 |
      Existing preview + still + video pipeline
```

Retain the existing shader ordering where feasible. Separate scene pixels from fixed screen-space overlays. The scene and its depth/normals must be latched together when a stop-motion frame is presented; never mix a held RGB frame with continuously changing depth. Keep responsive UI and frame controls independent. If current capture and preview intentionally differ in UI visibility, preserve that distinction. Use the existing ordering for color/tint/exposure/grain unless a documented dependency requires a change.

Suggested interfaces (pseudocode):

```text
FramePacket {
  timestampNs, rgbTexture, rgbIntrinsics, imageTransform,
  cameraToWorld, projection, gravityWorld, trackingState,
  width, height, sessionEpoch
}
DepthPacket {
  timestampNs, sourceTimestampNs, depthTexture, confidenceTexture?,
  width, height, rgbToDepthTransform, depthUnits, depthConvention,
  sourcePose, sourceIntrinsics, isNewObservation, sourceType, sessionEpoch
}
ScenePacket {
  timestampNs, rgbTexture, depthTexture, normalsTexture,
  validityMask, coverage, virtualPose, projection, sessionEpoch
}
```

Use a bounded producer/consumer queue or latest-frame mailbox. Never build a backlog to catch up with old camera frames. Distinguish valid depth, invalid depth, and unknown confidence; absence of a raw confidence image is not evidence of high confidence. Handle provider-specific depth range, orientation/crop, intrinsics and coordinate conventions explicitly. ARCore depth is optical-axis Z in millimeters, not Euclidean ray length. Convert to meters once for geometry. Do not pair stale depth with unrelated RGB or pose without valid reprojection. Increment `sessionEpoch` and invalidate stale geometry after camera reconfiguration or tracking-world reset.

Development flags: `depthFocus`, `depthMesh`, `virtualLift`, `surfaceMaterials`, `surfaceCache`. These are internal names; adapt to project style. A runtime quality controller can independently reduce quality or disable a stage.

## 4. Phase 1 — Depth-based focus and miniature lighting

**Objective:** Achieve an immediate depth improvement while preserving the original viewpoint and every existing filter.

### 1A. Depth acquisition

- Use ARCore automatic depth where supported. Acquire dense depth using `Frame.acquireDepthImage16Bits()` and raw depth/confidence when appropriate. Depth may be unavailable until tracking/motion is sufficient; treat that as normal.
- Handle actual depth dimensions and row/pixel strides. Close acquired `Image` objects promptly even on exceptions; reuse upload buffers/textures. Start with the native available depth resolution or a reduced aspect-correct working texture with a longest edge of roughly 256 pixels. No hard assumption of a square depth map.
- Align depth, camera image and display using the documented coordinate transformations (`Frame.transformCoordinates2d` where applicable), intrinsics, crop and rotation; test all supported aspect ratios. Explicitly mark uncovered pixels invalid.
- Use bounded edge-aware spatial filtering and pose-aware temporal filtering. Avoid smoothing across depth discontinuities, blending moving foregrounds into backgrounds or reusing depth indefinitely. Start with a 100–200 ms staleness budget for non-reprojected observations; tune from tests.
- Add debug displays for RGB/depth alignment, depth/validity, confidence, timestamps, tracking and frame times.

### 1B. Depth-derived optical effect

- Preserve current top/bottom tilt-shift as fallback and as an art-direction component. Estimate a stable focus depth around the existing focal region (robust median or tracked plane; reject invalid samples). Blend depth-based blur with the existing image-space effect.
- Compute a bounded circle-of-confusion proxy from depth, e.g. `abs(1/z - 1/zFocus)` with tuned scale and clamping. Use existing separable or mip-based blur facilities. Avoid blur leaking across depth boundaries; perform depth-aware composite/foreground dilation as appropriate.
- Estimate normals from neighboring unprojected depth points only where valid; reject unreliable edge gradients. Introduce subtle ambient/contact shading using local relative geometry and a few depth samples; do not call it true global illumination or physical shadows. Keep shading restrained and controllable internally.
- Preserve the separate vignette, blurred inner edges and foreground-wall shadows from the existing frame design. Frame elements must not be treated as camera-derived surfaces.

**Gate 1:** depth visualization aligns with scene edges; 8 FPS footage remains coherent; blur responds to real foreground/background separation; no unstable edge halos; unsupported devices run the original mode. Compare depth OFF/ON with identical exposure/material/frame settings. No virtual viewpoint movement yet.

## 5. Phase 2 — Real-time depth mesh and virtual render target

**Objective:** Turn visible RGB-D pixels into lightweight geometry that can be rendered from a nearby camera position.

- Create a reusable indexed grid mesh with aspect-correct resolution, initially around 96–160 vertices on its longest side; test 64/96/128/160 quality levels. Upload topology once, displace vertices from the aligned GPU depth texture or update in a bounded buffer if the renderer requires CPU geometry.
- Unproject optical-axis depth with depth-aligned intrinsics: `X = (u-cx)*z/fx`, `Y = (v-cy)*z/fy`, `Z = z` in a documented computer-vision camera frame. Convert axis/sign conventions into the renderer's coordinate frame and transform using the source camera-to-world pose.
- Reproject the current camera RGB onto this geometry using source projection coordinates. Render into an offscreen scene color/depth/validity target with depth testing. Begin with identity source-to-virtual pose, then test small controlled view offsets in a debug build.
- Reject triangles crossing invalid pixels or large depth discontinuities. An initial adaptive edge rule is `abs(z1-z2) > max(0.08 m, 0.08*min(z1,z2))`; tune against actual sensor noise and scene scale. Check all triangle edges. Use geometry rejection/validity rather than merely stretching background color across holes.
- Render normals and valid-pixel mask in additional GPU targets or efficient equivalent passes. Keep output color management and orientation consistent with current renderer. Never sample out-of-bounds coordinates.
- For tiny disocclusions only, use bounded edge-aware fill/dilation; larger gaps remain invalid and must trigger lower correction. No neural inpainting, texture duplication across large surfaces or stretched triangles. Judge coverage over the visible interior of the active container, not the decorative frame outside it.

Reference implementation: Google's Depth Lab `ScreenSpaceDepthMesh` grid displacement and `StereoPhoto` projective texturing/virtual camera examples. Port the relevant concepts or licensed components rather than importing an entire Unity project into a non-Unity app. Check actual branch, file headers and compatibility first.

**Gate 2:** at identity pose, reprojection looks like the source within measured sampling error; straight lines and object silhouettes remain stable, no upside-down/mirrored coordinate bugs. Controlled 5–10° virtual orbit on a static scene produces visible differential parallax without gross edge stretching. Depth and validity overlays match output. Revert to Phase 1 if the mesh becomes invalid.

## 6. Phase 3 — Automatic virtual camera elevation

**Objective:** Create the apparent top-down container view without requesting the user hold the phone at an awkward angle.

### 3A. Determine physical viewing angle and pivot

- Derive the camera forward unit vector and world-up from the tracked pose (gravity from the supported sensor/AR frame). In a gravity-aligned frame, physical downward pitch is `asin(clamp(dot(forward, -up), -1, 1))` in degrees. Validate sign and convention against a flat-phone test. Do not use screen orientation as pitch.
- Estimate a stable pivot near the central visible subject or dominant horizontal surface, using valid depth and a robust plane fit if enough geometry exists. Prefer a tracked ground plane when reliable; a table or other horizontal surface may be appropriate indoors. Do not assume that every scene has a detectable ground plane.
- Use the pivot as the center of a small upward orbit; preserve look-at framing, roll and left/right orientation. A mere upward rotation of the same camera center cannot reveal hidden tops or produce the required parallax. Keep virtual camera intrinsics/crop stable and avoid obvious zoom pumping.

### 3B. Automatic target and safety envelope

These values are starting parameters, not claims of measured mobile capability. Allow the quality controller to reduce every correction to zero.

| Physical downward pitch | Initial maximum additional lift |
|---|---:|
| Below 0° (looking up) | 0° |
| 0–15° | 5–8° |
| 15–30° | 8–15° |
| 30–45° | 5–12° |
| 45–60° | 0–5° |
| Above 60° | 0° |

Interpolate smoothly across ranges. Cap desired downward pitch around 50–55° initially; if the physical camera is already steeper, keep its real angle. Also cap the virtual camera translation by estimated scene scale; e.g. start with at most 0.15 times pivot distance and tighten until artifacts are acceptable. The translation cap may reduce achievable angular lift. After Phase 5, test whether greater lift is supported by verified cached geometry; no forced 90° overhead mode.

### 3C. Coverage-driven controller

```text
if tracking is unreliable OR no reliable pivot OR thermal limit:
    desiredLift = 0
else:
    desiredLift = min(anglePolicy, geometricLimit)
    evaluate candidate view coverage at reduced resolution
    reduce desiredLift until coverage and edge quality pass

actualLift = smoothWithHysteresis(actualLift, desiredLift)
if candidate view is still invalid:
    output original RGB + Phase 1 effects (if safe)
```

Use rendered valid mask to estimate uncovered area over the visible interior. Start by requiring >= 97% valid coverage and no large central connected hole for automatic live correction. Set separate entry/exit thresholds (e.g. enter >=98%, exit below 95%) and hysteresis; never continue rendering a clearly broken frame merely to honor smoothing. Use bounded candidate passes, e.g. at most 2–3 low-resolution tests per controller update, not an unbounded search. Apply pose/pivot smoothing over roughly 150–300 ms where appropriate; fast safety fallback takes precedence. Blend between geometrically consistent outputs only if it does not create double edges; otherwise reduce the virtual pose and transition using the existing glass blur for session-level resets.

Treat dynamic motion conservatively: compare observed RGB/depth across pose-aligned frames or use existing lightweight motion facilities. Lower lift when large motion, depth disagreement or uncertain foregrounds dominate. Do not attempt to track or reconstruct hidden sides of moving people.

### 3D. Container integration and initialization

- Retain each existing frame's crop, color and lighting. Composite virtual scene inside its aperture; keep walls/rim as an independent foreground layer with existing parallax behavior.
- Keep natural foreground/background relative scale and strong inner-edge contact shadow. Do not zoom the fixed outer frame at the same rate as the virtual scene unless the existing animation explicitly requires it. Keep any new reframing within the available scene coverage.
- During startup, use the existing blur/reveal transition while acquiring depth; initially budget 0.5–2 seconds but never guarantee successful depth. If quality is insufficient at timeout, reveal the normal camera immediately, then enable correction later when stable. Do not repeatedly restart the opening animation as confidence fluctuates.
- Continue source capture/tracking at supported normal rate, while the display samples the completed scene at the existing stop-motion cadence.

**Gate 3:** compare low, medium and high physical pitches on the same setup. A static scene should show a noticeable but bounded higher viewpoint at low/mid pitch; an already overhead shot should not be unnecessarily warped. Validate visible interior coverage, subject size, jitter, motion, fallback, frame boundaries and capture parity. A front-facing view with insufficient geometry is an expected fallback, not a reason to invent geometry.

## 7. Phase 4 — Geometry-aware textiles and new materials

**Objective:** Make handcrafted textures respond to 3D surface orientation and lighting instead of looking like flat screen overlays.

Keep all existing material shaders and parameters intact as the legacy mode. For geometry-aware mode, expose a common material input containing source color, corrected depth, surface position/normal, confidence/validity, world/local position as available, and material scale. Apply the stylization after reprojection and before scene blur/grain/stop-motion compositing, preserving established visual ordering where needed.

### Existing material upgrades (first)

| Material | Geometry-aware upgrade | Preserve |
|---|---|---|
| Brick | Triplanar or surface-aligned brick coordinates, recessed mortar, modest brick normal relief | Existing brick scale/color/pattern personality |
| Quilted | Surface-aligned stitching, padded cells, stitch grooves and restrained normal shading | Existing quilt pattern and colors |
| Cross-hatching | Orient hatch strokes relative to local surface/tone; stable projected anchors | Existing line density and contrast |
| Pencil | Preserve existing filter, optionally depth-aware stroke direction | Existing exposure and pencil controls; no unsolicited retuning |

Use normalized blend weights such as `pow(abs(N), sharpness)` with an epsilon. For triplanar mapping, sample three orthogonal surface projections and blend; avoid 3x expensive texture fetches for every unnecessary material feature. If pose/scale is unreliable, use existing screen-space coordinates or a bounded local mapping. Use tracked world-space mapping only on static geometry; moving surfaces cannot be assumed to have a stable world-space texture attached to them. Use per-frame local/screen mapping or lightweight motion alignment for dynamic areas; favor continuity over inaccurate tracking.

Generate local normal detail from procedural height gradients or a small baked tileable normal/height map. Do not physically displace the coarse depth mesh for textile fibers or bricks. Maintain real scene silhouette and scale. Fade directional effects when normal confidence is low; fallback remains the exact original shader.

### New textile pack (after existing upgrades pass)

| Material | Low-cost implementation | Main test |
|---|---|---|
| Knitted wool | Repeating interlocking loops, height/normal tile, mild fiber noise | Readable loop shape at normal zoom |
| Woven burlap | Alternating warp/weft tile, subtle irregularity | Stable fine weave without moiré |
| Corduroy | Directional ridges and softened grooves | Ridges follow surface orientation |
| Embroidery | Colored short stitches, tonal/directional thread mapping | Retains recognizable shapes and color |
| Crochet | Tileable raised stitch cells; suggest holes with shading, not fake transparency | Avoid black voids and temporal crawling |
| Corrugated cardboard | Directional ribbing, subtle paper grain | Maintains silhouette and readability |
| Needle felt | Banded fiber/noise detail and soft contrast | Woolly appearance without heavy blur |
| Ceramic mosaic | Quantized tiles, recessed grout, mild bevel | Tiles remain attached to static surfaces |

Implement each as a variant in the existing material registry; keep current selection interface and saved preset compatibility. Prefer procedural GLSL or small original tileable textures, packed shared height/normal atlases, mipmaps/derivative antialiasing and bounded sample counts. No full-screen diffusion/image generation. Verify third-party asset license and attribution before importing. Do not include all variants in a single giant shader with uncontrolled branching. Use shader variant compilation/caching consistent with the existing renderer.

Test textures on a plane, curved objects, edges, people, camera pan and near/far views. In the 8 FPS mode, texture changes must be sampled with the complete scene, not animate on a frozen image. Make visual side-by-sides of screen-space versus surface-aware variants, prioritizing bricks and quilted materials.

**Gate 4:** previous materials retain their identity and all existing controls; new geometry-aware variants visibly follow static surface orientation; no unacceptable temporal shimmer or aliasing. Added materials use the current selection mechanism, save/load and capture path. If a material is too costly, downgrade its surface mapping without disabling the entire camera feature.

## 8. Phase 5 — Multi-frame static surface cache

**Objective:** Recover recently observed geometry and color to fill small gaps revealed by virtual elevation, while preventing stale people, ghost trails or unbounded scene growth.

This is a small transient RGB-D reconstruction, not Gaussian splatting, a full persistent map or a SLAM replacement. Use ARCore pose/tracking where available. Require stable metric scale and world coordinates; do not fuse uncalibrated monocular predictions.

### 5A. Bounded static geometry

- Start with a rolling cache of ~4–8 keyframes and a bounded voxel-hashed surfel/point representation (or an equivalently measured lightweight mesh). Begin with a 2–3 m local radius around the focal region, 2–5 cm voxel size for indoor tests, 150k surfel cap and 32 MB total cache budget including keyframe textures/metadata; tune using device profiling. Outdoor scenes may need different scales; do not expand memory without bounds.
- Use raw depth/confidence for fusion when available; only integrate new observations, not every reprojected old depth image. Check timestamps as specified by provider; repeated raw timestamps or raw/frame timestamp mismatches must not multiply observations. Dense depth may be used for current-frame rendering, but interpolation alone is not fresh independent evidence for reconstruction.
- Store bounded positions, normals, colors/UV references, confidence, last-observed time and observation count. Merge only nearby compatible surfaces, with normal and depth agreement; limit weights so a stale surface cannot become permanent. Avoid duplicate points on repeated frames. Respect depth discontinuities.
- Capture keyframes at meaningful motion/rotation or improved coverage (initial thresholds 5–10 cm / 3–5°, at most 1–3 new keyframes per second). Use small keyframe RGB textures or measured GPU memory budgets, not copies of every full-resolution camera frame.
- Retain recent static geometry for ~2–5 seconds as initial TTL. Evict by age, low confidence, distance, memory pressure and scene change. Reset on tracking reset, camera/lens switch, source scale change or app pause/resume where necessary.

### 5B. Dynamic rejection

- Compare current depth/color with expected static observations after pose reprojection. Exclude large inconsistent depth/motion regions from fusion. Require repeated agreement before promotion to stable static geometry; begin with 2–3 independent observations. For uncertain regions, prefer not to cache.
- Current-frame geometry always has priority. Where current depth proves a cached surface is inconsistent or obstructed, invalidate or suppress it. A cached point must not show through a foreground person or replace their silhouette. Use depth testing plus explicit masks/confidence checks.
- Do not promise perfect dynamic segmentation; use conservative motion rejection. If motion occupies much of the view, disable cached contributions or virtual lift. Reject stale observations after a quick pan into a new room.

### 5C. Rendering integration

- Render the live scene first; render cache candidates into compatible depth/coverage targets. Use current depth to occlude stale background. Fill previously invalid pixels only with high-confidence compatible cached observations. Use z-tested splat/quads or lightweight cached mesh elements with bounded footprints; avoid unbounded projected disks and holes filled with arbitrary color.
- Prefer recent and viewpoint-compatible observations for texture sampling; do not average incompatible lighting or different foregrounds. Feather small seams only where geometry agrees. Track cache contribution and ghosting in debug views.
- Feed actual combined coverage into Phase 3 controller. Increase lift only when the cache demonstrably provides valid, stable coverage. Cache failure must return to live mesh, then depth-only, then legacy camera.

**Gate 5:** on a stationary scene, a gentle initial phone movement followed by a low-angle view yields greater stable corrected coverage than current-frame-only reconstruction at the same virtual pose. A moving hand/person is not left behind as a ghost. Confirm hard memory/time caps, eviction and reset tests. If cache cannot improve measured quality without unacceptable artifacts, leave it disabled and document the limitation.

## 9. Performance and graceful degradation

The following are proposed acceptance budgets, to be refined against Phase 0 measured baseline. They are not measured Pixel 10 results. Do not claim a passed gate without physical-device evidence.

| Item | Initial budget / policy |
|---|---|
| Camera/tracking | Maintain baseline supported capture rate; aim for 30 FPS internally |
| Presented motion cadence | Preserve 8 FPS and all existing settings; sample newest complete scene |
| Depth update | Target 8–15 Hz when supported; use actual fresh timestamps |
| Geometry update | 8–15 Hz / adaptive, with bounded GPU work |
| Added processing | Initial target <= 8 ms p95 per rendered scene on target device; independently profile GPU and CPU |
| Frame deadline | At 30 FPS total frame time ~33.3 ms; no accumulated work backlog |
| Memory | Initial <= 64 MB additional total working set, including <= 32 MB cache; record peak and native/GPU allocations |
| Long session | At least 15 minutes recording/preview each; no crash, runaway memory or severe sustained degradation |
| Preview responsiveness | No additional whole-frame queues; aim for <= one extra source-frame period of latency in normal mode |
| Init reveal | Timeout no later than 2 s of depth-specific waiting; normal camera visible if depth unavailable |
| Recording | Monotonic timestamps, intended stop-motion cadence, no visible A/V regression; compare baseline |

Instrument timings for acquisition, alignment, mesh, coverage test, materials, blur, cache and compositor; use existing timing tools and GPU timer queries if supported. Track actual camera FPS, rendered FPS, displayed unique frame cadence, frame drops, depth age/validity, coverage, requested/applied lift, cache count/memory and Android thermal status. Avoid per-frame verbose logs in production.

Automatic quality ladder, with hysteresis and recovery cooldown (e.g. 3–5 seconds of stable conditions before stepping up):

| Tier | Features |
|---|---|
| Q3 | Live mesh + cache + surface-aware materials + depth effects |
| Q2 | Live mesh + limited virtual lift, reduced grid/material quality, no cache |
| Q1 | Depth effects + optional inexpensive surface normals; no virtual orbit |
| Q0 | Original camera and original material filters; no depth processing |

If frame deadlines are repeatedly missed or thermal status becomes elevated, reduce mesh resolution, candidate coverage passes, depth update rate and cache quality, then disable cache/lift entirely. On tracking loss or unsupported depth, skip directly to the safe tier. No background camera capture when app is paused; no persistent scan storage. Do not sacrifice existing camera recording or rendering to keep a new effect enabled.

## 10. Acceptance matrix and evidence

Use the same scenes and settings in original, each isolated phase, and full feature mode. Store representative captures with the final handoff; document device/OS, APK commit and settings. Include both positive tests and deliberate failures.

| Test | Expected result |
|---|---|
| Feature flag OFF | Original behavior and recording preserved; no new depth processing |
| Brick/quilt/cross-hatch regressions | Existing identity, controls, color, contrast and cadence preserved |
| All existing container frames | Correct aperture/crop, wall separation, no border warping; existing color controls work |
| Indoor tabletop, 0–15°, 20–35°, 45–60°, 75° | Conservative correction, higher apparent camera only when supported, natural view at high angle |
| Static objects at different depths | Genuine depth-dependent parallax; no uniform trapezoid stretch |
| Scene near/far | Depth validity and adaptive fallback; no aggressive correction of unsupported distance |
| Low light, blank wall, glass/mirror, textureless scene | Reject unreliable depth; reveal legacy camera normally |
| Fast pan, slow walk, moving hand/person | No prolonged stale geometry, gross mesh smearing or cache ghosts |
| Compare cache ON/OFF on repeatable scan | Coverage gain at equal virtual pose where surfaces have actually been observed |
| Eight FPS and default/other frame rates | Correct frame latch; UI responsive, materials and depth not drifting independently |
| Still capture and 1–5 minute video | Output matches intended preview composition, frame pacing and A/V baseline |
| 15-minute thermal and memory runs | Bounded allocations, quality ladder works, no camera starvation |
| Orientation/camera switch/background-resume | Correct transforms, resources released, cache reset, no double-camera access |
| ARCore absent, depth unsupported, permission denied | Graceful existing-mode behavior (camera permissions handled as before) |
| App upgrade, saved settings and gallery | Existing settings and files remain intact |

Quantify the initial >=97% interior valid coverage target using the validity mask at selected output pose. Record p95 stage timings, memory high-water, dropped frames and virtual pitch statistics. Use controlled scenes with reference ground truth where possible (e.g. a physical elevated shot of the same static setup, acknowledging perspective differences). Check that correction is visually useful, not simply zero in all tests. Distinguish tests passed on hardware, emulator/unit tests, and tests not yet performed. A fallback-only result is not a pass for the virtual-lift or cache improvement gate.

Unit tests: camera coordinate conversions/signs, pitch policy continuity, invalid sample handling, depth/pose timestamp matching, mesh discontinuity rejection, quality hysteresis, queue limits, cache deduplication/eviction and reset. GPU/render tests: identity view, synthetic known-depth planes and depth steps, valid-mask holes and occlusion ordering. Device tests remain mandatory for camera ownership, thermals, visual quality and recording.

## 11. Implementation and handoff workflow

Implement one vertical slice at a time on the protected branch. Build and test after each phase. Commit a clean, reviewable checkpoint and retain a known working rollback artifact. Do not bundle five unfinished features into a single untestable merge.

```text
G0: baseline + camera ownership decision
 -> G1: depth focus / shading
 -> G2: depth mesh at identity and small controlled orbit
 -> G3: automatic conservative lift / container integration
 -> G4: surface-aware materials + new textile variants
 -> G5: bounded static cache + quality optimization
 -> RC: full regression suite + release candidate
```

At every gate, update one concise checkpoint Markdown file: commit, changes, test command/results, captures, metrics, open risks, next phase, rollback reference. Load only relevant source files and that checkpoint for subsequent coding-agent sessions; avoid repeatedly injecting full repositories/logs. Keep logs as files and retrieve specific failures. Do not hide failing tests, overwrite unrelated work, change the app's production distribution or replace the public APK without owner approval. Enable new features by default only after device acceptance; keep the kill switch.

**Final deliverables:**

- Source changes on the feature branch and reproducible APK build instructions.
- Development APK / candidate APK with version identifier and feature flags; package locally through the project's established pipeline.
- A brief implementation report, before/after clips or stills for angle tests and materials, phase-gate results, device metrics and remaining limitations.
- Dependency/license inventory and any third-party code attribution; pinned versions/commits, no unnecessary runtime dependencies.
- A documented fallback path and rollback commit/artifact.

The desired outcome is not a full artificial bird's-eye photograph. It is a stable, locally rendered miniature view that feels like it sits below the rim of the existing physical container, and that reliably retains the existing camera experience when scene reconstruction is not possible.

## 12. Implementation references

Read current SDK documentation and repository licenses before importing code. Use existing project dependencies first; pin any added versions only after checking compatibility. The following ARCore documentation and Depth Lab repository were checked for this handoff on 25 November 2026.

| Reference | Use |
|---|---|
| [ARCore Android Depth developer guide](https://developers.google.com/ar/develop/java/depth/developer-guide) | Depth mode/acquisition, Z convention, coordinate transforms, image buffers |
| [ARCore Raw Depth developer guide](https://developers.google.com/ar/develop/java/depth/raw-depth) | Confidence and fresh-vs-reprojected observation handling for fusion |
| [ARCore Shared Camera guide](https://developers.google.com/ar/develop/java/camera-sharing) | Camera2 integration and surface ownership spike |
| [ARCore SharedCamera API reference](https://developers.google.com/ar/reference/java/com/google/ar/core/SharedCamera) | Active-session restrictions and hardware depth sensor limitation |
| [ARCore Depth Lab](https://github.com/googlesamples/arcore-depth-lab) | `ScreenSpaceDepthMesh`, `StereoPhoto`, `RawPointClouds`, material wrap, depth effects; inspect relevant branch (some legacy demos are on `arcore_unity_sdk`) |
| [ARCore Android SDK samples](https://github.com/google-ar/arcore-android-sdk) | Reference native Android session/camera implementations; check current SDK compatibility |
| [Depth Anything V2](https://github.com/DepthAnything/Depth-Anything-V2) | Optional small-model fallback experiment; verify small-model/checkpoint license, export accuracy and device performance; no requirement to include |

No local repository, APK internals, or device benchmark has been inspected in writing this plan. Module names, numeric tuning thresholds and budgets are engineering starting points, not verified properties of the existing application. Phase 0 resolves these uncertainties before implementation.

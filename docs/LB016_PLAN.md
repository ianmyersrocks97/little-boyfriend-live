# Little Boyfriend LIVE — Material Scale, True Material Rendering, Top-Down Recenter & Slow Motion

**Coding-agent handoff | 2026-11-25**  
**Scope:** Patch the existing working Little Boyfriend Android APK and its existing shared rendering code, where applicable. Do not rebuild the app. Preserve the container/frame artwork, live camera, currently working materials, photo/video/gallery functions, existing transitions, focus controls, voice effect and stop-motion capability. Do not introduce Gaussian splatting in this patch. Web parity is secondary; do not promise depth features on the web without a supported depth/pose source.

## 1. Evidence and required outcomes

Inputs: screenshots `7596.png`–`7601.png`; recordings `7390.mp4` and `7391.mp4`.

- Screenshots show Balanced 720×1280 previews reporting 39–45 output/unique FPS in the sampled moments, Natural motion and a +5.00 semitone voice setting. The existing material picker has a Strength slider, but no independent material-element size control.
- The screenshots show examples of Cross-Stitch (strength 0.70), Printed Comic (1.28) and Paper Cutout (1.33). Those are example selections, not a mandate to replace each material's authored default strength.
- Sampled frames of the first clip show a moving person rendered with a repeated stitch-like grid; the second shows a dark moving scene with mosaic-like cells and periods of blur. Both preserve the decorative container border. The files are 720×1280, approximately 30 encoded FPS, 6.76 and 17.92 seconds long. Encoded FPS is not a measurement of unique frames, capture FPS or live rendering throughput.
- User reports that Watercolor, Knitted, Corduroy and a cardboard/corrugated-paper-like preset look like a texture laid over footage instead of the image being constructed from the material. The last preset's exact name is not visible in these screenshots; inspect the complete registry and identify it before modifying it. Audit all presets for the same problem.
- User reports that the top-down feature is not functioning. The supplied clips are rendered output, not raw depth, pose, shader or diagnostic data. They cannot establish the underlying cause. Source inspection and device profiling are mandatory.

**Definition of done:** Material element size genuinely changes; weak materials rebuild the scene in their medium; fresh defaults match the supplied values; a clearly visible top-down button becomes usable only after a valid stable view; the active top-down view automatically adopts a new stabilized center; people can move at 75% or 50% speed without sacrificing the choppy miniature aesthetic.

## 2. Lock in the approved natural camera look

Set these as the new factory defaults for a fresh install or an explicit **Reset to Natural**. Preserve existing explicitly customized settings on an update. Migrate old factory-default values only when they can reliably be identified as untouched. Do not overwrite a user's edits.

### Tilt-shift / optical defaults

| Existing setting | Approved value |
|---|---:|
| Intensity (0 = bypass) | 1.00 |
| Focus Y | 0.54 |
| Band width | 0.27 |
| Feather | 0.20 |
| Top blur | 0.75 |
| Bottom blur | 0.85 |
| Blur radius px | 48.00 |
| Angle (degrees) | 2.70 |

### Color and film defaults

| Existing setting | Approved value |
|---|---:|
| Saturation | 1.34 |
| Contrast | 1.21 |
| Gamma | 0.99 |
| Exposure EV | -0.09 |
| Sharpness | 0.23 |
| Warmth | -0.13 |
| Tint | 0.14 |
| Vibrance | 0.25 |
| Highlight roll-off | 0.06 |
| Film grain | 1.16 |
| Grain size px | 1.50 |

- Keep the existing Black & White toggle; default off, so the approved color grading is visible. Do not destroy saved color values when switching to monochrome.
- Keep the existing Balanced 720×1280 performance profile as the baseline for testing. The screenshot blur/grain pixel values should match at that baseline; preserve apparent size across other resolutions using the existing units or an explicit conversion.
- Maintain +5.00 st as the approved displayed voice setting if the product's Natural preset is intended to include voice. Keep voice controls independent from the new playback-speed effect. Do not silently migrate a customized voice setting.
- Keep Natural motion at 1.00× and the existing material strength defaults. The new slow preset is separate from Natural. Do not hardcode any one material as the default based on screenshot selection.
- Keep the focus band draggable. Auto-recentering of a new viewpoint must not reset the user's selected focus-band width, angle, grade, material or size.
- Centralize these values in a single versioned preset source shared by preview, export and reset. Add serialization and migration tests.

## 3. Add one global Material Size slider

Add the control directly below the existing Strength slider in the material picker. No per-material configuration screens, custom shader editors or arbitrary recipes. Preserve the established picker.

| Control | Meaning |
|---|---|
| Strength | How strongly the authored material replaces/stylizes the camera image |
| Material Size | Physical-looking size of one repeat unit, block, stitch, glyph, patch, ridge or mark |

Suggested UI: `Material Size: 1.00×` with **Tiny — Default — Huge** endpoints and a reset button. Use a continuous log scale from **0.25× to 4.00×**; default 1.00×. This is a proposed tuning range, not a value measured from the screenshots. A one-quarter-size block yields roughly 16× as many cells per image area in a regular grid (before clamping), not merely a higher-opacity texture. Four-times-size yields about 1/16 as many. The slider must visibly increase detail at the small end and produce exaggerated miniature construction elements at the large end.

```glsl
// Conceptual GLSL, integrate with the existing shader dialect and uniforms.
// t is normalized 0..1, midpoint is the authored 1x size.
float sizeScale = exp2(4.0 * t - 2.0);
float refScale = min(contentWidth / 720.0, contentHeight / 1280.0);
float unitPx = clamp(baseUnitPx * sizeScale * refScale,
                     minUnitPx, maxUnitPx);
vec2 p = contentUV * contentResolution;
vec2 cellId = floor(p / unitPx);
vec2 cellLocal = fract(p / unitPx);
vec2 sampleUV = (cellId + vec2(0.5)) * unitPx / contentResolution;
```

Use content coordinates (excluding decoration) consistently. For anisotropic materials use `vec2 unitPx` and preserve aspect ratio; scale both axes, not only one. For irregular watercolor/paper cells use the same multiplier on patch/region size or brush footprint rather than forcing a square grid. For multiple subfeatures, derive them from the parent unit so a stitch's loop, shadow, seam and color remain coherent.

- Implement a shared `materialSizeScale` parameter and each preset's authored unit definition, safe minimum/maximum, and shader mapping. Store the last global size across material changes. Disable/hide it for Original or any bypass mode; it must not modify the optical blur radius or film grain size.
- Start regular raster-cell presets at a 2-pixel effective minimum and an approximately 64–96-pixel maximum at 720×1280, then tune per preset. Subpixel glyph/stitch details need antialiasing or an appropriate minimum. Avoid invisible microscopic marks and broken giant-cell edges.
- For cells, quantize camera sampling to the cell before lighting/shape construction. Prefer a prefiltered/mipmapped source or a small footprint average to avoid center-sample shimmer. The number of source samples/loop iterations must not grow in proportion to the number of tiny elements. Use constant-cost GPU sampling or bounded passes.
- At larger size, color boundaries should visibly become larger units rather than remaining a sharp full-resolution photograph under bigger texture. At smaller size, more source information should become visible.
- Do not resize the container frame, focus band, scene framing or camera zoom when moving this slider.
- Render the same size and aspect in preview, photos, recorded video and any existing stream output; compare captures at matched timestamps and normalized sizes.
- Test every preset at 0.25, 0.5, 1, 2 and 4×, including transitions, screen rotation/crop if supported, landscape source, quality-profile changes and preference restoration.

## 4. Replace overlay-only materials with material synthesis

### 4.1 Architectural requirement

A texture overlay is not enough. At strong settings, construct the image from units of the medium: sample the scene at the material's scale, simplify source colors, generate coherent local shape, shade that shape, and composite the authored material. Original is a true bypass. Preserve the existing Strength control: low strength may legitimately mix source and material; at tuned/strong settings the material must dominate.

Reference renderer structure (adapt to existing GPU graph, do not create a separate camera pipeline):

```text
Camera capture + timestamped pose/depth (full capture cadence)
  -> corrected scene color/depth, or uncorrected fallback
  -> approved color grade
  -> material sampling / regional simplification
  -> material shape, pigment or fiber shading
  -> scene-only depth/tilt blur + existing film treatment
  -> scene motion scheduler / held rendered frames
  -> unchanged container/frame + existing UI composition
  -> preview / photo / video / stream outputs
```

Preserve existing intentional effect ordering if visual regression proves an alternative is better. Pose, depth acquisition and stability logic must continue at native cadence, outside the artistic frame-hold logic. The scheduler must select timestamped source frames and matching depth/pose; the diagram describes visual processing, not permission to pair a delayed image with current geometry. Render once and reuse output where practical. Keep debug guides and UI out of media exports; preserve decorative frame if that is existing behavior.

### 4.2 Required material repairs

| Material | Replace overlay with | What Size controls |
|---|---|---|
| Watercolor | Edge-aware color wash and simplified pigment regions, diffuse bleed at boundaries, pigment concentration toward selected edges, subtle paper absorption/granulation. Suppress photographic micro-detail; avoid merely adding paper grain over the photo. | Brush/wash footprint, pigment region scale |
| Knitted | Offset rows of interlocking V-shaped yarn loops; one representative source color per stitch; rounded thread highlights, contact shadows and gaps; no full-res photo under a knit mask at strong strength. | Stitch width and height |
| Corduroy | Coherent raised parallel wales and recessed grooves, rounded directional fiber lighting and source color sampled/smoothed across each rib segment. Highlights and occlusion must make ridges read as physical structure. | Rib spacing and segment size |
| Cardboard / Corrugated Paper (resolve exact name) | Simplified colored paper/cardboard regions, corrugated ridges and grooves, fibrous paper shading; where already intended by the style, use folded or layered cut-paper edges and depth cues. Avoid fake repetitive grid over an unchanged image. | Corrugation width, region/patch size |

Watercolor detail: use a bounded separable edge-aware smoothing/downsample-and-upsample pass, color quantization or region abstraction, pigment noise tied to the region and an edge-wash term. Do not make each pixel a distinct paper speckle; broad washes should survive motion and avoid temporal flicker. Keep paper texture subtle and separate from global film grain.

Knitted detail: build loop masks with signed-distance curves or a small repeat atlas. Alternate rows/interlock loops. Sample stitch color in its cell (or prefiltered footprint); use local normals or an analytic bevel for yarn lighting. Avoid a separate photographic silhouette beneath the knit at full strength except controlled edge preservation.

Corduroy detail: use a procedural rounded cross-section, dark troughs and a short longitudinal color sample. Directional fiber microstructure can be a compact repeat texture, but the underlying scene must read as colored ribs. Do not make it identical to knitted, corrugated cardboard or quilted.

Corrugated-paper detail: determine whether the existing preset represents exposed corrugation, flat cardboard, or folded paper. Preserve its identity; use wave/flute geometry for the exposed variant, layered/folded edges for the paper variant. Do not guess a new name or delete the existing preset.

### 4.3 Preserve and scale every other material

| Existing / previously introduced style | Native size unit |
|---|---|
| Original | Disabled / bypass |
| Anime | Color-region or line/edge scale (not arbitrary lens zoom) |
| Pencil | Stroke spacing and mark footprint |
| Soft Pixel | Pixel block width and height |
| Claymation | Clay patch / sculpted detail scale |
| Wool Felt | Felt tuft / fiber cluster footprint |
| Paper Cutout | Paper shape/region size and proportional layer edge |
| Printed Comic | Halftone dot pitch |
| Painted World | Brushstroke / paint patch size |
| Crosshatch Ink | Hatch spacing and proportional line width |
| Stained Glass | Glass-cell size and proportional leading |
| Cross-Stitch | X-stitch cell size |
| Toy Bricks | Brick/stud cell size |
| Quilted (if present) | Quilt patch / padded seam unit |
| ASCII / Digital Mosaic (if present) | Glyph cell width/height, preserved glyph aspect ratio |
| Other registered presets | Assign and test an explicit meaningful unit |

Preserve approved Toy Bricks, Crosshatch, quilt-like effects and all other working materials at 1.00×. An implementation that applies one generic pixelation shader to every preset is rejected. For continuous materials that have no literal discrete block, Size changes their native mark/region granularity.

Temporal behavior: do not generate a different random pattern every render. Keep deterministic per-cell seeds. Use existing stabilized content UVs or confident world/surface coordinates if already available; otherwise screen-space cells are acceptable for this patch if visually stable. Avoid attaching stale surface textures to moving people or leaving ghost trails. Use a bounded texture cache only if profiling supports it.

## 5. Fix the top-down perspective feature before adding polish

### 5.1 Diagnose existing implementation

1. Identify the current top-down toggle, setting bindings, 15° limit/eligibility implementation, depth provider, pose/IMU provider, camera ownership, coordinate transforms, render target, correction math and preview/export routing.
2. Add an opt-in debug panel/log recording: depth capability, permission/session state, active camera source, tracking state, failure reason, depth timestamp/age, valid-depth fraction, reprojection coverage, actual camera pitch/roll/yaw or relative pose, gyro speed, stationary duration, requested/applied virtual elevation, current anchor generation and output mode. Do not log camera frames by default.
3. Verify the feature actually reaches the rendering branch. Use an obvious test warp on a synthetic calibrated scene; then remove the debug warp. Test known 0°/5°/15° corrections. A changing setting or a green indicator without a changed projection is a failure.
4. Check device capability and acquisition. Reuse the existing depth/pose path if sound; if ARCore is already used, ensure depth support is checked, enabled, and timestamps/intrinsics match. If integrating ARCore, share/switch camera ownership using a supported architecture; never start a second independent camera client competing for the same camera. Keep the current camera path functional on unsupported devices.
5. Verify depth image orientation/crop/scale, units, stride, invalid values, intrinsics, texture-coordinate transforms, near/far clipping and render matrix conventions. Validate the warp before adding artistic effects.

ARCore Depth uses motion and can benefit from a short scan; a stationary phone for 1.5 seconds is necessary for this UX but is not proof that useful depth exists. Use a subtle move/scan cue when geometry is missing. In low light, blank walls, reflective surfaces, distant scenes or dynamic scenes, depth may be incomplete. Never fabricate unseen geometry or falsely mark the view ready.

### 5.2 Produce a genuine conservative elevated view

Keep the prior plan's depth-backed perspective approach. Treat the requested 15° as the existing modest correction/view range, not a claim that the phone can see the hidden top of an object. Inspect current semantics before changing them. Proposed default: no more than **15° added downward virtual elevation** for the stable-view mode, and retain the existing eligibility rules or correct them if demonstrated broken. Do not lock the physical phone's view permanently to its first orientation.

- Use synchronized RGB, depth and intrinsics to back-project valid pixels into 3D. For depth representing optical-axis Z, use `X=(u-cx)*Z/fx`, `Y=(v-cy)*Z/fy`, `Z=depth`; apply the engine's actual camera-axis convention and transform to a common world/anchor frame.
- Build a low-resolution confidence-aware depth mesh or splat-free point/triangle reprojection. Split/reject triangles across depth discontinuities; use visibility/depth testing. Preserve the foreground person and prevent stretched background at silhouettes. This patch excludes Gaussian splatting.
- Place the virtual camera above the physical view around a reliable center surface/subject pivot, looking back at the same pivot. A rotation-only 2D homography changes orientation, not parallax or visible surfaces. Use it only for explicitly labeled limited alignment fallback, not the successful top-down state.
- Reduce added correction when the real camera already points down or depth/reprojection coverage is weak. Increase from zero gradually to the allowed supported angle. Clamp to observed geometry; crop conservatively or fill only small cracks from valid prior observations. Do not invent hidden tops, faces, limbs or backgrounds. Use ordinary camera output if reliable geometry is insufficient.
- Initial tuning proposal: depth updates at 8–15 Hz, modest mesh resolution (~256×256 maximum starting point), reuse timestamp-matched geometry while valid; full-rate camera/pose tracking. Benchmark on the actual phone, decrease geometry cost before compromising the working camera. No requirement to run a new model every video frame.

### 5.3 Add the on-screen Top-Down button

Place a dedicated, large thumb-accessible icon button on the main camera screen, outside the scrollable settings panel; avoid obstructing the central scene or capture controls. Use an overhead-view icon plus a progress ring; accessibility label `Top-down view`. Suggested placement: a free lower corner above the existing photo/record controls. Follow existing visual styling. Button states:

| State | Button appearance and action | Preview behavior |
|---|---|---|
| Unsupported | Dim/unavailable with concise accessible reason | Normal camera works |
| Scanning / moving | Dim, progress ring empty or reset | Normal camera or existing curved-glass transition |
| Stabilizing | Ring fills during continuous 1.5s stable interval; activation unavailable | Continue live preview, acquire valid geometry |
| Ready | Clear bright/illuminated enabled button; short haptic on first readiness (if enabled) | Corrected view prepared but not applied until tap |
| Active | Selected/glowing icon; tap exits immediately | Depth-corrected view live |
| Reacquiring (while Active requested) | Visible progress ring, active intent retained | Smooth safe fallback while updating center |

A readiness timer is insufficient by itself. Enable only when continuous stability **and** tracking/depth/reprojection validity are satisfied. On valid hardware that lacks a reliable scene estimate, remain unavailable with scan guidance. Once the user activates top-down, automatically recenter on future valid stable views; do not require another tap. Exiting explicitly cancels automatic reacquisition.

### 5.4 Automatic recenter after phone movement

**Required behavior:** When the phone moves or changes direction, and then remains stable continuously for the configured **1.50 seconds**, adopt its *new* facing direction as the center of the corrected view, provided that the scene supports the correction. This includes moves within the 15° correction/view range. It must not keep trying to drag the picture back to the original direction. If the new scene is outside supported conditions, reacquire or gracefully fall back; when valid, establish a fresh center.

Use a state machine with two independent pieces of state: `topDownRequested` (user's active intent) and `viewReady` (current geometry/stability). Keep camera capture alive throughout. Use monotonic sensor and frame timestamps, not render-frame count.

Suggested starting thresholds, to be calibrated on the actual phone:

| Parameter | Starting value |
|---|---:|
| Continuous stable duration | **1500 ms (user setting)** |
| Added virtual elevation limit | 15° (interpretation of existing range; verify code) |
| Stable angular velocity | ≤ 2°/s |
| Movement angular velocity | ≥ 5°/s sustained ~100 ms |
| Significant orientation shift from center | ≥ 2° (not 15°) |
| Orientation variation over stable window | ≤ 1.5° |
| Significant translation if pose is reliable | ~3 cm, or calibrated equivalent relative to scene scale |
| Geometry freshness | Start at ≤ 250 ms; tune to actual provider cadence and frame alignment |
| Valid depth in usable scene ROI | Start at ≥ 70%, plus a separate reprojection coverage/quality gate |
| Recenter/fallback easing | ~250–450 ms |

Use hysteresis so tiny hand tremors do not continuously reset readiness. Compute relative angular difference from quaternions (or reliable AR pose), not naive Euler subtraction across wraparound. A gyroscope plus rotation vector may be used for stability; do not infer accurate translation by double-integrating accelerometer data. On platforms without reliable translation tracking, rely on relative rotation and validated visual features; moving subjects must not themselves trigger a phone-motion recenter.

```text
on each timestamped sensor/pose sample:
    update filtered orientation, angular speed, translation if reliable
    movement = sustained movement OR significant drift from active center

    if movement:
        reset continuous stability timer
        if active requested and not already reacquiring:
            invalidate the old center generation once
            smoothly reduce stale correction to ordinary live view
        set phase = MOVING / REACQUIRING

    else if stationary thresholds satisfied:
        start or continue continuous stability timer
    else:
        reset timer if stationary conditions are no longer satisfied

on each geometry/render update:
    eligible = supported + tracking valid + depth fresh + usable coverage
               + sufficient reprojection quality
    ready = continuousStableMs >= 1500 AND eligible

    if ready and not topDownRequested:
        prepare fresh candidate; enable button
    if ready and topDownRequested and center generation needs updating:
        latch current robust pose and a reliable new pivot/center
        commit one new anchor generation
        smoothly restore corrected view around new center
    if not eligible:
        disable readiness; if active requested, safely reacquire/fallback

on button tap:
    if topDownRequested: cancel intent; return to normal camera
    else if ready: set intent; commit fresh center; activate corrected view
```

Implementation details:
- Enter reacquisition once per movement episode; do not allocate a new anchor or restart easing every frame. Use generation IDs; ignore delayed depth/render results from obsolete generations. Capture a robust pose averaged over the stable window, not a single noisy sample.
- Accumulate subtle purposeful movement relative to the anchor; a slow 10° pan should trigger a new center even if peak gyro speed is low. Reset movement state only after a stable episode completes. If depth is not ready after 1.5s, wait for it while the phone remains still; do not force the view live on the timer alone.
- Recenter the virtual look-at pivot and depth-based focus target to the new scene. Retain normalized manual Focus Y / band / blur settings; if the depth focus mode is enabled, refresh its actual focus distance from valid center geometry. Avoid unexpected camera hardware AF hunts; if using center metering, update once per new anchor and respect current manual focus choices.
- Do not show a frozen old background under a new camera view. During movement use current uncorrected live imagery, and use the existing curved-glass reveal only if it remains responsive. No repeated full startup transition for minor recentering.
- With recording/slow-motion active, match center transitions to source timestamps. Readiness feedback uses current sensor state, while delayed video depicts the geometry appropriate to its own source frame. Never use a current anchor with old buffered geometry without validation.

## 6. Slow people down rather than speed them up

Retain Natural 1.00× and the existing stop-motion cadence controls. Add or repurpose a dedicated slow-motion preset with **0.75× (75%)** as the first test/default for that preset and **0.50× (50%)** as the stronger test. Existing fast presets may remain for compatibility, but do not use automatic speed-up as the new slow preset's visual intent. Keep the Extreme 8 unique frames per playback second option; use hold/repeat, not frame interpolation or motion smoothing.

### 6.1 Correct timing pipeline

```text
Native camera frames (prefer 30 or 60 FPS where supported)
    -> timestamped bounded capture/geometry buffer or source file
    -> select source time by playback rate
    -> render selected source frame with its matched pose/depth
    -> sample/hold at 8 unique frames per PLAYBACK second (Extreme)
    -> 30 FPS encoder/compositor where existing profile permits
    -> monotonic timestamps + synchronized audio
```

For exported footage of constant speed `s`, `sourceTime = start + s * playbackTime`, and `outputDuration = sourceDuration / s`. A 6-second recording becomes 8 seconds at 0.75× and 12 seconds at 0.50×. At 8 unique frames per playback second, sample at source-time intervals of `s / 8` seconds; repeated output frames fill the 30 FPS timeline. Do not first drop input to eight source FPS and then retime, unless intentionally choosing a different choppier style. Keep the border/controls responsive at normal UI cadence. Do not interpolate between held subject frames.

When slowing a moving person, slow the camera scene as a whole unless a tested segmentation/compositing implementation can reliably separate people. Person-only retiming over a live background needs clean occlusion/background reconstruction and temporal synchronization; defer that rather than introducing ghost limbs. The goal here is for human movement to feel deliberate and miniature, not a new person-segmentation system.

### 6.2 Live preview versus saved video

Continuous real-time capture played at 0.5× or 0.75× inevitably accumulates delay if no frames are skipped. Treat true slow export and live buffered effects as distinct modes.

- **Record/export:** Capture enough original-rate source frames with matched scene effect data; preserve material/frame settings and keyframes as needed. Apply exact retiming and 8 FPS holds to the exported clip using the existing renderer/encoder or a supported Media3 timing pipeline. Preserve photo capture as an instantaneous still, not a slow video. If the current recorder only stores 8 FPS baked frames, fix the capture path for slow mode before claiming 8 unique playback FPS. Do not replace the existing working normal-speed recording path.
- **Live preview / stream:** Implement bounded slow bursts with a proposed maximum 2-second additional delay. Start when motion is detected (with manual mode available through the existing motion selection). Recover at scene rest by returning to current capture time using an eased/cut transition under the existing frame effect, not by secretly speeding a person up. If there is no rest before the cap, exit the burst and resume real time with a controlled source-time skip. Label this as a buffered effect; do not claim indefinite live slow motion. Avoid silently presenting it as real-time during external streaming.
- Capture cadence and gyro/depth processing stay at native speed. Use current live sensor state for interactive UI, not delayed screen pixels. When buffering, keep matching frame/pose/depth or store rendered frames at sufficient source cadence; do not warp old frames with new pose. Use pooled GPU resources or bounded encoded buffers where practical. Never allocate a long raw full-resolution frame queue without measuring memory.
- Example memory risk: an uncompressed 720×1280 RGBA frame is about 3.52 MiB; 60 such frames are about 211 MiB before additional resources. Prefer compact formats/encoded buffers or explicitly bounded pooled textures, and reduce preview buffer budget on constrained devices.
- For audio, keep video/audio on the same source-time mapping. For export use pitch-preserving time stretch by default, then the existing voice pitch setting (+5 semitones when selected); offer the existing mute option where available. For live mode, delay audio consistently or disable audio for the buffered effect with explicit UI indication. Do not pitch-shift twice, duplicate audio or leave encoder timestamps nonmonotonic.

### 6.3 Motion acceptance

- Record a known 6-second movement and verify 8-second/12-second exports at the two slow rates within one output-frame tolerance, excluding explicit start/end transitions.
- Verify approximately eight distinct *scene* frames per playback second at Extreme in a continuously moving scene; count subject/content frames, not UI or decorative animation frames. Maintain intended output cadence and valid PTS.
- Use a moving hand/person, walking scene, fast hand gesture, a static room and a camera pan to test believable movement. Compare to the attached 7390/7391 clips. Verify normal-speed capture remains unchanged, pause/resume works and delayed live recovery never exceeds the configured cap.

## 7. Performance and failure handling

The screenshots establish a useful existing preview baseline, not a universal performance promise. Measure the current APK on the actual test device before modifying it. Keep 720×1280 Balanced; target ≥30 FPS responsive preview/compositor in Natural mode when the device/camera supports it. Keep 8 unique subject FPS deliberate in Extreme; distinguish source capture FPS, geometry update Hz, unique content FPS, compositor FPS and encoder FPS in diagnostics.

- For the size-only patch and material repair with top-down off, target no more than 10% regression from measured baseline in median GPU frame time and no unexpected sustained frame drops. Top-down may need a lower geometry update rate; preserve camera responsiveness rather than force a high-cost correction.
- Use existing shader programs, uniform updates for slider changes, fixed-size GPU passes, texture pooling and appropriate antialiasing. Avoid per-frame CPU readback, per-cell CPU geometry construction, shader recompilation on every slider movement and unbounded allocations.
- Keep the material scene inside the unchanged container. Inspect directional blur artifacts and edge bleeding in the existing tilt-shift shader; if demonstrated, fix using correctly normalized blur kernels and appropriate scene masks, not by altering the approved user-facing blur values.
- Run a sustained 10-minute camera/recording test, rotate/recenter repeatedly, switch materials, background/resume and test low light/thermal pressure. Release resources on pause/destroy, close every acquired depth image, cap buffers and fail back to the ordinary camera on camera/AR initialization failure.

## 8. Ordered implementation gates

Do not start a new app or replace existing code just to make these changes easier. Implement incremental reviewable patches on a branch from the actual current release.

| Gate | Work | Required proof before proceeding |
|---|---|---|
| G0 | Inventory current repository, settings, all material IDs, renderer, camera ownership, depth/pose path, capture/export and baseline device performance | Baseline APK + screenshot/clip comparison; identify exact missing material and reproduce top-down failure or document reproduction limit |
| G1 | Approved defaults and versioned migration | Fresh install/reset matches every value in §2; existing custom settings survive |
| G2 | Global material-size control and shader uniform integration | Side-by-side 0.25/1/4× renders across all styles; preview/photo/video consistency; 1× working looks preserved |
| G3 | Repair four weak materials; audit remaining registry | Macro crops demonstrate actual unit/region synthesis; daylight/low light/people/architecture tests; no generic overlay at full strength |
| G4 | Repair depth/pose/reprojection, implement ready button | Physical device: valid stable scene enables after ≥1.5s, no false readiness without depth; known virtual elevation works; fallback works |
| G5 | Automatic recenter and depth focus refresh | Recorded 0° → 5° → 12° → new direction tests, pan while active, move/rest in same range; new center commits once after each valid 1.5s window |
| G6 | Slow-motion preview/export and audio sync | 0.75×/0.50× duration and 8-unique-FPS tests, bounded latency, no A/V drift or invalid timestamps |
| G7 | Full regressions, profile, release | Signed/installable APK using existing release process; new build number; release notes, rollback target, test artifacts; web shared code parity only where supported |

### Mandatory test matrix

| Scenario | Expected result |
|---|---|
| Small vs huge Toy Bricks / Cross-Stitch | Cell count changes dramatically; small units reveal more detail; container unchanged |
| Watercolor / Knit / Corduroy / identified paper preset at tuned strength | Scene is painted/constructed in the medium, not just textured photography |
| All grade/optical controls after fresh install | Values exactly match §2 |
| Phone stable 1.49 seconds | Ready button cannot activate early |
| Phone stable ≥1.5 seconds, valid scene | Ready button illuminates and can activate |
| Stable phone, invalid/missing depth | Button remains unavailable; normal camera remains usable |
| Active, rotate 5° then hold | One automatic recenter to new direction after valid 1.5s; no return to old center |
| Active, pan to 12° then hold | Same behavior within the requested 15° range |
| Reorient beyond prior scene/coverage | Old anchor invalidated; reacquire or safe fallback, then center on valid new scene |
| Tiny hand tremor / moving person with stationary phone | No unnecessary repeated recentering |
| Tap active button off while reacquiring | Immediate cancellation; no late result re-enables mode |
| Top-down correction on person / edges | No severe holes, tearing, stretching or fabricated hidden surfaces; reduce angle or fall back |
| 0.75× and 0.50× + Extreme 8 FPS | Correct timing, choppy deliberate motion, normal audio/voice policy, capped live delay |
| Camera/photo/video/gallery/voice/frames/other materials | Existing behavior preserved unless explicitly changed |

## 9. Coding-agent execution rules and context budget

- Inspect the real repository first; do not assume filenames, language, shader API, AR library or current branch. The identifiers in this document are conceptual contracts, not claims about existing source. Keep changes scoped to the relevant modules and tests.
- Use bounded role/task packets. Each gate receives this section's relevant requirements, exact touched file list/symbols, last checkpoint, failing tests and remaining budget. Retrieve only needed prior material, not whole transcripts or entire repositories. Use targeted searches, diffs and short diagnostics; reuse cached results instead of repeatedly paying for the same context.
- Suggested operational ceilings (adjust downward to the agent's actual authorized limits): ≤12k tokens of retrieved context per gate, ≤2k rolling checkpoint tokens, ≤50k new model tokens across the patch before an explicit budget review; no spending or paid API calls beyond the user's approved hard monetary cap. Track input, output and cached-read tokens and estimated cost separately; stop before the cap rather than silently exceeding it. Keep a concise `BUILD_CHECKPOINT.md` with gate, commit, test status, measured performance, failure reason, next actions and costs; hand off fresh context at gate boundaries. Never turn this into an unbounded agent loop.
- Run unit/instrumentation/build tests and an actual device smoke test. If device, source or signing credentials are unavailable, mark the affected gate BLOCKED; do not invent passing results. Do not publish a release with top-down reported as fixed until real-device evidence exists.
- Deliver: working source changes, versioned defaults, test evidence (screenshots/clips and logs), measured performance comparison, APK if signing/build is available, and a concise changelog of what remains unavailable or intentionally deferred. Keep last known good APK accessible through the existing rollback mechanism.

## 10. Implementation references (verify against installed versions)

These are technical references, not evidence that the current APK already uses these APIs:

- Google ARCore Android Depth guide — capability checks, enabling depth, acquisition, coordinates and optical-axis depth: https://developers.google.com/ar/develop/java/depth/developer-guide
- ARCore depth behavior and limitations — motion-based depth and useful scene ranges: https://developers.google.com/ar/develop/depth
- ARCore DepthMode — automatic depth and confidence/raw-depth availability: https://developers.google.com/ar/reference/java/com/google/ar/core/Config.DepthMode
- Android position sensors — relative rotation vector behavior and drift: https://developer.android.com/develop/sensors-and-location/sensors/sensors_position
- Android Media3 Effects — synchronized timing effects for export; use the speed API supported by the repository's installed version rather than introducing deprecated APIs: https://developer.android.com/reference/androidx/media3/transformer/Effects

**End condition:** Deliver a patched build in which the user can see and independently change material-element size, the approved Natural grading is restored, the repaired materials visibly replace the camera's surface appearance, top-down is visibly available only when ready and recenters on a new steady direction, and slow movement is available without sacrificing the existing miniature stop-motion cadence or working camera features.

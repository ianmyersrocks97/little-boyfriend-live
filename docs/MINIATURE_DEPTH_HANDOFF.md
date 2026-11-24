# Little Boyfriend — Miniature Depth, Live Stop-Motion & Look Controls

**Date:** 2026-11-24  
**Type:** Incremental Android coding-agent build addition / research-backed handoff  
**Target:** Existing Little Boyfriend APK; Google Pixel primary device; preserve the existing Coach MYR5-derived app frame, recording, gallery and flight experience.  
**Status:** Proposed implementation and acceptance criteria; not a code patch. No current source checkout or APK runtime was inspected for this handoff. Discover actual symbols, architecture and preset ranges before editing.

## 0. Intent and evidence

Make the viewer feel as though they are looking into a tiny physical container that contains a living miniature world. Keep the existing UI frame and five-button camera layout. The foreground material, container interior and camera footage must not move, blur or scale as one flat image. Retain the resting crop of the existing frame artwork, and use its uncropped overscan for parallax. Make the existing Extreme 8-unique-frame cadence more expressive with a brief anticipation freeze followed by real 1.5x buffered motion. Give the chosen material its own color cycle, resolve clipped/overlapping gallery and settings controls, retain the user's current look, extend grain beyond 1.0 and add monochrome.

### Evidence from the eight supplied phone screenshots

- The outer blue/purple app frame, existing bottom controls (Frame, Strip, Photo, Record, Gallery), dollhouse and cardboard openings and the space-flight album are working visually. Do not redesign them. The photos establish visual behavior, not a verified internal implementation.
- Gallery top controls visibly collide with the Android status-bar time/icons. The close control/title and Oldest/Home area need a safe-area layout. At least one settings toolbar is horizontally clipped, and the large panel covers the lower preview while adjusting settings.
- In several camera screenshots the status overlay reports Balanced 720×1280, output roughly 34–44 fps and unique 15 fps. These are on-screen diagnostic readings, not a measured encoder rate. The user separately reports that Extreme 8 fps is their preferred motion look. Preserve other modes.
- The dollhouse framing and strong warm room/cool doorway colors are a reference, not colors to neutralize. The scene has a pronounced focus band, but the opening itself reads too much like a flat overlay. The user reports that footage and frame currently zoom out together; confirm this in code and with a debug trace.
- Exact visible settings are in §5. The screenshot does **not** show a numeric saturation setting, so read the current live/preset value rather than replacing it based on a guess. Earlier design direction retained the cropped assets as the resting composition, with additional material outside the visible screen for AR motion.

### Non-goals and guardrails

- No replacement app shell, new main-toolbar buttons, generic new container assets, gallery rewrite, external/cloud service or mandatory new AR dependency.
- Keep the existing camera/encoder stack, asset registry, voice effects, saved presets and gallery metadata unless a small additive change is necessary. No destructive reset of user presets or media. Keep the existing photo/recording output policy (outer app chrome excluded if it is excluded today).
- No claims of a true volumetric reconstruction or zero-latency continuous fast-forward. Do not add generated camera borders, repeated tile patterns, or invented scene detail just to make the background smaller.
- All new tuning values are recommended starting values, not measurements or user-approved final calibration. Keep them adjustable within existing settings screens. Values explicitly transcribed from screenshots are marked as such.

## 1. Build A — Separate depth and zoom

### 1.1 Research rationale

In perspective imaging, projected size depends on focal length and camera-to-object distance. Zooming a single image changes the common scale but does not change the near/far size ratio. A dolly zoom changes viewpoint and focal length together to alter apparent depth while preserving a reference subject [R1]. Here, simulate the useful visual behavior with a layered portal: the foreground is the scale reference and the footage recedes relative to it. This is a stylized dolly-zoom-inspired composite, not an actual physical camera dolly.

The miniature look also depends on a narrow focus band, soft foreground/background and recognizable subjects, with a higher/downward viewing angle when possible [R2, R3]. Encourage a moderately downward camera angle rather than forcing a perspective warp; a level camera view can still look like a small room through the container. Do not distort people or animals to make them smaller.

### 1.2 Render graph (logical; adapt to current engine)

```text
Camera frames + timestamps + transforms (+ capture-time pose)
  -> optional bounded temporal buffer / chosen camera sample
  -> lens/crop transform and background-only zoom
  -> tilt-shift / optional future depth-aware focus
  -> camera color grade and camera-only curved-glass distortion
  -> sample full-coverage camera texture through current inner aperture
  -> edge-local defocus of camera imagery
  -> inner contact shadow + wall occlusion + aperture vignette
  -> material wall layer and rim (their own transforms, masks, blur)
  -> final inside-portal look: monochrome scope and film grain
  -> shared effect composite for preview, photo and encoder as supported
  -> outer app frame, strip, settings, guides and diagnostics (UI only)
```

The logical order may be fused into existing GPU passes, provided output behavior stays equivalent. Use one shared aperture coordinate system. In linear color, multiply the camera by shadow transmittance and alpha-compose wall/rim textures with consistent premultiplied-alpha conventions; never blur RGB against transparent black. Use padding/dilated colors around alpha boundaries and avoid black/white halos. Render at current working resolution; any reduced-resolution blur intermediates must be resampled consistently. The outer shell and controls remain stationary and independent of capture cadence.

### 1.3 Zoom contract

Use independently addressable transforms and a stable portal-space anchor (default center or selected focus point; initial camera framing remains adjustable). Values below are relative multipliers on each layer's neutral resting transform, not raw UV scales, and do not change the chosen asset's final crop.

| Layer | Start | End | Delay | Duration |
|---|---:|---:|---:|---:|
| Existing outer app UI frame | 1.00 | 1.00 | 0 ms | none |
| Physical container rim | 1.10 | 1.00 | 0 ms | 480 ms |
| Inner wall geometry | 1.16 | 1.00 | 30 ms | 570 ms |
| Live camera image | 1.45 | 1.00 | 100 ms | 850 ms |
| Transition-only extra glass blur | 34 px | 0 px | 180 ms | 750 ms |

Proposed timeline is about 950 ms after readiness. Relative camera-to-rim scale changes from ~1.318 to 1.00 (assuming neutral scale ratios normalized), so a fixed camera feature becomes ~24% smaller **relative to the rim** than at the start. Actual apparent size also depends on optics/cropping. Camera 1.00 is the minimum safe image-cover scale, never an arbitrary size below coverage. Final neutral aperture is the user's existing cropped view. Inner-wall near/far boundaries must be derived from the rim and a connected wall mesh/mask (no independent floating wall texture or gap during their staggered transition).

```text
u_i = clamp((elapsedMs - delay_i) / duration_i, 0, 1)
easeOutCubic(u) = 1 - (1-u)^3
scale_i = mix(start_i, end_i, easeOutCubic(u_i))
```

- At app entry keep the existing curved-glass defocus/readiness behavior. Do not reveal blank frames, stale camera textures or partially initialized masks. Once a valid camera frame and required compositing resources are ready, trigger once. Existing tracking readiness may influence the transition but never keep the app permanently blurred: timeout into an explicitly marked safe 2D mode if needed. Do not use an arbitrary timer as the sole readiness check.
- Camera zoom starts after the rim; it finishes after the rim. Persistent edge blur/shadows remain after transition-only blur reaches zero. If the app has a user-configurable focus transition, retain it and map controls rather than introducing a competing timer. Avoid retrigger on minor motion, palette changes, or each camera sample. Test camera switch/restart and returning from gallery.
- Define safe camera coverage from actual source aspect, orientation, valid sensor crop, current aperture, lens warp, blur sample margin and parallax. Fit-to-cover the aperture plus the filter footprint; keep camera offset/zoom within this valid support. An aspect-ratio crop or stabilization may reduce the usable field of view. Expose both requested and effective zoom in diagnostics. Disable any competing whole-composite zoom.
- To make the *final* subject smaller, maximize true camera FOV rather than shrinking footage under safe coverage. Use current camera's widest supported non-distorting setting; optionally expose an existing ultrawide camera if supported and desired. Do not silently switch lenses (color/exposure/framing jumps). If final scale cannot be reduced, use a wider capture or change camera distance. No 2D transform can recover uncaptured pixels. Do not add generative padding or black gaps.
- Suggested settings (existing Look/Depth subpanel): independent camera start scale 1.0–1.8, rim start 1.0–1.25, camera zoom delay 0–300 ms, camera reveal duration 300–1600 ms; safe final camera scale controlled through existing camera zoom/cover policy; reset to reference defaults. Separate user controls from automatic clamps and show units.

### 1.4 AR/2.5D parallax and asset overscan

Use the existing tracking pipeline if available; otherwise begin with bounded gyroscope-derived rotation. A sensor-only approximation cannot infer world translation or actual depth. A later optional ARCore path can use camera pose and supported depth images [R4, R5] without replacing a proven camera pipeline blindly. Avoid opening two competing camera sessions. Depth from motion has availability/confidence and dynamic-scene limitations. No hard ARCore/depth requirement for this patch.

Each existing container asset should expose:

```text
assetId
neutralCropRect / neutralAnchor
overdrawTexture (existing uncropped image)
apertureMask (transparent cutout geometry)
rimMaterialMask / colorableMaterialMask
innerWallMask or generated inner-wall mesh
safeOverscanBounds
paletteId / savedPaletteIndex
optional per-asset depthProfile
```

Near rim and wall respond more strongly to virtual view movement than distant scene. Start with layer response factors rim 1.00, wall 0.60, synthetic camera-background 0.20, outer UI 0.00. Do not treat those as real-world meters. For real camera footage, physical camera motion is already present; only add a small synthetic camera-relative correction if tests justify it. Do not apply full device motion to the camera texture twice. Calibrate sign by moving phone left/right and up/down: near-side material and far-side reveal must change consistently with a fixed portal; avoid the whole flat mask sliding in one direction. Smooth pose (start around 80–120 ms time constant, tune for latency), cap offsets to available overscan and adjust the wall faces and shadow together. Preserve the exact neutral crop and continuous alpha coverage. Start with ±2–4% of aperture width/height max artificial travel; allocate/validate additional overscan per asset and zoom range (10–15% per side is a suggested starting envelope, not a guarantee).

For temporal effects retain capture-time pose/transform with each video frame. The opening animation/UI can remain presentation-time; use a common, bounded pose convention for the interior and aperture. During a hold, do not pretend stale camera pixels match a newly moved phone: suppress new holds during device motion, cancel active holds to bounded recovery on large pose change, and damp or lock content-coupled parallax if alignment cannot be maintained. Keep outer chrome interactive. A future depth-based reprojection may help but is not required.

## 2. Build B — Container walls, optical depth and shadow

### 2.1 Shape-aware inner wall

Use the real aperture, not the rectangle of the phone screen. Generate a near-to-far tapered wall ring between the opening and a smaller/recessed inner boundary. Prefer a small connected 2.5D mesh where simple, or an aperture SDF/mask with directional reveal. Anchor to the actual crop and reuse material shading/textures instead of introducing a second decorative border. The back camera must fill all visible interior. Don't obscure the focal subject more than needed. Keep dark creases and existing texture intact.

Use real shape boundaries: dollhouse rounded/irregular opening, birdhouse/wood opening as authored, mason jar circular opening (sides may be outside viewport; gingham appears at corners), cardboard rectangular opening with tape. Do not generate a rectangular shadow around an off-screen circular edge. Compute the distance field on the full asset/geometry before cropping to preserve off-screen continuity. Rasterize/dilate masks at working resolution where needed.

### 2.2 Independent blur/shadow parameters

| Parameter | Proposed default | Suggested range |
|---|---:|---:|
| Foreground/rim defocus | 6 px | 0–24 px |
| Inner wall depth | 0.07 of aperture short-side width | 0–0.15 |
| Camera inner-edge blur | 18 px | 0–48 px |
| Edge blur falloff width | 0.10 of short side | 0.02–0.22 |
| Contact shadow strength | 0.50 | 0–0.85 |
| Contact shadow falloff | 0.045 of short side | 0.01–0.15 |
| Aperture vignette strength | 0.40 | 0–0.75 |
| Vignette falloff | 0.20 of short side | 0.05–0.40 |
| Curved-glass distortion | 0.025 normalized warp coefficient | 0–0.08 |
| Wall lighting direction | follows existing or fixed key | adjustable if supported |

Pixel defaults are at 720-pixel short side; scale linearly for other render resolutions or map to normalized units. Foreground blur is independent of camera tilt-shift; it does not alter alpha coverage or blur outer UI. Stronger near-lip softness and a softer, more distant inner boundary give a macro-focus impression. Preserve fine detail on the selected focal plane.

For an inner aperture SDF `d` (positive inside, 0 at the visible inner edge; units pixels), `W` short-side aperture width, compute, for example:

```glsl
float edge = 1.0 - smoothstep(0.0, 0.10 * W, d);
float contact = 0.50 * exp(-max(d, 0.0) / (0.045 * W));
float vignette = 0.40 * (1.0 - smoothstep(0.0, 0.20 * W, d));
float opticalBlurRadius = 18.0 * edge;  // scaled to render resolution
// inside-only: combine with tilt blur via max or calibrated variance sum;
// avoid sequential full-strength blur that erases the focus band.
float transmission = clamp((1.0 - contact) * (1.0 - vignette), 0.0, 1.0);
```

This is pseudocode for an artistic starting point. Apply wall-contact falloff on the interior and alpha-composite the rim last. If combined darkening looks like a black outline, use separate softer terms, adjust shadow placement or reduce opacity. During zoom, vary wall reveal/shadow by a bounded multiplier (~0.8 to 1.0; adjust per asset) without fully removing the shadow. Shadow orientation should agree with revealed side wall. Optional debug toggles: show aperture mask, SDF, rim, wall and camera separately. Do not export guides, masks or debug overlays.

Use the existing tilt blur kernel (separable/dual-Kawase or existing blur pyramid as appropriate); compute multiple radius levels and blend rather than running an expensive per-pixel 41+ px full convolution. Prevent sampling outside valid camera image. The minimum render fallback is static shape-aware shadow + edge blur and existing tilt-shift, not a flat overlay with no depth.

## 3. Build C — Extreme 8 fps with live hesitation and catch-up

### 3.1 Time model

Frame stepping (unique camera samples) is not temporal acceleration. Adobe's miniature workflow separately speeds footage, and stop-motion cadence deliberately repeats images at a delivery frame rate [R3, R6]. A live source cannot indefinitely run faster than its capture clock. Use a short bounded capture buffer and a playback clock that temporarily spends accumulated delay, as conceptually demonstrated by live offset control in Android Media3 [R7]. Media3 ExoPlayer itself is not required for this camera path.

Three rates are separate:

- Capture: request approximately 30 fps if supported; use actual source timestamps/rate. Continue ingestion while a displayed pose is held.
- Unique selected scene samples: Extreme default 8 fps (one selection tick every 125 ms); preserve other presets and existing custom rates. Deliberate anticipation holds can reduce observed unique frame count below 8; 8 is a target outside holds, not a promise about source supply.
- Delivery: choose 24 fps for the new Extreme mode if existing encoder supports it (each selected pose repeated three output frames in normal operation); if encoder is already fixed at 30 or another rate, retain it and use fractional scheduling. Do not equate GPU render/swap count with encoded fps. UI/outer frame remain responsive at display rate. No optical flow interpolation between poses; flow is only for detection.

Factory default for new users/new Strong Miniature preset: Extreme 8 + anticipation enabled + 1.5x catch-up. Keep current saved user mode available and preserve user overrides. Add a Motion settings toggle to disable anticipation independently of 8 fps, and a direct 8 fps-only preset for comparison.

### 3.2 State machine and example

```text
WARMUP -> NORMAL -> ANTICIPATION_HOLD -> CATCH_UP -> NORMAL
                   ^ only on a qualifying movement onset
NORMAL/CATCH_UP -> RECOVERY (tracking lost, ring low/high, camera restart)
RECOVERY -> NORMAL when timestamps/buffer are healthy
```

| Control | Initial value | Range / behavior |
|---|---:|---|
| Base source offset target | 150 ms | 100–250 ms subject to hardware and audio headroom |
| Anticipation duration | 250 ms | 125–375 ms; quantize to delivery frames where useful |
| Catch-up speed | 1.50x | 1.10–2.00x; 1.00x explicitly disables anticipation/catch-up pair |
| Catch-up window at default | 500 ms | computed from backlog, not a fixed independent timer |
| Minimum motion event spacing | 1.0 s | tune 0.5–2.0 s; no re-entrant holds |
| Rearm quiet window | 200 ms | hysteresis; tune |
| Nominal max delay / ring history | 450 ms / 0.65 s | adjust caps consistently with tuning; bound memory |

The baseline 150 ms lag allows look-ahead on buffered camera motion so a qualifying onset can be detected before it is displayed. At the start of a hold, keep the last pre-motion pose for 250 ms; backlog rises from 150 to roughly 400 ms. At 1.5x the playback cursor gains 0.5 seconds on the source per wall second, so 0.50 seconds of catch-up consumes 250 ms and returns to the 150 ms target. Delay from camera capture, GPU and display/encoder is additional, not guaranteed by this math. Never play frames that do not exist.

General recovery: `catchupSeconds = (currentDelaySeconds - targetDelaySeconds) / (speed - 1)`. Clamp actual hold duration to available lag headroom; `headroom = max(0, maxDelay - currentDelay - safetyMargin)`. Maintain history capacity greater than max delay + source/selection/scheduling margin (at least 1–2 source frames plus 125 ms selection margin for defaults; enlarge or lower cap for larger settings). Use measured timestamps, not frame-count arithmetic. If configured combinations violate capacity or recovery duration, clamp effective values and surface diagnostics; don't silently grow memory. A very low speed above 1.0 may require a longer recovery; prevent repeated freezes until recovery and cooldown complete. Do not skip the pre-motion event by reading the newest texture after hold.

### 3.3 Implementation sketch

- Ingest camera frame + monotonic timestamp + its own camera transform/pose; convert the current external camera texture to an owned GPU texture/other retained frame before the next camera update. A `SurfaceTexture` updates to the most recent image and does not itself preserve historical textures [R8]. Use preallocated reusable slots and fences/reference counts to prevent overwrite while rendering. If incoming data is already YUV in existing pipeline, use compact retained buffers where efficient. Do not read full-resolution pixels to CPU on every frame or create textures per tick.
- Maintain a monotonic source playhead separate from wall/delivery clock. The selected frame is the latest retained source frame at or before the playhead. At 8 fps choose a pose every 125 ms of presentation time, holding until the next selection tick; normal cursor advances 125 ms per tick, 1.5x cursor advances 187.5 ms per tick. A hold advances the cursor by zero. During catch-up quantize selection, not the continuous cursor. At hold start explicitly latch the last displayed pre-motion sample, and pin it until release. Do not rewind the playhead. Clamp cursor at the newest available source timestamp minus safe headroom; if it reaches target delay during a catch-up tick, switch to 1x for the remainder rather than jumping or overshooting.
- For playback source time, normalize source timestamps against a common monotonic session timebase. Camera/sensor/audio timestamps may have different origins; verify camera timestamp source, mapping and drift. On non-monotonic source/reset, clear ring, pose and motion state together; do not reuse a stale frame. Use a separate monotonic output timeline.
- During capture hold, keep camera sampling, luma analysis, wall/UI rendering and encoding alive. Hold camera pose and grain seed (see §5) rather than stopping the GPU/camera thread. Prevent blank output when source stalls. Use timeout/recovery behavior rather than waiting indefinitely for a frame.
- Motion onset: low-resolution luma (e.g. 160x90, orientation/aspect adjusted) difference or sparse feature flow; compensate global translation/rotation with existing pose and/or robust dominant-flow fit. Exclude overlay/UI, normalize brightness changes and use valid interior scene only. Estimate residual local motion score with robust thresholds (e.g. rolling stationary median + 4 MAD to trigger, +2 MAD to rearm; calibrate a nonzero floor; require 2–3 consecutive samples or comparable duration). Look ahead on incoming timestamped motion events while output remains delayed; trigger only if a pre-onset displayed sample is still available, otherwise skip the anticipation event. Suppress auto-trigger during focus hunt, exposure jumps, camera motion, fast phone movement, gallery transitions, and tracking loss. Always allow manual disable. Optional lab-only test trigger to exercise deterministic events.
- On large phone motion mid-hold, end the freeze and recover to baseline in a bounded manner; do not re-enter HOLD until lag is recovered and quiet interval is satisfied. If lag cap exceeded or ring pressure is unsafe, choose a bounded forward resync with diagnostics; never silently delete the active pinned frame or let latency grow. Under load degrade hold/catch-up before compromising capture or the selected 8 fps aesthetic. Keep input and output frame sequence IDs visible in debug mode.

```text
# pseudocode on each presentation tick (units consistently seconds)
if !ready: warm up or use existing safe direct preview
else:
  delay = latestSourceTime - playhead
  if state == NORMAL and eventBeforeDisplay and quietRearmed and headroomOK:
      pin lastDisplayedPreMotionSample
      state = HOLD; holdUntil = now + effectiveHold
  advance playhead using piecewise wall-time intervals:
      HOLD: rate=0 until holdUntil, then CATCH_UP
      CATCH_UP: rate=burstSpeed until targetDelay, then NORMAL
      NORMAL: rate=1 with small bounded clock corrections
  cap advancement at safe available live edge; enter recovery on faults
  on unique-sample tick: select retained timestamp <= playhead (or pinned sample)
  on every delivery tick: composite held/selected camera sample; output with next PTS
```

The last camera sample may lag the continuous playhead by up to one 125 ms selection interval, plus camera frame granularity. Distinguish cursor lag from visible camera-sample age in diagnostics. In normal operation selected-frame timestamps are nondecreasing; repeated timestamps are expected during hold. Render counts, unique camera selections, capture fps, encoded fps, event count, lag and buffer occupancy are separate metrics.

### 3.4 Audio, video and live/export behavior

Keep existing voice/pitch controls and presets. Provide an audio policy explicitly rather than accidentally desyncing lip motion. Recommended order:

1. Video-only recordings or users with audio disabled: simplest; no audio work needed.
2. Synced audio mode (target for final release): buffer PCM against the same source timebase as video, map audio onto the output timeline using the playhead segments, fade/hold ambience or silence during the freeze (no repeated speech stutter), pitch-preserving time compression for catch-up, then apply existing voice-effect chain in a verified order. Android Media3's Sonic processor has separate speed/pitch settings and drain/flush requirements [R9]; reuse a suitable existing DSP or evaluate this only if transitions are continuous and sync holds. Do not simply call setSpeed every frame. Account for DSP latency. Keep existing audio permissions and local handling.
3. Immediate mic audio mode (optional): keep natural live audio/voice FX without retiming, but explicitly label that picture is delayed and may not match lips. Don't silently present it as synchronized. If synced DSP is not ready, ship the temporal mode as opt-in with muted capture or clearly labeled unsynced audio, keeping the previous recording mode available.

Preview, saved photos, recorded videos and any existing local live-output surface use the same composite and current settings. For recording, preserve monotonic media presentation timestamps at the delivery cadence, not the selected source timestamps (which deliberately repeat/jump). Existing encoder architecture should reuse its input surface; MediaCodec/Grafika demonstrate EGL timestamped surface submission [R10, R11]. Maintain audio timestamps on the same output clock. Save only valid finalized output on stop; define exact record start/stop semantics: shown preview moment at press starts the recording, stop ends at shown moment; do not export buffered future/unseen frames by default. Preserve gallery thumbnails/durations and album data. Photo should capture the currently presented image/pose, not a newer ungraded camera frame. Existing live streaming integration, if any, must get the composite stream; this patch does not create a virtual camera or imply TikTok can ingest an arbitrary Android camera preview.

### 3.5 Resource limits

At 720×1280 RGBA8 a retained frame is about 3.52 MiB. A 0.65 s history at 30 fps needs ~20 frames before extra working slots: ~70 MiB; 22 slots ~77 MiB, excluding the renderer, camera, encoder and audio. Compact 8-bit YUV420 is ~1.32 MiB/frame (~29 MiB for 22, before stride/padding/import overhead). Budget actual driver allocations; don't assume all buffers are free or that YUV import is supported. Set an explicit history cap (start around 0.65 s and max ~22 owned 720p slots if measured budget permits; adjust slot count for measured input fps and in-flight fences, degrade gracefully). At higher resolutions allocate based on byte budget, not just time. Start with existing Balanced resolution. Keep retained audio bounded. Disable anticipation or lower ring resolution if required by memory/thermal constraints while preserving baseline eight-pose motion; expose fallback, do not silently change user-selected look.

## 4. Build D — Contextual material colors, no new main buttons

The existing `Strip` button should stop rotating the outer light-strip color in its primary action. It now rotates colors of the *currently selected physical container*. Keep existing button position/size/icon style; change accessible label and visible short label to `Color` or `Material` so behavior is clear. The existing outer Frame button keeps its established behavior, and the existing frame/container selector remains available. If container selection is currently bound to Strip, move that selector to the existing settings/frame picker and preserve its functionality. Do not add another main-toolbar button. Preserve original strip lighting code, including its off state and any saved style; relocate that option to existing customization settings (not a new toolbar).

| Material | Recolor | Preserve unchanged |
|---|---|---|
| Dollhouse / Barbie | pink molded plastic surface, through alternative palettes | seam/hinge detail, highlights, texture, opening alpha |
| Birdhouse / wood | stain or paint on the wood | grain, cracks, nail/peg hardware unless specifically authored as recolorable |
| Mason jar | gingham fabric pattern colors | metal ring, frayed edge alpha, fabric pattern structure |
| Cardboard | duct-tape material | cardboard brown/fibers and cutout geometry |

Use per-material authored masks and palette data rather than blanket hue shifting the entire render. For color masks preserve luminance/shading, specular response, fabric pattern contrast and edge alpha; keep footage and outer app shell untouched. Make palette choices deterministic, with original asset color first, a small set of distinct alternatives per asset and optional custom color in existing settings. Palette suggestions are implementation defaults, not final art direction. Use stable asset IDs and store palette index/custom color per container. Frame switches restore each frame's last color. Provide an original/reset option. Gallery/photo/video show the chosen material as captured, not recolored retroactively. Monochrome mode must not erase saved color choices; switching back restores them. Existing strip animation remains separately configurable. If a mask or overscan artwork is missing, keep original safe rendering and report it, rather than pretending color bleed or cropped edges are fixed.

## 5. Build E — Preserve and intensify the cinematic look

### 5.1 Exact visible settings (reference)

| Existing control | Reference value from screenshots |
|---|---:|
| Intensity (0 = bypass) | 1.00 |
| Focus Y | 0.80 |
| Band width | 0.40 |
| Feather | 0.38 |
| Top blur | 0.75 |
| Bottom blur | 0.85 |
| Blur radius | 41.30 px |
| Angle | -0.36° |
| Sharpness | 0.18 |
| Warmth (negative = cooler) | -0.12 |
| Tint (negative = green) | -0.09 |
| Vibrance | 0.52 |
| Highlight roll-off | 0.44 |
| Film grain | 1.00 (current visible maximum) |
| Grain size | 4.00 px (current visible maximum) |

The focus band is a user-adjustable position, not a required target for every subject. Keep drag-to-focus behavior and guide toggle. Confirm original parameter units and coordinate orientation before porting. Preserve all visible values above in a named `Strong Miniature — Reference` preset (grain=1.0). Make the stronger look the new factory option for new installs or explicit reset; do not overwrite existing saved profiles on upgrade. Keep the strong miniature color grade across every container palette. Unshown saturation, contrast, brightness and exposure values must be read from current active preset/source before patching. The user asked for the same tint/saturation look as standard; the exact saturation is not visible. Preserve it if recoverable. If no value is recoverable, document that and use a clearly labeled provisional saturation multiplier of 1.20 only if 1.0 is neutral in the actual pipeline (adjust mapping for signed/other units); A/B on the provided visual reference. Retain existing warmth/tint slider ranges, expanding only if confirmed desired; do not infer range endpoints from a single slider screenshot. Vibrance and saturation are independent. Do not auto-white-balance the artistic grade away or double-apply vibrance with a new saturation boost. Preserve existing camera AE/AWB behavior unless specifically needed for stability.

### 5.2 Heavy film grain

Realistic film-grain effects use coherent noise with independent strength, particle size and a luminance-dependent response [R12]. Here an exaggerated amount is an artistic goal. Extend current grain control from 0–1.0 to 0–3.0 (default 1.75 in `Strong Miniature`, reference 1.00, maximum 3.00); optional experimental 0–4 range only after preview/encode quality evaluation. Grain size remains 4 px by default, extend range to 1–8 px while preserving 0 if it had a meaningful legacy mapping. Scale nominal size with render short side (720 px reference). Keep the exact legacy shader output at 1.0 and for existing 0–1 presets if practical; remove hidden `clamp(amount,0,1)` only where it blocks strength above 1 and rework post-tone response carefully. Use amplitude mapping that continues to increase visibly above 1; don't just change slider label. Use luminance-aware headroom (e.g. stronger in midtones, softer in highlights/shadows), bounded output and monitor clipped pixel count. Prefer fine/coherent grayscale texture or existing filmic noise, not colored digital speckle unless user chooses it. Do not confuse noise grain with pixelation/resolution reduction.

Default grain seed advances on selected camera-pose changes, not every UI redraw, to maintain stop-motion hold appearance; no flashing grain on repeated poses. Optional `Living grain` mode may update at delivery cadence for a film-projector look. Apply grain to camera and physical interior for cohesive captured image, with lower optional material grain response to preserve product texture; never grain app controls. Maintain legacy camera-only grain behavior for existing saved look if required by compatibility. Do not generate fresh random noise separately for preview and encoder; derive seed deterministically from session and selected frame ID, persist the exact composite for still capture. Test heavy grain in encoded video at existing bitrates; higher entropy may require bitrate tuning if current encoder supports it, or reduce grain under explicit performance fallback with a visible setting/status rather than silently erasing the look. No sudden strobing.

### 5.3 Black and white

Add a toggle or look choice inside the existing Look settings, not a main toolbar control. Default off. `Black & White` converts the whole inside-portal captured composite (camera + material, not outer app UI/strip) to monochrome, retaining focus/edge blur, wall shading and strong grain. Optional `Camera only` monochrome scope can retain colorful material, if straightforward. Use luminance conversion in the existing working color space (linear Rec.709/sRGB primaries example `Y = dot(linearRGB, vec3(0.2126, 0.7152, 0.0722))`, then RGB=Y, followed by appropriate display encoding); if the pipeline works in a different color space adapt coefficients/transfer. Preserve highlights and tonal separation. Apply monochrome after any intentional grading and before final monochrome grain; avoid double gamma conversion and colored grain. Do not overwrite warmth, tint, vibrance, saturation or palette settings when toggling. Restore exact previous color settings when off. Preview, photo and video must match; gallery records retain baked look.

## 6. Build F — Menu safe areas and spacing

Android edge-to-edge layouts can put app controls under system bars; use correct runtime insets and protect interactive content [R13–R15]. Gallery screenshot shows a concrete overlap, not merely an aesthetic issue. Keep starfield/flight viewport drawing edge-to-edge if desired, but inset its interactive header and bottom interaction region. Do not hardcode screenshot-derived pixels or device status-bar heights. Avoid applying padding twice if parent already consumes insets.

- For native Compose, apply `WindowInsets.safeDrawing` or appropriate union via `windowInsetsPadding`/Scaffold to the gallery header and controls; for Views use `WindowInsetsCompat` system bars + display cutout insets and appropriate gesture/IME handling; for a web-based UI only if existing stack uses it, map Android host insets or CSS `env(safe-area-inset-*)` if verified reliable. Do not introduce Compose solely for this. Keep content frame aligned to current viewport.
- Gallery compact header: first row `Close | Album title and count | Home` (title uses remaining width, ellipsis only where needed, album rename accessible); second row `Sort (Oldest/Newest)`, optionally aligned to trailing edge. On sufficient width allow single row with proper minimum spacing. Preserve Home and sort behavior and album count, and ensure header doesn't obstruct flight controls/cards. Keep sort stable and preserve scroll/flight position through layout changes where possible. Background may extend under status bar; interactive controls must not.
- Settings: keep current Look/Motion/Voice/other existing tabs; ensure `Close` remains reachable. Use horizontally scrolling tab group with a visible scroll affordance or responsive wrap; never leave a clipped trailing button without a way to scroll to it. Give slider labels and values enough vertical space, keep controls in a height-bounded vertically scrollable panel, reserve camera preview area as practical, protect navigation/gesture insets. Keep existing ability to drag focus band in visible camera area and maintain touch dispatch separation from sliders. Put additional depth/look controls into existing subpanels or collapsible groups, not permanent overlays.
- Target at least 48 dp touch areas [R15] and ~8 dp gaps when possible; keep text scalable, allow content to reflow at compact widths and font scale, accessible content descriptions, and system status/nav icons readable. Test the exact Pixel portrait layout plus 320/360/412 dp widths, landscape if supported, font scale 1.0 and 1.3–1.5, gesture and 3-button navigation, display cutouts, keyboard during album rename. The physical screenshot dimensions (684×1536) are not dp.
- Existing main camera toolbar keeps Frame, contextual Color (formerly Strip), Photo, Record, Gallery. Guides and diagnostic HUD remain togglable; clean mode and captured media must not include diagnostic text or yellow guides unless an existing explicit debug-export option demands it.

## 7. Integration order and release gates

Do not start a parallel rewrite. First commit a baseline snapshot/branch from the actual current working source, identify previous changes, read repo build instructions and record existing install/version code. Trace rendering and encoder paths, actual asset list and preset persistence. Preserve current working media and verify baseline record/photo/gallery. Use the repo's normal branch, build, signing and distribution conventions; do not invent repo paths or replace the publicly hosted APK without explicit release authorization. Deliver a local/test APK and change report for review.

| Gate | Scope | Required proof before proceeding |
|---|---|---|
| A0 | Baseline and trace | Existing app builds, sample camera/record/photo/gallery works; log current scales, source/preview/encoder rates and presets. Inventory cropped/overscan/masks and existing UI inset handling. |
| A1 | Independent zoom | Debug layer toggles and trace show fixed outer frame, distinct scale curves, 100 ms background delay, background ends later. Neutral cropped art exact; no gaps at extremes. |
| B | Depth and AR | Shape-aware masks, walls and shadows for all available containers. Slow tilt and lateral movement show correct near/far response; no stretched borders, mask holes, double parallax or harsh black halo. Stable readiness/fallback. |
| C1 | Temporal baseline | Extreme selects ~8 unique frames/s from recorded deterministic motion test, delivery stays at chosen stable cadence. Existing 15 fps/other modes unaffected. |
| C2 | Hold + catch-up | Timestamp tests demonstrate true 0x hold followed by 1.5x source progression and return to baseline; no fake fast-forward by frame skipping alone. Bounded buffer, no increasing lag. |
| C3 | Capture and audio | Preview/photo/encoder share effect; monotonic PTS, audio policy explicit, synced path meets AV tolerance or experimental mode labeled. Existing voice/pitch modes and gallery unaffected. |
| D/E | Material + grading | Palette masks don't recolor camera; per-container state persists; reference values correct; heavy grain visibly above 1; black-and-white restore exact prior state. |
| F | UI | Status-bar/header overlap gone, tabs accessible, 48dp controls and existing flight experience works. |
| G | Regression and packaging | On-device camera thermal/performance run, lifecycle and media tests, build version and reproducible evidence, candidate APK path/hash. |

UI safe-area corrections and grade preset changes may land as independent small commits before GPU features, but do not merge competing renderer changes or bypass gates. Feature flags recommended: depth layers, temporal anticipation, palette recolor, extended grade. Ensure a working fallback and reversible migration for each. Version settings schema (additive; legacy fields read unchanged). New factory defaults apply only to new install/explicit preset or reset. Store existing custom profiles intact.

## 8. Acceptance tests (coding-agent checklist)

Use deterministic prerecorded synthetic fixtures for objective time/scale math and actual device footage for perception. Store test capture metadata with before/after clips; never add user recordings to a public repo. The numeric targets below are proposed release targets, subject to actual device profiling; report any failed target with measured results instead of claiming success.

### Visual / depth

- [ ] Replay the same dog/room or equivalent controlled fixture through old coupled zoom and new independent zoom. A/B clip shows background landmark shrinking relative to near rim (reference relative-scale target ~24% reduction, subject to safe camera coverage). Neutral final crop matches reference asset; show a log of requested/effective transforms.
- [ ] Phone side-to-side, up/down, rotate and return to neutral. Every container with available artwork reveals the expected side wall and keeps source image coverage; no transparent slivers, mirrored edge smear or black outside source. Include extreme zoom + tilt combination. Show shadow with and without depth.
- [ ] Dollhouse shape-specific shadow; jar circle remains curved/cropped with corner gingham; tape/wood shape fidelity. Foreground edge softness persists after zoom; focus band still movable. Visual tests in bright/dim rooms and high/downward viewing angle.
- [ ] No whole-image blur at steady state except requested effect; readiness has fallback. Capture output matches clean preview without controls/guides/HUD.

### Temporal / performance

- [ ] Deterministic timestamp fixture: 30 fps capture, 24 fps delivery, 8 unique selections/sec outside holds over 10 seconds (allow one endpoint/sample-count boundary). Each normal 24 fps pose appears for ~3 output frames. With 30 fps delivery use correct fractional repeats, not cumulative error.
- [ ] Movement onset fixture holds actual last pre-motion sample ~250 ms (±1 delivery frame) then source clock advances at ~1.5x for ~500 ms (±1 delivery frame at default continuous clock, excluding documented cap/ramp). Example 400 ms cursor delay returns to ~150 ms ± one source frame. Log cursor lag separately from selected-frame age. Encoded source progression proves speed independent of sparse cadence. No reverse timestamps or future frame requests.
- [ ] Static scene, camera shake, autofocus/exposure pulse and subject-only motion test. Camera motion does not repeatedly trigger holds; local qualifying motion does. Continuous movement doesn't create runaway backlog. 30+ repeated motion events over multiple minutes maintain bounded delay/occupancy; low buffer or camera restart safely recovers.
- [ ] Camera preview remains responsive and stable at 720×1280 Balanced on actual Pixel; measure 10-minute capture, GPU pass time, p50/p95 frame time, actual source/encoder fps, missed delivery deadlines, temperature/thermal throttling, RSS/GPU memory, active ring slot count, and camera-sample age. Aim p95 render + submission within chosen delivery frame budget (41.7 ms at 24 fps; tighter if existing output faster) without unbounded allocations. Default cursor lag <=450 ms outside transient recovery; visible source age additionally includes selection/ingest/processing/display latency. Report measured end-to-end latency with an external timer/LED test, not just playhead math. Existing direct mode remains available.
- [ ] Record, stop, play, seek, gallery thumbnail/duration, photo capture, orientation/lifecycle, camera switch and app pause/resume; no corrupt output or lost previous media. Verify timestamp monotonicity and actual fps in encoded file. Audio on/off and existing voice FX. For synced audio, target ≤80 ms measured AV alignment on flash/clap fixtures outside deliberate silent anticipation; verify no cumulative drift, clicks or distorted voice beyond chosen effect. If not met, keep explicit audio limitation and previous mode available.

### UI / state / look

- [ ] Color button cycles only chosen material; camera/outer UI not affected. Switching materials restores respective colors and original strip settings remain reachable. Persist through restart. Missing asset masks listed explicitly.
- [ ] Named reference look matches all screenshot values; stronger look starts grain 1.75/size 4.0, range reaches 3.0 and encoded output shows increased grain. At 1.0 legacy look matches A/B. Grain does not animate unpredictably across held poses; extreme values don't create objectionable clipping or encoder artifacts. Confirm exact existing saturation if recoverable; otherwise label provisional setting.
- [ ] Black & white covers captured interior; no colored grain; outer UI unchanged; color mode toggling restores values and material palette. Check preview/photo/video consistency.
- [ ] Gallery close/title/count/Oldest/Home and settings tabs are visible and usable below system bars at tested sizes/font scales. Album rename/keyboard works; flight can still navigate and open photos/videos. Main toolbar remains five buttons. No lost control access or media data.

## 9. Research references (implementation guidance, not a dependency list)

- [R1] MIT CSAIL computational photography text, perspective and dolly zoom: https://people.csail.mit.edu/fredo/comp-photo-book/02-fundamentals-02-pinhole-image-formation-and-linear-perspective.html — near/far size relationship changes with viewpoint, not uniform zoom alone.
- [R2] Adobe, tilt-shift creative focus: https://www.adobe.com/creativecloud/photography/technique/tilt-shift.html — shallow focus emulates macro miniature photography.
- [R3] Adobe Premiere, miniature video: https://helpx.adobe.com/sk/premiere-pro/how-to/tilt-shift-miniature-effect.html — feathered focus mask, image coverage, and sped-up footage. This is offline reference, not a live algorithm.
- [R4] ARCore Depth: https://developers.google.com/ar/develop/depth — optional depth from motion and limitations.
- [R5] ARCore Android session: https://developers.google.com/ar/develop/java/session-config — camera frames and device pose; only adopt if compatible with current camera lifecycle.
- [R6] Stop Motion Database, on twos: https://stopmotiondatabase.com/wiki/on-twos/ — separate unique poses from delivery fps; use eight poses at 24 fps as a deliberate on-threes variant. Also animation timing principles: https://dsourcechallenge.org/dsource/tool/animation_tool/timing-and-spacing.html
- [R7] Android Media3 live streaming: https://developer.android.com/media/media3/exoplayer/live-streaming — analogous bounded live offset/speed adjustment, not a requirement to use ExoPlayer.
- [R8] Android SurfaceTexture API: https://developer.android.com/reference/android/graphics/SurfaceTexture — texture update, capture timestamps and frame skipping; AOSP architecture: https://source.android.com/docs/core/graphics/arch-st
- [R9] Android Media3 SonicAudioProcessor: https://developer.android.com/reference/androidx/media3/common/audio/SonicAudioProcessor — speed/pitch separately, buffering and transition requirements.
- [R10] Android MediaCodec: https://developer.android.com/reference/android/media/MediaCodec — surface/timestamp semantics.
- [R11] Google Grafika texture encoder example: https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/TextureMovieEncoder.java — example EGL encoder surface and PTS submission. Reference only; archived example, adapt to current code and licenses.
- [R12] Unity film grain documentation: https://docs.unity.com/en-us/engine/6000.5/manual/post-processing-and-full-screen-effects/urp/effect-list/film-grain — grain type, intensity and luminance response. Also https://docs.unity.cn/Packages/com.unity.postprocessing%403.5/manual/Grain.html for independent size. No Unity migration is proposed.
- [R13] Android edge-to-edge setup: https://developer.android.com/develop/ui/compose/system/setup-e2e
- [R14] Android Views edge-to-edge: https://developer.android.com/develop/ui/views/layout/edge-to-edge ; Compose insets: https://developer.android.com/develop/ui/compose/system/insets-ui
- [R15] Android accessibility touch targets: https://developer.android.com/guide/topics/ui/accessibility/apps

## 10. Copy/paste coding-agent instruction

> Implement this document as an additive patch against the current working Little Boyfriend Android app, not a rebuild. Read the repo and identify the actual renderer, camera/encoder architecture, current coupled zoom, existing asset crop/overscan and aperture masks, tracking source, settings persistence, voice chain, gallery layout and main toolbar handlers. Record baseline behavior and build state. Keep all existing successful features and local media intact. Do not introduce new main-toolbar buttons or a second camera session. Implement independent foreground/background depth transforms and persistent shape-aware wall shadow, vignette and optical blur first. Preserve the exact existing neutral crops and use available uncropped art for bounded parallax. Implement a real timestamped 8-unique-fps motion scheduler with pre-motion anticipation hold and 1.5x buffered catch-up, maintaining monotonic encoder PTS and bounded latency; handle audio sync explicitly. Change Strip's primary tap to cycle current material colors while relocating old strip behavior into existing settings. Preserve screenshot reference values, extend film grain above 1.0, add black-and-white mode, and correct gallery/settings safe-area layout. Keep legacy custom presets and original 8 fps mode. Use feature flags and small reversible commits, test each gate, and deliver a candidate APK plus a Markdown report listing real file paths/symbols changed, source commit/build version, actual measured fps/lag/memory/audio alignment, before/after screenshots or clips, outstanding asset or device blockers, and acceptance failures. Do not claim tests or live-platform compatibility without verification. If a required asset, source feature or dependency is absent, preserve current working behavior, state the gap and implement the safest available subset. Do not overwrite the published APK until release approval.


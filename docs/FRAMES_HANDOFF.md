# Little Boyfriend — Immersive Physical Frames + Internal Tilt-Shift

**Coding-agent build handoff | 24 November 2026**

## 0. Objective and scope

Replace the current generic outer blurred border with four interchangeable photographic foreground frames: pink dollhouse, wooden birdhouse, gingham mason jar, and duct-taped cardboard box. The user should feel that the phone is an optical window into a real miniature environment, not that a decorative sticker is covering a normal camera.

**Non-negotiable:** the existing live tilt-shift effect must remain active inside the opening of every frame. The near-field frame blur is an additional, independently controlled optical effect. Never replace the existing miniature shader with a simple blurred frame, and never blur the entire composited screen.

This is an additive update to the Little Boyfriend Android app, reusing the Coach MYR5-style app frame/control plumbing already requested for the project. The previous build direction includes a curved-glass focus transition, color and light-strip cycling, photo and video capture, gallery, and motion-aware live miniature processing. Preserve these features and any existing audio pitch control, gallery/flight-space work, recording cadence and sensor behavior; do not make an unrelated rewrite. Retain the existing default capture/export behavior unless a deliberate change is approved.

The eight supplied PNGs were inspected for dimensions and alpha. The application repository and current APK were not inspected in preparing this handoff. Component names and parameter values below are proposed contracts, not claims about existing implementation.

## 1. Source asset register

Copy the original eight PNGs into a source-art directory, preserve them unmodified, and generate runtime variants into a separate directory. Locate the files by exact filename in the attachments or owner-supplied asset folder; the coding agent must not assume the ChatGPT sandbox is available on its machine.

| Frame ID | Full composition (all five controls visible) | Tall / cropped composition | Opening |
|---|---|---|---|
| `dollhouse` | `7324.png` — 941 × 1672, RGBA | `7342.png` — 684 × 1536, RGB | Pink, perspective-tapered window with right-hand hinges and open shutter |
| `birdhouse` | `7328.png` — 941 × 1671, RGBA | `7341.png` — 684 × 1536, RGB | Oval wooden entrance, side seed trays, peg below opening |
| `mason_jar` | `7332.png` — 941 × 1672, RGBA | `7340.png` — 684 × 1536, RGB | Frayed gingham opening, metal rim; tall version crops left/right arc offscreen |
| `cardboard_box` | `7338.png` — 864 × 1536, RGB | `7339.png` — 684 × 1536, RGB | Rounded rectangular opening surrounded by silver duct tape; tall version shows top/bottom edges only |

### Asset inspection findings

- The three RGBA full compositions have a genuinely transparent central area. However, the visible art is largely alpha 252–253 rather than exactly 255, and some boundary pixels have colored remnants. Inspect and clean the alpha before use. Preserve real partial coverage along the aperture, especially the gingham fibers, while removing accidental holes, colored fringe and unintended global transparency. Do not blindly threshold all alpha.
- All four tall images and the full cardboard composition are opaque RGB. Their black or charcoal opening is not transparency. Create an explicit per-image aperture mask. The cardboard center is textured charcoal (center RGB approximately 24/24/24), so exact-black keying cannot solve it.
- The tall pink, wood and jar renders have some outer controls clipped; the tall cardboard render has no controls at all. These are viewport art references/variants, not standalone drop-in UI screens. Use full compositions as the source of complete controls, and independently place a crisp control strip. Do not stretch a tall screenshot to make the missing buttons appear.
- Preserve the original visual distinctions: pink plastic and hinges/flowers; wooden seed trays and peg; woven gingham with torn threads and metal; corrugated cardboard and wrinkled tape. The black areas are only placeholders for the live view.

### Runtime asset contract (suggested)

```
assets/immersive_frames/
  source/                          # the original eight PNGs, or separate source-art archive
  dollhouse/
    full/frame.webp                # lossless alpha-bearing WebP or PNG
    full/aperture.png              # single-channel mask; white = scene visible
    full/controls.webp             # crisp artwork, if separated from frame
    full/layout.json
    tall/frame.webp
    tall/aperture.png
    tall/layout.json
  birdhouse/...
  mason_jar/...
  cardboard_box/...
  manifest.json
```

Optional generated layers: static near-field blur texture(s), edge-shadow mask, subtle glass highlights. Keep controls in a separate asset or render them using the existing UI system with matching themed material. Remove or cover baked control art with a clean material plate to avoid duplicate icons. If the repository uses another asset structure, follow that structure.

Each layout stores source dimensions, aperture bounds, safe focal-band reference, frame/control placement, fit policy, and version/checksum. Store all coordinates normalized to the corresponding source art; calibrate from the actual pixels rather than assuming identical cutouts. For tall variants without full buttons, derive a separate bottom control strip from the full design and reserve the necessary screen space. If that cannot be made cleanly, use the full variant with fitted layout rather than showing clipped or duplicated buttons.

### Mask preparation and QA

1. For RGBA, extract the central aperture from existing alpha; make its inverse and any independent exterior transparency explicit. Identify the center-connected opening separately from outside corners. Preserve true frayed edge detail with a soft coverage mask.
2. For opaque RGB, manually trace or semi-automatically segment the center-connected opening, then inspect it at full resolution. Treat actual image edges crossed by the opening as intentional. Never globally chroma-key black or dark tones (seeds, shadows, cardboard texture, symbols must survive).
3. Produce a complementary foreground alpha and aperture matte with consistent anti-aliasing and premultiplied-alpha handling; remove dark/RGB color contamination from partially covered pixels. Keep black placeholder pixels from entering the foreground texture or blur pass.
4. Composite over white, black, saturated colors, checkerboard and a real camera sample. Check frayed fibers, hinges, aperture corners and outlines at 1:1 and device scale. No black line, halo, extra holes, transparent background bleed through opaque material, or leftover black center. Use the same transformation for aperture, foreground and any glass mask.

## 2. Rendering architecture — two independent depths

Use the current camera/render pipeline and insert a lightweight frame compositor; do not start a second camera or a parallel recording system.

```
Existing camera + motion state
    -> existing camera sampling / frame cadence / crop
    -> existing curved-glass warp and color processing (retain current order where proven)
    -> existing internal tilt-shift (aperture-aware UVs)
    -> temporary startup focus blur / zoom on scene only
    -> aperture-aware scene + optional restrained edge shadow
    -> independent near-field frame art / blur
    -> sharp bottom controls + status indicators + system UI
```

The diagram is a logical ownership order, not a requirement to reorder working shaders. Apply the glass warp to scene coordinates and the internal tilt-shift in the intended final aperture coordinate space. If the current rendering order produces the approved result, keep it and adapt the transforms consistently. Avoid multiple scene resamplings when possible.

**Layer A — live miniature scene.** Preserve the current tilt-shift focus center, band width, gradients, upper/lower blur strength, color grading, existing motion/stop-motion cadence and existing motion-driven changes. Measure the current build before modification. Convert the current focal-band coordinates to the aperture's visible bounds rather than treating the complete screen (including the thick frame and controls) as the scene. Do not make the blur radial in the scene merely because the aperture is circular/oval. The scene stays sharp in its focal band; blur ramps above and below. If existing focus tracking or orientation logic shifts the band, preserve its behavior. Sample the full camera image beyond the aperture when calculating blur, then mask/composite afterward. Do not blur a black-filled, already-clipped scene.

**Layer B — near-field physical frame.** The art is a foreground object almost against the lens. Add an independent soft optical defocus, strongest toward the closest outer edges and restrained along the opening to preserve its silhouette. Keep a textured, recognizable frame: not a smeared color wash. Preserve metallic shine, pink highlights, wood grain, and tape/fabric character. For the opening edge, allow a soft, narrow transition into the live scene, not a thick artificial vignette. Use a foreground-only distance/blur profile or precomputed blur variants and an independent coverage matte. Blur RGB and coverage consistently in premultiplied space; do not blur transparent black RGB as if it were real art. Extend the live scene underneath the softened edge so it is never composited against a black gap. A suitable composition is foreground premultiplied RGB plus live scene RGB × (1 − foreground alpha), with the aperture/coverage policy defining which scene is visible. Do not apply a second unrelated hard mask after soft compositing and cut away its edge. Keep any explicit exterior/background policy separate from the aperture.

**Layer C — functional UI.** Controls must remain crisp, full-size, touchable and distinct from the defocused art. Apply no camera blur, glass warp or stop-motion cadence to the interactive layer. Bind the five visuals to actual existing actions (see §4). Separate the button material/plate from the blurred foreground if necessary. Preserve accessibility semantics, focus and minimum touch targets (target at least 48dp). Use existing safe-inset handling. Keep control positions consistent across themes even if their visual art differs.

### Suggested initial tuning, not changes to existing tilt-shift defaults

| Parameter | Starting point |
|---|---|
| `frameBlurEnabled` | true |
| `frameBlurOuterSigma` | 0.8–1.8% of viewport width (at 1080px: roughly 9–19px) |
| `frameBlurInnerSigma` | 0.2–0.6% of viewport width |
| `apertureEdgeSoftness` | 0.15–0.5% of viewport width, calibrated per mask; retain frayed threads |
| `frameBlurStrength` | 1.0; developer adjustable 0–2 |
| `internalTiltShift` | current approved behavior, enabled by default |
| `startupBlur` | reuse existing design/implementation or tune separately |
| `controlBlur` | zero |

Use sigma in device-independent normalized units mapped to render resolution, not hard-coded device pixels. Clamp practical limits on the actual GPU. Treat all proposed values as initial visual tuning. Frame blur should not alter scene blur radius, focal plane, exposure or recording frame rate. Provide independent developer switches for frame blur, internal tilt-shift, glass optics and edge shadow to aid comparisons.

## 3. Optical startup and frame switching

Retain the previously requested illusion: on opening the app, the user sees a physically framed but initially out-of-focus tiny world. The controls remain sharp. The app waits for the camera image, shader/texture readiness, and any actually required surrounding-scene/motion data. Do not introduce a dependency on an unimplemented spatial reconstruction system; use available signals and a bounded fallback.

```
LOAD_ASSETS -> WAIT_FOR_VALID_SCENE -> FOCUS_IN -> LIVE
                    |                  |
                    +-> fallback/retry <-+ if camera fails
LIVE -> FRAME_CHANGE -> LIVE
```

- Show the physical frame immediately once decoded; use a fallback shell if decoding fails.
- Keep the live image heavily blurred until the first usable scene and required current pipeline state are ready; never show stale camera imagery or an unmasked feed. Permission denial/error must show a useful message and retry path, not indefinite blur.
- Reuse the curved-glass focus sequence: ease the scene from a slight zoom-in (e.g. 1.04–1.10× if no existing value) to its normal framing while fading the temporary blur. A 350–650ms transition is a proposed tuning range; do not force fixed artificial delay. The internal tilt-shift remains on after the startup blur reaches zero. Preserve the near-field frame blur throughout.
- Switching themes must not restart the camera, recording, motion sensors, or live scene. Decode/cache the next frame and mask, then atomically swap them as a matched pair; optionally crossfade two complete, correctly masked composites briefly. Never reveal black or unmasked areas during a swap. For a simple first version, use an atomic swap instead of an expensive animation.
- Persist chosen frame, use the last selected on next launch, and keep existing app preferences intact. Suggested first-launch default: pink dollhouse unless product owner requests another.

## 4. Frame selection and controls

Add frame selection without taking over an existing feature. Proposed default: a long press on the existing palette button opens a four-theme picker; also expose an explicit accessible “Change frame” action in existing settings or a small themed menu so discovery does not depend on a gesture. A normal tap must still perform its existing color-cycling action. Do not use swipe gestures that conflict with the live camera/flight controls.

Retain the five bottom controls, in order:

| Button | Action |
|---|---|
| Palette | Existing color cycle; separate long-press/menu opens frame selection |
| Sun/light | Existing light strip cycle, retaining actual current functionality |
| Camera | Existing photo capture |
| Video | Existing start/stop recording; crisp visible recording state |
| Gallery | Existing local photos/videos and gallery navigation; preserve any connected flight gallery |

Use shared actions and state, not separate click logic per frame. The themed images determine material and icon style but not application behavior. Keep all controls reachable on the target Pixel and typical tall Android screens. Respect existing back behavior, camera permissions, media storage, and any audio settings.

## 5. Layout and media behavior

- Use the 9:16 full compositions as source art and the 684:1536 tall compositions where their intended aperture is better suited. Choose layouts based on actual available viewport aspect ratio and system insets, not only device marketing dimensions. Never stretch x and y independently; preserve photographic proportions.
- Select art/layout atomically and use a single registered transform for all matched assets. Place shared UI in a safe anchored bottom region. If a cropped composition has an opening reaching screen sides, it is fine for the scene to fill those sides; controls must not be cropped with it. Avoid letterboxing inside an aperture unless it is a deliberate product decision.
- Preserve the current app's photo/video export path and gallery folder logic. The viewfinder theme is not automatically burned into all saved media. If the current app already records composited content, keep that behavior and integrate through its existing compositor where appropriate. If it records clean scene content, retain it; optionally add an explicitly separate “include frame” export later. Do not silently change stored media or create a new folder/database format. Confirm and document preview-vs-export behavior before shipping.
- Verify the existing internal tilt-shift/cadence/audio behavior in captured media according to the prior build's contract. If the current recording path bypasses preview processing, document it rather than claiming equivalence; handle a necessary export fix as a separate scoped task.

## 6. Implementation gates (execute in order)

| Gate | Work | Evidence / exit condition |
|---|---|---|
| F0 — Baseline | Inspect current repo, branch, renderer, frame assets, existing camera, focus, controls and capture paths. Record baseline build and reference screenshots/video; preserve current branch and unrelated work. | Reproducible build, known working features and relevant file inventory. No assumptions presented as fact. |
| F1 — Asset prep | Import eight originals. Produce registered masks, themed runtime assets and control layers. Validate alpha/matte at full and tall sizes. | Four frames pass checkerboard/bright/dark compositing; all five controls visible. |
| F2 — One-frame compositor | Implement behind a feature flag with dollhouse first. Preserve live tilt-shift and map it to the aperture. Independent foreground blur, correctly composited glass, crisp UI. | Live view shows two independent optical effects; baseline toggle restores old render. |
| F3 — Four-theme system | Add manifest/layouts, theme picker, persist selection, prewarm resources and swap atomically. | All four frames work on target viewport; no capture/camera restart; all buttons functional. |
| F4 — Transition | Integrate existing focus-ready state and scene-only zoom/defocus; bounded error path. | Cold/warm launch, resume, and permission failure tested; internal tilt-shift remains after focus completes. |
| F5 — Capture and gallery regression | Verify photo/video/audio, playback, gallery folders, existing flight gallery if present, app pause/resume, permission denial and recovery. | No regression from baseline, storage/recording behavior documented; gallery receives expected content. |
| F6 — Performance and delivery | Test on target Pixel or closest available device. Profile GPU, allocations, dropped frames and thermal behavior. Build signed/testable APK using existing release process, update documentation and publish only using current project rules. | Device/emulator evidence clearly labeled; APK, version, commit, checksums and known issues reported. |

### Performance rules

- Frame art is static: generate blurred variants offline or when settings/layout change, cache textures and reuse render targets. Do not run a full-resolution foreground Gaussian blur every live camera frame when nothing changes.
- Keep existing live blur implementation and performance optimizations; use reduced-resolution blur targets / separable kernels only if required. Render the scene at normal preview cadence and the UI at its own normal responsiveness. Do not interpret intentional stop-motion cadence as a GPU failure.
- Decode only necessary active/next resources. Avoid per-frame bitmap creation, CPU camera readback, redundant full-screen copies, GPU sync stalls and texture leaks. Release unused variants on memory pressure. Keep runtime asset sizes within measured memory limits.
- Compare baseline and new GPU/render timings, p50/p95 frame time, sustained preview/capture cadence, latency, memory and dropped frames on the same device/configuration. Target no perceptible regression; proposed initial budget is no more than 10% increase in p95 rendering frame time versus baseline, with no additional missed target cadence. If exceeded, profile, simplify or fall back before shipping. No invented performance measurements.

## 7. Acceptance tests

- The four frames each have real transparent openings and show the live camera rather than black or charcoal placeholders. No alpha fringes or seam halos on black/white/colored scenes. Tall and full layouts maintain intentional shape.
- With frame blur toggled off, internal tilt-shift is unchanged. With internal tilt-shift toggled off in a diagnostic build, the scene loses its upper/lower miniature blur but foreground frame defocus remains. With both enabled, center focal band is crisp and the physical rim is soft. Return both effects to enabled for shipping.
- Frame changes do not alter the underlying focal-band strength, motion, color settings, light state or camera session. No accidental scene stretch/warp beyond existing glass effect. Controls remain sharp and correctly hit-test.
- Startup focus completes on real readiness, transitions to normal tilt-shift, never displays a naked feed, and recovers from camera errors. No indefinite loading.
- Each of the five controls works for every frame; palette tap retains color cycle; frame picker is accessible; gallery route and stored media remain functional. Verify one photo and one video per frame, recording state, resume and orientation/insets according to current app policy.
- Verify the target device's tall screen plus at least a 9:16 layout and a different tall layout. No clipped outer controls or unintended black bars.
- Record comparative screenshot/video proof: existing build, four new live frames, debug blur isolation, startup transition, control interactions, capture/gallery and performance. Mark tests not run as unverified. Do not treat mockups or successful compilation as live-device proof.

## 8. Copy/paste coding-agent prompt

> Implement the Little Boyfriend immersive physical-frame upgrade using the eight attached reference PNGs and this build handoff. This is a continuation of the current working Android APK, not a rewrite. First inspect the actual repo, branch and current renderer; preserve any dirty or unrelated work and baseline all existing miniature, camera, audio, focus, controls, photo/video and gallery behavior. Use the existing Coach MYR5-style frame/control plumbing where present.
>
> Replace the generic outer blurred border with four selectable photographic environments: dollhouse (7324/7342), birdhouse (7328/7341), mason jar (7332/7340), and cardboard box (7338/7339). The wide/full control compositions are 7324, 7328, 7332 and 7338; the tall/cropped references are 7342, 7341, 7340 and 7339. Preserve the actual art and geometry. Clean the RGBA apertures and author explicit masks for opaque RGB images, including the charcoal cardboard hole. Do not globally key black. Derive clean themed control assets separately so tall screens do not crop controls, duplicate icons or blur the buttons. Validate every mask against a checkerboard and real scene.
>
> Maintain two independent optical depths: (1) the original tilt-shift and existing miniature motion/cadence inside the live aperture, with a sharp central focal band and existing upper/lower blur; (2) a physically plausible near-field defocus applied ONLY to the surrounding foreground frame, using a soft edge matte and appropriate premultiplied-alpha compositing. Never blur the entire finished screen or replace the tilt-shift with the frame blur. Sample the camera scene before masking, map the existing focal coordinates to each aperture, and keep the controls sharp. Retain existing curved-glass optics and the previous focus/zoom-out startup behavior. Only the temporary scene blur clears when valid camera/render data is ready; tilt-shift and physical frame blur remain. Do not block on nonexistent spatial data. Provide bounded fallback and permission/error recovery.
>
> Implement one shared frame manifest, responsive layout/mask transform, independent blur parameters and an atomic, cached frame-switch mechanism. Add an accessible four-theme selector without sacrificing the palette's existing tap action (long press plus menu/settings is an acceptable default). Keep palette, light strip, photo, video and gallery actions fully functional in all skins. Persist selected theme. Do not restart the camera or recording on theme changes. Preserve media-export and gallery contracts; frame-inclusive output is not a mandated default change. Retain existing audio and flight gallery features if present.
>
> Complete gates F0–F6 in order. Ship the first verified frame behind a feature flag before enabling all four. Optimize static foreground blur through caching/precomputation and measure live performance against baseline on the target Pixel or label emulator-only evidence. Add isolation tests proving frame blur and internal tilt-shift are independent, verify all four frames in tall/full layouts, then test photo/video/gallery, cold start and recovery. Do not claim functionality based only on a mockup or build. Return the commit, changed files, manifest/mask inventory, screenshots and short clips of each live frame, test results, performance comparison, APK artifact/version/checksum, and any remaining blockers. Follow the project's actual publishing policy; do not overwrite an unrelated working branch or publish an unverified build.

## 9. Handoff and decisions

Send this packet together with all eight PNG originals once the coding agent has a stable checkpoint for the current camera/miniature features. F0 and F1 can begin without waiting for an unrelated future gallery expansion, but land the compositor on a clean integration point. If another agent is editing the same camera pipeline, use a separate worktree/branch and reconcile at its checkpoint rather than creating conflicting changes. No estimate of the current coder's status is assumed here.

Proposed choices needing visual review: use the full art as the basis for complete controls, treat the tall art as alternate geometry, use the dollhouse as the first test/default unless changed, and tune foreground blur independently. Frame selection gesture, numerical blur values and performance budget are proposed defaults; the key user requirement is independent physical blur plus preserved internal miniature optics. The source assets were inspected; no runtime modification or APK build was performed in this handoff.

# Little Boyfriend — AR foreground crop and customization correction

**24 November 2026 | Coding-agent patch | Authoritative over conflicting instructions in the earlier immersive-frame handoff**

## 1. Owner-approved intent

Keep the current Coach MYR5-derived app frame, buttons, control strip, and actions exactly as they are. The four supplied physical objects are foreground environments **inside** that existing viewfinder. The artwork's baked buttons and extra decorative UI border are artifacts of image creation, not new application controls. Exclude those baked controls from every runtime texture and every visible pose; do not copy their appearance into the app. Do not create a second toolbar.

The cropped versions establish the neutral visible composition. The corresponding wider originals already contain additional left/right material to reveal during motion. Do not generate or extend artwork for the initial implementation; do not replace the approved tall composition with a fit-to-screen view of the entire wider image. Keep the approved opening proportions and framing. If a crop cannot match perfectly from the original, register corresponding physical features and document residual differences rather than stretching or silently substituting a new design.

## 2. Source pairs

| Environment | Approved neutral crop (RGB, 684 × 1536) | Wider source | Recolor material |
|---|---|---|---|
| Dollhouse | 7342.png | 7324.png (941 × 1672 RGBA) | Pink plastic, shutter and roof; preserve flowers and foliage |
| Birdhouse | 7341.png | 7328.png (941 × 1671 RGBA) | Wood and perch, preserving grain, seeds and hardware |
| Mason jar | 7340.png | 7332.png (941 × 1672 RGBA) | Colored gingham threads, preserving white checks, metal and fiber detail |
| Cardboard box | 7339.png | 7338.png (864 × 1536 RGB) | Duct tape, preserving wrinkles and cardboard |

Keep all eight originals. Use the wider artwork as the continuous motion source and the tall artwork as the neutral framing reference. Treat the four cropped images as opaque visual references, not usable transparent masks. Validate aperture mattes for all four; the cardboard source is RGB and needs an explicit aperture mask. The other wider originals have alpha but require boundary inspection. Do not globally key black pixels.

At the tall references' nominal height, the wider images are roughly 864–865 px wide, versus the 684 px crop (about 90 px per side for a simple centered crop at that scale). This is a rough initial geometric estimate, not a measured registration or guaranteed motion budget: the images differ in resampling and composition and removing baked UI changes the usable bounds. Register the neutral camera view against visible landmarks (rim, roof, peg, sill, tape); measure actual remaining usable extent in each direction after excluding the baked controls. Store per-environment crop transform, aperture/material masks, usable bounds and movement limits.

## 3. Rendering and motion

- Preserve the existing camera, glass startup/focus transition, tilt-shift, color/light controls, audio, capture, recording and gallery paths. Inspect the repository and use its established renderer and motion implementation; this patch does not assume ARCore or any particular engine is already installed.
- Layer order: existing camera and internal miniature effect -> existing curved glass/scene startup effect -> registered physical foreground with aperture and independent defocus -> existing sharp fixed app UI. Blur scene from full available camera pixels before compositing; never blur the entire final UI. Keep internal tilt-shift settings unchanged by foreground controls.
- Use the wider source once, with a movable viewport sampled inside its valid content. At rest, reproduce the approved tall crop within the existing app viewfinder. Movement should reveal the previously offscreen material on one side while reducing the other. Reuse existing motion/pose information. Smooth the response, avoid drift, preserve recentering, and verify direction on the device against the intended looking-around-an-opening effect. Match aperture, material masks, and foreground texture transforms exactly so the live camera continues behind the opening.
- Keep motion bounded using actual available art coverage, including blur kernel support and combined yaw/pitch limits. Clamp softly as limits are approached; do not show texture edges, baked icons, repeated/stretch-filled pixels, uncovered black areas, or the entire wide composition at neutral. Do not assume horizontal reserve also provides vertical reserve.
- Initial implementation is an image-based parallax effect (2.5D simulation). If the existing renderer has depth-aware geometry, use the same asset and registered UVs where practical. True six-degree-of-freedom disocclusion or arbitrary views cannot be recovered from one front image alone; do not add new art/geometry without owner approval if the supplied reserve is exhausted. Report the usable limits instead. Do not shift the camera feed a second time if device movement already changes its physical viewpoint.

## 4. Live material and focus tuning

Provide a collapsible settings/debug panel using existing app UI conventions, not the baked image controls. Preserve the existing palette button's behavior. Provide per-environment color picker with hue/saturation/lightness (or tint strength) and reset to original; recolor only the specified material using aligned masks and preserve luminance, surface texture and highlights. For gingham, preserve white threads and metal; for cardboard, recolor tape only. Store the settings separately for each object. Perform recoloring before the foreground optical blur.

Provide independently adjustable foreground controls: frame blur amount (including zero), aperture-edge softness, optional inner vs outer blur profile, and frame focus/sharpness control that maps to foreground defocus rather than camera autofocus. If focus depth is not represented in the existing renderer, label it as a simulated focus control and avoid redundant controls that manipulate the same value. Keep real camera focus and internal tilt-shift center/band width/strength separate. Provide debug toggles for frame blur and internal tilt-shift, plus movement strength/recenter for calibration. Changes should preview immediately on the live view; persist selected settings, and include reset per object. No APK rebuild needed for optical tuning. Exact values are calibration parameters, not final approved presets. Cache static blurred/tinted assets or use efficient GPU sampling; preserve premultiplied alpha and frayed boundaries. Do not slow the existing live camera or recording path.

## 5. Build sequence and acceptance

1. Baseline current app, controls, capture and motion; preserve a rollback checkpoint.
2. Import and register the eight files; make clean aperture/material masks and exclude all baked controls. Show four neutral reference comparisons inside the existing app UI.
3. Prove one environment with bounded motion revealing actual original offscreen art. Verify center/left/right and combined pitch/yaw; then extend to the other three with individual limits.
4. Add independent optical and material controls; demonstrate zero-to-strong foreground blur with unchanged scene tilt-shift, and demonstrate recoloring all four materials without changing protected regions.
5. Verify startup focus, camera/capture/gallery regression, motion and safe-area behavior on target Pixel, and persistence. Check no gaps or duplicated controls during motion, blur changes, and environment switches. Record actual performance and motion limits; build test APK following current release process.

## Coding-agent prompt

Apply this correction before implementing the earlier immersive-frame plan. The existing outer app shell is immutable for this feature. Do not build themed buttons. The supplied narrow images are the intentional home compositions; their paired wide originals already provide the side reserve for motion. Register the art rather than treating the two files as interchangeable layouts. Use only the supplied artwork in this first pass, render it inside the existing app viewfinder, and expose bounded movement so the physical foreground reveals more of its left/right material as the device viewpoint changes. Preserve the existing internal tilt-shift and all camera/capture features. Add material-specific recoloring and live per-environment foreground focus/blur tuning, independent of the scene. Deliver comparisons at neutral and maximum safe poses, material and blur test evidence, actual supported movement limits, and a testable APK. If the art cannot cover the requested range, clamp and report that limitation instead of generating replacement artwork or modifying the fixed UI. Verify actual code structure before changes; this handoff has not inspected the repository or current APK.

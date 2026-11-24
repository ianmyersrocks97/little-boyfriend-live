# LITTLE BOYFRIEND — HD MATERIAL WORLDS
## Research dossier, unresolved research program, and coding-agent build handoff

**Date:** November 24, 2026  
**Status:** Research-backed implementation specification; no new app code or device benchmarks performed  
**Scope:** Incremental native Android camera-renderer addition, with a compatible future web/PWA renderer contract  
**Primary deliverable:** Local, live, fixed material presets that preserve the existing 8-pose-per-second stop-motion miniature effect.

---

## 1. Product intent and constraints

The camera should make the live person and room look as if they inhabit a miniature world made of a specific animation medium: cel animation, clay, pencil, wool felt, softened pixels, cut paper, opaque paint, or printed comic ink. This is a whole-scene effect, not a portrait-only face filter. The physical viewing container should remain photographic and distinct from the world inside it. The existing stop-motion cadence supplies the illusion that a tiny animator is repositioning the subject between exposures.

Use a fixed set of authored looks. Selection is allowed; new material sliders, per-material tuning screens, stacking arbitrary filters and user-editable recipes are not. Existing unrelated controls (frame color, light strip, focus, grain, cadence, etc.) must not be removed or redesigned; material mode can internally constrain conflicting scene treatments while active, restore the exact previous values on exit, and must not silently overwrite the stored user look. Do not make the existing camera mode disappear.

Preserve the Coach MYR5 frame, aperture and its color/light-strip controls; existing dollhouse, birdhouse, jar and cardboard frame assets where present; the miniature interior/foreground separation, curved-glass reveal, AR/parallax, aperture shadow/vignette and tilt-shift features wherever implemented. Do not add a fake 3D person or generate a replacement room. The camera must work offline and on the phone, without a cloud, desktop, model download, or second camera requirement.

Keep the existing photo, recording, gallery, streaming and lifecycle behavior where already shipped. Do not assume planned features exist; if an output is missing, document it, reuse the existing shared render target and test the current outputs rather than expanding this ticket into a gallery/streaming rewrite. Preserve separate timing/retiming experiments as independent work. No forced 1.5x export or 0.5x live delay is introduced by this ticket. No motion interpolation or smoothing between held poses.

**Prior baseline evidence (not a new source inspection):** the earlier `Little_Boyfriend_Camera_Upgrade_Plan_v2_Coach_MYR5.md` recorded APK `little-boyfriend-live-0.2.0.apk`, package `com.mominc.littleboyfriend`, activity `com.mominc.lbf.MainActivity`, Camera2Source, RootEncoder GenericStream, a native SurfaceView, GLES 2.0, MiniatureFilter extending BaseFilterRender, Cadence and a strict Look JSON schema. Earlier APK behavior included real-time MP4 recording and MediaStore saving. The live source may be ahead of that baseline. The existing extreme 8 FPS behavior is the user-approved visual reference. Treat all source paths, versions and new feature status as unverified until Gate A. Do not use the unrelated stale `D:/MBS Pages` worktree or edit the site just to build this camera feature.

## 2. Research findings and engineering choices

### 2.1 Established technique: non-photorealistic rendering (NPR)

The central technique is image-space stylization. Separate the image into simplified color, important contours, tonal shading and material detail, then recombine them. It changes representation without changing subject geometry or requiring training. The underlying literature is mature, though real-time results in papers are not Pixel or iPhone benchmarks.

| Research / source | Finding | Application to this build |
|---|---|---|
| [R1] Winnemöller, Olsen & Gooch, Real-Time Video Abstraction (2006) | Edge-aware abstraction, soft tonal quantization and DoG contour enhancement are parallelizable; the work addresses stable video abstraction. | Foundation of Anime Cel; shared smoothing and line maps for paper and comic. |
| [R2] Kyprianidis & Döllner, Structure Adaptive Filtering (2008) | Directional filtering and coherent edge extraction improve appearance. | Quality upgrade if simple bilateral filtering makes broken or noisy lines. |
| [R3] Kyprianidis et al., Anisotropic Kuwahara (2009) | Direction-sensitive painterly smoothing; the authors demonstrate real-time GPU processing. | Optional Painted World quality candidate, not a requirement on GLES2. |
| [R4] Winnemöller et al., XDoG (2012) | Variants of difference-of-Gaussians can produce sketch and ink aesthetics. | Soft black lines, pencil strokes, ink weighting; implement only necessary subset first. |
| [R5] He & Sun, Fast Guided Filter (2015) | Subsampling the expensive part of guided filtering is an established acceleration strategy. | Alternative to bilateral smoothing if tested edges are cleaner and performance superior. |
| [R6] Lu, Xu & Jia, Combining Sketch and Tone (2012) | Pencil rendering benefits from separate line and tonal texture components. | Combine a shape-defining edge map with luminance-driven graphite shading. |
| [R7] Praun et al., Real-Time Hatching (2001) | Precomputed nested hatch textures can represent shading coherently across tones and scales on 3D surfaces. | Borrow tonal texture idea for a cheap screen-space approximation; not full 3D surface mapping. |
| [R8] O'Donovan & Mould, Felt-Based Rendering | Tangled fiber layers, overlapping colors and self-shadowing create felt appearance. | Use an authored fiber atlas, controlled boundary fuzz and tone-weighted fiber shadows; do not run the original 3D fiber synthesis in a camera loop. |
| [R9] Hoang, Digital Clay Look (practitioner experiment) | Handmade clay reads through bumps, fingerprints, folds and flattened imperfections. | Bake inexpensive imperfections into tileable textures and approximate soft shading from image detail. The source is a 3D experiment, not proof of 2D relighting. |
| [R10] Wang & Yu, White-box Cartoonization (CVPR 2020) | Learned cartoonization separates surface, flattened structure and high-frequency texture features. | Useful visual design principle, not a shipping dependency; official repo has a noncommercial license. |

### 2.2 Alternatives considered

| Method | Strength | Problem | Decision |
|---|---|---|---|
| Single-pass Sobel + posterize | Very cheap, easy reference | Heavy noise outlines and poor skin/room flattening | Use as a comparison baseline, not final anime quality. |
| Downsampled bilateral + full-res contour + texture | Good quality/cost balance; deterministic | May leave fine patterns, need contour tuning | **Default shipping architecture.** |
| Guided filter / directional DoG / anisotropic Kuwahara | Potentially better flattening and coherent painterly edges | More passes, bandwidth, implementation work | Research behind feature flag after baseline. |
| Neural image-to-image cartoonization | Can change style more aggressively | Identity drift, inconsistent frames, input scaling, heat, weights/dataset licensing | Offline research only if shader approach fails a visual gate. |
| Per-frame diffusion / 3D scene reconstruction | Strong transformations in some conditions | Latency, inconsistent geometry, hardware complexity | Explicitly out of scope. |

The original AnimeGANv2 and White-box Cartoonization repositories explicitly restrict commercial usage without authorization [R11, R12]. Do not redistribute their models or code. The existence of research demos is not commercial clearance. If neural work ever becomes necessary, audit code, checkpoint and training data rights independently; also test facial identity and temporal stability. Do not treat any model as required for v1.

### 2.3 Existing implementation leverage

RootEncoder's public API includes BaseFilterRender and built-in Cartoon, Pixelated, Edge Detection, Blur and Halftone Lines filters [R13]. Its repository is Apache-2.0 [R14]. Android GPUImage contains comparable GLSL filter examples and an Apache-2.0 license [R15]. Inspect the pinned version, actual implementation, relevant source notices and license terms before adapting anything. Reuse the existing GL context and camera/encoder surfaces. These projects are algorithm examples and comparison fixtures, not a reason to replace the working pipeline or add a second GL stack.

Mobile tile-based GPU bandwidth matters: minimize render-target changes, passes and texture transfers [R16]. Use persistent GPU resources and avoid CPU round-trips; this is especially important for recording plus live preview. Android's Thermal API [R17] and profiling tools [R18] enable device-level measurements. None of the target frame times below are measured on the user's device yet.

## 3. Fixed catalog and art direction

Names/IDs below are proposed release names. Eight materials plus the original photographic mode. User requested the first five; the remaining three are recommended inexpensive expansions, not replacements. All numeric values are internal engineering starting points, never user-facing controls. Pixel scales and edge widths are normalized to output short edge or to a 1080-wide reference, not physical screen density.

| ID / display name | Distinct visual signature | Initial internal recipe | Reject if |
|---|---|---|---|
| `original` / Original | Existing camera/miniature look | Exact existing pipeline; bypass material stage | Any baseline appearance or cadence regression |
| `anime_cel` / Anime Cel | Broad flat color islands; clean ink; stepped shadows | Half-scale edge-aware base; 5–7 soft luma bands; 1–2.5 px contour at 1080 short edge; moderate saturation; preserve chroma | Raw photo with black edge overlay, darkened eyes, noisy hair, thick outlines everywhere |
| `clay` / Claymation | Smooth matte sculpted color and rounded shading, fingerprints, slight handmade imperfection | Strong low-frequency smoothing, gentle highlight compression, no ink, low-strength clay microtexture, sparse fingerprint atlas, subtle curvature cue | Plastic gloss, airbrushed human skin, heavy embossed edges, obvious tiled fingerprints |
| `graphite` / Graphite | Neutral black/white pencil on pale paper | Gray luma; XDoG-lite edge map; 4–6 nested tone textures; restrained fine paper grain; shadows darken graphite, highlights expose paper | Generic grayscale, inverted photo, white gaps in dark areas or crawling scratch noise |
| `felt` / Wool Felt | Matte fibers, soft color bleed, slightly fuzzy boundaries | 5–8 soft tonal bands; oriented fiber atlas; 1–3 px edge-selective fuzz; small tonal modulation with soft fiber shadow; no black ink | Random speckle, lens blur alone, white halos, uniform fabric wallpaper over eyes |
| `soft_pixel` / Soft Pixel | Retro limited-detail image with softened pixel boundaries | Anti-alias/downsample to 180×320 for 9:16; 120×~213 and 240×~427 are internal test variants; nearest or analytic soft-grid upsample; very light subcell softness; restrained quantization | Hard privacy mosaic, continuous blur without cells, pixel grid changing on every pose |
| `paper_cutout` / Paper Cutout | Flat paper patches and tiny offset shadows | 4–6 broad bands; 1–3 px offset boundary shade, subtle paper tooth, no full ink outline | Global drop shadow around frame, double contours, claims of true paper layers from RGB |
| `gouache` / Painted World | Opaque soft paint with small directional marks | Edge-preserving base, soft tonal compression; static brush texture modulated by local gradient; optional Kuwahara variant | Heavy oil smears, facial detail loss, unstable blocks |
| `printed_comic` / Printed Comic | Strong ink + orderly printed dots | Simplified palette, 2–3 px ink, antialiased 5–9 px pitch halftone, density driven by luminance, light paper texture | Aliasing/moiré in encoded video or oversized dots hiding faces |

Use neutral gray ink rather than pure black unless the art direction calls for it. Use luminance-aware quantization rather than independently quantizing RGB in Anime Cel (which can produce unexpected color shifts). Use a soft transition near quantization thresholds to reduce band flicker. Preserve eyes, teeth, hands and room geometry without face alteration. Do not promise stylized anatomy, actual 3D clay surfaces, or object-level material segmentation from a single RGB frame.

### 3.1 Shared algorithm definitions

- **Base abstraction:** edge-aware spatial denoise and flattening, not a uniform Gaussian blur. Begin with two cross-bilateral passes at 0.5 linear scale. A 5–9 tap per-axis candidate is sufficient to start; tune luma/chroma range weights. Upscale with full-res guidance if edge leakage is visible. Compare against a simple one-pass reference.
- **Contour map:** Sobel on lightly filtered luma for the MVP; compare small/large Gaussian response (`D = G_sigma1(L) - k*G_sigma2(L)`) and smooth thresholding for DoG/XDoG-lite. A true XDoG implementation requires its actual nonlinear response, not just a Sobel filter renamed XDoG. Use signed/absolute response consistently and tune threshold on fixed fixtures. Include chroma discontinuities if isoluminant edges disappear. Limit fine texture response and soften antialiasing at line edges.
- **Color flattening:** blend quantized and original low-frequency luma using a soft band transition, preserve limited chroma, protect highlights; use epsilon and clamps for near-black values. Compare output transfer functions against the original pipeline. No accidental double gamma/saturation.
- **Graphite/ink:** multiply a line/transmittance mask and a tone-dependent hatch mask with neutral off-white paper. Use prebuilt nested stroke tiles so darker tones add stroke density rather than changing pattern entirely. Avoid high-frequency single-pixel hatching after encoding.
- **Clay:** use a low-frequency luma gradient and texture height perturbations as artistic shading cues only. Flatten pore detail; retain original broader highlights/shadows; gently compress specular peaks. Blend sparse, low-contrast fingerprints into surfaces, not across all edges. A luma gradient is not surface normal or depth; disable fake shading if it makes false bevels or changes faces excessively.
- **Felt:** generate offline tangled-fiber textures at 2–3 scales with small tonal variation; blend neighboring simplified colors using a narrow edge mask. Use static fiber orientation or a stable gradient-based orientation with a low-frequency blend. No animated noise every display frame. Do not simulate true individual wool geometry at runtime.
- **Paper:** shade one side of selected edges by a tiny offset; this is a visual overlap cue, not a segmentation or depth claim. Keep outline shadows outside facial details where possible using edge strength and scale, not face recognition.
- **Pixel:** render to a deliberate low-resolution texture or sample filtered cell centers, preserve aspect and square cells; apply controlled soft boundaries in output pixels (start ~0.5–1 px at 1080 reference), not global blur. Stable grid in scene space. No uncontrolled texture mip bias.
- **Paint:** use shared low-frequency color; compare small Kuwahara implementation only if needed; modulate sparse brush texture by local color/gradient, using bounded orientation changes.
- **Comic:** analytic dots or antialiased texture tiles; use smoothstep and scale-aware coverage or mipmaps; test at 720p and compressed output to avoid moiré.

## 4. Proposed render graph and cadence contract

```text
Camera2Source / SurfaceTexture (existing camera clock)
    -> OES conversion / sensor orientation + mirror / crop / color normalization
    -> select latest eligible camera pose (8 unique/s in extreme mode)
    -> GPU-owned held source texture (immutable until next accepted pose)
    -> optional cached low-resolution spatial base / edge map as required
    -> style-specific compose + anchored texture -> held material RGB texture
    -> existing miniature scene crop/zoom, tilt-shift / interior focus and grain
    -> physical aperture/edge vignette, foreground container, glass/reflections
    -> shared final image / existing export policy
         -> preview surface
         -> existing encoder surface (nominal 30 FPS if supported)
         -> existing still capture path
    -> app controls remain UI; not material-filtered or burned into media
       unless existing documented output composition requires them
```

This graph is a **target logical order**, not a claim that every stage exists today. Map to actual order at Gate A, keep `original` on the unmodified path, and preserve recorded/streamed composition policy. If an existing material-relevant scene grade precedes pose capture, fold it into the cached stage. Artistic grain for the material must be frozen with the pose; existing optical film grain can remain separately animated only if not ruining the effect. Use stable texture coordinates in the camera/scene crop domain so optical zoom also scales the material. This cannot guarantee object-anchored fibers as a person moves; evaluate before adding optional motion tracking. The optical compositor is allowed to animate smoothly while the character pose is held.

### 4.1 Decouple three clocks

- Camera capture continues at existing validated rate (30 or 60 FPS where supported); avoid reconfiguring it just for material effects. Fresh camera frames must be drained even when unused for display, or the source may stall.
- Material pose scheduler: extreme mode = 8 unique image updates/s, period 125 ms. Respect other existing cadence modes rather than removing them. Use monotonic time and timestamps, not an integer modulo frame counter or wall clock. Render one newest pose at a due deadline; skip missed slots instead of queueing stale frames. No synthesized in-between poses. If no new source frame exists, keep the previous material pose.
- Display/encoder compositor: preserve actual existing output pacing; target 30 FPS encoded video when negotiated. Each output frame samples the cached material texture; no new expensive style execution just because a new output timestamp is required. At 30 output FPS, 8 poses/s yields a mixture of three- and four-frame holds (subject to sampling and dropped frames). This keeps real-time playback; audio remains on its existing timeline. Smooth camera/foreground transforms must not accidentally advance the held scene pose. If the existing extreme mode is whole-output hold, preserve that mode in Original, and validate any split-clock behavior as an additive material path.

Pseudocode (GL-thread ownership; map to library hooks, not a drop-in API):

```text
onCameraFrameAvailable:
  drain/update external texture on correct GL thread; keep latest timestamp

onRenderTick(monotonicTime):
  due = floor((monotonicTime - epoch) / cadencePeriod)
  if due > lastAttemptedSlot:
    lastAttemptedSlot = due
    if latestCameraTimestamp > lastAcceptedCameraTimestamp:
      capture latest eligible external image into owned texture
      material = renderMaterial(heldSource, activePreset, stableSeed, backBuffer)
      if complete and still active configuration:
        swap held front/back texture; increment poseId; record source timestamp
  drawExistingOpticsAndContainer(heldFront, opticalClock)
  submitToExistingSinksWithMonotonicTimestamps()
```

Initialize a first pose immediately. Real implementation should handle missed slot reporting, GL/context loss, pause/resume, camera timestamp resets, camera switches, resolution/orientation changes, stale preset generations, shader failures and texture ownership. If processing and composition share one GL thread, the pose work can still block the compositor: measure, optimize and do not claim independent clocks alone guarantee smoothness. If RootEncoder invokes filter drawing on every camera frame, implement cached returns or an owned stage that copies a held texture on intermediate frames. Do not suppress encoder submissions, use a mutable OES texture as held content, sample an FBO while writing to it, or call `glFinish` to schedule work. Use existing supported fences/GL ordering; never create an unproven cross-context race.

### 4.2 Why 8 FPS helps, and its limit

Eight expensive stylizations per second instead of 30 would reduce the number of material executions by approximately 73% (30/8 = 3.75x fewer). This is an execution-count comparison, not a benchmark or a promise of 73% whole-app battery savings. A 30 FPS compositor still has a 33.3 ms output interval; even though the pose interval is 125 ms, a 100 ms synchronous shader chain can visibly miss compositor deadlines. Design for small bursts and measure the real pipeline.

720p/1080p refers to the final 9:16 output, not the required dimensions of every internal pass. Proposed high tier: camera/held scene and output 1080×1920 where supported; shared smoothing/contours can be half-scale (540×960) with selected full-resolution contour/texture composition. Standard tier: 720×1280 output, matching internal scale. Lower the internal quality before reducing export dimensions or accepted pose cadence. Preserve 8-pose extreme style by default; any unavoidable thermal loss must be recorded, never silently represented as full performance. An RGBA8 1080×1920 texture consumes about 7.9 MiB; a half-scale texture about 2.0 MiB. Count all simultaneously allocated surfaces, including held front/back, source, scratch targets and encoder resources, not just one texture. Measure peak memory on actual devices.

## 5. Additional research program (mandatory before promoting uncertain modes)

The literature establishes tools, not final art direction, device throughput or fidelity of this specific app. Build a reproducible research notebook/Markdown report with actual comparisons, not just links. Each spike has a decision and a stop rule.

| Spike | Unknown and method | Evidence to return / decision |
|---|---|---|
| R-A: actual pipeline | Inspect live checkout, dependency versions, draw calls, cadence placement and texture ownership. Trace one input frame to preview and encoder; verify existing state schema. | Real file/function anchors, commit, renderer diagram, baseline APK and measurements. If held poses cannot be reused at a safe hook, implement minimal adapter/prototype before feature work. |
| R-B: line quality | Compare Sobel, lightly blurred Sobel and DoG/XDoG-lite on consented test clips (faces, hands, patterns, text, backlit room, low light). | Matched stills and 10-second 8-pose clips; choose cheapest approach that preserves important contours and avoids ringing/flicker. Escalate to directional DoG only on failure. |
| R-C: flattening | Compare small bilateral, separable cross-bilateral, optional guided filter and small Kuwahara at 0.5 and 0.33 internal scale. | GPU timing plus subjective/edge-leakage score, band crawl, face/detail retention. Choose per-style or shared winner. Stop if baseline meets gate. |
| R-D: clay/felt | Photograph or generate owned physical clay swatches and wool fiber swatches; test matte transfer, edge cues, texture size and contrast. Compare simple tile against gradient-aware composite. | Matched examples with and without texture/shading; blind material-recognition score. If merely a screen overlay, revise or withhold. No depth model required until demonstrated need. |
| R-E: texture stability | Compare static scene-space texture, fixed grid and optional bounded pose-seeded changes; test pan, zoom, stationary person and movement. | Exact repeated-pose pixel test before optics; quantify stationary flicker and visual crawling. Do not add optical flow until a simpler solution fails. If needed, research object/flow anchors, disocclusion and drift; keep no frame interpolation. |
| R-F: compressed look | Compare screen, stills and local MP4 for graphite, halftone, fibers and soft pixel. Use negotiated 720p/1080p and existing bitrate settings. | Pixel-scale, compression loss and moiré tests; material recognition after encode. Prefer texture scale/contrast adjustment before encoder setting changes. |
| R-G: sustained mobile | Run original and each candidate on target Pixel, including simultaneous preview/record, actual camera capture and encoder. Record cool start and 20-minute sustained tests; try a midrange Android if accessible. | CPU/GPU trace, p50/p95/p99 timing, missed pose/output counts, capture-to-display age, thermal status, battery trend, peak memory. No performance claim until measured. |
| R-H: web/PWA | Build small independent browser proof of concept: camera permission, WebGL texture, 8-pose FBO caching, canvas capture/record. Test Safari iPhone tab and installed PWA, Android Chrome. | Actual supported resolution, front/rear camera, codec/container, audio, interruptions, download/share and offline startup. Do not assume browser API availability means parity. |
| R-I: escalation options | Only if visual gates fail: investigate licensed mobile neural cartoonizer or optional depth/segmentation/flow. Compare at same resolution/cadence with offline shader baseline. | License chain incl. weights/data; latency, thermal, identity drift, temporal coherence and web feasibility. No production merge unless independently approved. |

### Reference clip pack and art evaluation

Create a versioned local test fixture set with permission to use and redistribute its clips if shared. Include stationary daylight room, low-light room with sensor noise, strong patterned clothing, hair/skin, near/far subject, standing/sitting slowly, brisk hands, phone pan, foreground container reveal and camera switch. Use 10–20 seconds per clip and retain the source timestamps. Prefer generated or consented, nonprivate footage for any repository examples. Never upload live private camera feeds for profiling or visual tuning.

For each preset, render the same representative input at all candidate resolutions. Evaluate unlabelled outputs against actual material references, not aesthetic filters alone. Score material recognition, source identity/shape, scene readability, edge quality, static stability and miniaturization from 1–5. Proposed release gate: at least 4/5 material identification for each named mode across five independent viewers when possible (or report smaller test sample, do not invent results), median >=4/5 overall readability/identity, no serious geometry/identity failure. These are project acceptance targets rather than published metrics. If nobody else is available, obtain owner approval on paired evidence and report that blind testing remains outstanding.

## 6. Build plan and sequencing

### Gate A — establish ground truth and a rollback point

1. Find the **active** Little Boyfriend source and branch. Run `git status --short`, `git branch --show-current`, `git rev-parse HEAD`, `git remote -v`, and inspect build files and dependency lock/pin. Preserve existing uncommitted changes; no reset, force push, branch deletion, stale worktree use or dependency upgrade without necessity.
2. Search for `MiniatureFilter`, `BaseFilterRender`, `Cadence`, `Look`, `GenericStream`, `Camera2Source`, `setFilter`, `SurfaceTexture`, recording, photos, gallery and frame/optics composition. Record actual paths and functions. Check GL version and extensions at runtime and encoder format/configuration.
3. Build unchanged debug APK using actual repo build commands; test launch, camera permission, original 8-pose behavior, existing effects/outputs. Save baseline clips, logs and timing. If baseline fails, report exact error and isolate unrelated regression before feature edits.
4. Work on an isolated feature branch/worktree from the active baseline; e.g. `w/lbf-material-worlds` only if it is available and conforms to repo conventions. Do not publish to the live download route.

**Exit:** baseline commit, build log, test clip and actual render graph recorded. If repository is unavailable, stop claiming implementation; return evidence and request correct checkout.

### Gate B — material engine and pose cache, only one real effect

1. Define stable preset IDs and recipe version in an additive registry. Use a dedicated `MaterialPresetId` state separate from the strict Look schema if easier. If changing schema, add a backwards-compatible migration; missing/unknown IDs resolve safely to `original`. Preserve prior settings on exit. Never serialize internal tuning controls into the UI.
2. Implement an isolated renderer adapter with GPU-owned source/held target, reusable scratch targets, fixed shader programs and asset textures. Use existing GL-thread lifecycle. All new GL calls stay on their owner thread. Allocate on init/size change, not per frame. Validate shader compilation, framebuffer completeness, precision, texture coordinate mapping, color transfer, camera mirroring and alpha. Use ES 2.0 compatible fragment operations, constant bounded loops and RGBA8 baseline; use GLES3 features only under capability checks. Don't require half float, derivatives or external sampler extensions beyond actual existing support; provide fallback.
3. Implement cadence gate and counters; preview the cached pass-through source first. Verify 8 updates/s, current optical clock, timestamp monotonicity, unchanged original bypass and no queue accumulation.
4. Implement `anime_cel` with shared base abstraction, edge map and full-resolution combine. If multiple filter classes are needed, keep cache control at a point that avoids reevaluating the whole chain per output draw.
5. Implement a debug-only fixed clip replay path or offline reference renderer so changes are testable with identical input. Keep any debugging settings private/developer-only and disabled in release.

**Exit:** original + anime visible in live app; no regressions in current camera/outputs; paired clips and timing on physical target. If the cache cannot reduce material work to pose cadence, do not scale to eight modes yet.

### Gate C — requested five materials

- Add Graphite and Soft Pixel first using the shared engine (cheap, high visual differentiation). Implement tonal texture generation and pixel-grid math; test under encoder compression.
- Add Claymation and Wool Felt as separate experiments. Author original tileable grayscale clay heights/fingerprints, wool fibers, paper grain and hatch maps; start 256–512 px, mipmaps or manually band-limited textures as appropriate. Texture atlas assets must include provenance, permission/license, source/generation script, dimensions and purpose. Use repeat on power-of-two textures for GLES2 compatibility unless verified extensions/constraints allow otherwise. Avoid assets requiring download at runtime.
- Choose final authored recipe after controlled comparisons. Keep clay/felt disabled in production until visual gate passes; debug builds can expose candidates for evaluation.

**Exit:** all five user-requested presets individually pass visual/functional/performance gates or report specifically which are unready and why.

### Gate D — expansion and fixed-selection interface

Add Paper Cutout, Printed Comic, then Painted World. Each is independent; do not block release of the requested five for additional research. Keep controls compact: one `Material` item/chip in the existing menu, opening a simple choice list with eight named presets and Original, using representative locally bundled thumbnails. No new top-row crowding, no custom buttons replacing the existing frame controls. Persist only the last chosen stable ID plus schema/version as appropriate; do not change the existing first-launch default without explicit owner approval (Original remains default). Use selection changes at a pose boundary or re-render the existing held source immediately without advancing motion. Add no other user sliders. When switching presets during recording, follow existing UI/recording policy and ensure the same change reaches all rendered outputs. If this is unsafe, disable changes while recording and communicate the actual limitation.

### Gate E — integration, performance, delivery

- Confirm current output paths consume the correct final render texture; no raw camera preview/export mismatch. Preserve existing frame/overlay composition policy in photos, video, streams, and gallery thumbnails. A UI overlay excluded by existing output policy remains excluded. Do not capture unrelated UI or controls. Still capture should use the currently displayed held pose unless current documented photo semantics dictate otherwise; explicitly document choice and match style. Readback only on explicit capture or QA, not live loop.
- Run acceptance tests in section 8, fix regressions, document capabilities and thermal strategy. If native streams already exist, use only authorized test destination; never change service credentials or send footage without permission.
- Produce debug and, if existing approved signing process is available, a versioned installable release candidate without changing package ID/signing identity. Preserve last known working APK. Supply SHA-256, changelog, actual build commands, screenshots/clips, test logs, known limitations and rollback steps. No publication or production URL replacement unless authorized.

### Gate F — web/PWA companion, not native replacement

After native material and cadence contracts are proven, reuse the algorithm specifications and normalized parameters in the separately planned iPhone-compatible web app. Prefer small portable fragment shader functions where compatible, without forcing all platform-specific code to be shared. Native APK remains a supported option.

- Web camera: HTTPS `getUserMedia()` with user permission; inline video; request ideal 1080p/30 and inspect actual track settings; use `requestVideoFrameCallback` when available, timestamped fallback when unavailable. WebGL2 preferred where supported, WebGL1 portable path. Use video texture, cached render targets, `requestAnimationFrame` for compositor, cap visible recording work to measured capability. No per-frame CPU pixel reads. Pause on hidden/interrupted lifecycle and handle context loss/restoration.
- Output: canvas captureStream if supported, combine authorized microphone audio track, `MediaRecorder.isTypeSupported` plus actual short sample encode/decode, preserve duration and cadence. Test browser-supported MP4/H.264/AAC and WebM alternatives rather than requiring either universally. If output unavailable, label the feature honestly; still images via local canvas export if supported. iOS home-screen/PWA camera, save/share, storage and interruption behavior need real-device tests. Do not promise parity for RTMP, native gallery or background recording; web streaming is a separate scope. Use service worker for app shell/shaders/textures, not user recordings or camera feeds. Respect existing local-first storage and explicit user action for saving/sharing.

MDN describes camera access, video-frame callbacks, GPU texture use, canvas stream capture and MediaRecorder capability detection [R19–R23]; WebKit confirms MediaRecorder can take media tracks including canvas-generated ones [R24]. This demonstrates viable APIs, not proof that a specific iPhone/browser combination meets the performance target.

## 7. Suggested module/asset layout (adapt to actual codebase)

```text
<existing Android module>/
  .../material/MaterialPresetId.kt
  .../material/MaterialRecipeRegistry.kt
  .../material/MaterialRenderer.kt
  .../material/HeldPoseController.kt
  .../material/MaterialDiagnostics.kt
  .../res/raw/ or assets/shaders/material/   # follow existing shader loading scheme
    material_base.glsl
    material_edges.glsl
    anime_cel.glsl
    graphite.glsl
    soft_pixel.glsl
    clay.glsl
    felt.glsl
    paper_cutout.glsl
    painted_world.glsl
    printed_comic.glsl
  .../assets/material_textures/              # source/license manifest alongside
  .../test/...                              # unit and deterministic replay tests
  docs/material_worlds/{baseline, research, verification, changelog}.md
```

Names are suggestions, not assertions that files exist. Avoid unnecessary abstraction or duplicate shaders; GLES GLSL includes need actual preprocessing or source assembly, not assumptions about native `#include`. Avoid changing external RootEncoder files by default; if its pinned implementation genuinely prevents reuse, propose a minimal version-pinned adapter/patch and document upstream changes and licenses.

## 8. Acceptance tests and performance gates

All targets below are proposed engineering targets, not observed measurements. A shipping mode must pass with actual device evidence. Where the app uses a different existing encoder FPS, adjust tests to its negotiated output and report the difference rather than claiming 30.

| Test | Proposed target / pass condition |
|---|---|
| Original regression | Exact bypass path, original look and 8-FPS cadence; same crop/flip/optics/frame and current media behavior. Compare deterministic original fixture pixels before encoder; no forced preset changes. |
| 8-pose cadence | On deterministic 30/60 FPS timestamped replay, 480 accepted unique poses in steady 60 seconds ±1 boundary; on live device, >=99% due slots receive new source poses under supported conditions; no duplicate accepted camera timestamp counted as unique. Count material executions separately, with documented preset/invalidation exceptions. |
| Held stability | Raw material texture identical across repeated display frames of same pose, before optical compositor; fixed material seed. Intentional optics/grain differences tested separately. No blending/interpolation. |
| Timing | 30 FPS output where configured, <=1% missed output slots in supported 60-second test, no accumulated latency, no recurring long compositor stalls. GPU material work target p95 <=20 ms on 1080 output/high tier if feasible; p95 compositor GPU work <=8 ms. Shared critical path target <=33.3 ms total; prove with real traces. These budgets are aspirational and must be revised from baseline, not used to misstate success. |
| Camera-to-display | Compare to original 8-pose baseline (sampling delay included); added material processing target p95 <=50 ms with no drift/queue. Record input timestamp, latch timestamp and displayed/encoded time with clock alignment. |
| Thermal | 20 min preview and 20 min preview+record stress, report start/end and periodic status. At moderate throttling reduce optional passes/internal scale with hysteresis, preserve appearance and cadence; at severe sustained pressure use tested lower tier or explicitly suspend recording/offer existing safe behavior, never silently deliver broken footage. Honor platform thermal limits. |
| Memory/GL | No per-frame allocation or leaks across repeated preset changes, 20 pause/resume cycles, rotation/camera switch, and resolution transitions. Report peak GPU/native/Java memory and GL errors; verify context loss recovery and safe fallback. |
| Output parity | Same material and held pose semantics on preview/still/video/authorized stream where implemented; compare pre-encode output and tolerant decoded samples (encoding changes pixels). Correct orientation/aspect/mirroring; no controls in content unless explicitly existing. |
| Audio | Real-time audio unchanged; timestamps monotonic; on 60 s fixture, A/V alignment no worse than baseline and target absolute drift <=80 ms after accounting for intentional video holds. No speed change. |
| Material identity | Owner-approved paired clips + blind recognition/readability targets in research section. For every mode, retain readable eyes, hands, room shapes; no disturbing false contours, aliasing or texture crawl. |
| UX/offline | One selection affordance, fixed recipes, Original fallback, old settings recover, app runs offline, no camera/cloud uploads, no new unnecessary permissions. |
| Web qualification | Actual iPhone Safari and installed PWA plus Android Chrome test matrix; report feature parity limitations separately from native release. |

Measure via debug counters and platform tracing (Android GPU Inspector where supported, Android Performance Analyzer/Perfetto or supported timer-query extensions when available). Do not equate CPU submission time with actual GPU execution. Log `pose_due`, `pose_accepted`, `material_executions`, `cache_reuse`, `missed_pose`, `presented_output`, `missed_output`, camera source age, internal resolution, preset, thermal and context events. Do not log frame pixels or private content. Use actual device timestamps and encoded PTS inspection (e.g. ffprobe) for recording checks. Profile without altering release timing or camera behavior.

**Failure policy:** a failed material shader should keep or fall back to the last valid Original path, report a nonintrusive status and preserve the user's camera session where possible. A failed optional preset should not crash or disable the remaining camera. Never return a black texture as successful output. Reduce costly optional texture layers/passes or internal scale before reducing the visual pose cadence. If quality still fails, do not enable that preset for release. Original must remain selectable.

## 9. Copy/paste execution prompt for the coding agent

> Implement the Little Boyfriend HD Material Worlds expansion from this handoff as an additive native Android feature. The current product is a live miniature camera, and the extreme 8-unique-FPS stop-motion behavior must remain intact. Do not rewrite the camera app, replace Coach MYR5 frame controls, modify unrelated site worktrees, add user-facing material tuning, or switch to neural/cloud rendering. Start with Gate A: inspect the real repository, commit, pinned RootEncoder version, MiniatureFilter/Cadence/Look and exact output render flow. Build and capture baseline evidence before changing anything. Treat prior APK findings and suggested filenames as hypotheses until verified.
>
> In Gate B, introduce a fixed preset registry with Original as an exact bypass, GPU-owned held pose caching, and Anime Cel first. Run expensive stylization at accepted source pose cadence, not output cadence. Continue fresh camera acquisition and existing output timestamps; do not interpolate, accumulate frames or retime audio. Composite the existing optical/container effects on the intended clock and preserve current output policy. Add deterministic fixture tests and instrumentation. Compare shader quality and actual device costs before choosing final recipes.
>
> Then implement the five required material modes in order: Anime Cel, Graphite, Soft Pixel, Claymation and Wool Felt. Add Paper Cutout, Printed Comic and Painted World after the required five are proven. All modes are fixed authored looks, with one selector and no new adjustment sliders. Use owned/licensed precomputed texture assets and include provenance. Research alternatives only when a measured or visible issue warrants them. Keep unready modes out of release; do not declare pass based on static images alone.
>
> Verify preview and all currently implemented export paths, real 8-pose cadence, frame reuse, sustained mobile performance, orientation, visual identity, lifecycle, rollback and unchanged Original mode. Keep browser/PWA work as a separate post-native proof of concept with shared rendering recipes, and verify actual Safari iPhone functionality before claiming compatibility. Do not publish or replace production APK downloads without separate approval. Return exact files changed, commits, build/install commands, APK/checksum if produced, comparison images and short recordings, performance logs, research decisions, unresolved issues and the next gate. Clearly distinguish physical-device measurements from estimates and emulator tests. Do not claim full completion if any gate is untested.

**Recommended first dispatch:** hand the whole file to the coding agent when it has the active native camera source and has integrated or isolated any ongoing frame/cadence changes. Ask it to complete Gates A–B before proceeding to all material effects. That is the smallest vertical slice that proves the renderer can sustain the desired approach. If the current frame/cadence branch is still changing, isolate the renderer work and integrate against a known-good checkpoint instead of overwriting it.

## 10. Sources and further reading

Research verified through public source pages as of the document date. Papers describe their own hardware/algorithms; they are not benchmarks of this application. Links are included for coding-agent follow-up. Implementation is proposed original code informed by the techniques, not a claim that research assets or code may be reused without checking licenses.

- [R1] Adobe Research, [Real-time video abstraction](https://research.adobe.com/publication/real-time-video-abstraction/), Winnemöller, Olsen & Gooch (2006). Also [MIT Computational Photography, non-photorealistic rendering](https://people.csail.mit.edu/fredo/comp-photo-book/08-single-image-computational-photography-10-non-photorealistic-rendering.html), accessible technical overview.
- [R2] Kyprianidis & Döllner, [Image Abstraction by Structure Adaptive Filtering](https://www.kyprianidis.com/p/tpcg2008/) (2008).
- [R3] Kyprianidis, Kang & Döllner, [Image and Video Abstraction by Anisotropic Kuwahara Filtering](https://www.kyprianidis.com/p/pg2009/index.html) (2009).
- [R4] Winnemöller, Kyprianidis & Olsen, [XDoG: An eXtended difference-of-Gaussians compendium including advanced image stylization](https://www.kyprianidis.com/p/cag2012/) (2012).
- [R5] He & Sun, [Fast Guided Filter](https://arxiv.org/abs/1505.00996) (2015); [Guided Image Filtering](https://pubmed.ncbi.nlm.nih.gov/23599054/) (2013).
- [R6] Lu, Xu & Jia, [Combining Sketch and Tone for Pencil Drawing Production](https://diglib.eg.org/items/a5ae8570-62a0-4afa-820f-194888f84c73) (2012).
- [R7] Praun, Hoppe, Webb & Finkelstein, [Real-Time Hatching](https://gfx.cs.princeton.edu/pubs/Praun_2001_RH/index.php) (2001); [Fine Tone Control in Hardware Hatching](https://gfx.cs.princeton.edu/proj/fine_tone/) (2002).
- [R8] O'Donovan & Mould, [Felt-Based Rendering](https://www.dgp.toronto.edu/~donovan/felt/felt.pdf).
- [R9] To Nhi Hoang, [Digital Clay Look](https://tonhihoang.com/?page=digital-clay-look), practitioner/student 3D shader experiment.
- [R10] Wang & Yu, [Learning to Cartoonize Using White-box Cartoon Representations](https://openaccess.thecvf.com/content_CVPR_2020/html/Wang_Learning_to_Cartoonize_Using_White-Box_Cartoon_Representations_CVPR_2020_paper.html), CVPR 2020.
- [R11] [Official White-box Cartoonization repository and noncommercial license](https://github.com/SystemErrorWang/White-box-Cartoonization).
- [R12] [AnimeGANv2 repository and commercial authorization requirement](https://github.com/TachibanaYoshino/AnimeGANv2).
- [R13] [RootEncoder API documentation](https://pedrosg94.github.io/RootEncoder/), [filter menu reference](https://github.com/pedroSG94/RootEncoder/blob/master/app/src/main/java/com/pedro/streamer/utils/FilterMenu.kt). Check pinned version.
- [R14] [RootEncoder source and license](https://github.com/pedroSG94/RootEncoder).
- [R15] [Android GPUImage](https://github.com/cats-oss/android-gpuimage), filter references and Apache-2.0 licensing; verify actual upstream revision and notices before reuse.
- [R16] Samsung Developer, [OpenGL ES Usage Recommendations](https://developer.samsung.com/galaxy-gamedev/resources/articles/opengl.html).
- [R17] Android Developers, [Thermal API](https://developer.android.com/games/optimize/adpf/thermal).
- [R18] Android Developers, [Android GPU Inspector](https://developer.android.com/agi), [profiling quickstart](https://developer.android.com/agi/start).
- [R19] MDN, [getUserMedia](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia).
- [R20] MDN, [requestVideoFrameCallback](https://developer.mozilla.org/en-US/docs/Web/API/HTMLVideoElement/requestVideoFrameCallback).
- [R21] MDN, [WebGL best practices](https://developer.mozilla.org/en-US/docs/Web/API/WebGL_API/WebGL_best_practices); web.dev, [Recording video from the user](https://web.dev/articles/media-recording-video).
- [R22] MDN, [HTMLCanvasElement.captureStream](https://developer.mozilla.org/en-US/docs/Web/API/HTMLCanvasElement/captureStream).
- [R23] MDN, [MediaRecorder.isTypeSupported](https://developer.mozilla.org/en-US/docs/Web/API/MediaRecorder/isTypeSupported_static).
- [R24] WebKit, [MediaRecorder API](https://webkit.org/blog/11353/).

## 11. Explicit limitations and author decisions

No current source checkout, latest APK, or target device was inspected or benchmarked for this handoff. Prior APK facts come from the earlier project plan. The rendering graph, internal thresholds, performance budgets, filenames, names/order of presets, quality tiers, and three additional materials are proposed decisions. The owner requested fixed looks and existing choppy motion; preserve them. Clay/felt/paper simulations based on 2D RGB are approximations with possible screen-space texture slippage, not physical material reconstruction. No tested PWA implementation or browser parity is claimed. All unresolved visual, timing, integration, licensing and browser risks have an explicit investigation in Gate A and the research program. Ship only after the relevant evidence gates.

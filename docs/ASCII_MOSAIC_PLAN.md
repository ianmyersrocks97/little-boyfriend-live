# Little Boyfriend — Digital Mosaic ASCII Filter

## Mission

Add a single fixed, full-color ASCII material to the existing Little Boyfriend Android camera app. Deliver a testable APK with the effect on live preview, photo capture, video recording, and the existing gallery/playback path. Preserve the current camera frame, tilt shift, zoom/reveal, color processing, vignette, stop-motion timing, and existing controls. No new app, custom ASCII settings UI, MOM avatar, web port, AI model, or camera pipeline rewrite in this milestone.

## Evidence from reference clip (`7409.mp4`, ~21.57 seconds)

The watermark identifies `@pythonascii`; the editor shows `ascii_player.py — Renderer.convert() + draw()`, lines 259–337. The following is an analysis of observable code, not a recovered complete source tree:

| Clip time | Observed operation |
|---|---|
| 0–3 s | OpenCV area resize to columns × rows; LUT; HSV saturation; BGR to RGB; optional two-sample block mode. |
| 3–6 s | Weighted RGB luminance, rounded density-ramp index, dark cutoff 0.06; 3×3 Sobel derivatives, directional edge substitution. |
| 6–9 s | Brightened foreground color, separately tinted background; blank glyph foreground black. |
| 9–13 s | Previous glyph/color grid comparison; first frame paints all cells. |
| 13–17 s | Changed cells grouped by row into spans, split at gaps greater than six; ANSI cursor and color updates; terminal write. |

The footage depicts dense colored glyphs on a nearly black canvas. Its implementation is CPU Python/NumPy/OpenCV plus ANSI terminal output, not a GPU shader. The exact glyph ramp, LUT construction, saturation/edge/background settings and full source license are not visible. Searches did not establish an exact public repository for this creator. Do not copy the displayed implementation verbatim; independently implement its mathematical operations or adapt appropriately licensed code.

### Reference behavior

- Sample average RGB per rectangular character cell; apply color grading before selecting glyphs.
- For reference parity use gamma-encoded normalized RGB and luminance `Y = dot(rgb, vec3(0.299, 0.587, 0.114))`. Map Y to a ramp ordered by coverage; below 0.06 use blank.
- Sobel on reduced luma grid: `m = length(vec2(gx, gy))/4`; tangent angle = gradient angle + 90°, modulo 180°. Select nearest of horizontal, diagonal, vertical, other diagonal glyph. Match orientation to texture coordinate convention. In clip, edge override requires `m > 0.8 - 0.6*edgeStrength` and `Y > 0.12`.
- Reference foreground in normalized RGB: `0.4*rgb + 0.6*rgb/max(maxChannel(rgb), 1/255)`. Background = `rgb*bgTint`; blank glyph foreground = black. This boost preserves hue while brightening colored strokes. Exact LUT and creator's chosen parameter values are unknown.
- Previous-grid comparison in the original is terminal write optimization, not temporal smoothing. On mobile render a cached GPU texture; optional hysteresis is a new enhancement, not a feature demonstrated by the original.

## Source acquisition

1. Primary GPU donor: https://github.com/mrsarac/glyphbooth (MIT per repository README; verify at pinned revision). Inspect `atlas.ts`, `source.frag`, `effect.frag`, `cells.frag` and relevant tests; exact paths to be discovered. Reuse the coverage-ranked atlas, cell averages and directional Sobel selection; do not import the application shell/audio/UI.
2. CPU reference candidate: https://github.com/Ken70-afk/Video-to-ascii-art (MIT per README; distinct project, not the video creator's code). Use only if useful for offline fixture generation, not as Android runtime dependency.
3. Android API: https://developer.android.com/reference/androidx/camera/core/CameraEffect and https://developer.android.com/reference/androidx/camera/core/SurfaceProcessor. Only if the app already uses CameraX and no reusable GL pipeline exists, integrate through a compatible SurfaceProcessor targeting preview/video/photo or use the existing processed-frame capture route. Confirm installed CameraX version.
4. JetBrains Mono font in Glyphbooth is SIL OFL 1.1. Verify font and dependency licenses; preserve required notices. Pin the source commit, record changes and attribution in THIRD_PARTY_NOTICES. No source cloning into the active app root.

## Gate 0 — Baseline and integration audit

- Locate actual Little Boyfriend repo/branch/build system; record HEAD, dirty state and tested APK/version. Do not assume historical APK 0.2.0 is the latest checkout. Create a dedicated branch without touching unrelated changes.
- Trace camera input (OES/SurfaceTexture or actual implementation), UV/crop/orientation transforms, existing effect and frame compositor, stop-motion scheduler, photo capture and encoder. Identify a shared processed-scene texture consumed by all outputs. Inspect only relevant files and summarize actual locations in `docs/ascii-filter-integration.md`.
- Build/run baseline and capture performance and screenshot samples. If baseline cannot run, log blocker and avoid broad rewrites. If material interface already exists, add one enum/preset and implementation; preserve defaults.

## Gate 1 — Offline reference and atlas

Implement a small independent Python/OpenCV or existing test harness with deterministic source fixtures: RGB/gray ramps, black image, diagonal/horizontal/vertical lines, colored flowers, face, moving hand. Implement the math above and save glyph-ID, RGB and rendered PNG outputs. CPU reference is development-only; no Android Python/OpenCV dependency unless already required by unrelated existing app features.

Generate a single texture atlas with a bundled licensed monospaced font. Include space, punctuation, letters and digits; sort fill candidates by measured ink coverage (space first), and keep edge glyph IDs separately. Generate a 256-entry coverage LUT or explicit density ramp; test coverage monotonicity and atlas UVs (padding to prevent bleed). Prefer raster masks for initial size; no SDF requirement. Include edge orientation tests to avoid diagonal flips with front-camera transforms.

## Gate 2 — Native GPU filter

Use the existing GL renderer; target OpenGL ES 3 where supported (GLSL ES 300), or the existing compatible API if different. No GPU readback per frame, per-glyph draw calls, DOM/terminal view, ML, or CPU bitmap conversion.

Pipeline:

```
Camera + existing orientation/crop
 -> existing scene grade, tilt shift, miniature zoom + sampled motion timing
 -> scene RGB texture (not physical frame/UI)
 -> PASS A: cell-sized RGB average texture (area reduction or mipmapped sampling)
 -> PASS B: cell-sized glyph ID + foreground/background color textures
            (Sobel on the reduced grid; optional cached previous state)
 -> PASS C: sample glyph atlas to compose high-resolution mosaic
 -> existing container/foreground/frame/vignette compositor
 -> preview + photo/video output according to existing capture framing contract
```

Use cell coordinates based on scene output dimensions, not sensor orientation or physical app UI. Keep font aspect ratio; crop/pad partial cells consistently. Preallocate textures and FBOs, clamp border samples, avoid NPOT/mipmap/OES assumptions: resolve OES into a 2D texture before mipmapping, if applicable. Use nearest cell metadata reads and appropriately filtered atlas masks. Sample only the cached mosaic on held frames. Keep the full camera pipeline alive while the existing stop-motion logic controls accepted frame timestamps.

Suggested internal implementation interfaces (adapt naming to repo):

```
AsciiPreset { cellWidth, cellHeight, darkCutoff, edgeStrength,
              edgeMinLuma, saturationMultiplier, bgTint }
AsciiRenderer.init(glContext, atlas, config)
AsciiRenderer.renderAcceptedFrame(sceneTexture, size, timestamp)
AsciiRenderer.cachedTexture()
AsciiRenderer.reset(reason)
AsciiRenderer.release()
```

Color composition: `mix(bg, fg, atlasMask)` for occupied cells; blank cells draw only the background. For the dark canvas preset, explicitly suppress near-black background tint where desired. Preserve source hues and do not tint physical container graphics. Avoid accidental double saturation/color-space conversion. If the source is HDR, use the existing SDR tone-map before applying the reference luma math, and validate recorded output.

## Gate 3 — Fixed material art direction

One material entry: `Digital Mosaic` (internal ID e.g. `ascii_mosaic`). Default look: colored glyphs, dark canvas, no added glow, no fake code rain, no unrelated overlay text. Full coverage of the camera scene; no subject segmentation needed. Preserve flowers/skin/objects with directional edge glyphs, not a block-pixel aesthetic. Dense enough for faces but readable glyphs.

Initial developer-only values (not recovered creator settings):

| Parameter | Starting value |
|---|---|
| Output | Existing aspect/resolution; target 1080×1920 where supported |
| Default cell dimensions | 8×12 output pixels (135×160 cells on 1080×1920) |
| Fine internal candidate | 6×10 pixels (180×192 cells) |
| Lower-cost candidate | 10×16 pixels (108×120 cells) |
| Dark cutoff | 0.06 |
| Edge strength | 0.65; threshold ≈0.41 |
| Minimum edge luma | 0.12 |
| Saturation multiplier | 1.1, account for existing saturation |
| Foreground boost | 60% peak-normalized color, 40% source RGB |
| Background tint | 0.02–0.05; choose one after comparison |
| Stop-motion | Respect existing mode, especially 8 accepted scene updates/s |
| Preview/record refresh | Existing output clock, e.g. 30 FPS recording |

All values are internal. Do not expose sliders. Select one density and one appearance based on phone tests; if hardware fallback needed, decrease grid resolution deterministically, not frame rate arbitrarily. Preserve user's existing motion/focus/frame/color controls and material-off behavior.

## Gate 4 — Temporal stability and capture integration

- Use the existing sampled-frame clock (8 FPS means about 125 ms between new scene samples); do not create a competing timer or add latency to motion processing. Hold the glyph arrangement across presentation ticks. At 30 FPS video, some holds are 3 and others 4 encoded frames; use timestamps rather than assuming a constant integer ratio.
- If stationary-cell flicker is excessive, add a small coverage hysteresis or cell color delta threshold, reset on scene/camera/preset/size changes. Compare against baseline; reject visible trails. Do not freeze moving edges to suppress noise.
- Ensure a screenshot/photo actually captures the rendered material and the video encoder receives the same effect, not raw camera frames. Keep current intentional photo/video frame composition and microphone/audio behavior. Gallery opens processed media; no new gallery redesign.
- Check encoder bitrate and color subsampling: very fine red/blue strokes can become muddy in 4:2:0. Choose readable glyph size and supported bitrate; inspect exported MP4, not just preview. Do not force unsupported formats.
- Handle switching cameras, orientation, pause/resume, context loss, camera permission, capture interruption, and material switch; reset cached grid/atlas as needed; release resources on teardown.

## Gate 5 — Verification and release

1. Test synthetic color/brightness ramps, blank cutoff, directional edge orientation, atlas alignment, black/white, front/rear camera mirroring, non-square cells, and off-mode regressions.
2. Physical Android tests: outdoors, flowers, face close-up, indoor/low-light, slow hand motion, quick pans, tilt-shift extremes, existing container frames and zoom/focus reveal. Record before/after comparison, photos and 30-second MP4. Check gallery playback and A/V sync.
3. Performance acceptance targets (not measured): 1080p on target phone where supported, 8 glyph updates/s in extreme stop-motion, no unbounded queues, no GL readbacks, no crashes; target incremental GPU p95 ≤ 8 ms per accepted scene update, maintain baseline presentation cadence, no sustained queue backlog. Run 10-minute preview and recording thermal tests; compare baseline CPU/GPU/thermal/frame drops. If target missed, document measured values and use deterministic quality fallback before changing effect style.
4. No regressions in ordinary camera, capture, audio, gallery or frame selection. Material off should return original path without extra passes. Confirm offline operation.
5. Build installable versioned APK using the repo's existing signing/build process. Include SHA-256, version, commit, test results and known issues. Install on physical phone and verify; report emulator-only tests separately. No production upload without the user's normal release authorization.

## Agent loop and cost limits

Use one bounded implementation agent with reviewer/test checkpoints; do not start unrelated research or multiple parallel full-context agents. Keep this file as immutable spec; create a rolling checkpoint ≤1,000 words and a small relevant-file manifest. Load only current gate's files; cap each context packet around 12k input tokens; roll over before large logs fill context. Summarize test output and retain raw logs on disk; retrieve excerpts only on failure. Track input/output/cached-read tokens and cost at every gate; default total ceiling 60k input tokens (including cached reads), 15k output tokens and $15 paid API spend, whichever is reached first. Stop earlier if provider billing cannot be measured or cap cannot be enforced; return checkpoint, evidence and next action rather than silently exceeding limits. No repeated full repo dumps or cache replay. Work through gates with baseline, implementation, review, regression and measured evidence; do not label untested results verified.

## Deliverables

- Existing app with one selectable, fixed Digital Mosaic material.
- Versioned test APK, screenshots, recorded MP4 and performance logs.
- Offline reference fixtures and shader/atlas tests.
- Source/license manifest and integration notes; concise changes/known limitations.

## Scope and blockers

The full `@pythonascii` source and license are not established; the plan is based on visible algorithms and independently licensed sources. The actual Little Boyfriend repo and current render stack have not been inspected in this research session; Gate 0 must resolve integration points. Parameter choices, GPU timings, and output resolutions are hypotheses/targets, not verified on device. Future MOM avatar or iOS/WebGL port is out of scope until this APK is accepted.

# PLAN V3: unblock the page + local surround generation + AR dollhouse (24 Nov 2026)

Source: Ian's screenshot of mominc.online/games/lilboyfriend/ stuck at "The download stopped" (~10%).

## What is actually broken
- `/tv/game-loader.js` covers the WHOLE Lil Boyfriend page (`body>* {visibility:hidden}`) until the
  28 MB museum pack (`/tv/game-packs/lilboyfriend.json`, 115 files, incl. other games' badges/SVGs)
  finishes. On a phone link it stalls and the page is unusable.
- The APK link is a footer text link next to an old 0.2.0 link.

## Phase 1: site (mominc.online), small PR
1. Lil Boyfriend page renders immediately. The pack download becomes a slim bar fixed to the
   BOTTOM of the page (progress + retry), not a full-screen cover. Opt-in per game
   (`data-loader="bar"`), other games unchanged.
2. "Tour the museum" waits on the bar only when tapped before the pack finishes.
3. Trim the pack: drop assets the museum never loads (other games' badges, drgf SVG, etc.).
4. Bottom of the page: one clear "Little Boyfriend LIVE camera" download card (latest APK only,
   size + version). Remove the 0.2.0 link.
Check: phone-width load on throttled 3G, page usable at once, bar finishes or retries, museum still plays.

## Phase 2: local generation, two model options (APK, Gate D)
Generation runs on the phone. No server, no key. Output is SMALL on purpose: the surround is
viewed blurred through the magnifying square, so 256 to 512 px is enough; never HD.
The live person/aperture is never generated (existing source-preservation rule stays).

| Option | Model | Size | Role |
|---|---|---|---|
| Small (default) | MI-GAN inpaint/outpaint, ONNX Runtime Mobile | ~30 MB | instant blurry fill, any phone |
| Large | Stable Diffusion 1.5 inpainting, int8, ONNX Runtime (or MediaPipe if inpaint path works) | ~1 GB | richer rooms/dollhouse, Pixel-class only |

- Settings > Scene: picker Small / Large / Procedural (current). Large downloads on demand over
  Wi-Fi with progress, resumable, checksum-verified; Small can ship inside the APK.
- New `LocalGenSceneSource : SceneSource` (Scene.kt). Input = downscaled sharp reference with the
  aperture masked; output plate gets the same gentle blur before compositing. Timeout/cancel/fallback
  to procedural per §9.4 of PLAN_V2.
- Spike first (1 day): run both on the Pixel 10, record latency + peak memory at 256/384/512.
  If Large > 45 s at 384 px, it stays opt-in "high quality" only.

## Phase 3: AR dollhouse
- Add ARCore (Pixel supports it). After generation, the plate is mapped onto a box/dollhouse
  anchored in world space; moving the phone shows correct perspective/parallax of the container.
- Focus follows distance to the anchor: a sweet-spot distance is sharpest ("comes into focus"),
  closer drifts softer, and past a far limit the whole image blurs out completely.
  `blur = smoothstep(near, sweet, d)` reversed + `smoothstep(sweet, far, d)`, tunable in Scene tab.
- Tracking lost = frosted safe state (existing rule). No regeneration while the user just moves.
Check on Pixel: walk around the box, perspective holds, blur at far distance is total.

## Phase 2 status (0.5.0, branch w/local-gen): skeleton built, NOT device-tested
- Settings > Scene: Small / Large / Procedural picker (pref `sceneModel`, default Small), download status + button.
- `LocalGenSceneSource` (LocalGen.kt) + pure `LocalGenMath` (mask, canvas, composite, blur, aperture punch) + `ModelDownloader`/`ModelManager`.
- Pipeline: GlassFilter grabs the sharp PRE-glass frame (288x512) -> pasted into the aperture of a 288x512 canvas (grey elsewhere), mask 255 = aperture ->
  MI-GAN fills the rest -> reference pixels restored exactly -> 3 px double box blur -> bilinear to 720x1280 -> aperture alpha forced to 0 at full size.
  30 s timeout (coordinator prepTimeout is 45 s), cancel via `RunOptions.setTerminate`, any failure -> ProceduralSceneSource immediately (logged `LBFLocalGen`).
- Large: download manager + `Sd15InpaintEngine` stub (throws -> procedural). `Models.LARGE.url` is null until a file is vetted.
- **Small model: first-run download, not bundled.** The model is only 27 MB, but ONNX Runtime itself adds ~29 MB (arm64) / ~35 MB (x86_64) of stored .so files:
  the debug APK went 24.8 MB -> 88.5 MB (both ABIs) before any model, and ~115 MB with it. Bundling would also put a 27 MB blob in git history. Download (HTTPS, resumable,
  SHA-256-checked, auto-starts on unmetered networks when Small is selected) keeps the model out of git and the APK; until it lands the app uses Procedural, so nothing regresses.
  Size lever left for a phone-only build: drop `x86_64` from abiFilters (about -35 MB); not done because the emulator needs it.
- Device spike still owed (needs the Pixel): latency + peak memory at 256/384/512, y-flip check of the reference grab, visual check of seam at the aperture edge.

## Spike findings
**Small (MI-GAN)** verified on desktop onnxruntime (CPU): `migan_pipeline_v2.onnx` inputs `image` uint8 [1,3,H,W], `mask` uint8 [1,1,H,W] (255 = keep, 0 = generate), output `result` uint8 [1,3,H,W]; dynamic H/W; pre/post-processing (crop around mask, resize to 512, blend) is inside the graph. 288x512 with our aperture mask: ~0.65 s/run on a desktop CPU (phone number unknown). The graph's blend leaves interior pixels slightly off (not bit-exact), which is why `restoreKnown` copies the reference back and `punchHole` removes the aperture entirely.

**Large (SD 1.5 inpainting), best Android-runnable options found (24 Nov 2026, Hugging Face API + file listings):**
| Option | Size | License | Verdict |
|---|---|---|---|
| ONNX fp16 diffusers-style export `RanaLLC/stable-diffusion-v1-5-inpainting-onnx-fp16` (rev a612b433…) | unet 1720 MB, text_encoder 246 MB, vae_decoder 99 MB, vae_encoder 68 MB, (+safety_checker 609 MB, skippable) = ~2.13 GB | none stated on the repo; base `benjamin-paine/stable-diffusion-v1-5-inpainting` is CreativeML Open RAIL-M | Only ready ONNX inpaint set with an encoder, but fp16 + 2 GB: not "~1 GB int8", poor on phone CPU. Unvetted uploader. |
| ONNX fp32 split `JasonYANG170/sd15-inpainting-onnx-fp32` (rev 2b359848…) | unet.onnx 2 MB + external weights (not listed as files), text_encoder 492 MB, vae_decoder 265 MB, vae_encoder 137 MB | creativeml-openrail-m | Metadata-only unet listing; needs verifying; fp32 is bigger still. |
| Self-convert from `stable-diffusion-v1-5/stable-diffusion-inpainting` (fp16 safetensors: unet 1719 MB, text enc 246 MB, vae 167 MB; ~122 likes, 327k downloads) via Optimum/Olive, then ORT weight-only int8 quantization | est. unet ~0.86 GB + text enc ~0.12 GB + vae enc/dec ~0.1 GB = ~1.1 GB | CreativeML Open RAIL-M (attribution + use restrictions, must pass on) | Realistic route to the plan's "~1 GB int8". No public pre-quantized int8 SD1.5-inpaint ONNX found. We would publish and pin our own conversion with a SHA-256. Needs a quality check of int8 UNet and a tokenizer + scheduler in Kotlin. |
| MediaPipe Image Generator | SD 1.5 text-to-image converted bins, ~1 GB | model license applies | Supports text-to-image and condition plugins (face, edge, depth) per its docs; no inpainting task, so it cannot do aperture-masked outpaint. Rejected for this use. |
| Qualcomm AI Hub SD 1.5 | n/a | n/a | Snapdragon NPU only; the Pixel (Tensor) cannot run it. |
Recommendation: self-converted int8 ONNX hosted on our own storage, behind the existing downloader, only after the Pixel spike confirms Large <= 45 s at 384 px (otherwise it stays opt-in "high quality"). Pipeline work still to do: CLIP tokenizer, PNDM/DDIM scheduler loop, VAE encode of the masked image, 9-channel inpaint UNet input, latent-space mask blend, VAE decode.

## Order / owners
P1 site worker (Sonnet) -> PR, Ian checks on phone, go live on his go.
P2 spike -> P2 build (worker) -> APK 0.5.0. P3 after P2 lands. Local LM Studio workers for grunt
edits per use-local-agents rule.

## Open
- Large model: SD1.5-inpaint ONNX vs MediaPipe path decided by the spike.
- Web version of the AR camera: not planned; the APK is the camera.

## Phase 3 status (0.6.0, branch w/local-gen): AR hold zone + spatial depth, NOT device-tested
Ian 24 Nov: after loading, the phone can be held within a safe angle; the out-of-focus house gets an iPhone-Spatial-Scene-style depth effect.
- `PoseTracker` (Stability.kt): game rotation vector, pose locked when the reveal starts. `PoseMath.relative` -> yaw/pitch/tilt (unit-tested).
- Coordinator: in REVEALING/FOCUSED, hand wobble / background drift no longer invalidate. Only aim past `limitDeg` (debounced) or a real shake (`shakeAbove` = 4x) rescans.
- GlassFilter: defocus = smoothstep(safeDeg, limitDeg, tilt) -> fully blurred at the limit. COMPOSE_FRAG shifts the surround by aim x depth
  (depth = distance from the live hole, so the hole/focus plane never moves; matching overscan stops edge smear). Headless WebGL render checked.
- Settings > Scene: "Safe hold angle" (5-30, default 15; limit = +10) and "Depth effect" (0-1, default 0.6).
- Not done: ARCore translation/world anchor and distance-based focus (plan above). Rotation-only covers "hold in a safe angle"; add ARCore if walking around the box is wanted.
- Device knobs: `PARALLAX` (0.05) sign/strength in GlassFilter, `shakeAbove`.

# CHECKPOINT - 2026-11-25 (v0.16.0 versionCode 17, branch w/lb016, Ian's plan docs/LB016_PLAN.md)

**Base:** be8f9ce = live 0.15.0 (rollback target). Not pushed, not on the site. APK dist/moms-little-boyfriend-live-0.16.0.apk (debug key, same signer as 0.15.0) sha256 9ffc0fc7f41642a50ebdc9fb40032bf6c9cf1ab78f951fc9b7dd084345fde189, 92.3 MB.
Lanes merged clean: w/lb016-look (A: Natural defaults + Reset, Material Size slider/uMatSize for every look), w/lb016-weave (B: Watercolor/Knitted/Corduroy/Corrugated Cardboard rebuilt as synthesis), w/lb016-topdown (C: TopDownController + on-screen Top-down button, lift fixes), w/lb016-slow (D: Slow 75%/50% + bounded live burst + slow export). Notes: docs/lb016/LANE_A..D.md.
Merged tree: 269/269 unit tests, assembleDebug OK, 110/110 shader compiles (WebGL1+2, surface + legacy), topdown harness 19/19, 1.00x looks bit-identical except printed_comic 1/255.
Gates: G0-G3 done on SwiftShader pixels; G4-G6 logic + harness only. Every phone item is BLOCKED (phone): look GPU cost (knit/watercolor heaviest), real ARCore depth readiness/lift/recenter thresholds, slow export encode + A/V sync (export is VFR ~22.5/15 fps nominal, 8 unique/s), live burst feel. Phone lists: docs/PERSPECTIVE_DEVICE_TESTS.md T1-T11, docs/lb016/LANE_D.md.
Ship like 0.15.0 on Ian's go (signed releases.json + both cards).

---# CHECKPOINT - 2026-11-25 (v0.14.0, branch w/perspective, Miniature Perspective Phases 0-5, all flags OFF by default)

**Commit:** see `git log -1 w/perspective`. **Rollback = 04b503f** (live 0.13.0). Not pushed, not on the site.
APK dist/LittleBoyfriendLIVE-0.14.0-debug.apk sha256 81f71d9dd8a5fdb3d0aeb7a0fff2feea164a5aa716b5d314dfec20d0b888e81f.
Lanes merged: w/perspective (G0/G1) + w/perspective-mesh (G2/G3) + w/perspective-mat (G4) + w/perspective-cache (G5).
Unit tests 226/226. WebGL (swiftshader): depth focus 18/18, mesh/lift 41/41, cache 15/15, materials 86 compiles + 114/114 flag-off pixel-identical renders.
Dev toggles in Gear > Diag: Perspective (kill switch), Depth focus, Depth mesh, Virtual lift, Textures 3D, Surface cache, Debug view.
Every gate is UNVERIFIED on hardware (no phone connected). Device list: docs/PERSPECTIVE_DEVICE_TESTS.md (steps 1-17).
"Quilted" in the plan has no matching look; Cross-Stitch got the quilting upgrade (needs Ian's confirmation).

---
# CHECKPOINT - 2026-11-25 (v0.14.0, branch w/perspective, Miniature Perspective Phase 0 + 1)

**Base:** 579e64c (= 04b503f live 0.13.0 + plan/contract). **Rollback = 04b503f** (0.13.0). Not pushed. APK dist/LittleBoyfriendLIVE-0.14.0-debug.apk (versionCode 15, dist git-ignored), sha256 8b484e01e47152f2a3eb128f48b5a4c9e5f343e94b6b7c3590a728925ebceeed (debug build, ~97 MB incl. ARCore natives).

## What changed
- Kill switch pref `miniaturePerspective` (default OFF) + phase flags `depthFocus/depthMesh/virtualLift` + DebugView cycle, all in Gear > Diag (no rail/public UI). Refused while recording/streaming. OFF = original Camera2Source, original shaders, no ARCore class touched (activity only calls `ArCoreGate` from the toggle tap / start-up with the pref on).
- `ArCoreSource : VideoSource` (own thread + EGL, RGBA8888 with 8-bit alpha): session.update() BLOCKING -> OES camera texture -> RootEncoder's SurfaceTexture, depth in alpha (DepthCodec), `FrameMeta` every frame, any failure/surface loss/camera disconnect -> release everything -> Camera2Source. Front camera flips back to Camera2. ARCore 1.57.0 pinned (optional manifest entries, notice added).
- MiniatureFilter (flag on + depthFocus + Q1 only): held pre-material alpha is the depth; robust median focus depth from a 24x32 alpha readback per fresh pose (200 ms smoothing); CoC proxy blended 70/30 with the band; foreground dilation; crease + faint normal shading; DEPTH/VALIDITY/NORMALS debug views; opaque copy for the material stage; output alpha always 1; `sceneStage` hook (fresh renders, before material, only when depthMesh and a stage is set; init/release owned by the filter).
- Q0/Q1 controller (3 s up, immediate down; flag off, no tracking, no live depth, stale meta, thermal >= severe -> Q0). Diag line: AR state, tracking, depth live + age + size, tier, camera fps, focus metres, why.
- Decisions D3-D5 appended to docs/PERSPECTIVE_DECISIONS.md. Contract (Perspective.kt) unchanged.

## Tests / evidence
- Unit tests 166/166 (19 new in PerspectiveMathTest: codec round trip + GLSL constants + blit encode twin, intrinsics mapping x3 aspect ratios, pose convention + pitch sign, staleness, depth-plane stride packing, config pick, quality hysteresis, focus median/smoothing, band mask, fade). `assembleDebug` OK.
- `node tools/perspective/shader_check.mjs` (WebGL1 / GLSL ES 1.00, swiftshader): 8 programs compile (7 existing/new + the ARCore blit with the external sampler swapped for sampler2D); 18 pixel checks ALL OK on a synthetic near box on a far plane: focus far -> box blurred, bg sharp; focus box -> box sharp, bg blurred, foreground dilation ring sharp; mix 0 == original composite exactly; crease darkens the groove ~6%, floor ramp with 8-bit terraces < 1.5%; alpha 255 on every path; blit codes == DepthCodec, invalid/off -> 255, no blended codes across the jump. PNGs + contact_sheet.png in docs/evidence/perspective/.

## NOT verified (no device; everything physical)
ARCore session start/depth on Pixel 10, alpha really surviving SurfaceTexture -> OES sampling, depth/camera coordinate coincidence and orientation (DEBUG DEPTH), pose/intrinsics convention against the real frame, 30 fps pacing and thermal, recording/photo parity, ARCore install flow, source swap timing (front flip, resume), preview-surface teardown join (<= 2.5 s on the main thread), `Image.timestamp` on depth images (assumed = camera frame; 0 treated as current frame), APK size.

## Open risks
1. Framing assumption D3 (portrait buffer, ROTATION_0 display geometry): if the picture is rotated/mirrored on device, the fix is in ArCoreSource.start (buffer size) or the NDC quad, nothing else.
2. 8-bit alpha depth terraces beyond ~3 m; bilinear blending of codes at invalid borders (1-2 px). Upgrade: side R16 texture.
3. ARCore `AUTOMATIC` depth may not exist for the rear camera of some phones: gate refuses, camera stays normal.
4. Q0 -> Q1 re-renders the held pose once (needsRender) so tier switches don't leave a stale held frame.
5. ARCore classes can still be loaded by the verifier only if something calls ArCoreGate; OFF path never does.

---
(previous checkpoint)

# CHECKPOINT - 2026-11-24 (v0.8.0, branch w/memory-universe)

**Contract:** docs/MEMORY_UNIVERSE.md (followed as written). APK dist/LittleBoyfriendLIVE-0.8.0-debug.apk (versionCode 8, dist git-ignored). Unit tests 89/89 (6 new: UniverseSlots + catalog JSON). Not pushed.

## What exists
- Rail Gallery -> chooser (Album | Memory Universe), same recording/streaming guard. Album path unchanged.
- MemoryUniverseOverlay: plain WebView, serves only https://lbf.universe/ from shouldInterceptRequest (assets/universe, /catalog.json, /thumb/<slot>?s=), everything else 404, shouldOverrideUrlLoading true, file/content access off, DOM storage off, no cache. One @JavascriptInterface `LBF` with open(slot)/back(). Thumbs via loadThumbnail on a 2-thread pool, cancelled on hide/pause. No URI/name/path logged or sent.
- UniverseSlots (pure): _ID -> slot, prefs `lbf_universe`; new ids max+1 oldest first; deleted slots stay reserved; rename-stable. Catalog JSON hand-built (no new deps), maxSlot included so layout never reflows.
- Web: vendored XP flight (byte-identical, PROVENANCE.md) + glue universe.mjs/css/html. Sector = 10 slots on chapterConstellation, oldest top, newest bottom, start at bottom. Press-hold flight, ship, lasers, asteroids, warp hyperjump (Home/Oldest) unchanged; tap (<250 ms, <12 px) on a panel = LBF.open. At most 48 imgs with src (IntersectionObserver 1 screen load / 2 screens drop). Empty state per contract. No ambient video (Gate E not built).
- GalleryOverlay.showSingle(item) reuses the viewer (no grid); delete -> universe reloads catalog. Back: viewer -> universe -> camera. Activity onPause pauses the WebView.
- AlbumRepository.Item gained w/h/durMs (defaults, old callers compile).

## Evidence
tools/universe-harness/run.mjs (Playwright, 412x915, 10/100/1000 items): flight moves scrollTop, tap -> open(slot), hold opens nothing, <=21 imgs with src, 0 requests off origin, 60 fps / longest frame 17 ms (headless Chromium, software GL: NOT a phone number). Screenshots + results.json in docs/evidence/universe/.

## Not verified (no device)
Real WebView: shouldInterceptRequest for module scripts/CSP, visibilitychange on WebView.onPause, loadThumbnail speed, touch flight feel, back gesture stack, viewer-over-universe on a Pixel, Chrome-vs-WebView frame rate on 100+ sectors. Video w/h for rotated clips may be unrotated (panel letterboxes, no crash).

## Next
Install on Pixel; if module loading is blocked, check WebView version / mime. Then Gate E ambient video spike, Gate D2 detail tier.

---
(previous checkpoint)

# CHECKPOINT - 2026-11-24 (v0.4.0, branch w/viewfinder-v2, Gate B viewfinder + Gate C)

**Commits:** 1c271ea frame+rail+panel, 9ced977 coordinator+tests, da21b1b glass/scene/stability/wiring, e0b93ad version. APK dist/LittleBoyfriendLIVE-0.4.0-debug.apk (versionCode 4, dist is git-ignored). Unit tests 54/54.

## What exists
- Chain: MiniatureFilter (held pose) -> GlassFilter (scene composite, zoom, curved glass, frosted defocus, every tick) -> FinishFilter (grain, last). Frame/rail/gear are views over the SurfaceView, never encoded.
- CoachFrameAdapter + RailButton: Coach housing port (rail gradient 160deg, 8 bolts, 4-channel 9000 ms strip, aura); nameplate dropped. Window is 9:16 = encoder aspect. Palette = Coach default + 8 hue-knob steps (every 3rd), wraps. Strip button cycles COACH purple / TINTED from frame hue / OFF. Both in prefs (frameIdx, stripMode); repaint only.
- Rail: frame colour, strip, photo (dimmed until Focused; tap explains), record (REC clock), gallery. Gear opens the old tab panel (+ new Scene tab: bypass, style, reveal s, final scale, stability s, re-scan).
- ViewfinderCoordinator = Section 9.4 machine with revisions, conjunctive gate (surface, stable, candidate, valid, GL upload, GL trial composite, alignment), hysteresis, cooldown, retries, fallback, surface-loss reset. RevealMath: log-scale smoothstep zoom, defocus smoothstep(0.10,0.85). Thresholds in VConfig / StabilityAnalyzer are starting values.
- SceneSource interface (Gate D plugs in); ProceduralSceneSource draws cardboard + dollhouse with a transparent live hole (validated by pixel probes).
- Stability = gyro + accel jerk + 24x42 background luma diff at ~8 Hz, centre downweighted.

## Not verified (no device; emulator will not boot)
Everything visual and GL: shader compile, frame look vs Coach screenshots, strip animation, scene art, reveal smoothness, stability thresholds, photo after Focused, record through reveal, preview-vs-encoder crop. 

## Next
Install on Pixel, tune thresholds/blur radius, check cold-start frosted frame. Gate D generation client.

---
(previous checkpoint, v0.3.0)

# CHECKPOINT - 2026-11-23 (v0.3.0, branch w/viewfinder-v2, engine half of Gate A + B)

**Objective:** plan docs/PLAN_V2_COACH_FRAME.md Gate A + the Gate B pieces that do not need the Coach frame UI. Map: docs/IMPL_MAP_V2.md.
**Commits:** 88267fe (stage split, colour/grain, Look schema 2, presets, version 0.3.0) and 00340f2 (photo, album, gallery, export) plus the wiring/docs commit after it.
**APK:** dist/LittleBoyfriendLIVE-0.3.0-debug.apk (versionCode 3). Unit tests 28/28 (Look migration, album-name rules, speed timeline, 10 Hz pose hold, cadence).

## Decisions
- Look split: MiniatureFilter = held pose (blur only); FinishFilter = grade + indoor colour + grain on EVERY output tick. Future zoom/glass passes slot between/after as extra filters.
- Look schema 2 appends 7 params (warmth, tint, vibrance, roll-off, grain, grain size, saved speed). Schema-1 JSON loads with neutral new fields. "Little Boyfriend" -> Classic (15 Hz, stored pref remapped); default for new installs = "Stronger miniature" (10 Hz, 1.5x, Low grain).
- Photo = RootEncoder takePhoto at encoder size (real dims, not sensor), recipe read on the GL thread in the same tick; JPEG; IS_PENDING publish. Readiness hook is a plain lambda (Gate C plugs in).
- Speed export: Media3 1.8.0 SpeedChangeEffect + FrameDropEffect(30) + SonicAudioProcessor(pitch 1). 1.8.0 has no EditedMediaItem.setSpeed, so no double retime. Master published on failure; sidecar recovery at launch.
- Gallery: in-activity overlay, refused while recording/streaming (session never rebuilt). Back via OnBackInvokedCallback (targetSdk 37).

## Not verified (no device)
Emulator crashed on launch, so NO runtime smoke test of anything above: GL shaders, takePhoto in preview-only state (expected to work; 3 s guard if not), MediaStore rename on a real album, Transformer output duration/pitch, grain bitrate cost. Real test = Ian's Pixel 10.

## Next
1. Install on Pixel: Photo (dims shown in toast), 60 s record at 1.5x -> ~40 s, voice pitch unchanged, album rename survives restart, A/B indoor colour vs Classic.
2. Coach-frame agent: replace temporary Photo/Saved/Gallery buttons; call controllers as-is.
3. Gate C: ViewfinderReadiness (stub in IMPL_MAP_V2.md) + glass/zoom passes after FinishFilter order review (grain must stay last).

# CHECKPOINT â€” 2026-11-23 (plan Rev 2)

**Repo:** D:/Repos/little-boyfriend-live Â· package `com.mominc.littleboyfriend` Â· v0.1.0
**Pinned:** RootEncoder 2.8.1 = cca548ab7942ab50d34dede272d5da90d46c6b67 (JitPack) Â· AGP 9.3.2 Â· Gradle 9.7.1 Â· JDK 21 Â· compile/target SDK 37 Â· minSdk 29

## Done (Phases 1â€“2, Phase 3 basic)
- Camera2 preview, 9:16 portrait, record â†’ Movies/LittleBoyfriend (MediaStore).
- MiniatureFilter: 4-level separable blur pyramid + band mask + unsharp + colour as one RootEncoder filter, so preview = record = stream.
- Live motion cadence (P0): Cadence slot scheduler; Natural/20/15/12/10/8; LB preset = 15; one-tap Natural; counters.
- Presets: 4 built-in + save/reset/lock, JSON copy/paste (schema 1, strict validation).
- RTMP(S): session-only key, scheme check, explicit confirm, bounded 1/2/4/8/15 s reconnect, stop on auth error / leaving foreground.
- Stream-key hygiene: RootEncoder Log calls rerouted to NoLog at build time (ASM) + R8 strips Log in release.
- Thermal: status shown; CRITICAL stops record/stream.

- **v0.2.0 Miniature Voice** (patch): exact +3â€¦+6 oct (default +4) + separate Speech-friendly semitones; native Signalsmith DSP with anti-alias; 64 ms latency; bypass keeps timing; mute on failure. Host acceptance PASS; see VOICE_PATCH.md.

## Evidence
DEVICE_TESTS.md + VOICE_PATCH.md. 22/22 unit tests; voice DSP host acceptance PASS. Emulator only â€” **no Pixel run yet**.

## Next
1. Pixel 10 install + DEVICE_TESTS checklist + Voice tab self-test (band orientation, 15 fps cadence, A/V, thermal at 1080p).
2. G0: Ian checks TikTok LIVE Center for an RTMPS URL/key (TIKTOK_GATE.md).
3. Shutter 1/120â€“1/250 control (needs Camera2 manual sensor access beyond RootEncoder's API).
4. 60 fps capture option; thermal downgrade ladder; foreground service only if background is needed.
5. Release keystore (outside repo) + signed APK + SHA-256.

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

# CHECKPOINT — 2026-11-23 (plan Rev 2)

**Repo:** D:/Repos/little-boyfriend-live · package `com.mominc.littleboyfriend` · v0.1.0
**Pinned:** RootEncoder 2.8.1 = cca548ab7942ab50d34dede272d5da90d46c6b67 (JitPack) · AGP 9.3.2 · Gradle 9.7.1 · JDK 21 · compile/target SDK 37 · minSdk 29

## Done (Phases 1–2, Phase 3 basic)
- Camera2 preview, 9:16 portrait, record → Movies/LittleBoyfriend (MediaStore).
- MiniatureFilter: 4-level separable blur pyramid + band mask + unsharp + colour as one RootEncoder filter, so preview = record = stream.
- Live motion cadence (P0): Cadence slot scheduler; Natural/20/15/12/10/8; LB preset = 15; one-tap Natural; counters.
- Presets: 4 built-in + save/reset/lock, JSON copy/paste (schema 1, strict validation).
- RTMP(S): session-only key, scheme check, explicit confirm, bounded 1/2/4/8/15 s reconnect, stop on auth error / leaving foreground.
- Stream-key hygiene: RootEncoder Log calls rerouted to NoLog at build time (ASM) + R8 strips Log in release.
- Thermal: status shown; CRITICAL stops record/stream.

- **v0.2.0 Miniature Voice** (patch): exact +3…+6 oct (default +4) + separate Speech-friendly semitones; native Signalsmith DSP with anti-alias; 64 ms latency; bypass keeps timing; mute on failure. Host acceptance PASS; see VOICE_PATCH.md.

## Evidence
DEVICE_TESTS.md + VOICE_PATCH.md. 22/22 unit tests; voice DSP host acceptance PASS. Emulator only — **no Pixel run yet**.

## Next
1. Pixel 10 install + DEVICE_TESTS checklist + Voice tab self-test (band orientation, 15 fps cadence, A/V, thermal at 1080p).
2. G0: Ian checks TikTok LIVE Center for an RTMPS URL/key (TIKTOK_GATE.md).
3. Shutter 1/120–1/250 control (needs Camera2 manual sensor access beyond RootEncoder's API).
4. 60 fps capture option; thermal downgrade ladder; foreground service only if background is needed.
5. Release keystore (outside repo) + signed APK + SHA-256.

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

# DECISIONS

1. **Plain Android Views, not Compose.** One Activity, programmatic layout. Fewer deps, faster builds; nothing needs Compose yet.
2. **One filter = whole look.** MiniatureFilter overrides `draw()` and runs its own FBO passes on RootEncoder's GL thread. No second pipeline, no CPU readback. Preview/record/stream share it.
3. **Blur:** cumulative pyramid 1/2..1/16 res, 9-tap Gaussian (5 bilinear fetches) per axis, step 2 texels; composite blends levels by log2(sigma). sigma = 0.5 × radius × (outW/1080). Dual-Kawase not tried.
4. **Colour space:** display-referred (no linearisation). Exposure ×2^EV, contrast around 0.5, Rec.709 luma saturation, gamma pow(1/g), clamp. Unsharp = sharpness × (sharp − L1), clamped.
5. **Band coordinates:** uv.y = 0 at top of the upright output; x scaled by aspect so width/feather are fractions of frame height. Upright confirmed on WebGL fixture and emulator encoded frame.
6. **Motion cadence:** absolute monotonic slot clock `slot = floor((t − origin + 1/60 s) × fps)`. The half-tick phase stops perfectly paced frames truncating into the previous slot (caught by unit test). Hold = skip rendering; the filter's output texture persists and RootEncoder still encodes every tick with a fresh PTS; audio untouched. The duplicate draw RootEncoder makes for preview while encoding (same frame) is ignored within 4 ms.
7. **Cadence is independent of Look intensity** (Rev 2: motion has its own one-tap bypass).
8. **Capture = 30 fps** for now: 15/10 exact; 20/12/8 alternate hold lengths. 60 fps capture pending.
9. **SharedPreferences** instead of DataStore for presets (tiny data).
10. **Stream key never persisted** (session only). Keystore storage not built; add only if Ian wants saved keys.
11. **RootEncoder logs the stream key** (CommandsManager `publish` AMF strings at INFO; `"$cmd failed: $description"` at ERROR). It has no switch, and R8 `-assumenosideeffects` could not strip calls inside its coroutine state machines. Fix: AGP `AsmClassVisitorFactory` reroutes every `android.util.Log` call in `com.pedro.*` to `NoLog`, in both build types. dexdump: 0 remaining calls.
12. **Thermal:** display + hard stop at CRITICAL only. Full downgrade ladder waits for Pixel measurements.
13. **Voice DSP = Signalsmith Stretch via NDK**, not RootEncoder's PitchShiftEffect (granular, capped at 3×, would buzz at 16×). Block 3072 for ≤0.3% pitch error at 64 ms latency.
14. **Anti-alias before the transposer** (8th-order Butterworth at 0.42·sr/ratio). Signalsmith already drops steady tones above Nyquist, but moving tones left −21…−28 dB residue.
15. **Constant latency, no PTS shift**: the dry path is delayed to match the wet one, so bypass is seamless. Audio runs +64 ms vs video; acceptable within the 80 ms target, revisit if the clap test shows more.
16. **Host harness compiles the same `minivoice_core.h`** with MSVC, so DSP acceptance runs without a phone.

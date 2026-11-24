# Miniature Voice — patch report (2026-11-23)

Patch: My_Little_Boyfriend_Live_Voice_Pitch_Patch.md. App v0.2.0.

## What changed
| File | Change |
|---|---|
| app/src/main/cpp/minivoice_core.h | DSP core: 8th-order anti-alias low-pass at 0.42·sr/ratio → Signalsmith Stretch transposer (mono, equal in/out counts) |
| app/src/main/cpp/minivoice.cpp, CMakeLists.txt | JNI wrapper (critical arrays, no allocation on the audio thread) |
| app/src/main/cpp/third_party/ | Signalsmith Stretch 1.4.0 @ a670068 + Signalsmith Linear 0.6.4 @ de55e6a, MIT, vendored unmodified |
| app/src/main/java/com/mominc/lbf/Voice.kt | VoiceMath (exact 2^oct; separate semitone mode), NativeTransposer, VoiceChain (glide, latency-matched dry path, 50 ms crossfade, −1 dBFS limiter, mute-on-failure) |
| app/src/main/java/com/mominc/lbf/VoiceSelfTest.kt | On-phone tone/alias/cost self-test (Voice tab button) |
| MainActivity.kt | Voice tab, "Voice:" bypass button in the action bar, persisted settings, failure banner, Diag line |
| app/build.gradle.kts, proguard-rules.pro | NDK 29.0.14206865, CMake 3.31.6, arm64-v8a + x86_64; JNI names kept |
| tools/voice-harness/ | Host build of the same core (MSVC) + analyze.py acceptance script |

Hook: RootEncoder 2.8.1 `MicrophoneSource.setAudioEffect(CustomAudioEffect)`. It runs on the existing mic PCM before the AAC encoder, so the effect reaches both the MP4 and RTMP output. No second mic session.

## Design facts
- ratio = 2^octaves (3.00–6.00, step 0.25). Speech-friendly = 2^(st/12), 3–6 st, default +4, a separate explicit mode.
- Block 3072 / interval 768 @ 48 kHz → **64.0 ms DSP latency** (target ≤ 80). Block 2048 (42.7 ms) read 100 Hz tones 1.5–1.8% flat; 3072 is ≤0.3%.
- The dry path is always delayed by the same 64 ms, so turning the voice on/off never shifts timing. Audio vs video then sits a constant 64 ms late (≤ 80 target; not yet compensated with PTS).
- Pitch glides in the log domain (τ ≈ 70 ms); wet/dry crossfade 50 ms; peak limiter −1 dBFS (raw DSP peaks hit +3.5 dBFS at +5 oct).
- DSP failure while ON → silence + red banner; raw mic is only sent after the user turns the voice OFF.

## Host acceptance (tools/voice-harness, exact app core) — PASS
100 Hz synthetic input:

| Setting | Want Hz | Got Hz | Error |
|---|---:|---:|---:|
| +3.00 oct | 800.0 | 802.32 | +0.289% |
| +3.25 oct | 951.4 | 954.00 | +0.277% |
| +3.50 oct | 1131.4 | 1131.44 | +0.006% |
| +3.75 oct | 1345.4 | 1348.30 | +0.213% |
| +4.00 oct | 1600.0 | 1600.12 | +0.007% |
| +4.25 oct | 1902.7 | 1904.62 | +0.099% |
| +4.50 oct | 2262.7 | 2265.08 | +0.103% |
| +4.75 oct | 2690.9 | 2693.05 | +0.081% |
| +5.00 oct | 3200.0 | 3202.39 | +0.075% |
| +5.25 oct | 3805.5 | 3805.92 | +0.012% |
| +5.50 oct | 4525.5 | 4526.59 | +0.025% |
| +5.75 oct | 5381.7 | 5382.20 | +0.009% |
| +6.00 oct | 6400.0 | 6401.31 | +0.021% |

Alias (tones whose transposed frequency is above Nyquist must vanish):

| Setting | Input | Out vs in |
|---|---|---:|
| +3 oct | 3500 Hz → 28000 Hz | -81.4 dB |
| +4 oct | 2000 Hz → 32000 Hz | -36.4 dB |
| +5 oct | 1000 Hz → 32000 Hz | -35.8 dB |
| +6 oct | 500 Hz → 32000 Hz | -200.0 dB |

Log sweep 30 Hz→3 kHz @ +4 oct: worst above-Nyquist residue -31.3 dB (pass < −30). Before the 8th-order filter this was −21 dB (4th order) / −28 dB (none).
Latency: reported 3072 samples, measured by noise correlation 3073 (64.0 ms).
DSP cost on the PC: ~0.7% of real time per stream. **Phone cost not measured yet** — run the self-test.

## Speech (documented, not assumed)
Phrase from offline Windows TTS, rendered through the same core, then transcribed by local Whisper (turbo). WAVs are in tools/voice-harness/speech/ for listening (low volume).

| Setting | Whisper heard | Duration |
|---|---|---|
| original | full sentence, exact | 7.85 s |
| Speech-friendly +4 st | full sentence, exact | 7.85 s |
| +3 oct | "Bye." | 7.85 s |
| +4 / +5 / +6 oct | nothing | 7.85 s |

Conclusion: the exact octave effect works as specified but is not speech at +3 oct and above. Use Speech-friendly when words matter.

## Not verified (needs the Pixel)
- Native self-test on the phone (Voice tab → "Run tone self-test"): latency, tone accuracy, CPU load on Tensor G5.
- Toggling/sliding during an actual recording and stream; mic interruption (call) recovery.
- 30-minute soak (drift, underruns, thermal). A/V offset is a constant +64 ms by design; measure it with a clap test.
- Emulator runs failed today (it hung at GPU init), so no on-device audio evidence yet.

# Lane D: slow people down (plan section 6)

Branch w/lb016-slow. Presets `Slow 75%` (0.75x) and `Slow 50%` (0.50x) added next to the untouched Natural / Light 20 / LB 15 / Clay 12 / Extreme 10 / Exp 8 / Extreme 8 Live. Factory motion default unchanged (pref `slowRate` defaults 0).

## Design
- Cadence: 8 unique scene images per PLAYBACK second, hold/repeat only, no interpolation.
- Saved video: the recorder bakes the scene at recordFps = 8/s unique SOURCE images/s (10.67 at 0.75x, 16 at 0.50x; `SlowMotion.recordFps`, applied through the existing `Cadence` on a plain, ring-free path, so the old "bake 8 fps then retime" flaw is gone). On stop, `PlaybackExportWorker` (unchanged) retimes the master by s = rate x saved-speed: sourceTime = start + s*playback, duration = source/s (6 s -> 8 s / 12 s). Audio: existing Sonic speed=s, pitch=1 (pitch-preserving stretch); the Miniature Voice pitch is already baked in the master mic, so pitch is applied once and nothing is duplicated. Mute option unchanged. Photo untouched (instant still). Normal-speed recording path unchanged (slowRate 0 => `exportSpeed` = saved speed).
- Preset/Natural-bypass changes are blocked while recording slow (master cadence would no longer match the retime); the rate is frozen at record start (`recSlow`).
- Live preview/stream: `SlowBurst` (pure) + pooled GPU ring. IDLE = no delay. Motion for 0.1 s (score > 0.02, unmeasured) or the "Slow now" button starts a burst: shown source time steps rate/8 s every 1/8 s (lag grows (1-rate)/s). Rest 0.4 s = cut back to now (never faster than 1x); lag reaching the cap (2.0 s, or less if the ring is smaller) = controlled skip to now. Phone-motion >= 0.6 aborts. Only the ring copy is gated (stores 8/rate images per source second); camera, gyro and depth run at native cadence. Motion tab says "BUFFERED EFFECT, not real time"; status line adds "buffered effect, not real time". Audio stays live (runs ahead of the picture during a burst), labelled. While recording slow, live burst is off (recording is the plain retime master).
- Eased transition: implemented as a CUT (plan allows cut/eased).

## Files
SlowMotion.kt (new: SlowMotion, SlowBurst), TempoModel.kt (+selectAt), MiniatureFilter.kt (slow fields, ingestSlow, allocRing, draw branch), MainActivity.kt (Motion tab block, record start/stop, pushLook, setSlow), SlowMotionTest.kt.

## Tests
240/240 JVM unit tests pass (`testDebugUnitTest`), 9 new in SlowMotionTest: 6 s -> 8 s / 12 s within one output frame, ~8 distinct scene images per playback second (+-1), monotonic PTS, live lag never > 2 s, rest cut and cap skip, burst never ahead of real time, 16 unique per 2 s at 0.5x, Natural/Extreme 8 Live untouched. `assembleDebug` OK.

## Host evidence (host model, NOT the APK encoder)
docs/lb016/evidence/host_0.75.txt and host_0.5.txt: ffmpeg `fps=8/s,fps=30,setpts=PTS/s,fps=30` on the first 6 s of C:/lbf-work/lb016-inputs/7390.mp4, ffprobe: 8.13 s / 12.13 s, 244 / 364 frames, monotonic PTS, framemd5 pre-encode = 8 unique scene images per playback second.

## Memory budget (live ring)
720x1280 RGBA = 3.52 MiB/frame. Ring slots = min(budget 128 MiB / frame, ceil(2 s * 8 / rate) + 2): 0.50x = 34 slots = 119.7 MiB; 0.75x = 24 slots = 84.4 MiB (existing Extreme 8 Live ring: 22 = 77 MiB). Allocated once when slow mode is live, freed on mode change/pause. At 1080x1920 the ring shrinks (15 slots) and the delay cap shrinks with it (<1 s at 0.50x), never memory growth. No per-frame allocation; one 32 px luma readback per STORED frame (8-16/s). 120 MiB is large: if the phone is memory-pressed, drop RING_BUDGET (cap shrinks automatically).

## Caveats
- Media3 1.8 `FrameDropEffect` only drops frames, so the APK export is probably variable frame rate (nominal 22.5 / 15 fps; held images keep exact PTS), not a constant 30 fps as in the host model. Check on device; a constant-30 fix would need a duplicating GL effect.
- Master cadence comes from a 30 fps camera: 16/s and 10.67/s slots land on whole camera frames (+-33 ms source jitter, +-66 ms playback at 0.5x). 60 fps capture would tighten it.
- Motion threshold (0.02), start 0.1 s, rest 0.4 s are unmeasured starting values.

## BLOCKED (phone) - not claimed to work
On-device MediaCodec/Transformer encode of slow exports, A/V sync of stretched audio, output frame rate, live burst feel/threshold tuning, ring memory and thermal behaviour, preview during recording at 10.7/16 unique fps.

## Phone checklist
1. Record 6 s of hand movement at Slow 75% and Slow 50%: saved clip ~8 s / ~12 s; ffprobe PTS monotonic and fps; ~8 distinct images/s.
2. Voice: pitch correct once (voice +4 oct on/off), speech slowed not pitched down, lips in sync, no duplicate audio; mute works.
3. Natural and Extreme 8 Live record exactly as before; photo is still instant.
4. Live: move hand, picture lags up to 2 s then cuts back at rest; keep moving: skip at cap; panning phone does not trigger; "Slow now" works; label shows buffered.
5. Stream with slow on: status says buffered effect; memory/thermals over 10 min (Diag).

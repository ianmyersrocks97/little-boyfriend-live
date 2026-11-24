# Device tests

## Done 2026-11-23 — emulator (MYR5_Pixel_API35, Android 15 x86_64, virtual-scene camera). NOT a Pixel.
| Check | Result |
|---|---|
| Unit tests (Look, preset JSON, StreamTarget redaction/backoff, Cadence scheduler x7) | 15/15 pass |
| Shaders compile/link (same GLSL in WebGL harness `fixtures/shadertest.html`) | pass, 0 GL errors |
| Fixture renders: LB preset, Extreme @30 deg | `fixtures/fixture-lb.png`, `fixtures/fixture-extreme-30.png`: band sharp, ramps blurred, upright |
| Launch, camera open, preview with tilt-shift + guides | pass |
| Record -> Movies/LittleBoyfriend (MediaStore) | pass: 720x1280 H.264 + AAC; encoded frame matches preview (`evidence/encoded-frame.png`); gallery copy lands ~10 s after STOP |
| ~12 s gap inside that recording | emulator stalled while the UI-inspection tool ran; recheck on Pixel |
| RTMP to local ffmpeg receiver (10.0.2.2) | pass: 15 s, 720x1280, 411 frames (~27.5 fps), audio 14.73 s vs video 14.93 s (`evidence/rtmp-received.mp4`) |
| Stream key in logcat | FAIL on first build (RootEncoder logged `publish ... <key>`). Fixed with NoLog build-time reroute; dexdump shows 0 android.util.Log calls in com.pedro.* (debug + release). Live logcat re-test NOT done (emulator crashed on reboot) |
| Emulator camera rate | ~13 fps software camera, so "unique 10" at the 15 setting; not representative |

## To do on the Pixel 10 (Ian)
1. `adb install -r app-debug.apk` (or sideload). Grant camera + mic.
2. Band: with Little Boyfriend, middle sharp, TOP and BOTTOM blurred? If the band runs sideways, set Angle 90 and tell me.
3. Motion tab counters at LB 15: Output ~30/s, Unique ~15/s, misses stay ~0.
4. Record 20 s of fast movement at Natural, 20, 15, 12, 10. Voice still in sync at the end?
5. Output -> Quality 1080: still ~30 out? Phone temperature after 10 min?
6. Stream to the PC receiver: on PC `ffmpeg -listen 1 -i rtmp://0.0.0.0:1935/live/test -c copy test.mp4`; in the app, server `rtmp://<PC-LAN-IP>:1935/live`, key `test`. Then `adb logcat -d | findstr test` must show nothing from the app.
7. Voice tab → "Run tone self-test": must say PASS, latency ~64 ms, cost well under 50%.
8. Voice ON at +4 oct, record 20 s talking with headphones at LOW volume; then Speech-friendly +4 st. Toggle the Voice button mid-recording: no click, no timing jump. Check the clip in Gallery has the effect.
9. Clap test: clap on camera with the voice on; in the clip the sound should land ≤ 80 ms after the hands meet.

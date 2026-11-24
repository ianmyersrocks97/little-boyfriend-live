# Verification - 0.10.0 native Material runtime (2026-11-24)

## Proven (JVM, `gradlew testDebugUnitTest`): 137 tests, 0 failures (127 old + 10 new in MaterialTest)
- Registry parsing: passes, scale clamp, textures (string or {file}), duplicate id first-wins, ship/candidate/rejected visibility (candidates debug-only), bad JSON / wrong schema -> Original only.
- Unknown / missing / rejected / hidden id (and old prefs with no `materialId`) -> `original`.
- Shader source assembly order: precision line + common.glsl + pass; shared vertex shader.
- Pose-gated execution: 300 output ticks @ 8 poses/s, switches mid-stream: executions == poses-while-active + switch re-renders, ~8 poses/s, executions < 100 of 300 ticks; Original never executes; a switch re-render is not counted as a pose.
- Build: debug APK assembles with the merged LAB milestone library (Anime, Pencil=graphite, Soft Pixel ship; 8 candidates debug-only).

## NOT proven - emulator demo was BLOCKED
The T3 device panel could not be driven: the emulator (emulator-5554, MYR5_Pixel_API35) was held by another thread's agent-device session `t3-84a4563e47d9adc197c3e104` (created 13:55, last event 14:16, before the emulator restarted at 15:27 - looks stale). `open` returned DEVICE_IN_USE even after `--wait 120000`. Per the device-tool rules I did not close or reuse another session and did not drive the UI over adb. The 0.10.0 APK is installed on the emulator via adb with camera/mic granted, ready to drive.
So NOTHING GL is runtime-verified yet: shader compile of the LAB shaders on GLES (any driver), texture loading, FBO completeness, the Material list UI, live camera + dollhouse frame look, photos, recording with Anime (ffprobe), logcat counters (the app logs `MATCOUNT mat=... pose_accepted=... material_executions=... cache_reuse=... presented_output=...` once per second under tag LBF, and the Diag tab shows the same line). No evidence files exist under evidence/.
A shader failure is handled (material disabled, Original, status text), but that path is also untested on a device.

Design limits worth knowing
- Switch re-render reuses the exact held pose in Extreme 8 Live (ring texture). In plain 8 fps modes the held raw pose is not kept (Original is a no-copy bypass), so a switch re-renders from the current camera frame (one new pose, not a motion step).
- GL context/size change drops material programs; they recompile on the next tick (old FBOs leak only on a size change).
- Photo: takes the displayed output, so it includes the held material pose.

## Not proven anywhere
Physical Pixel thermals/perf, 1080p 20-minute sustained run, GPU timing (only counters), memory across 20 pause/resume cycles, A/V sync with material, iPhone/web.

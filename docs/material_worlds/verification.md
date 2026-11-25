# Verification - 0.10.0 native Material runtime (2026-11-24)

APK: dist/LittleBoyfriendLIVE-0.10.0-debug.apk sha256 8b9998c0b4bbe9f62a6a1cfd1b9de82645f349eea4d8ff740e97a172e0d39462 (merged with lab head d091139).

## JVM (`gradlew testDebugUnitTest`): 138 tests, 0 failures (127 old + 11 new in MaterialTest)
Registry parsing/fallback (unknown, missing, rejected, hidden, bad JSON -> Original), merge of registries, shader assembly order, highp->mediump downgrade, pose-gated counting (300 ticks @ 8 poses/s: executions == poses-while-active + switch re-renders, far below output ticks), Original never executes, a switch re-render is not a pose.

## Emulator (MYR5_Pixel_API35, Android 15 x86_64, camera = virtualscene room with a TV, EMULATED, not a phone) - evidence/
Setup note: with the T3 default `-gpu auto` (and swiftshader_indirect) the host emulator process died ~10-15 s after this app started (no guest crash in logcat; Settings alone survived). `-gpu host` is stable; the demo ran on an emulator I booted with `-gpu host -camera-back virtualscene`.
- Launch: app up, camera live (00_launch.png), pink dollhouse frame on, Extreme 8 Live selected (Motion tab; status line "NORMAL lag 150ms ring 22/22 uniq ~8/s").
- Material list (Scene tab -> Material): Original, Anime, Pencil, Soft Pixel, Claymation, ..., Paper Cutout (debug build also shows candidates).
- Screenshots + photos per material: Anime 01/05 + photos/photo_anime.jpg, Pencil 02 + photo_pencil.jpg, Soft Pixel 03 + photo_softpixel.jpg, Paper Cutout 04 + photo_papercutout.jpg (all 720x1280 JPEG, material baked in, frame untouched), Original 07.
- Frame art, rim, glass, light strip, gear stay unfiltered in every screenshot; only the interior scene changes. No black frames, no shader errors, nothing logged as "disabled" (all 5 materials compiled and ran on this GL stack).
- Recording ~15 s with Anime (app saved the Extreme 8 Live 1.5x export; no separate master was left): evidence/LBF_20261124_161843_1.5x.mp4. ffprobe: `h264 1280x720 (rotation -90 = 720x1280 portrait) 237 frames 9.41 s` + `aac 10.37 s` -> video + audio present. clip_frame_4s.png shows Anime look inside the pink frame.
- Counters (logcat tag LBF `MATCOUNT`, 1/s; evidence/logcat_recording_anime.txt): Anime, 15 s window: pose_accepted +120 (8.0/s), material_executions +120 (8.0/s), presented_output +562 (~37/s), cache_reuse +442. So material work follows the 8/s pose cadence, not output frames.
- Switch to Original: mat=original, material_executions frozen at 2033 while pose_accepted keeps rising (2884 -> 2925): exact bypass, no material work (evidence/logcat_after_original.txt).
- Switches counted: 6 over the session (Anime, Soft Pixel, Pencil, Paper Cutout, Anime, Original).

## What looked off
- Pencil is very streaky/horizontal on this checkerboard + wood scene; a look call for Ian/lab, not a runtime fault.
- Emulator output was 30-37 fps ticks and 7.5-8.8 unique/s (host emulator, not a Pixel).
- In plain 8 fps modes (not Extreme 8 Live) a material switch re-renders from the current camera frame (one new pose); in Extreme 8 Live it re-renders the exact held pose (ring). Only the Extreme 8 Live path was exercised on the emulator.

## NOT proven (needs a physical phone)
Pixel GPU timing/thermals, 1080p and 20-minute sustained runs, real camera footage and tone, real-device shader precision (fp16 behaviour of mediump paths, highp fallback), memory over 20 pause/resume cycles, A/V sync against material load, Exp 8 path, iPhone/web.

## Tuned lab shaders (lab head 592759f) - re-check 2026-11-24
APK dist/LittleBoyfriendLIVE-0.10.0-debug.apk sha256 b89383a941c3d2a4cb4db82620723b50d09f65376eedb04553cc7eabad7e1b3b; 138 JVM tests, 0 failures.
Runtime note: Pencil's half-scale pass stores a feature layer in ALPHA. Passes render into plain RGBA8 FBOs and the renderer now calls `glDisable(GL_BLEND)` before every chain (no blend/premultiply); the final graphite pass writes alpha 1.0, so nothing leaks downstream.
Emulator (same -gpu host emulator, pink dollhouse, Extreme 8 Live, virtualscene): evidence/tuned_anime.png, tuned_pencil.png, tuned_softpixel.png, tuned_papercutout.png, tuned_contact.png (3-up), photos/tuned_*.jpg (720x1280), tuned_logcat.txt.
- All four compile and run; no black frames, no shader errors/disabled-material log lines; frame art, rim, glass, strip untouched.
- Counters per active material: Pencil (4 passes) 8.0 poses/s = 8.0 executions/s vs ~38 presented/s; Soft Pixel 8.0/8.0/34; Paper Cutout 8.0/8.0/30; Anime 7.0/7.0/18 (window includes the Original start and a slow emulator period). The 4-pass Pencil still runs once per pose.
- Looks: Pencil is now mostly clean white paper with sparse diagonal graphite hatching and checker detail (much cleaner than before); Soft Pixel is chunky with a palette; Paper Cutout is bolder with flat shadows. Emulator-only judgement on a synthetic scene, not real faces/rooms.
Still NOT proven: physical phone GPU time of the 4-pass Pencil, real footage look, fp16 behaviour, thermals.

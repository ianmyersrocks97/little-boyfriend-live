# LB 0.16.0 contract (Ian's plan: docs/LB016_PLAN.md)

Base: w/moms-suite @ be8f9ce = LB 0.15.0, LIVE (signed self-update via ReleaseUpdater). Integration branch: w/lb016 (C:/lbf-work/lb016).
Reference inputs (Ian's phone, Pixel/Android, Balanced 720x1280): C:/lbf-work/lb016-inputs (7596-7601.png screenshots, 7390/7391/7413.mp4).
7413.mp4 = sleeping person, a line/stitch texture sitting OVER the photo: this is the overlay problem Ian means.

## Lanes (one worktree + branch each, all off the w/lb016 contract commit)

| Lane | Branch / worktree | Plan sections | Owns |
|---|---|---|---|
| A look | w/lb016-look, C:/lbf-work/lb016-look | §2 defaults, §3 Material Size, §4.3 audit of every look EXCEPT the four in lane B | Look.kt, MaterialRenderer.kt, MaterialRegistry.kt, materials.json schema + every entry's size fields, every material .glsl except lane B's, the Look-tab picker UI, Reset to Natural |
| B weave | w/lb016-weave, C:/lbf-work/lb016-weave | §4.1, §4.2 | watercolor.glsl, knit.glsl, knit_s.glsl, corduroy.glsl, cardboard.glsl, any NEW pass files for those four, and ONLY those four entries' `passes`/`textures` in materials.json |
| C top-down | w/lb016-topdown, C:/lbf-work/lb016-topdown | §5 | Perspective*.kt, ArCoreSource.kt, Stability.kt, shaders/perspective_*, a new TopDown*.kt, the on-screen Top-down button + Diag perspective rows in MainActivity |
| D slow | w/lb016-slow, C:/lbf-work/lb016-slow | §6 | Cadence.kt, TempoModel.kt, PlaybackExportWorker.kt, the ring/hold section of MiniatureFilter.kt, Voice.kt only if audio retime needs it, the Motion tab in MainActivity |

MainActivity is shared: touch only your own block (A: Look tab + strength slider area, C: main-screen button + Diag perspective rows, D: Motion tab). No drive-by reformatting anywhere.

## Shared names (do not rename)

- **Material Size**: pref key `matSize` (float multiplier, 0.25..4.0, default 1.0; one global value kept across look changes). Slider position t in 0..1 maps `size = 2^(4t - 2)` (log). Label `Material Size: 1.00x`, ends `Tiny / Default / Huge`, its own reset. Hidden for Original.
- **GLSL uniform** `uniform float uMatSize;` (multiplier, 1.0 = authored look). MaterialRenderer sets it on EVERY pass of a material (loc -1 = unused, fine). A shader scales its own authored unit with it and clamps to its own safe px range (§3: about 2 px min, 64-96 px max at 720x1280, scaled by the existing `uRef`). It never touches tilt-shift blur radius or film grain size.
- Lane B uses exactly `uMatSize` in its four shaders; lane A wires it in the renderer. If a look needs a grid FBO resize (ascii `cell`/`grid`), that is lane A's.
- **Approved Natural defaults** (§2 tables) live in ONE versioned source in Look.kt; fresh install + explicit Reset to Natural use them; existing customised prefs survive (migrate only values provably untouched).
- **Top-down**: state lives in a new `TopDownController` (pure Kotlin, unit-tested): `topDownRequested` + `viewReady`, states UNSUPPORTED / OFF / SCANNING / STABILIZING / READY / ACTIVE / REACQUIRING, 1500 ms stability, generation ids. Max added downward virtual elevation 15 deg.
- **Slow motion**: two Motion presets `Slow 75%` (0.75x) and `Slow 50%` (0.50x), each at the Extreme 8 cadence (8 unique scene frames per PLAYBACK second, hold/repeat, no interpolation). Natural stays 1.00x. Factory motion default is unchanged.

## Rules for every lane

- Build: JAVA_HOME=C:/Tools/jdk-21, `gradlew.bat --no-daemon --max-workers=2 testDebugUnitTest assembleDebug`. Four lanes build at once: build only when you need to. local.properties is git-ignored: copy it from C:/lbf-work/lb016 if missing.
- Never let RootEncoder log (it prints the stream key); the NoLog ASM transform in app/build.gradle.kts stays.
- Look work must be proven with PIXELS (tools/materials harness: lookdev/contact/amt_sheets/tune scripts render real frames), not exec counters. Emulator counters cannot see visuals.
- The emulator on this PC (emulator-5554) belongs to another session: do not use, start, or kill emulators. Never kill processes by image name (taskkill /IM). No git push, no site edits, no version bump (the conductor bumps to 0.16.0).
- No physical phone is connected. Anything that needs the phone is marked BLOCKED (phone) in your lane notes; never claim it passed.
- Commit on your own branch only, small commits. Finish with docs/lb016/LANE_<A|B|C|D>.md: what changed, files, tests + evidence paths, perf notes, what needs Ian's phone.

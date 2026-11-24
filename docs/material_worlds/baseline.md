# Baseline (Gate A) - 2026-11-24

Worktree D:/lbf-work/materials-native, branch w/materials-native, base a0dbb6b (= live APK 0.9.0 source 3b186be + docs).

Build: `JAVA_HOME=C:\myr5-work\world-bake\tools\jdk-21.0.12.1+1`, `gradlew.bat --no-daemon testDebugUnitTest assembleDebug` -> BUILD SUCCESSFUL in 2m43s, unmodified source.
**Unit tests: 127 run, 0 failed, 0 skipped.** (baseline compiled before any Material* class existed: verified no Material classes in build output.)

## Actual render chain (RootEncoder GenericStream GL interface)
`MainActivity.setupStream` (MainActivity.kt ~L203-205):
1. `setFilter(MiniatureFilter)` - stage 1, held pose.
2. `addFilter(GlassFilter)` - scene composite, zoom, curved glass, frosted defocus, every tick.
3. `addFilter(FinishFilter)` - grade + grain, every tick, last.
Frame art / rail / gear are Android views over the SurfaceView, never encoded. Preview, encoder and photo (`takePhoto`) all read the final FBO of this chain.

- `MiniatureFilter.draw()` (MiniatureFilter.kt L115): `cadence.isDuplicate` (L119) drops RootEncoder's 2nd draw per camera frame; `cadence.tick` (L124) = pose due; `if (!fresh) return` (L134) = **pose hold: nothing is rendered, the filter's output FBO keeps the last pose** (blurred tilt-shift result). Accepted pose bumps `frameId` (L136; FinishFilter grain seed). Extreme 8 Live picks the pose texture from a ring (`TempoModel.select`, `ringTex[id % capacity]`); Exp 8 etc. use `previousTexId` (the live camera texture) directly.
- `GlassFilter.draw()` (GlassFilter.kt L150): own 4 ms duplicate guard (L153), samples MiniatureFilter output as `uLive` through the live hole of the frame/scene; runs every tick, so zoom / glass animate while the pose is held.
- `FinishFilter.draw()` (FinishFilter.kt L55): `tickId++`, grain seeded from `filter.frameId`.

## Material insertion point (decided from the chain)
Inside `MiniatureFilter.draw()` right after the pose decision: when `fresh` and a non-Original material is active, run the material chain on the selected pose texture, and feed its output to the existing blur pyramid / composite in place of the raw pose. Order = held pose -> material -> tilt-shift -> glass/frame -> finish, so frame art, rim, glass, Coach housing, grain stay unfiltered, and the held-output behaviour (hold = skip) is unchanged. Original = no code path touched.

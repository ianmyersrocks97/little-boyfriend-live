# IMPL MAP V2 (Gate A + engine half of Gate B, v0.3.0)

Verified against source @ 38af015: `MainActivity` (single Activity, programmatic views), `MiniatureFilter`, `Cadence`, record flow
(RootEncoder -> app-private mp4 -> MediaStore, IS_PENDING), RootEncoder pinned 2.8.1 (cca548ab, JitPack), NoLog ASM transform kept.
`onPause()` stops recording + stream (unchanged). Gallery is an in-activity overlay, so it never triggers onPause; it is **refused
while recording/streaming** (session stays untouched, no rebuild).

## Render chain (RootEncoder GL thread, one chain for preview = record = stream = photo)
`camera -> MiniatureFilter (stage 1, HELD) -> FinishFilter (stage 2, EVERY tick) -> screen/encoder/photo`
- Stage 1: blur pyramid + band mix + unsharp. Cadence hold = skip draw; output FBO keeps the pose. `frameId` = accepted pose id.
- Stage 2: exposure, warmth/tint, contrast, highlight roll-off, saturation, vibrance, gamma, luma grain (cell size scales to output width). `tickId`/`seed` per draw.
- RootEncoder draws filters up to 2x per camera frame while encoding; stage 1 ignores a draw within 4 ms (Cadence.isDuplicate), stage 2 just redraws.
- New viewport zoom / glass pass must be added as stage 1.5 or 2.5 `addFilter`, never inside stage 1.
- Transforms: output = portrait 9:16 at encoder size (540x960 / 720x1280 / 1080x1920); uv.y=0 is TOP in shaders; band coords scaled by aspect.

## Contracts
- Photo: `PhotoCaptureController.capture(cb)`; RootEncoder `takePhoto` re-draws at encoder size, GL-thread callback reads `stage1.frameId`, `finish.seed`, `finish.params` (same tick as pixels), JPEG q95 off-thread, `AlbumRepository.publishPhoto`. Real dims reported; NOT sensor res.
- Save: photos `Pictures/LittleBoyfriend/<Album>/`, videos `Movies/LittleBoyfriend/<Album>/`; legacy root videos listed in default album, moved only by rename. Rename = journaled per-item RELATIVE_PATH update, resumes at launch, refused during capture/export; publish and rename share one lock.
- Video: record master (real time, voice baked in) -> `PlaybackExportWorker.enqueue(master, speed, bitrate)`. speed 1.0 = publish as-is. Else one Media3 1.8.0 Transformer job: `SpeedChangeEffect(S)` + `FrameDropEffect(30)` + `SonicAudioProcessor(speed=S, pitch=1)`; no other retiming. Master published instead on failure; `<master>.job` sidecar + `recover()` at launch.
- `Look` schema 2 (20 params; schema 1 JSON loads with neutral new fields). `speed` lives in the preset; "Little Boyfriend" -> "Classic" (15 Hz); new default "Stronger miniature" (10 Hz, 1.5x).
- All controllers are UI-agnostic (plain calls, callbacks on main thread); the temporary buttons in `MainActivity` (Photo / Saved speed / Gallery) just call them.

## Readiness interface (STUB for Gate C; not implemented)
```kotlin
interface ViewfinderReadiness {          // owned by the scene/reveal state machine
  val state: StateFlow-like { SCANNING, PREPARING, REVEALING, READY, INVALIDATED }
  val sceneRevision: Long
  fun notReadyReason(): String?          // null == READY; plug into PhotoCaptureController(readiness = ::notReadyReason)
}
```
Rules: photo only when READY for the revision it was armed on; record never gated; reveal/glass passes read `state`, never the UI.

## Open
No Pixel run yet. Pitch-preservation of the speed export is by Sonic design, not yet measured on a tone. Grain bitrate cost unmeasured.

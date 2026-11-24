# Little Boyfriend — Universal PWA (contract)

Date 2026-11-24. Branch `w/pwa` off `w/miniature-depth` @ 3b186be (= live APK 0.9.0).
Target URL: `https://mominc.online/little-boyfriend/app/` (site repo MomInc-MBS/mominc-mbs.github.io, GitHub Pages, no custom headers).
The APK download stays where it is (`/download/lilboyfriend/`, card on `/games/lilboyfriend/` + TV channel).

## 0. Hard rules

1. **Do not touch the APK.** No edits under `app/`, `gradle*`, `build.gradle.kts`, `settings.gradle.kts`. Gate: `git diff 3b186be -- app gradle build.gradle.kts settings.gradle.kts gradle.properties` is empty. Kotlin stays the source of truth; the web reads from it (shader extraction, parity check).
2. **Do not redesign the interface.** Same Coach frame housing, same 9:16 window, same 5-button rail (Frame, Strip, Photo, Record, Gallery), same gear settings panel tabs, same gallery + Memory Universe. References: `docs/evidence/coach-frame-*.png`, `docs/evidence/frames/`, `docs/evidence/universe/`, the Kotlin views (`CoachFrameAdapter.kt`, `RailButton.kt`, `GalleryOverlay.kt`, `MainActivity.kt`).
3. **No uploads.** Media never leaves the device unless the user taps Share/Export. No analytics, no third-party requests. Everything same-origin.
4. Plain ES modules, no bundler, no framework, no npm runtime deps. A vendored file is OK if it already exists in this repo or is a single pinned file with its licence (e.g. Signalsmith Stretch web build, MIT).
5. Ponytail: reuse Kotlin math by porting it 1:1 (same constants, same names), not by inventing new behaviour.
6. **Merge coordination (Ian, 24 Nov):** another agent ships downloadable games on the site (unlock-tour lane, `D:/myr5-work/site-unlock-tour`, `docs/unlock-tour/CHECKPOINT.md`). Right before the site merge, the conductor checks that lane and either hands this to them for their next update or merges while they are idle. Workers never push to the site repo and never run git checkout in another lane's worktree.

## 1. Layout (who owns what)

```
web/                      shipped as-is to /little-boyfriend/app/
  index.html  app.mjs  app.css            SHELL
  manifest.webmanifest  sw.js  icons/     SHELL
  hw.mjs  voice.mjs (+ vendor/)           SHELL
  effects.v1.json  effects.schema.json    ENGINE
  gen/shaders.mjs (generated)             ENGINE
  render.mjs  tempo.mjs  depth.mjs        ENGINE
  frames/ (copied from app assets)        ENGINE
  gallery.mjs  gallery.css  store.mjs     GALLERY
  universe/ (from app assets/universe)    GALLERY
  dev/engine.html  dev/gallery.html       harness pages, not linked from index
tools/web/
  extract_shaders.mjs  check_parity.mjs   ENGINE
  build_icons.py  stamp_version.mjs       SHELL
  e2e/*.mjs (Playwright)                  each lane its own file
```

A lane edits only its own files. If you need a change in another lane's file, write it in your report instead.

## 2. Interfaces (fixed; extend, don't rename)

```js
// render.mjs (ENGINE)
export async function createRenderer(canvas, {effects, base}) -> {
  setSource(videoEl),              // live camera <video>; null = test pattern
  setLook(lookObj),                // same fields as Look.kt Param list
  setFrame(id|null),               // 'dollhouse'|'birdhouse'|'mason_jar'|'cardboard_box'|null
  setMaterialColor(index),         // MaterialColor/FramePalette step
  setTempo(modeName),              // TempoModel modes incl. 'Extreme 8 Live'
  setPose({yaw, pitch, roll}|null),// radians, from DeviceOrientation; null = no parallax
  reveal(),                        // readiness reveal + staggered zoom (DepthMath)
  setQuality('high'|'balanced'|'low'), // adaptive; renderer may self-step down
  frame(nowMs),                    // draw one tick; app drives rAF
  stats() -> {fps, uniqueFps, ms, quality, w, h},
  photo() -> Promise<Blob>,        // filtered JPEG of the encoded window (no rail/UI)
  outputCanvas,                    // what MediaRecorder captures (window only, no UI)
  dispose()
}
// hw.mjs (SHELL)
export async function openCamera({facing}) -> {video, stream, stop(), facing, caps}
export async function openMic() -> MediaStream | null
export function motion() -> {start():Promise<bool>, stop(), onPose(fn)}   // iOS requestPermission on tap
export function recorder(canvas, audioStream|null) -> {start(), stop():Promise<{blob,mime,durMs}>}
export const capabilities = {camera, mic, motion, recorder, webgl2, storagePersist, share} // booleans
// store.mjs (GALLERY)
export async function save({blob, kind:'photo'|'video', w, h, durMs}) -> id
export async function list() -> [{id, kind, w, h, durMs, createdAt, thumbBlob}]
export async function get(id) -> {..., blob}
export async function remove(id); export async function getAlbumName(); export async function setAlbumName(s)
// gallery.mjs (GALLERY)
export function openGallery(host, {onClose}); export function openUniverse(host, {onClose, onOpen})
```

## 3. Parity checklist (Ian's Phase 2–4 list → owner)

| Feature | Native source | Owner |
|---|---|---|
| Live camera processing | MainActivity, ViewfinderRuntime | SHELL (hw) + ENGINE |
| Tilt-shift DoF | MiniatureFilter.kt | ENGINE |
| Film grain + tint, B&W | FinishFilter.kt, Look.kt | ENGINE |
| Curved glass distortion, interior shadow, vignette | GlassFilter.kt | ENGINE |
| Independent foreground/background zoom | DepthMath.kt, FrameMath.kt | ENGINE |
| Frozen-frame hesitation then 1.5x catch-up | TempoModel.kt, Cadence.kt | ENGINE |
| Miniature motion via frame sampling (unique fps) | Cadence.kt | ENGINE |
| Frame materials + colours | PhotoFrameSource, MaterialColor, FramePalette | ENGINE |
| MYR5 outer frame + lighting strip | CoachFrameAdapter, RailButton | SHELL (DOM/CSS) |
| Camera / mic / motion / MediaRecorder / captureStream | — | SHELL |
| Processed audio (Miniature Voice) | Voice.kt, cpp/minivoice | SHELL (AudioWorklet; Signalsmith web build if it fits, else report gap) |
| Gyro parallax | Stability.kt rotation-vector hold zone | ENGINE math, SHELL feeds pose |
| Gallery, album name, export/share | GalleryOverlay, AlbumRepository | GALLERY |
| Memory Universe flight + progressive thumbs | assets/universe, UniverseSlots | GALLERY |
| Nearby video plays on approach / dwell (Gate E) | not built natively | GALLERY |
| Manifest, SW, offline, icons, install help, safe areas, versioned updates | — | SHELL |

Graceful degradation: no camera → test card + message, rest of app works; no mic → silent video; no motion → no parallax; no MediaRecorder → Record hidden with reason; no WebGL2 → plain message + APK link (no WebGL1 path).
Performance: target 60 fps; renderer measures and steps high→balanced→low (lower internal resolution, 30 fps cap) on sustained misses. Record path may run 30 fps.

## 4. Acceptance (each lane proves its part; conductor re-runs)

- `node tools/web/check_parity.mjs` passes (effects.v1.json values == Kotlin constants; shaders.mjs == Kotlin shader strings).
- Playwright Chromium with `--use-fake-device-for-media-stream --use-fake-ui-for-media-stream`, 412×915 touch: app loads, camera live, each frame selectable, photo saves to gallery, 3 s video records with audio track, gallery survives reload, offline reload (SW) works, no request leaves the origin, console has no errors.
- Screenshots of web vs `docs/evidence` references side by side in `docs/evidence/pwa/`.
- APK gate from rule 1.
- Physical iPhone + Android (Ian): checklist in `docs/PWA_DEVICE_TESTS.md` (SHELL writes it). Nothing is published before that passes, except on Ian's explicit go.

## 5. Deliverables at the end

`docs/PWA_CAPABILITY_REPORT.md` — native vs web per feature, what cannot reach parity (RTMPS live streaming, native ultrawide/lens control, Media3 speed export, etc.) and why.

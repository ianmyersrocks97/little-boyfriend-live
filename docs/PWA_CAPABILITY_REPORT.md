# Little Boyfriend: native APK 0.9.0 vs web app (PWA)

Date 2026-11-24. Branch `w/pwa` (APK source of truth = `3b186be`, untouched). URL once shipped: `mominc.online/little-boyfriend/app/`.

**Proof level, read this first:** everything marked Ported below is proven only in headless desktop Chromium (SwiftShader WebGL2, Chromium fake camera and mic, 412x915 touch emulation). Nothing has run on a real iPhone or Android phone. Real-device unknowns: GPU speed and heat, camera frame rate, iOS Safari quirks (audio, MediaRecorder, motion permission), real gyro sign and drift. Checklist: `docs/PWA_DEVICE_TESTS.md`.

Status: **Ported** = same behaviour, same constants, headless-proven. **Partial** = works with a stated difference. **Not possible** = browser cannot do it.

## Phase 2: camera, look, motion

| Feature | Native source | Status | Notes |
|---|---|---|---|
| Live camera processing | MainActivity, ViewfinderRuntime | Ported | getUserMedia rear camera, `<video>` uploaded to WebGL2 each new frame (requestVideoFrameCallback). Permission-denied and interrupted-camera recovery with per-OS text. Camera is asked at 1280x720 (see 720p cap). |
| Tilt-shift depth of field | MiniatureFilter.kt | Ported | Kotlin GLSL strings extracted verbatim into `gen/shaders.mjs`. Engine e2e compares web vs a hand-wired native-shader reference: mean abs diff under 0.06/255. |
| Film grain + tint, B&W | FinishFilter.kt, Look.kt | Ported | Same shader, same Look params and intensity master. Look params and presets now come from one file, `effects.v1.json` (extracted from Look.kt). |
| Curved glass distortion, interior shadow, vignette | GlassFilter.kt | Ported | Same shader, same constants. |
| Independent foreground/background zoom | DepthMath.kt, FrameMath.kt | Ported | 1:1 JS port, reveal runs after the camera is stable. |
| Frozen-frame hesitation, then 1.5x catch-up | TempoModel.kt | Ported | Extreme 8 Live: engine e2e measures ~8 unique/s, hold gaps of 0.37 s, catch-up steps of x1.33 to x1.5. |
| Miniature motion by frame sampling (unique fps) | Cadence.kt | Ported | All seven cadence labels. Under SwiftShader the app measured ~5 unique/s at the 720x1280 tier (renderer too slow in software, adaptive quality steps down); real phones unknown. |
| Frame materials and colours | PhotoFrameSource, MaterialColor, FramePalette | Ported | Four frames x 6 colours; recolour is CPU per colour, cached. |
| Gyro parallax | Stability.kt hold zone | Partial | Hold-zone math ported. Feed is DeviceOrientation (alpha/beta), not the Android rotation vector, so it carries Euler gimbal issues near 90 deg pitch and slow drift; no sampler (see below). Sign mapping (yaw = -alpha, pitch = +beta) derived from the spec, NOT confirmed on a phone. iOS asks permission on the first tap. |
| Stability sampler (sensor-fusion hold) | Stability.kt | Not possible | Needs the raw rotation-vector sensor at sensor rate; the web has only throttled DeviceOrientation. |

## Phase 3: capture, voice, gallery

| Feature | Native source | Status | Notes |
|---|---|---|---|
| Photo (filtered, no UI) | PhotoCaptureController | Partial | Exports the processed window canvas as JPEG. Resolution is the render tier (720x1280 at best), not the sensor resolution. |
| Video recording | Media3 pipeline | Partial | MediaRecorder on the output canvas. Chrome/Android webm (VP9+Opus), iOS mp4. Capture rate is 30 fps (recorder limit), the renderer may run at 60. Chrome webm has no duration header, so the app saves its own measured duration. Adaptive quality is frozen while recording because a canvas resize breaks MediaRecorder. |
| Saved video speed (1.25x/1.5x/2x) | PlaybackExportWorker.kt | Not possible | Needs a re-encode pipeline. WebCodecs could do it on Chrome only; not built. Output tab says so; web saves real time. |
| Miniature Voice (pitch DSP) | Voice.kt, cpp/minivoice | Partial | Signalsmith Stretch **1.3.2** web build (AudioWorklet+WASM, MIT) versus native **1.4.0**. Same +/- octave and semitone ranges and warnings. Headless test: a 220 Hz tone comes out at 3516 Hz (+4 oct). Latency about 64 ms. Not compared by ear against native. |
| Processed audio into the video | Voice.kt | Ported | The processed graph stream is what MediaRecorder gets (video+audio tracks verified). |
| Gallery, album name, share/export | GalleryOverlay, AlbumRepository | Partial | Same screens, stored in IndexedDB inside the browser (not the phone photo library, not a visible album). Share uses the Web Share API where present, else download. Browser may evict storage; the app asks for persistent storage. |
| Memory Universe + progressive thumbs | assets/universe | Ported | Same vendored flight page via iframe; 10/100/1000 items proven; thumbnails are blob URLs, at most ~22 images with a src at once. |
| Nearby video plays on approach/dwell (Gate E) | not built natively | Ported | Web only; max 2 videos playing. |

## Phase 4: shell, install, safety

| Feature | Native source | Status | Notes |
|---|---|---|---|
| Coach frame housing, 5-button rail, strip lighting | CoachFrameAdapter, RailButton | Ported | DOM/CSS port; same geometry maths, 9 metal colours, strip modes, 8 bolts. Pixel parity not auto-compared. |
| Settings panel (8 tabs) | MainActivity | Ported | Look, Motion, Voice, Scene, Camera, Presets, Output, Diag; custom presets saved in localStorage. |
| Material pass system (Material Worlds hook) | MATERIALS_CONTRACT.md | Ported (hook only) | Runner reads `materials/materials.json` + GLSL; runs only when a pose is accepted; never touches frames; compile failure disables the material and keeps Original. Ships only Original plus one candidate test shader; the Material item stays hidden until a ship-status material exists. |
| Install, offline, versioned updates | none (APK) | Ported | Manifest, icons, service worker with stamped precache, "New version ready" prompt. Offline reload proven in Chromium. iOS needs Add to Home Screen; Android can install or use the APK. |
| Safe areas (notch, home bar) | SafeInsets.kt | Ported | CSS env() insets; tested with injected insets only. |
| No uploads / no third parties | | Ported | e2e fails on any off-origin request (0 found). |

## Not possible or not built in the web app

| Item | Why |
|---|---|
| RTMPS live streaming (StreamTarget) | Browsers cannot open RTMP sockets; WebRTC/WHIP needs a server we do not run. |
| Procedural scenes (Scene.kt) | Not ported: native-only scene generator. The web uses the photo frames only. |
| On-device surround models, Small/Large inpainting (LocalGen, ModelDownloader) | Large native model downloads and GPU inference; no web equivalent built. Settings Scene tab says Android-only. |
| Native ultrawide / lens selection | The browser exposes facingMode and flip only; no ultrawide/zoom lens picker. |
| Resolution above 720p | Camera is requested at 1280x720 and the render tiers top out at 720x1280, to keep frame rate and memory sane on phones. Native is not capped this way. |
| Background recording / screen-off | Browsers stop the camera when the page is hidden; the app stops the camera and recording on hide. |
| Reading the phone photo library, saving to it automatically | No silent save; the user must tap Share or download. |

## Known gaps and risks in this build

- Everything above is desktop Chromium only. iOS Safari is wholly unproven (WebGL2 render speed, `requestVideoFrameCallback`, AudioWorklet resume after the first tap, mp4 recording, DeviceOrientation permission).
- Software rendering in the test box ran ~11 presented fps at 720x1280; real GPUs should do far better but nobody has measured. Adaptive quality (high, balanced, low with 30 fps cap) exists for this.
- The reveal waits for stable camera frames only; the native readiness checks (SCANNING to REVEALING) are simplified.
- Motion: yaw/pitch sign unconfirmed on hardware; gimbal and drift limits as above.
- Voice library is 1.3.2 on the web vs 1.4.0 native; output not A/B tested.
- First visit: the service worker claims the page and the app reloads once to be under SW control.
- Material runner counts executions vs unique poses, but changing a Look slider re-renders the held pose and re-runs the material (extra executions, same pose).
- IndexedDB storage is per-origin and clearable by the browser; the gallery here is not the native album.

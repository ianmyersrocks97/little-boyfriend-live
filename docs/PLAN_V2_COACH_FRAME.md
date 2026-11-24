# Little Boyfriend: Miniature Viewfinder — Coach MYR5 Frame, Optical Reveal, and Generative Camera

## Research-backed build plan and coding-agent handoff

**Date:** November 23, 2026, Pacific time  
**Revision:** 2 — Coach MYR5 frame reuse and readiness-gated optical reveal; supersedes the original camera upgrade handoff.  
**Implementation baseline:** Little Boyfriend LIVE `0.2.0`, version code `2`  
**Target device:** the user's Google Pixel 10; verify behavior on the actual device  
**Requested outcome:** a miniature camera with photos, a simple editable-name gallery, stronger indoor color, deliberately stepped live motion, genuinely accelerated saved videos, whole-scene grain, and generated dollhouse/cardboard surroundings that reveal themselves through a smooth zoom-out.

**Recommendation:** retain the existing Kotlin/native-view, Camera2, OpenGL, and RootEncoder camera foundation, but replace its primary camera-screen chrome with the existing Coach MYR5 gym app frame. Reuse its color cycling and light-strip implementation rather than redesigning them. Make the curved, defocused glass aperture and readiness-gated zoom-out the default startup and reacquisition experience. Build the reusable frame and optical transition alongside the core camera improvements, then connect procedural and actual generated surrounds through the same readiness contract. Preserve Gaussian splatting as a separate depth/viewpoint experiment after the requested photo and stationary-video experience works.

**Revision scope:** The original APK findings, research sources, media behavior, color/grain, motion/export, audio, gallery, offline operation, generation and depth branches remain in force. The newly requested frame, bottom toolbar and optical transition supersede the original Photo/Video mode selector and any earlier instruction to show a sharp normal preview while waiting for a scene. No Coach source inspection was performed for this revision; actual reuse must be verified by the coding agent.

All numerical settings introduced below are **proposed starting values or acceptance targets**, not performance measurements from the Pixel. Research capabilities, inspected APK behavior, visual observations, and proposed implementation are distinguished explicitly.

---

## 1. Start here: bounded execution packet for the coder

Implement this as changes to the source repository that produced the supplied APK. Locate that repository and inspect its actual build files before choosing dependencies or filenames. A previously discussed Little Boyfriend web/game directory is not proof of the Android source location. The APK is a verified implementation reference, not a replacement for the source project.

### Product decisions

1. Keep the existing camera, recording, voice, and authorized streaming foundation.
2. Reuse the Coach MYR5 frame and its existing color/light-strip code. Put separate frame-color, light-strip, photo, video-record and gallery buttons along the bottom. Add one simple gallery with an editable album name at the top; no Photo/Video mode toggle is required.
3. Introduce an indoor miniature look with white-balance/tint adjustment, controlled contrast and vibrance, and a common film-grain finish.
4. Keep live output on its real-time timeline. Use 10 unique camera poses per second as the proposed stronger miniature preset, retaining existing cadence choices.
5. Add saved-video speed independently: 1.0×, 1.25×, 1.5×, and 2.0×; propose 1.5× for the new stronger miniature preset.
6. Add offline cardboard-box and dollhouse cutaway scenes. Optional generative outpainting prepares a surrounding image once per stable scene.
7. Preserve the live camera interior. Do not generate replacement people or faces in the core expansion mode.
8. Run lens-like zoom movement and final grain at output cadence, independently of the held person/camera texture.
9. Use the same effect recipe and coordinate system for preview, photo, recording, and streaming.
10. Make ordinary capture and cached scenes work without a computer or generation service.
11. Default launch: immediately show the Coach frame and a heavily defocused curved-glass camera aperture. Track camera movement, settle, prepare the surround, validate its alignment and readiness, then automatically zoom out and focus into the miniature scene. Never briefly expose a sharp unprepared image or stale background.
12. Keep the decorative frame separate from camera imagery; the optical reveal is a recordable camera effect, while frame controls and status remain UI-only by default. Preserve all existing advanced camera settings in a secondary panel.
13. Treat scene preparation as a bounded, cancellable state machine, not a fixed-length loading animation. Offline/cached fallback must be genuinely ready before revealing; do not imply generated content exists when it does not.

### Work order

| Gate | Deliverable | Read next |
|---|---|---|
| A | Source baseline, Coach frame reuse audit, dependency map, render/save/lifecycle contracts | Sections 2–4 |
| B | Reused Coach frame, bottom controls, curved-glass startup shell, photo/gallery, faster saved video, color/grain, preset migration | Sections 3–8, 12–13 |
| C | Offline dollhouse/cardboard compositor and complete readiness-gated optical reveal/reacquisition | Sections 3–4, 9, 11–13 |
| D | Actual generated photo and stationary-video surrounds | Sections 10–13 |
| E | Optional depth, subject extraction, and Gaussian research | Section 14 |

Finish each gate with a runnable build and the relevant acceptance evidence. An offline procedural frame is a useful first milestone; **the full requested feature is not complete until actual image outpainting is connected and demonstrated for both photo and stationary video.**

Do not repeatedly load the whole research document. Use the phase-specific context rules in Section 15.

---

## 2. Verified baseline and evidence

### 2.1 APK inspection

Source: [little-boyfriend-live-0.2.0.apk](https://mominc.online/download/lilboyfriend/little-boyfriend-live-0.2.0.apk).

The APK was downloaded and inspected statically through its manifest, ZIP contents, application DEX methods/constants, and embedded shader. It was not installed or executed. This is not a runtime performance measurement or a complete source audit.

| Fact | Inspected value |
|---|---|
| Application ID | `com.mominc.littleboyfriend` |
| Version | `0.2.0`, code `2` |
| Size | 17,445,949 bytes |
| SHA-256 | `617340ae9011cbee1258f7ab2e2e99a277315320671de8283489967efe45f9a2` |
| Minimum / target API | 29 / 37 |
| Activity | `com.mominc.lbf.MainActivity`, platform `android.app.Activity` |
| UI / preview | Native Android views and `SurfaceView` |
| Camera / encoding | RootEncoder `GenericStream` and `Camera2Source` |
| Custom filter | `MiniatureFilter`, extending `BaseFilterRender` |
| Temporal control | `Cadence` |
| Audio components | `VoiceChain`, `NativeTransposer`, `VoiceMath`, `VoiceSelfTest` |
| Presets | `Look` JSON schema 1 with strict validation |
| Graphics baseline | OpenGL ES 2.0 |

Earlier design material discussed Compose, but the actual APK uses native Android views. Preserve that camera/render/lifecycle foundation. The newly requested Coach frame is a justified UI change; reuse or port the frame only, rather than migrating the entire camera app to the Coach framework.

### 2.1a Coach MYR5 reuse source — discovery required

Prior project context identifies the Coach MYR5 app source as `D:/coach-live`, GitHub `MomInc-MBS/coach-app`, and release worktrees `D:/myr5-work/*`. These are starting pointers, not current verified paths or an assertion that the frame is in a specific file or framework. The user confirms the desired frame, color switching and light-strip code already exist. Gate A must locate the authoritative current revision, inspect the actual component and dependencies, record its source paths/commit, and take a screenshot of its existing appearance and cycling behavior. Do not invent a replacement based only on the name. Reuse the exact implementation when compatible; if a web or other incompatible UI framework is involved, port the existing geometry, assets, color tables, strip animation/state logic and timing into a thin Android adapter. Document parity and only the necessary differences. Do not import Coach authentication, workout features, app navigation, or unrelated data dependencies. Verify asset redistribution rights and keep any shared code changes isolated from the existing Coach release.

The three output profiles are 540×960 at 1.5 Mbps, 720×1280 at 2.5 Mbps, and 1080×1920 at 3.8 Mbps. Video preparation requests 30 fps. Audio preparation uses 48 kHz mono AAC at 128 kbps. Actual hardware output must still be measured.

### 2.2 Findings that change the implementation plan

**Recording is currently real time.** `toggleRecord()` records through RootEncoder. After stopping, `saveToGallery()` copies that MP4 into MediaStore under `Movies/LittleBoyfriend`. There is no retiming in this inspected path. Its existing interface explicitly describes real-time playback.

**The existing filter holds its whole rendered result.** `MiniatureFilter.draw()` can return early when `Cadence.tick()` says to hold. Putting zoom animation inside that held pass would make the zoom move in steps too.

**Color is currently a global treatment.** The custom shader uses exposure, contrast, luminance-based saturation, gamma, and sharpening. Its default Little Boyfriend preset has saturation 1.25, contrast 1.15, gamma 1.0, exposure 0 EV, sharpening 0.10, and cadence 15 Hz. No grain, selective vibrance, tint, or highlight roll-off term was found in that shader. Bundled generic RootEncoder shader resources do not establish active app features.

**Manual shutter is not wired in the inspected application.** The help text says phone auto exposure is in charge. Some white-balance-lock references exist; the entire camera-control behavior was not traced.

**Leaving the activity currently stops capture.** `onPause()` stops recording and streaming. Gallery navigation needs an explicit design so opening an internal screen does not accidentally invoke that behavior.

### 2.3 Uploaded clip observations

| Clip | Measured file properties | Visual assessment |
|---|---|---|
| `7286.mp4` | About 13.47 seconds; 720×1280; H.264 near 30 fps; BT.709 metadata; mono AAC | Strong top/bottom defocus and a useful elevated view. The room has a pronounced warm cast, a bright ceiling light, and deep shadows. The distant figure already reads as relatively small. |
| `7288.mp4` | About 0.98 seconds; 720×1280; H.264 near 30 fps; mono AAC | Short, moving doorway/floor view. It is insufficient to validate a stable seated-person bathroom scene. |

These are observations of the processed clips, not a comparison with unfiltered camera originals. The color cause cannot be isolated to the filter or lighting from these clips alone. Container frame rate does not establish unique-pose cadence or playback acceleration. The APK's save path is the stronger evidence for the absent speed conversion.

---

## 3. Rendering architecture: separate pose cadence from camera movement

RootEncoder supports custom OpenGL filter stages and OpenGL photo capture. Extend those integration points instead of migrating the camera stack. [R1, R2]

```mermaid
flowchart TD
    A[Camera frames and timestamps] --> B[Select latest pose]
    B --> C[Cache live texture and blur levels]
    D[Procedural or generated surroundings] --> E[Compose scene and animate viewport]
    C --> E
    E --> J[Optical glass distortion and readiness-gated focus]
    J --> F[Common color finish and grain]
    F --> K[Preview inside Coach frame]
    F --> G[Live stream without UI]
    F --> H[Photo or real-time recording]
    L[Coach frame, light strip, bottom buttons] --> K
    H --> I[Optional accelerated video export]
```

### 3.1 Required stage contracts

| Stage | Update frequency | Responsibility |
|---|---|---|
| Acquisition | Existing supported camera rate | Supply the most recent frame with monotonic timestamp |
| Pose selection | Chosen cadence, initially 10 Hz | Select the latest available source frame; never build a delayed queue |
| Live texture preparation | When the accepted source changes | Normalize orientation, camera-only correction, optional denoise, reusable blur levels |
| Static-scene preparation | Once per scene revision | Load/render surrounding plate, its blur levels, foreground mask, color matching |
| Scene composition | Output cadence, target 30 fps | Position live aperture, masks, foreground, focus region, and smooth viewport transform |
| Optical glass | Output cadence | Apply the curved-glass refraction mapping and readiness-controlled defocus to the composed camera scene; keep controls outside this pass |
| Final finish | Output cadence | Apply creative grade once, then whole-scene grain |
| UI overlay | Display cadence | Reused Coach frame, strip/color state, status, capture buttons; do not encode these by default |
| Recording / streaming | Existing timestamped output | Consume final composite; live time remains real time |
| Export | After recording, bounded worker | Retiming and audio time compression |

Refactor the existing `MiniatureFilter` so held processing does not hold viewport animation. A minimal first change can add a second `BaseFilterRender`; the eventual implementation should expose neutral/blurred live textures so the creative grade is not baked once into the camera region and again over the whole scene.

Cache the static surround's blur pyramid. Remove the reference-frame camera interior from the cached plate before filtering: use a center-hole validity mask and alpha-aware/premultiplied filtering of the surroundings, with normalized weights to avoid dark fringes. Otherwise a reference-frame person can blur into the border and remain there as a frozen ghost even after the live center is drawn over it. Keep the protected safety margin wider than relevant seam/filter footprints. Reuse a source-coordinate focus mask, transformed with the live image, rather than recomputing expensive full-frame blur for every zoom update. A final composition shader can sample the appropriate sharp/blurred levels for live and generated regions.

Audit the RootEncoder version actually pinned in the repository: GL-thread ownership, FBO lifetime, filter order, orientation, forced rendering, encoder presentation timestamps, and photo readback target. Do not assume the newest online API exactly matches the packaged build.

### 3.2 Coordinate and color contracts

Maintain explicit transforms for sensor orientation, source image, scene canvas, output viewport, subject protection, focus mask, foreground occluders and curved-glass sampling. All photo/video paths consume the same normalized recipe. The frame's aperture geometry must be shared with the preview layout; decorative UI occupies its own layer, not a resampled screenshot of the camera. No accidental crop or incorrect output aspect when the viewfinder is smaller than the screen.

Use one intentional SDR pipeline first. Account for camera texture interpretation, BT.709 video signaling, generated sRGB images, premultiplied alpha, and display transfer functions. Do blending in a declared working space; do not multiply gamma-encoded values and describe it as physically linear exposure. Preserve correct tags on export.

The generative model must never become the source of the live person pixels. Restore the source image after generation before optional user-selected grade, blur, and grain. Inpainting masks alone can still permit changes to retained image regions. [R3, R4]

---

## 4. Coach MYR5 camera frame, photo capture and simple gallery

### 4.0 Primary interface — reuse, not redesign

The app opens directly into the miniature viewfinder. The existing Coach MYR5 housing, its shape, bezel, accents, decorative light strip and supported color variants are the visual source of truth. The camera appears behind the frame's central curved glass aperture. The frame and controls remain crisp while the glass interior stays blurred during scanning/preparation. Do not blur the entire Android screen or turn the controls into part of the video texture.

Suggested bottom control order (fit within the existing frame's bottom rail; preserve existing colors and icon styling):

| Button | Behavior |
|---|---|
| Frame color | Cycle through the existing Coach frame color choices, using existing palette/state logic; wrap to first choice. |
| Light strip | Cycle the existing light-strip modes/colors with existing animation logic. Do not confuse the decorative strip with the phone flashlight, camera exposure or scene saturation. |
| Photo | Capture the finished miniature image when the viewfinder is ready; separate shutter, not a mode toggle. |
| Record | Start/stop video; show unmistakable recording indicator and elapsed time; recording may include the optical reveal. |
| Gallery | Open the existing-activity album overlay with editable album name and thumbnail grid. |

Use accessible labels, touch targets, recording state and screen-safe insets. Retain the existing Coach visual control behavior where it is compatible with these actions. Store frame and light-strip selections independently of image grading, in a small persistent UI preference model. An ordinary frame/light-strip change must not trigger outpainting, restart the camera, change exposure, or cancel a recording. A future frame-in-export toggle can be considered separately; default output is clean camera imagery with the glass effect and no decorative buttons, status text or Coach frame.

Keep Look, Motion, Voice, scene style, strength, reveal duration, saved speed, and authorized streaming settings in a secondary panel so the main screen is not a dashboard. Explicitly label the normal camera/expansion-off option as a bypass; default launch is the readiness-gated miniature viewfinder, not a sharp standard camera. Gallery close returns to the existing camera/session state where feasible, rather than starting a new scene job merely due to UI navigation.

### 4.1 Capture interaction during readiness and reveal

Photo and record are independent controls. The default photo button captures after the current scene has been validated and its reveal has finished, so the saved still is clear in the intended focal band. During scanning/preparing/revealing keep the button visible with an explicit not-ready state; tapping it explains that the viewfinder is focusing (or offers a clearly indicated one-shot capture-on-ready request). If a one-shot request is implemented it must be explicitly armed, cancellable, tied to the current scene revision and never silently execute after a camera move, gallery navigation or failure. An explicit normal-photo bypass can provide immediate capture; do not secretly save a blurred preview as a finished miniature photo.

The record button is always an explicit start/stop action when camera permissions and encoder are ready. If pressed during scanning/preparation, record the same frosted glass output and subsequent reveal, not a secretly sharp underlying feed. If pressed during the reveal, begin at that point; after ready, record the composed scene normally. Do not automatically record on launch, stability, or readiness; do not silently buffer and publish footage from before the user's record action. Offer an optional explicit start-on-ready mode later if needed. Audio and timestamps stay continuous through all optical states. A user can stop recording even if preparation never succeeds. While recording, a second press stops immediately and follows the existing export path. Keep record state independent of scene readiness and frame/strip choices.

The existing privacy and generation opt-in still apply: camera preview and stability analysis are local, and remote frame processing only occurs after the user has knowingly enabled that backend. The glass blur is a presentation effect, not a privacy guarantee or consent substitute.



For a normal photo:

1. Shutter selects a definite current source frame and freezes its effect recipe.
2. Capture the finished OpenGL composition through the verified RootEncoder readback path. Snapshot its pixels, source-frame ID, scene revision, viewport transform, and recipe together on the GL thread (or an equivalent fenced immutable snapshot), so asynchronous readback cannot pair one frame with the next frame's metadata. Encode/write off the render thread.
3. Save a JPEG with correct orientation and declared output dimensions.
4. Publish through MediaStore; update the thumbnail immediately after a successful save.

OpenGL capture is not automatically a full sensor-resolution still. Start at the actual compositor resolution, show the real dimensions, and avoid labeling an upscaled 720p framebuffer as a high-resolution camera photo. A later Camera2 still path may render the same recipe at higher resolution after supported stream combinations are tested. [R1]

When a generated surround is already prepared, capture the finished expanded scene immediately. Save a recoverable ordinary miniature photo/source snapshot as appropriate under the original photo job contract; a later higher-quality generated rendition must use that exact frozen frame and recipe. In the separate normal-photo or explicit deferred-generation path, save the normal photo first, then add the finished expanded version as a related rendition. Do not overwrite the successful normal capture on failure. The default ready-gated shutter does not needlessly regenerate a surround that is already validated.

### 4.2 Gallery scope

The first gallery needs only a thumbnail grid, photo viewer, video playback, share, and delete. Place an editable album/folder name at the top. No account, cloud catalog, or elaborate tagging system is required.

Use a stable internal `albumId`, a display name, and content-URI media records. Keep the UI inside the existing activity. During an active recording or stream, keep that session's surface and processing alive behind any internal gallery overlay; do not rebuild the camera session. If that cannot be supported in the first patch, disable opening the gallery until capture stops and explain it in the control label. External sharing can leave the app and should be available after capture ends.

### 4.3 Folder-name semantics

Use these paths for new media:

- Photos: `Pictures/LittleBoyfriend/<AlbumName>/`
- Videos: `Movies/LittleBoyfriend/<AlbumName>/`

Present the two media types as one album in the app. Discover existing app-owned `Movies/LittleBoyfriend` videos and show them in the default album without moving them automatically on upgrade.

Editing the header renames the app album and its corresponding new-media subfolders. Existing app-owned items assigned to that album participate when the user performs this rename. Use MediaStore `RELATIVE_PATH` updates, not direct filesystem moves. Android documents access to an app's own media and path updates through MediaStore. [R5, R6]

Validate the name, prevent empty names/path separators/traversal, and handle collisions without replacing existing files. Keep a small per-item rename journal: multi-file moves are not atomic. Defer a rename while capture or export is writing; resume an interrupted rename on relaunch. Verify each moved URI and update future-save paths at a coordinated point. Never move unrelated user media merely because it has a similar folder name.

Keep the existing `IS_PENDING` publication pattern. If save/export fails, retain the recoverable app file and expose retry. Broad access to the user's entire photo library is unnecessary for this app-owned gallery; use the system picker if import is added later. [R5]

---

## 5. Stronger miniature motion and genuinely faster saved video

### 5.1 Four independent settings

| Setting | Proposed behavior |
|---|---|
| Acquisition rate | Preserve the working 30 fps setup; test 60 only where supported and useful |
| Live motion steps | New stronger miniature preset: 10 unique source images/second; keep 8, 12, 15, 20 and natural choices |
| Output rate | Target 30 timestamped frames/second for preview/stream/record |
| Saved playback speed | Independent 1.0× / 1.25× / 1.5× / 2.0×, proposed new-preset default 1.5× |

Keep the previous 15 Hz look available as `Classic`. Preserve saved custom presets on migration. Explain the two user controls plainly: **Motion steps** changes the stepped movement; **Saved speed** changes how quickly the finished recording plays.

At 10 Hz with a 30 fps output, each accepted pose is normally visible for three output frames. At 8 or 12 Hz, the hold lengths alternate. Schedule acceptance against elapsed monotonic time, not a fixed count of camera callbacks. If callbacks are missed, accept the newest frame and advance the schedule; do not run catch-up renders of stale frames.

Frame holding does not accelerate time. A live feed must keep pace with actual events; it cannot sustain 1.5× event playback forever without eventually running out of new events. Export acceleration provides the stronger recorded effect.

Reducing unique scene updates can reduce expensive filter work. It does not eliminate the camera, final 30 fps compositor, audio, or encoder workload; measure the real savings.

### 5.2 Saved-video timeline

For constant speed `S`, map the common media timeline as `t_out = (t_in - timelineOrigin) / S`. Use the same origin and transformation for both tracks, respecting original offsets, rather than independently zeroing each track.

| Recorded duration | Speed | Expected finished duration |
|---:|---:|---:|
| 60 seconds | 1.0× | 60 seconds |
| 60 seconds | 1.25× | 48 seconds |
| 60 seconds | 1.5× | 40 seconds |
| 60 seconds | 2.0× | 30 seconds |

A 10 Hz source becomes 15 unique poses per output second at 1.5×. Therefore, acceleration alone can make motion faster while increasing its output pose frequency. Keep the 8 Hz option for stronger visible stepping; at 1.5× it yields 12 unique poses per output second. These are arithmetic relationships, not measured device results.

### 5.3 First export implementation

Continue recording the real-time final composite through RootEncoder. After stop, run one Media3 Transformer job to create the accelerated deliverable. Do not implement speed by merely changing a player preference or MP4 frame-rate label.

The current Media3 builder supports speed changes and a maximum output frame-rate setting; preserve 30 fps as the export target and verify actual timestamps, not only metadata. Current speed APIs are version-sensitive, including an explicit pitch-preservation parameter. Pin compatible Media3 modules together and validate the selected version. [R7, R8]

Do not apply retiming twice through both the builder and another speed-changing effect. If the selected version needs a different paired audio/video implementation, document and test that exact path.

Retain the master until accelerated export is successfully finalized and published. On failure, show the master and offer retry. Keep one export active at a time and defer heavy exports while livestreaming if they compromise sustained output. A process death must leave a recoverable master and a resumable/restartable job, not a broken final gallery item.

### 5.4 Audio and the existing miniature voice

Keep live microphone timing continuous. Preserve Voice OFF as the initial state and the previously requested +3 to +6 octave slider, +4 default when enabled, in quarter-octave steps. The voice effect remains independent of playback speed. An octave is a doubling: +4 octaves is a 16× pitch ratio, not four semitones.

For accelerated exports, time-compress audio to the same duration as video while retaining the selected voice pitch. Current `setSpeed(SpeedProvider)` is documented as using pitch-maintenance `false`; use a verified pitch-preserving configuration such as `SpeedParameters(provider, true)` where the pinned API supports it. Do not assume the default. [R7, R8]

### 5.5 Zoom duration during export

Retiming an already composited master accelerates the zoom too. Define the first slider as **Live reveal duration**. For example, an eight-second live reveal becomes approximately 5.33 seconds in a 1.5× export. Show that consequence next to the saved-speed setting.

If the user selects a target finished reveal duration later, set live duration to `finishedDuration × speed`, or introduce a separate export re-render using saved scene metadata. Do not promise both independent timing behaviors from a simple one-pass master transcode.

---

## 6. Indoor color treatment

The long uploaded clip supports a specific working hypothesis: warmth, uneven exposure, and dark midtones are limiting the miniature palette. It does not establish which adjustment alone caused the look. Compare the unfiltered camera, v0.2.0, and proposed look under the same room lights.

### 6.1 Proposed controls

| Control | Purpose |
|---|---|
| Auto / Indoor miniature preset | Starting color treatment |
| Temperature and tint | Correct excessive yellow/orange or green/magenta casts |
| Exposure and shadows | Lift useful scene detail without flattening the scene |
| Highlight compression | Keep lamps and pale surfaces from hard clipping |
| Color pop | Selectively increase muted colors |
| Saturation | Retain an optional global adjustment |
| Look strength | Blend the creative color transform with the corrected image |
| Skin protection | Reduce aggressive hue/saturation changes where relevant |

Implement camera normalization before the creative look. Add modest vibrance-style behavior that rolls off on already vivid colors, and avoid amplifying chroma noise in dark areas. Apply a common final creative grade to live and generated regions so they belong together. The generated plate can also have a small independent matching transform, locked for the shot.

A useful first preset should be evaluated by neutral whites, recognizable skin/material colors, retained shadow detail, and vivid props—not by maximizing saturation. Do not promise recovery of information already lost to clipping, darkness, or compression.

### 6.2 Exposure and white balance

Allow the camera to settle before locking exposure/white balance for a generated scene. Detect substantial lighting changes and release/re-establish the scene deliberately.

Camera2 automatic modes can override manual sensor or color settings. Implement capability checks and confirm applied values through capture results. A UI slider with no supported request path is not a completed control. [R9]

Replace the earlier unconditional 1/250-second suggestion with **Auto** and a capability-checked **Crisp motion** mode. Compare reasonable short-exposure candidates against brightness, gain/noise, and LED/room-light flicker. Short exposure may make stepping more legible, but can make this room darker and noisier. Keep Auto when it produces the better indoor result. Test anti-banding under the actual exposure mode. [R9]

---

## 7. Whole-scene film grain

Apply grain after composition, focus blur, and final grade, covering the camera region, generated background, foreground rim, and transitions alike. Film grain can help unify texture; it cannot conceal a large perspective mismatch or a frozen extra person.

Start with two controls: **Strength** and **Size**. Use fine, mostly luminance grain in final output coordinates so its apparent size is consistent across the scene. Avoid independently textured layers and grain that grows as the live aperture shrinks.

Proposed initial tuning: Off / Low / Medium, with Low for live video. A small normalized amplitude around 0.004–0.012 is a shader-tuning range, not a required visual standard; measure after transfer functions and encoding. Store the algorithm version and seed. Animated grain can use output-frame time; a photo should use a reproducible capture seed.

Do not add the grain again when transcoding a master that already includes it. Use the existing 2.5/3.8 Mbps profiles as test baselines and compare encoded output: extra changing detail can consume bitrate and smear fine room details. Increase bitrate only where the actual live route and thermal budget support it, or reduce grain first.

---

## 8. Effect recipe, presets, and upgrade behavior

Extend the existing preset system with a backwards-compatible schema. Schema 1 is strict in the inspected APK, so simply adding required fields can break saved looks.

Suggested persistent concepts:

| Concept | Required content |
|---|---|
| `EffectRecipe` | Version; focus/blur; camera correction; creative look; unique-pose rate; grain; output crop/orientation |
| `SceneRecipe` | Style; scene revision; source rectangle; transforms; masks; reveal timing; scale; generated asset identity; glass optical parameters and transition curve version |
| `FramePreferences` | Coach frame palette/variant ID; strip mode/color ID; original source revision; UI-only by default |
| `ViewfinderReadiness` | Ephemeral state; scene revision; validated plate identity; alignment/focus/GL readiness; transition progress; invalidation reason |
| `MediaItem` | Stable ID; album ID; content URI; capture time; dimensions; photo/video; rendition/master relationship |
| `ExportJob` | Input URI/path; target speed; pitch policy; output settings; state; retry/recovery data |
| `SceneAsset` | Plate/masks; source hash; style/seed; dimensions; model/workflow version; completion state |

These are contracts, not mandatory class names or a requirement for a large database. Use a small durable index suited to the existing app.

Migrate schema 1 with defaults for new fields. Preserve the user's prior custom values. Introduce the stronger default as a distinct updated miniature preset, retain Classic, and version saved scene assets independently of color presets.

Store precise frame/scene/recipe identity at capture time so a delayed generation result cannot silently attach to a different photo. Treat cloud/API keys as settings secrets, never as recipe fields.

---

## 9. Dollhouse and cardboard scene composition

### 9.1 What creates the smaller-person illusion

Place the original camera view inside a larger believable scene, then reveal more of that scene. If the live view occupies 60% of the output's linear size, the same person is approximately 60% as tall on screen, assuming the same aspect and framing. This is a scale relationship, not an inferred physical measurement.

Use tangible scale cues: thick cutaway walls, exposed cardboard edges, a foreground rim, a tabletop, oversized framing objects, and plausible contact shadows. The room may be fictional, as requested. Preserve the captured person's viewing angle so the composition remains coherent.

The first mode protects the whole live rectangle. It preserves the real person's motion, furniture, and nearby moving objects without requiring perfect hair/body segmentation. A later distinct mode can extract only the person and replace the whole room.

### 9.2 Initial scene styles

| Style | Implementation |
|---|---|
| Cardboard box | Textured walls, a top-open edge, visible material thickness, foreground lip and supporting surface |
| Dollhouse cutaway | Roof/front removed, side-wall thickness, extended floor and exterior surface |
| Extended room | Perspective-matched surrounding floor/wall continuation with fewer obvious framing elements |

Use procedural meshes/quads and licensed textures for the first offline scenes. Generated scenes later provide richer matching surroundings through the same `SceneAsset` interface.

A genuinely top-down view of a person cannot be obtained from a low/eye-level camera by expanding its borders alone. For a top-open dollhouse appearance, guide an elevated downward-facing phone setup and match the generated room to it. The first renderer should offer a frontal/oblique cutaway for lower camera angles rather than invent a new live viewpoint of the body.

### 9.3 Starting composition settings

- Live rectangle at full reveal: 0.60 of output linear size; adjustable 0.45–0.85, with conservative presets initially.
- Give more of the added space to the sides and foreground. Do not require equal margins on every edge.
- Keep all live motion inside the source aperture and an internal safety margin.
- Define a border seam region on static background. A foreground cardboard/dollhouse rim can hide an unavoidable rectangle boundary naturally.
- Protect the person with a margin; do not feather generated pixels across their moving silhouette.

If the subject moves beyond the camera's original field of view, the app has no real pixels for that movement. Defocus the aperture and request repositioning or explicitly offer normal-camera bypass; do not generate missing limbs to imply live continuity.

### 9.4 Readiness-gated curved-glass state machine (mandatory default)

Use device motion plus robust background-feature motion. Exclude the moving person, pets, screens, and other dynamic regions where possible. A moving person with a stationary phone must not continually reset the stability timer. Gyroscope readings alone cannot reliably rule out camera translation.

Start with a two-second stability window and an eight-second live reveal, both configurable. Treat motion thresholds as device-tested parameters. A low-resolution background analysis path around 5–10 Hz is a starting budget, not a proven throughput. Use the sharp normalized source internally for stability and generation; the user sees only the defocused composite until readiness. Do not feed the glass-distorted/blurred preview into the generation model.

```mermaid
stateDiagram-v2
    [*] --> Scanning
    Scanning --> Settling: Motion drops below threshold
    Settling --> Scanning: Camera moves
    Settling --> Preparing: Stability window met
    Preparing --> Validating: Candidate uploaded and compositable
    Preparing --> Scanning: Scene invalidated
    Validating --> Revealing: All readiness checks pass
    Validating --> Preparing: Retry within budget
    Validating --> Scanning: Scene invalidated
    Preparing --> Fallback: Unavailable or timed out
    Validating --> Fallback: Candidate rejected and retries exhausted
    Fallback --> Validating: Offline or cached surround prepared
    Fallback --> Scanning: Camera moved or user retries
    Revealing --> Focused: Focus and zoom settled
    Revealing --> Reacquiring: Alignment lost
    Focused --> Reacquiring: Camera/scene materially changes
    Reacquiring --> Scanning: Glass defocused, stale scene cleared
```

| State | Visible camera aperture | Work performed |
|---|---|---|
| Scanning | Strong frosted/curved glass, live indistinct color and movement; no sharp feed flash | Capture locally; assess motion; cancel obsolete jobs. |
| Settling | Same strong glass blur | Wait for stable background, auto-exposure/white-balance settlement and an acceptable source frame. |
| Preparing | Same blur; unobtrusive truthful status such as Preparing miniature scene | Choose valid cache/procedural asset or generate one surround asynchronously. Keep frame/buttons responsive. |
| Validating | Still blurred; no premature reveal | Verify source revision, background alignment, masks, protected source, dimensions, lighting, texture upload/fences and a successful composite. |
| Revealing | Smooth pull-back from close aperture while defocus diminishes | Animate glass focus and framing at output cadence; preserve source-coordinate tilt-shift and held-pose cadence. |
| Focused | Full smaller-world composition; subtle optical curvature and existing selective tilt-shift remain | Continue live poses and small compensated motion; permit still capture. |
| Reacquiring | Quickly frost the aperture before stale content can show; remain live underneath | Increment scene revision; remove stale surround; re-enter scanning once masked. |
| Fallback | Blurred until a validated replacement exists; clearly label offline/cached mode or show retry/bypass | Cancel failed worker job; use a matching local surround, or remain defocused with a recoverable status. |

**Readiness is a contract, not elapsed time.** The coordinator may enter Revealing only when all required conditions are true for the same current `sceneRevision`:

- Camera/preview and encoder/compositor surfaces are initialized and a valid latest frame exists.
- Background stability has passed the configured window; camera focus/exposure/white balance are acceptable where measurable. Compare background sharpness and AF state where supported; do not wait forever on unavailable hardware metadata.
- The chosen surrounding plate (actual generated, aligned cached, or intentionally selected procedural) and required masks, transforms, foreground and blur textures are prepared and successfully loaded on the render thread.
- The current background still matches the source used to construct the surrounding scene within the tested alignment budget; no material camera/lens/orientation/lighting change has occurred.
- Candidate validation passes source preservation, border compatibility, absence of duplicate people/body fragments, and protection-mask checks. Automated checks are bounded and do not imply perfect semantic verification; allow a user reject/retry.
- A complete trial composite exists; GPU readiness is acknowledged, not inferred from a network response or merely from an image file being present.
- The current scene and transition token are still valid at the frame boundary where the new scene is committed.

Once these gates pass, commit the prepared scene atomically behind the blurred aperture and begin the reveal automatically (no extra tap required). Keep the startup aperture blurred for the entire preparation period. A minimum cosmetic dwell (e.g. 250 ms, proposed) can prevent a flash when a cached scene is immediately ready, but it never overrides the readiness checks. Do not present fake progress percentages or intentionally stretch a successful render just to meet an arbitrary wait time. Never upload more than the approved reference image for a preparation attempt; reuse the existing bounded one-job/two-candidate policy.

**Invalidation and reacquisition.** Continue motion and alignment checks throughout Preparing, Validating, Revealing and Focused. For substantial phone movement, lens switch, rotation, aspect change, lighting change, or tracking loss, stop expanding immediately, invalidate the revision and suppress stale content. Fast defocus (proposed 120–250 ms for small disturbances; immediate opaque/frosted safe state if tracking is lost or textures are invalid) hides the return/reframe while the next scene settles. Apply bounded stabilizing transforms only for small shake; large parallax requires reacquisition. A walking person within a stationary aperture must not trigger continuous generation. A late result for an old revision must never become visible even behind a briefly reused scene. Add hysteresis and a cooldown to prevent thrashing from sensor noise, while allowing a fresh scene after genuine camera movement.

**Bounded failure behavior.** Measure real worker latency, configure a finite generation timeout (initial development target 45 seconds, adjustable from measurements; not a performance promise) and retain a responsive Cancel/Retry and local-scene choice. Prefer an already aligned cached scene or build a local procedural scene if the configured worker is unavailable. Label the fallback truthfully. If no valid surround is available, stay frosted with a concise retry or normal-camera bypass control rather than unblur an unfinished environment. No indefinite spinner, hidden retry loop, or stale image substitute. The app still supports normal capture explicitly; the default scene experience never reveals an invalid plate. Recording/streaming continue on their own timeline through readiness transitions; no frame queue or audio stall.

### 9.5 Curved glass, zoom-out and optical focus implementation

Make the aperture resemble curved glass rather than a generic full-screen Gaussian blur. The Coach frame defines the stationary glass boundary. Behind it, render a mild radial/refraction UV displacement (calibrate direction against the existing frame), softly rounded aperture, subtle edge highlights/reflections and edge shading/vignette. Keep highlights on the glass/UI boundary rather than multiplying them into a generated room. Avoid extreme fisheye stretching of a person's face, black corners, hard alpha seams or a moving bezel. Use a bounded center-preserving inverse UV map with sufficient overscan, and clamp only as an emergency fallback. Preserve the existing source orientation and account for output aspect.

Keep the optical glass camera effect distinct from the decorative Coach frame: UI controls and decorative strips never enter the encoder. The camera composite uses the same glass/zoom recipe for preview and clean saved/streamed output by default; any extra frame-specific decorative glass reflections are preview-only and must not alter framing. Test preview and output correspondence using an aperture-aligned crop. Provide a direct normal-camera bypass outside the default viewfinder experience.

At readiness, use **one continuous animated optical transition**, not a hard cut or a loading screen dismissal:

1. Begin close in, with the source occupying approximately 1.0 of output linear size and the peripheral surround mostly hidden. The camera and surroundings are already composited and valid behind the glass.
2. Ease into a pull-back, revealing the prepared side space and foreground. Initial target is 0.60 source scale, preserving the earlier adjustable 0.45–0.85 final range.
3. Gradually reduce the strong preparation defocus. Keep a subtle curved-glass look and bring the selected source area into sharp focus as the miniature world becomes apparent. The final image retains the original tilt-shift focus band and deliberate foreground/background softness; the whole image must not become uniformly sharp.
4. Finish at a stable composed scale and sharp focal region; keep live subject movement stepped independently of the continuous optics.

Update viewport scale and glass defocus at 30 fps while accepted poses remain at 10 Hz. Define normalized reveal progress `u = clamp((now - revealStart) / liveRevealDuration, 0, 1)` from monotonic time. Use smoothstep `e = 3u² - 2u³` for zoom, with logarithmic scale interpolation `s = exp(lerp(log(sStart), log(sEnd), e))`. For the extra glass defocus, start at a heavily obscuring normalized blur strength and reduce with a separately eased curve over the middle/end of the reveal (e.g. `smoothstep(0.10, 0.85, u)`); these are proposed tuning values. At 720p, prototype a downsampled separable blur with initial effective radius around 24–48 output pixels, then tune by eye so motion is visible but no crisp unprepared details flash. Final extra defocus approaches zero; existing tilt-shift blur remains. Keep curvature modest and persistent, independent of scale. Fade blur using cached blur levels or a low-resolution separable pass; do not run costly full-resolution multi-pass blur and image generation per frame.

Move the focus band/mask with the captured image. Keep the same subject/source region sharp as its screen position changes; keep foreground and far surroundings soft. Apply coherent blur falloff across layer boundaries. Avoid a fixed screen-space stripe that drifts away from the person during the reveal. Reuse the source-coordinate focus and glass transforms during capture; grain remains in output coordinates. In recordings the same complete optical transition is stored; the earlier independent saved-speed setting accelerates the transition along with the rest of the master.

The desired first effect is a smooth virtual change of framing and optical focus, not true camera translation or perspective change. The latter requires additional geometry and is reserved for Section 14.

---

## 10. Generative photo and stationary-video surroundings

### 10.1 Selected research direction

Outpainting directly addresses the need to invent content outside the captured frame. Diffusers documents masked canvas extension and original-image restoration. [R3, R4]

Use **Qwen/Qwen-Image with InstantX/Qwen-Image-ControlNet-Inpainting** as the first desktop benchmark. The exact model repositories identify Apache-2.0 licensing, and the ControlNet explicitly supports masked inpainting/outpainting. The author links a Comfy-Org workflow; it supplies masked conditioning and image compositing. [R10, R11, R12]

This is a concrete candidate to test, not a claim it has already succeeded on these clips or runs interactively on a Pixel. Inspect the user's existing Little Boyfriend ComfyUI tooling before creating a second service. Pin the exact workflow, base model, text encoder/VAE, ControlNet, and any optional acceleration adapter; record each dependency's license and checksum. Start without an optional LoRA until its quality and terms are checked.

The official workflow is an inpainting starting point. Add larger-canvas construction, a source-placement transform, and an outer-canvas mask to make the required outpainting service.

### 10.2 Photo job

1. Capture and retain an orientation-corrected, camera-normalized source frame.
2. Save the ordinary photo and its recipe.
3. Place the source inside the larger scene canvas with explicit coordinates.
4. Construct an outer-generation mask and protect the whole live source rectangle. Keep any seam-feather region outside that protected interior and keep the person's safety margin inside it. Person-only protection belongs to the later subject-extraction mode, not this MVP.
5. Submit one job containing the still frame, masks, style, dimensions, source hash, scene revision and seed.
6. Generate only the surrounding material and allowed static seam area.
7. Re-composite the original protected source pixels over the model output.
8. Apply optional foreground rim, matching correction, focus blur, common grade and grain.
9. Save the finished photo as a related rendition with the actual output dimensions.

Compare preservation against the identical normalized/resized reference used to build the canvas. Pixel differences from intentional resizing or grading are distinct from unwanted generative alteration.

### 10.3 Stationary-video job

Reuse the photo-style worker to prepare one static surrounding plate from a stable reference frame. The phone then replaces the protected center with current live camera poses on every accepted update and performs the smooth reveal locally. The worker's completed response is only a candidate: validate it and wait for GPU/compositor readiness under Section 9.4 before opening the glass. Photo mode can reuse this already prepared scene; a deferred still job remains available for a higher-quality rendition.

Do not run image generation on every frame. A static plate avoids continuous generation cost and the repeated invention of inconsistent rooms. It also means moving reflections, television content, or dynamic objects must remain inside the live aperture or be treated as a scene mismatch.

Do not leave the reference-frame person burned into the border. The safety margin and foreground masks must keep their entire silhouette in the live area. Reject a candidate that adds people, faces, or duplicate body fragments in the generated surroundings.

### 10.4 Example scene prompt contract

Use the following as a starting prompt structure, not as a substitute for masks:

> Extend the surrounding scene into an open-top miniature cardboard diorama. Match the camera angle, vanishing lines, lighting direction, material colors, and perspective of the supplied interior. Reveal more floor in the foreground and more surroundings at the sides. Include visible cardboard wall thickness and a subtle foreground box rim. Keep the supplied interior as the live opening. Add no people, faces, body fragments, lettering, or logos in the new surroundings.

The model's authors report prompt sensitivity; describe the full desired environment instead of relying on a one-word style. [R11]

### 10.5 Bounded service contract and caching

Key a job by `sceneRevision + sourceFrameHash + sourceRect + styleId + outputAspect + modelVersion + seed`.

Return a plate plus metadata: dimensions, source rectangle, protected/center-hole validity masks, optional foreground alpha/depth layers, model/workflow revision, and completion state. Strip the frozen reference interior before building the plate's blur levels as specified in Section 3. Validate dimensions, format and revision before accepting it.

Default to one active scene job, at most two candidate attempts per user preparation action, and no automatic repeated generation caused by subject motion. Use a configurable timeout based on measured worker performance. On timeout or cancellation, ignore late completion for the old revision and keep the camera working behind the frosted aperture; choose a validated local fallback or display retry/bypass controls as specified in Section 9.4. Track generation elapsed time, peak worker memory, failures, and cost if a paid service is later selected.

Normal mode performs no remote frame upload. Enabling a configured generation backend clearly indicates where the one reference image is processed. Keep provider credentials out of the APK source and use a protected worker connection. Cached scenes and procedural scenes must work offline after preparation.

---

## 11. Resource and lifecycle behavior

Keep the following on the phone: reused Coach frame and controls, camera, pose cadence, composition, curved glass, readiness/focus/reveal state machine, grade, grain, photo/gallery, recording, export, and authorized RTMP streaming. Offload only optional image generation and later heavy scene construction.

Do not assume the user's computer is running merely because generation is configured. Handle unavailable worker, disconnected network, pending result, and cached scene explicitly. Never block the GL thread or main UI thread on network, image decoding, disk IO or generation. Prepare the aperture's blurred live path before first exposing a camera surface (default to an opaque frosted placeholder until then). Reuse a single camera session as the shell, frame/light-strip preferences and gallery change. Handle permissions denied, pause/resume, surface recreation and context loss by resetting readiness, rejecting old texture handles and rebuilding resources before another reveal. A frame theme change is UI-only and does not invalidate scene preparation. Confirm frame/preview alignment across device rotation and safe areas; portrait remains the baseline.

Use bounded textures and job queues. Two 2048×2048 RGBA8 plates alone occupy about 32 MiB before mipmaps and auxiliary layers; that arithmetic illustrates why retaining many full-resolution candidates is undesirable. Measure the actual GL allocation footprint and target device behavior. Lower analysis/plate resolution or grain before sacrificing audio continuity. Keep source-frame buffering shallow.

For a sustained performance test, target 720×1280 at 30 fps first, then test the quality profile. An initial compositor budget of less than 33.3 ms per output frame is necessary for 30 fps; reserve headroom rather than treating that entire interval as available shader time. Record timing percentiles, thermal behavior, dropped outputs and camera-to-display latency. These remain targets until tested.

Opening an internal album must follow Section 4's lifecycle rule. Background capture, simultaneous access by another camera app, and a universal TikTok virtual-camera feed are separate platform problems. Preserve the existing authorized RTMP(S) route and confirm account access during end-to-end streaming validation.

---

## 12. Build phases and proposed module boundaries

Names below describe responsibilities. Map them to the existing repository rather than forcing these names or a broad rewrite.

### Gate A — baseline and contracts

- Identify the source commit, signing/update configuration, dependency versions, and current presets.
- Confirm `MainActivity`, `MiniatureFilter`, `Cadence`, recording save flow, and `onPause()` behavior against source.
- Locate and inspect the existing Coach MYR5 frame, color cycling and light-strip code; pin the revision, map component/assets/state logic, record a parity screenshot and choose direct reuse or a thin port. Audit dependencies and isolate from Coach production features.
- Establish source/scene/output/aperture transforms, optical transition and readiness interfaces, recipe versions, and a clean separation between UI chrome and encoded imagery.
- Record a baseline camera, photo-readback experiment, audio and stream smoke test.

**Exit:** a short verified implementation map and a buildable baseline.

### Gate B — immediately useful camera update

- `CoachFrameAdapter`: existing MYR5 frame, palette and strip cycling; use the original component/assets/behavior. Bottom rail with five independent actions; persisted frame settings, secondary advanced panel.
- `ViewfinderShell` / `GlassPass`: curved aperture, strong initial blur, safe first frame, UI-only status, clean output routing. Start in scanning; use a minimal genuinely ready local surround to exercise the contract before generation is connected, not a fake timer-driven reveal.
- `PhotoCaptureController`: separate shutter action, readiness gating, final-compositor still capture and publication.
- `AlbumRepository` / in-activity gallery: app-owned media, header rename, existing videos.
- `PlaybackExportWorker`: speed transformation, pitch policy and recovery.
- `CameraColorControls` / `ColorFinish`: indoor correction and creative look.
- `GrainPass`: whole-scene final texture treatment.
- Preset schema migration and new stronger miniature preset.

**Exit:** original Coach frame/strip/color behavior is demonstrated from verified reused source; five bottom controls work without camera restarts; initial aperture stays blurred until the local test surround is ready; photos save correctly, album renames survive restart, a 60-second recording exports to 40 seconds at 1.5×, voice remains independently controlled, and indoor A/B samples demonstrate the color changes.

### Gate C — offline expanded scenes

- `SceneComposer`: camera aperture, foreground rim and shared focus coordinates.
- `SceneStabilityController` / `ViewfinderCoordinator`: explicit scanning, settling, preparing, validating, revealing, focused, reacquiring and fallback states; conjunctive readiness gate, revision identity and cancellation.
- `RevealAnimator`: continuous output-rate viewport and glass defocus/refraction parameters, source-anchored tilt-shift. Record the optical transition if recording is explicitly active.
- Procedural cardboard and dollhouse scenes plus persistent scene settings.

**Exit:** cold launch and handheld scans remain frosted; the stationary prepared scene reveals automatically with a smooth pull-back and optical focus while live subject motion stays stepped. Camera movement re-frosts the aperture and reacquires, without exposing stale geometry or flashing a sharp ordinary feed. Demonstrate offline fallback and recording through the whole transition.

### Gate D — actual generative scenes

- `SceneGenerationClient`: one-shot request, progress, cancellation and stale-result rejection.
- Worker adaptation of the selected masked-outpainting workflow.
- Generated photo rendition and reusable stationary-video plate.
- Candidate validation, source preservation, cache and offline replay.

**Exit:** generated room/box surroundings work for both photo and a stationary live take, with the curved glass staying blurred until the actual candidate is validated and compositable. At least one candidate from a new room is demonstrated; a bundled/static asset alone does not pass this gate. Show delayed/failing worker and stale result tests, with no premature reveal.

### Gate E — optional research

Implement only after the requested 2D expansion meets its visual and stability gates. Compare a layered-depth prototype and a pre-scanned Gaussian set before committing to a new runtime renderer.

---

## 13. Acceptance evidence

Test the risks that could break the requested effect. Avoid broad unrelated test expansion.

| Test | Required evidence |
|---|---|
| Upgrade | Existing schema-1 presets load with their original values; current app media remains accessible |
| Coach reuse | Record original source files/commit and parity screenshot/video; frame/color/strip use original assets/state logic or a documented parity port, not an invented substitute |
| Bottom rail | Independent color, strip, photo, record and gallery controls; no need to switch photo/video modes; color/strip cycle wraps and persists; no camera or scene restart |
| Cold start / scanning | Screen recording from first visible frame through handheld movement proves the camera aperture remains blurred and the Coach frame/buttons stay crisp; no sharp flash |
| Readiness gate | Inject delayed worker, missing mask, invalid candidate, GPU upload delay and camera motion; no reveal before all checks are true for the same revision; automatic reveal when they pass |
| Optical reveal | Compare beginning/end frames and logged frame timestamps; smooth pull-back and decreasing glass blur, retained tilted focal band, no hard cut; target 30 fps output even when pose holds |
| Reacquisition | Move phone during preparation, mid-reveal and after focus; defocus before displaying invalid scene, reject old result, then prepare/reveal anew; moving subject alone does not restart |
| Offline / timeout | Worker unavailable, cancelled or timed out; validated local surround reveals with truthful status, or aperture stays frosted with retry/bypass; no endless job loop |
| Capture while preparing | Photo visibly not-ready (or explicitly armed and revision-bound); record starts/stops only on user action and records the same optical transition, with continuous A/V; no unrequested pre-roll |
| Output isolation | Photo, MP4 and stream include the intended optical/tilt-shift treatment but no Coach buttons/strip/status by default; compare preview's glass aperture with encoded framing |
| Frame navigation | Gallery open/close and advanced settings preserve valid camera state; permission denial, context loss and rotation never reuse invalid scene/texture state |
| Photo fidelity | Saved image matches displayed crop, rotation, scene, focus and color; actual dimensions reported |
| Photo during generation failure | Explicit normal/deferred capture survives timeout, worker disconnect and process restart; default miniature shutter never silently saves a blurred unfinished scene |
| Album rename | Existing items and new saves resolve to the renamed album; interrupted per-item moves recover without loss |
| Gallery lifecycle | Opening/closing an internal gallery neither silently stops nor restarts an active session; otherwise entry is clearly unavailable during capture |
| Unique-pose cadence | Log accepted `sourceFrameId` and monotonic time; show 10 new poses/second within expected scheduling tolerance |
| Continuous reveal | Pose can be held while viewport scale continues updating at output cadence |
| Playback speed | A visible 60-second stopwatch yields approximately 48 seconds at 1.25× and 40 seconds at 1.5×; initial duration tolerance 0.2 seconds |
| A/V timing | Start/middle/end claps show no growing drift; compare with the master while accounting for the intentional pose hold interval |
| Pitch independence | A low synthetic reference tone confirms export speed does not multiply the selected pitch again |
| Grain cadence | Disable grain or use source-frame IDs for hold tests; whole-frame pixel hashes are not valid cadence evidence when grain/zoom animates |
| Color | Same indoor setup captured neutral, v0.2.0 and proposed look; inspect warm cast, shadows, noise, highlights and skin/material colors |
| Source preservation | Before grade/blur/grain, protected pixels exactly match the normalized reference in photo generation; live interior always comes from its accepted camera frame |
| Boundary motion | Person approaches every source edge; no frozen duplicate, invented limb or person-edge blend with the generated plate |
| Camera motion | Moving phone cancels/revises the scene and prevents late jobs from attaching; test rotation and lens changes |
| Subject motion | Person walking inside a stable shot does not continually restart scene preparation |
| Focus tracking | Subject stays in the intended sharp source region throughout scale and viewport changes |
| Compression | Compare low/medium grain after real encode at baseline bitrates, not just preview |
| Sustained operation | 10–15 minute actual-device runs of preview, record, and authorized stream; report timing, memory, thermal throttling and audio continuity |
| Recovery | Low storage, cancelled export and process death preserve a recoverable master and do not publish a broken final file |
| Offline | Normal camera and cached/procedural expansion work with the generation worker unavailable |

For A/V acceptance, deliberate 8–10 Hz sample-and-hold means the image can be roughly one pose interval old. Separate that expected visual quantization from an added fixed offset or accumulating audio drift. A reasonable initial export-regression target is less than one 30 fps frame of new timing error relative to the speed-mapped master, allowing actual codec packet granularity.

Use the longer supplied clip as an initial framing/color reference. A longer stationary bathroom take remains a separate test input; the short second upload cannot establish that case.

---

## 14. Preserved future branches: depth, subject placement, and Gaussian splatting

### 14.1 Person in a fully new set

Add a distinct mode that extracts the person and places them in a generated environment. It needs temporal matting, hair/hand edges, floor/contact points, scale, shadows and foreground occlusion. Keep a fixed live aperture as the reliable fallback. MediaPipe segmentation is an available starting point, not proof of clean distant-person mattes in this footage. [R13]

### 14.2 Layered depth

Estimate depth once for a photo or static surround, split it into floor/wall/foreground layers, and add conservative parallax. Depth Anything V2 Small is an Apache-2.0 candidate; its larger variants have different terms. Layered-depth photo research demonstrates the relevant representation and disocclusion problem. [R14, R15]

Keep the live human as a protected 2D layer initially. Large orbiting moves will expose that flatness; define a small permitted movement range and benchmark whether the effect improves enough to justify the complexity.

### 14.3 Gaussian set reconstruction

Traditional 3D Gaussian Splatting learns a representation from scene images and reconstruction/calibration data. It is useful for a recurring empty-room set captured from multiple views. It does not automatically invent coherent missing room boundaries around arbitrary live video. [R16]

SHARP demonstrates single-image Gaussian prediction for nearby novel views, which makes it relevant research. Its published hardware results are not Pixel results, and the released model license excludes product development/commercial use. Treat it as research reference rather than a bundled app dependency under those terms. [R17, R18]

For a shipping-oriented computer-side experiment, `gsplat` provides an Apache-2.0 CUDA implementation. That does not supply an Android renderer or make all models/assets permissively licensed. Original graphdeco code has separate research/evaluation terms. [R19, R20]

Use two controlled experiments: (1) an empty recurring set reconstructed from multiple views using dependencies permitted for the intended product work; (2) a layered-depth still compared with a separately permitted nearby-view method. Use published SHARP results as a research reference; do not execute its restricted released model as a product-development benchmark without separate permission. Evaluate extra revealed area, perspective artifacts, live-person integration, memory and preparation time. Keep the successful 2D camera effect independent of either experiment.

---

## 15. Mandatory context-window and cost management for the coding agent

These controls implement the user's standing requirement for efficient coding handoffs.

1. **Bound each task.** One gate/subfeature per work packet. Read Section 1, the active gate, its relevant technical sections, and only the source files needed for that change. For Coach reuse load Section 2.1a and 4.0; for the viewfinder load Sections 3 and 9.4–9.5. Keep a compact source-pointer/asset/license/revision map rather than pasting the entire Coach repository into subsequent prompts.
2. **Use a compact baseline.** Maintain a roughly 600–900-token project brief with the verified APK/source relationship, render/save contracts, current decisions and active blockers. Do not paste all earlier build plans into every prompt.
3. **Budget retrieved context.** Starting target: 8,000–12,000 relevant input tokens per implementation packet, excluding a genuinely necessary large source file; summarize or split before growing the conversation indefinitely. These are operational defaults, not model capacity claims.
4. **Separate ownership.** UI/media work, shader work, and optional generation-worker research may run in parallel only with explicit file ownership. Shared recipe/render contracts have one owner. Delegates return changed paths, interface decisions, validation and blockers in concise form.
5. **Checkpoint at useful boundaries.** After a meaningful change or before compaction, write a 300–600-token checkpoint: objective, decisions, files/commit, validation, remaining risk and exact next action.
6. **Retrieve evidence once.** Record official source links, chosen dependency versions and a short finding. Reopen only when resolving a specific incompatibility or changed requirement.
7. **Bound research and model trials.** At most two initial scene candidates per test input and one active generation job. Log failures and change a hypothesis before repeating. Do not accumulate dozens of speculative dependencies.
8. **Track actual cost.** Per packet, record input/output tokens, cache-read/write tokens where exposed, paid generation calls and estimated cost. Treat cache reads as billed work where the provider charges for them. Use configured spend limits; when no paid-service limit exists, use the local/offline path and present the concrete optional cost decision.
9. **Measure context efficiency.** Report accepted changes and resolved risks per task, context size, number of repeated reads and useful checkpoint coverage. A large conversation is not evidence of progress.
10. **Finish with an executable handoff.** Deliver the source commit, update APK location, preset migration notes, short demonstration clips/photos, relevant acceptance results and unresolved limitations. Publishing a release follows the user's existing authorization for that environment; the research plan itself does not publish anything.

### Suggested first implementation instruction

> Continue the source project that produced Little Boyfriend LIVE 0.2.0. First locate the existing Coach MYR5 app frame and its already-written frame-color and light-strip code; start from the prior project pointers in Section 2.1a and verify the current source, component files and revision. Reuse that frame with the central curved-glass camera aperture and five bottom actions: color, light strip, photo, record, gallery. Preserve the existing RootEncoder/Camera2, native Android camera, MiniatureFilter/Cadence, Look schema, real-time recording and voice foundation. Default launch and reacquisition must show frosted glass, never an unprepared sharp feed. Only automatically pull back and reduce glass defocus when the current stable source, surrounding plate, alignment, validation and compositor are all ready. Keep original tilt-shift, stepped subject motion, smooth output-rate optics and final grain separate. Implement Gate A then B/C in reviewable increments; demonstrate the transition first with a real local surround, then wire actual masked outpainting in Gate D. Deliver photo/gallery, independent faster saved video, indoor color, grain and recoverable export as previously planned. Preserve the Gaussian branch, existing presets, offline operation and authorized streaming. Follow Section 15's bounded context/cost rules; do not rewrite Coach or the Android camera stack to accomplish frame reuse.

---

## 16. Primary research sources

These sources were checked for this plan. Repository/model branches can change; pin the chosen revision during implementation. Facts from the APK and the uploaded clips are documented separately in Section 2.

- **R1 — RootEncoder GL interface:** custom filter chaining, encoder surfaces and OpenGL photo capture. <https://pedrosg94.github.io/RootEncoder/library/com.pedro.library.view/-gl-interface/index.html>
- **R2 — RootEncoder custom filters:** extension through `BaseFilterRender`. <https://github.com/pedroSG94/RootEncoder/wiki/Real-time-filters>
- **R3 — Diffusers outpainting:** expanded canvas and mask-based surroundings. <https://huggingface.co/docs/diffusers/en/advanced_inference/outpaint>
- **R4 — Diffusers inpainting:** unmasked regions may change; restore the original with an explicit overlay. <https://huggingface.co/docs/diffusers/en/using-diffusers/inpaint>
- **R5 — Android shared-media storage:** MediaStore, app-owned media, pending writes and picker. <https://developer.android.com/training/data-storage/shared/media>
- **R6 — MediaStore columns:** `RELATIVE_PATH`, `DISPLAY_NAME`, and media organization. <https://developer.android.com/reference/android/provider/MediaStore.MediaColumns>
- **R7 — Media3 edited-item builder:** speed transformation, maximum frame rate, and incompatible duplicate speed effects. <https://developer.android.com/reference/androidx/media3/transformer/EditedMediaItem.Builder>
- **R8 — Media3 SpeedParameters:** pitch-preservation behavior. <https://developer.android.com/reference/androidx/media3/common/SpeedParameters>
- **R9 — Camera2 CaptureRequest:** exposure, AWB, locks, manual-mode interactions and anti-banding. <https://developer.android.com/reference/android/hardware/camera2/CaptureRequest>
- **R10 — Qwen-Image official model card:** exact base model and Apache-2.0 designation. <https://huggingface.co/Qwen/Qwen-Image>
- **R11 — InstantX ControlNet model card:** explicit masked outpainting/inpainting, implementation example, license and limitations. <https://huggingface.co/InstantX/Qwen-Image-ControlNet-Inpainting>
- **R12 — Comfy-Org workflow:** author-linked Qwen/InstantX masked inpainting template to adapt for outer-canvas expansion. <https://raw.githubusercontent.com/Comfy-Org/workflow_templates/refs/heads/main/templates/image_qwen_image_instantx_inpainting_controlnet.json>
- **R13 — MediaPipe Image Segmenter:** candidate person/background segmentation. <https://developers.google.com/edge/mediapipe/solutions/vision/image_segmenter>
- **R14 — Depth Anything V2:** depth model variants and their distinct licenses. <https://github.com/DepthAnything/Depth-Anything-V2>
- **R15 — Layered-depth photo research:** 3D Photography using Context-aware Layered Depth Inpainting. <https://shihmengli.github.io/3D-Photo-Inpainting/>
- **R16 — Original 3DGS implementation:** multi-view scene/reconstruction workflow. <https://github.com/graphdeco-inria/gaussian-splatting>
- **R17 — SHARP research:** single-image prediction and nearby-view rendering. <https://apple-aiml-research.github.io/ml-sharp/>
- **R18 — SHARP released model license:** research scope and product-development exclusion. <https://github.com/apple-aiml-research/ml-sharp/blob/main/LICENSE_MODEL>
- **R19 — gsplat:** Apache-2.0 CUDA Gaussian rasterization library. <https://github.com/nerfstudio-project/gsplat>
- **R20 — Original graphdeco license:** research/evaluation terms. <https://github.com/graphdeco-inria/gaussian-splatting/blob/main/LICENSE.md>


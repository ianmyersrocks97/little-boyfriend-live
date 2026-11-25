# Perspective mesh stage: wiring note

Lane: Phase 2 (depth mesh + virtual render target) and Phase 3 (automatic lift). Branch `w/perspective-mesh`.
Everything below is **UNVERIFIED on a device**; only JVM unit tests (30) and the WebGL harness (`tools/perspective-harness`, swiftshader) have run.

## Files
- `Perspective.kt` (contract, unchanged).
- `PerspectiveStage.kt` : `PerspectiveStage : SceneStage` (GL thread only).
- `PerspectiveMesh.kt` : `Aperture`, `MeshGrid`, `PitchPolicy`, `PivotEstimator`, `VirtualCamera` (pure Kotlin).
- `PerspectiveControl.kt` : `CoverageMeter`, `LiftController`, `QualityLadder` (pure Kotlin).
- `assets/shaders/perspective_{mesh.vert,mesh.frag,quad.vert,fill.frag,probe.frag}`: loaded by Kotlin and by the WebGL harness, same text.

## Attach (MiniatureFilter / MainActivity; owned by the other lane)
```kotlin
// MiniatureFilter (field the other lane adds):  @Volatile var sceneStage: SceneStage? = null
// MainActivity, once, before the first draw (any thread; the stage touches GL only inside init/process/release):
val stage = PerspectiveStage(assets)
filter.sceneStage = stage          // keep `stage` to feed the inputs below
```
`MiniatureFilter.draw()` calls, on the GL thread and only for a fresh pose, before the material stage:
```kotlin
val s = sceneStage
if (s != null) srcTex = s.process(srcTex, width, height, FrameMetaBox.latest)   // returned texture replaces srcTex
```
- Call `s.init(width, height)` from `initGlFilter` (new GL context / size). `process` also re-inits itself when it sees a different size, so a missed call is not fatal.
- Call `s.release()` from `MiniatureFilter.release()` and when swapping the stage out.
- The returned texture is a stage-owned FBO texture (valid until the next `process`); do not delete it. When the stage passes through it returns `srcTex` itself.
- `process` leaves GL state as: framebuffer 0 bound, DEPTH_TEST/BLEND disabled, ARRAY/ELEMENT buffers unbound, texture unit 0 active. It changes clear colour/depth and viewport (every pass in `MiniatureFilter` sets its own viewport).
- Output is the contract texture: RGB + alpha = corrected depth code, 0 where the virtual view has no coverage. Downstream must treat alpha 0 as invalid; the grade/blur stages must not read it as transparency.

## Inputs the stage needs
| Input | How | Notes |
|---|---|---|
| `PerspectiveFlags.depthMesh` | static flag | false = pure pass-through, coverage 1, zero GL work |
| `PerspectiveFlags.virtualLift` | static flag | false = mesh at identity pose (Gate 2 identity check), no pivot/controller work |
| `PerspectiveFlags.debugView` | static flag | `VALIDITY` = validity mask only (green/red), `COVERAGE` = 50% overlay; other values ignored |
| `FrameMeta` | `FrameMetaBox.latest` passed to `process` | null or `depthLive == false` = pass-through (legacy frames carry alpha 255) |
| `stage.thermal` | `@Volatile Boolean`, UI thread | set true when `PowerManager.currentThermalStatus >= THERMAL_STATUS_MODERATE` (or the `OnThermalStatusChangedListener` fires); forces Q1 + lift 0 until a 4 s cooldown after it clears |
| `stage.aperture` | `@Volatile Aperture(x0,y0,x1,y1)` normalised, **bottom-left origin** | the visible interior of the active container; default full frame. Set whenever the frame/aperture changes (a new instance, no per-frame cost) |
| `stage.ladder.budgetMs` | optional, default 8 | stage p95 budget for the quality ladder |
| tracking | `FrameMeta.tracking` | false forces lift 0 |

Session resets: a changed `FrameMeta.sessionEpoch` resets the controller and the pivot.

## Behaviour summary
- Pass-through (coverage 1): flag off, no meta / no live depth, ladder at Q1 (thermal or repeated deadline misses). Coverage 0 + pass-through: no vertex texture units (`GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS == 0`) or any GL/shader failure (stage disables itself, source text in `status`).
- Lift cap: 0.15 x pivot distance translation = 8.6 degrees maximum lift; pitch + lift <= 52 degrees.
- Per fresh pose: 1 pivot readback, up to 3 candidate low-res renders (stop at first pass), 1 full render + fill, 1 coverage readback; if a lifted frame fails (`< 95%` or a central hole) the stage re-renders at identity in the same call and the controller drops to 0.
- Quality ladder (this lane): Q2 grid 128 -> 96 -> 64 -> Q1 (stage off). Step down on thermal (straight to Q1) or p95 over budget; step up one level per 4 s of calm with p95 <= 0.6 x budget.
- GPU memory about 21 MB at 1080x1920 (two RGBA targets + 16-bit depth), small probe targets.

## Status string (Diag panel)
`stage.status`, built on read, e.g.
`lift pitch 31 lift 6.2/8.1 (cap 8.6) cov 99% grid 128 Q2 p95 3.1ms probes 1`
= note (`off|no VTF|disabled|Q1|thermal|no depth|mesh|id|lift`), physical pitch (deg), applied/desired lift (deg), geometric cap, coverage of the shown frame inside the aperture, grid longest side, quality tier, stage p95 ms, candidate probes in the last update.
Other readable values: `stage.coverage`, `stage.controller.applied/desired/target`, `stage.ladder.level/p95`.

## Known edges to check first on device
1. Alpha-0 strips along every depth edge (one-to-two grid cells, 5 px at 128 over 720 px) are by design.
2. Depth quantisation: the 8% edge rule fires on single 8-bit code steps beyond about 5 m, so far scenes become holes.
3. `ladder.p95` is CPU-side time including one sync readback, not GPU timer queries.

## Phase 5 addendum (flag `PerspectiveFlags.surfaceCache`, default false)
`stage.status` gains ` cache k/8 conf C% fill F% mem M MB` (+ ` motion` / ` off-tier` / ` broken: why`) while the flag is on. `QualityLadder` gets a Q3 tier above Q2 (`ladder.setCache`, driven by the flag inside `process`).
Extra shaders: perspective_{kf,agree,stats,cache,cachecomp,union}. Design, constants and ceilings: docs/PERSPECTIVE_DECISIONS.md "Phase 5". Nothing outside the stage needs wiring except the FrameMeta field (ArCoreSource fills it).

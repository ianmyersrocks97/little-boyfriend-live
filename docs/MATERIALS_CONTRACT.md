# Material Worlds — shader library contract

Date 2026-11-24. Branch `w/materials` off `w/miniature-depth` @ 3b186be (live APK 0.9.0).
Full research handoff (Ian): `docs/material_worlds/HANDOFF.md`. Ian's extra rules on top of it:
reuse open-source GLSL first (do not write every algorithm from scratch), one Material selector and no per-material sliders,
materials only inside the camera scene (container/frame stays photographic), shader logic portable to the WebGL PWA.

**First milestone (Ian):** Anime, Pencil (= `graphite`) and Soft Pixel running on live camera footage inside the existing miniature frame
and the 8 fps stop-motion path. Then: as many materials as fit in the web app.

## 1. One library, two runtimes

```
app/src/main/assets/shaders/material/
  materials.json          registry (schema below) — read by Kotlin AND by the web app
  common.glsl             shared functions (luma, bilateral, sobel, dog/xdog, quantize, noise) — prepended to every pass
  <id>[_<pass>].glsl      one fragment shader per pass
  textures/*.png          POT (256/512), REPEAT, grayscale where possible
  NOTICE.md               per-file source repo + pinned commit + licence + copyright line
```
The web app copies this folder byte-identical. No Kotlin-only or web-only shader variants.

## 2. GLSL rules (GLES 2.0 / WebGL1 / WebGL2 all compile)

- GLSL ES 1.00: `precision mediump float;` (highp only where needed, guarded by `GL_FRAGMENT_PRECISION_HIGH`), `varying vec2 vUv;`, `gl_FragColor`.
- Constant-bounded loops only. No derivatives (`dFdx`), no `texture2DLod`, no extensions, no float textures. RGBA8 targets.
- `common.glsl` is plain text concatenated in front of each pass (no `#include`). The runtime assembles: `precision line + common.glsl + pass.glsl`.
- Vertex shader is the shared full-screen quad: `attribute vec2 aPos; varying vec2 vUv; void main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.,1.); }`

Uniforms every pass gets (declare only what you use):
| Uniform | Meaning |
|---|---|
| `sampler2D uSrc` | held camera pose, already oriented/cropped, sRGB RGBA8 |
| `sampler2D uPass0..uPass3` | outputs of earlier passes in this material |
| `sampler2D uTex0..uTex3` | material textures from `materials.json` (REPEAT) |
| `vec2 uTexel` | 1/size of `uSrc` |
| `vec2 uSize` | this pass's output size in px |
| `float uRef` | output short edge / 1080 (scale widths with it) |
| `float uSeed` | stable per pose (0..1); never animate per display frame |

## 3. Registry (`materials.json`, schema 1)

```json
{ "schema": 1, "version": "m1",
  "materials": [
    { "id": "original", "name": "Original", "status": "ship", "passes": [] },
    { "id": "anime_cel", "name": "Anime", "status": "ship",
      "passes": [ {"frag": "anime_cel_base.glsl", "scale": 0.5},
                  {"frag": "anime_cel.glsl",      "scale": 1.0} ],
      "textures": [] } ] }
```
`status`: `ship` (selectable in release), `candidate` (debug builds only), `rejected` (kept with reason in NOTICE/research).
Pass N sees `uSrc` and `uPass0..uPass(N-1)`. Last pass output = held material texture. `original` = exact bypass (no pass runs, no copy).

## 4. Runtime rules (both platforms)

- Material passes run ONLY when a new pose is accepted (native: MiniatureFilter's accept point, the output FBO already holds the pose). Display/encoder frames reuse the held material texture. Count `material_executions` vs `presented_output`.
- Order: held camera pose -> material -> existing miniature tilt-shift -> glass/frame/container/optics -> finish (grain etc.). Frame art, rim, walls, shadows, Coach housing are never material-filtered.
- Switching material re-renders the current held pose immediately without advancing motion. Unknown/missing id -> `original`. A shader that fails to compile -> that material is disabled, camera stays on `original`, small status text. Never a black frame.
- One `Material` item in the existing gear/settings menu opening a list (Original + shipped materials). Persist only the chosen id. Default stays `original`. No sliders.

## 5. Surface inputs (Phase 4, Miniature Perspective; opt-in)
A material may declare `"surface": "<frag>"` in materials.json. That fragment replaces its LAST pass only when `PerspectiveFlags.enabled && surfaceMaterials` and depth is live for the frame; otherwise the
legacy passes run untouched. A pass with `"surf": true` is a dual shader (always assembled with the surface libs; `LBF_SURFACE 0` in screen space). Assembly:
`precision + #define LBF_SURFACE n + common.glsl + surface.glsl + pass + surface_main.glsl` (legacy passes keep `precision + common + pass`). The pass supplies
`const vec2 SCELL; const float SREL; vec3 look(vec2 p, vec2 cuv, vec2 q, float aa, out vec2 dh)`; surface_main.glsl is the driver (triplanar, confidence fade, relief).
Extra uniforms on surface variants only:
| Uniform | Meaning |
|---|---|
| `sampler2D uDepth` | held pose texture, ALPHA = DepthCodec code, texture unit 9 (`MaterialRenderer.DEPTH_UNIT`; passes use 1..4, textures 5..8) |
| `vec4 uK` | fx, fy, cx, cy in px of the held pose, GL bottom-left origin (FrameMeta, rescaled to the texture) |
| `vec2 uDepthSize` | held pose size in px |
| `vec3 uUp` | world up in the camera frame (gravity-aligned pattern axes) |
| `float uZf` | focus depth in m: pattern scale equals the legacy on-screen scale at this depth |
Rules: depth decode is `DepthCodec.GLSL` verbatim; every surface variant must fall back to its screen-space look where `gConf` is low; texture fetches stay bounded; 10 texture units needed (else legacy).
Looks added: Woven Burlap, Corduroy, Embroidery, Crochet, Corrugated Cardboard (dual); surface variants for Toy Bricks, Cross-Stitch, Crosshatch Ink, Knitted, Wool Felt (needle felt), Mosaic.

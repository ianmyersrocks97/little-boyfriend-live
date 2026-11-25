# Digital Mosaic (ASCII) filter, 0.13.0

Spec: `docs/ASCII_MOSAIC_PLAN.md` (immutable). Branch `w/ascii-mosaic` off `w/materials-native` @ 30e0ecb (live 0.12.0).
One fixed, selectable material `ascii_mosaic` ("Digital Mosaic", status ship). No sliders, no camera-pipeline change, `MiniatureFilter` untouched.

## Where it lives
- Registry `assets/shaders/material/materials.json`: new optional material `"cell":[8,12]` (px at 1080 short edge) and pass `"grid":true`. `MaterialRegistry.kt` (`Material.cell`, `MaterialPass.grid`, `MaterialGrid` maths: cell px = max(4, round(cell*short/1080)), grid = ceil(size/cell)).
- `MaterialRenderer.kt`: grid passes render at the cell grid; every pass of a cell material gets `uCell`, `uGrid`. Textures named `atlas_*` load without mips, LINEAR, CLAMP.
- Passes: `ascii_cell.glsl` (4x4 bilinear cell average, sat x1.1) -> `ascii_glyph.glsl` (id in alpha, fg in rgb) -> `ascii_mosaic.glsl` (atlas mask, 2x2 taps, mix(bg, fg, mask), bg = avg*0.05).
- Atlas `textures/atlas_ascii.png` (256x256, 24x36 cells, 1 px gutter) from `tools/materials/make_ascii_atlas.py` (JetBrains Mono Bold, OFL); sidecar `tools/materials/ascii_atlas.json`.
- Pose gating, held texture, photo/video/preview path: all existing material machinery (passes run only on an accepted pose).
- Proof: `tools/materials/ascii_ref.py` (NumPy reference + checks) and `ascii_proof.mjs` (runs the real shaders in Chromium WebGL1/SwiftShader). Log: `docs/material_worlds/contact/ascii_proof.txt`. Look dev: `docs/material_worlds/contact/lookdev_ascii_mosaic.jpg` (1080x1920 renders).

## Decisions
8x12 cell kept (6x10 / 10x16 not tried: faces and flowers read at 8x12). Bold font, because Regular gave a washed grey picture (top ramp coverage 0.29 vs 0.42). bg tint 0.05. Mosaic mask uses 2x2 taps because the atlas glyph is ~4x larger than a cell (single tap measured 0.126 ink error, 4 taps 0.026). Edge glyphs are stretched to the cell so strokes join. Generic src/material strength mix used, no uAmt.

## Measured
Unit tests 142 -> 147, 0 failures. CPU-vs-GPU glyph ids 100% on 7 cell-aligned fixtures (black, gray ramp, h/v/both diagonals, coloured patch); ramp monotonic; black all blank; diagonals not mirrored; orange hue within 0.1 deg; ink vs atlas coverage within 0.026. All 27 material shaders compile in WebGL1 and WebGL2 (54 combos).
## Not measured
Real phone / emulator rendering, GPU time (plan target p95 <= 8 ms), thermal, 10-minute runs, MP4 export and A/V sync, front camera, flicker/hysteresis in live motion, mediump-only GPUs (index maths is small integers; coordinate maths asks for highp and falls back to mediump).
## Known limits
Thin red/blue strokes may smear in 4:2:0 encoding (unverified). Brightness is lower than Original (glyph ink 0..42%). Grid anchored bottom-left; a partial cell is cropped at the top/right. Held pose size on device decides cell px (5x8 at 720x1280).

## APK
`dist/LittleBoyfriendLIVE-0.13.0-debug.apk` (gitignored), versionName 0.13.0 / versionCode 14, 95,687,958 bytes, sha256 `19fd643bc934b9d4cb600fc586f86c8b0dee9bdf7c87812eac85f7f052197bd7`. Not installed on a phone or emulator (emulator attempt skipped).

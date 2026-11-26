# Lane A (look) - LB 0.16.0

## What changed
- **Natural defaults (plan 2)**: `LookDefaults` in Look.kt is the one versioned source (VERSION 1). `Look.BUILT_IN["Natural"]` = approved tilt-shift + colour/film tables; `Look.DEFAULT` = Natural. Preview, export, fresh install and the new Look-tab button **Reset to Natural** all read it. Motion (10 fps / 1.5x saved) and per-look strength are unchanged; B&W stays off and keeps saved colours.
- **Migration** (`LookDefaults.migrate`, pref `lookDefaultsV`): fresh install -> Natural + voice +5.00 st; existing install -> only a saved preset == old factory "Strong Miniature" with no saved `intensity` and no custom preset of that name moves to Natural; every other pref (custom presets, voice, B&W, other looks) is kept. Caveat: a user who explicitly picked "Strong Miniature" and never touched intensity is indistinguishable from the untouched default and is moved (the old look is still in the preset list). Slider edits were never persisted by the app, only preset name/intensity.
- **Material Size (plan 3)**: pref `matSize` (global, 0.25..4, log map 2^(4t-2)), slider + Tiny/Default/Huge + own reset directly under Strength in the Look picker (hidden for Original), snaps to 1.00x within 2%. `MaterialRenderer.render(..., size)` sets `uMatSize` on every pass (uniform only; MiniatureFilter re-renders the held pose like a strength change, no recompile). Photo/recording use the same MiniatureFilter material stage.
- **Per-look units (4.3)**: soft_pixel block, toy_bricks brick/stud, cross_stitch X cell, mosaic_tiles tessera, printed_comic dot pitch, stained_glass pane (+proportional lead), crosshatch + graphite hatch tile (spacing + line width; pencil mark footprint via graphite_blur2), anime region/ink scale, clay patch + sculpt, felt tuft, paper_cutout region + layer edge, gouache brush, wax_crayon strokes, linocut gouge pitch, kuwahara_oil brush, burlap/crochet/embroidery/cross_stitch_s/toy_bricks_s/mosaic_tiles_s/felt_s/crosshatch_ink_s cells via the surface driver, Digital Mosaic via `MaterialGrid.cellPx(cell, short, size)` (both axes, 4 px floor, 96 px cap at 720). Helper `msz()` in common.glsl clamps units (about 2 px .. 93 px at 720).
- New prefilter files `ms_base_h/v`, `ms_strong_h/v` (tap step follows uMatSize; 1.0x identical). Only my 8 regional looks use them in materials.json, so lane B's entries (watercolor etc.) still use base_/strong_ unchanged.
- **Surface driver contract for lane B** (surface_main.glsl): a pass that declares `uniform float uMatSize;` + `#define LBF_MATSIZE` (optional `LBF_MS_LO/HI` = cell range in ref px) gets SCELL scaled in screen and surface mode. knit_s/corduroy/cardboard can opt in with those two lines. Do not declare uMatSize in surface.glsl.

## Files
Look.kt, MaterialRegistry.kt (MaterialSize, cellPx overload), MaterialRenderer.kt, MiniatureFilter.kt, MainActivity.kt (Look picker + Look tab button + startup migration), common.glsl, surface_main.glsl, materials.json (20 lines, prefilter names), 20+ shaders, tools/materials/harness.js (H.size), tools/materials/size_proof.mjs, tests LookDefaultsTest, MaterialSizeTest, LookTest pin.

## Evidence
- Unit tests: 244 total, 0 failures (`gradlew testDebugUnitTest assembleDebug` green).
- **1.00x regression** (24 looks x 2 photos, 720x1280, before vs after): worst max channel diff **1/255** (only p3_woman_phone printed_comic, mean 0.0000); every other render bit-identical. Raw dumps (not committed, 177 MB): C:/lbf-work/lb016-look-evidence/before_1x and after_1x; command `node tools/materials/size_proof.mjs diff <before> <after>`.
- Contact sheets 0.25/0.5/1/2/4x for all 24 looks (incl. lane B's, which only get the renderer uniform): docs/lb016/evidence/size_sheets/size_<id>.jpg.

## BLOCKED (phone) / deferred
- Real-phone checks: Pixel GPU cost, fp16 mediump on `msz`/clamps, slider feel/snap, photo vs recording size match on device, rotation/landscape, quality-profile change, pref restore after update. No phone or emulator used.
- Lane B's four shaders do not scale until they read uMatSize (renderer already sets it).
- Large-size prefilter uses 7 sparse taps (step up to 5.2 half-res px): fine in sheets, watch for halos on phone.
- Stray empty dir C:/lbf-work/lb016-evidence (mine, harmless).

# Lane B (weave): Watercolor, Knitted, Corduroy, Corrugated Cardboard

Each look now synthesises the picture from the medium (sample at the unit, one colour per unit, shape + shading, composite); no full-res photo survives at strength 1.0.
Strength is unchanged: none of these shaders reads uAmt, so MaterialRenderer's generic mix pass handles it. `uMatSize` (0 treated as 1) scales each unit, clamped.

| Look | Files | Unit (uMatSize 1) | Construction |
|---|---|---|---|
| watercolor | watercolor.glsl, weave_h1/h2/v1/v2 (reused prefilter passes) | wash footprint | region quantisation, edge wash, bleed, paper granulation (commit 9a1b763) |
| knit | knit.glsl, knit_s.glsl, knit_pre_h/v.glsl | 28x32 ref px stitch, 3.5..100 | offset rows of interlocking V yarn legs, one footprint colour per stitch, contact shadows (700cba3) |
| corduroy | corduroy.glsl, cord_pre_h/v.glsl | 22 ref px wale, segment = 3 wales, 3.5..90 | raised round wales, recessed grooves, colour averaged per rib segment and glided along the wale, nap + sheen |
| cardboard | cardboard.glsl, card_pre_h/v.glsl | 20 ref px flute, patch = 7 flutes tall, 3.5..90 | exposed sine flutes (lit/shadow slope), kraft tinted per paper patch with stepped tones, layered paper edges, fibres |

materials.json: only these four entries changed (corduroy/cardboard gained two 0.25-scale prefilter passes before the surf pass). corduroy/cardboard stay DUAL: the final pass is the surface variant (surface.glsl + surface_main.glsl); SCELL is a uMatSize-scaled define, `SCELL_BASE` const satisfies the existing well-formed test.
SurfaceMaterialTest: the "dual looks only pass" assertion now checks the LAST pass and allows cord_pre/card_pre prefilters before it.

## Evidence (D:/Research/lbf-materials/lb016/b)
- after_sheet.jpg (before/after, 2 photos), cur.jpg, cur_crop.jpg (watercolor/knit macro), cord2.jpg, card2c.jpg (macro crops), sizes.jpg (0.25/1/4, all four), card2.jpg
- flick.mjs (noise robustness, repeat): all four flicker ratio vs source < 1 (0.46-0.67), repeat diff 0 B.
- surface_proof.mjs --only=corduroy,cardboard,knit: surface compiles and renders (period ratio 0.93-1.0, corr >= 0.995).
- Tests: testDebugUnitTest 231/231, assembleDebug OK.

## Perf (SwiftShader CPU, not phone GPU)
Constant per-pixel cost: prefilters are 6 taps/axis at 0.25 scale; corduroy/cardboard final pass ~3 texture reads. corduroy ~35 ms, cardboard ~32 ms legacy; knit ~240 ms and watercolor ~190 ms (heavier: 3x2 stitch loop; watch on phone).

## BLOCKED (phone)
Real-device look at Balanced 720x1280, tilt-shift/film interplay, surface path with live ARCore depth, frame time on the Pixel.

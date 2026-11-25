# Material Worlds: shader library research (MATERIAL LAB worker)

Date 2026-11-24. Branch `w/materials-lab` off `w/materials` (3b186be live 0.9.0). Owner files: `app/src/main/assets/shaders/material/**`,
`tools/materials/**`, this file, `docs/material_worlds/contact/`. No Kotlin/res/gradle touched.

Ian's rule applied: acquire, audit, adapt, benchmark existing open-source GLSL first. What was reused vs written is in section 4 and in
`shaders/material/NOTICE.md` (per file: repo, pinned commit, licence, copyright line).

## 1. Result in one table

All numbers: SwiftShader (CPU software GL under Chromium/ANGLE) on the dev PC, 1080x1920 output, 30 runs, `gl.finish()+readPixels` wall time.
**These are NOT phone numbers.** They only rank relative cost (3 runs of the full harness gave +-25% on the absolute values). Real GPU time must come
from the device (R-G).

Flicker = mean absolute luma change (0..255) between consecutive frames of 16 frames sampled at 8 fps, inside regions where the SOURCE is static
(8x8 block mean moves < 2.5 levels). `x` = material flicker / source flicker (below 1.0 = the material hides sensor noise, above 1.0 = it amplifies it).
Sequences: `rtmp` = 16 frames of docs/evidence/rtmp-received.mp4 (85% static, H.264 noise); `noise3`/`noise8` = ONE static pose (CC0 photo p3) + independent
gaussian sensor noise per frame, sigma 3 and 8 levels (a daylight and a dim-room sensor).

| id | name | status | passes (scale) | ms @1080x1920 (SwiftShader) | held-pose repeat diff | flicker rtmp | flicker noise3 | flicker noise8 |
|---|---|---|---|---|---|---|---|---|
| original | Original | ship | 0 (exact bypass) | n/a | 0 | n/a | n/a | n/a |
| anime_cel | Anime | **ship** | 3 (.5 .5 1) | 69-84 | 0 B | 0.24 (0.79x) | 0.69 (0.25x) | 1.27 (0.19x) |
| graphite | Pencil | **ship** (tuned r2, see 1b) | 4 (.5 .5 .5 1) | 143 | 0 B | 0.32 (1.07x) | 0.29x | 0.24x |
| soft_pixel | Soft Pixel | **ship** (tuned, 96 cols) | 1 (1) | 41 | 0 B | 0.23 (0.76x) | 0.63 (0.23x) | 1.58 (0.24x) |
| paper_cutout | Paper Cutout | **ship** (tuned) | 3 (.5 .5 1) | 66 | 0 B | 0.23 (0.76x) | 0.67 (0.24x) | 1.26 (0.19x) |
| clay | Claymation | candidate | 5 (.5 .5 .5 .5 1) | 148-183 | 0 B | 0.19 (0.62x) | 0.37 (0.13x) | 0.74 (0.11x) |
| felt | Wool Felt | candidate | 3 (.5 .5 1) | 150-186 | 0 B | 0.19 (0.64x) | 0.51 (0.18x) | 1.00 (0.15x) |
| printed_comic | Printed Comic | candidate | 3 (.5 .5 1) | 102-127 | 0 B | 0.16 (0.53x) | 0.68 (0.25x) | 1.34 (0.20x) |
| gouache | Painted World | candidate | 3 (.5 .5 1) | 94-118 | 0 B | 0.21 (0.69x) | 0.46 (0.17x) | 0.97 (0.14x) |
| crosshatch_ink | Crosshatch Ink (extra) | candidate | 2 (.5 1) | 84-106 | 0 B | 0.47 (1.56x) | 2.19 (0.78x) | 5.45 (0.82x) |
| watercolor | Watercolor (extra) | candidate | 5 (.5 .5 .5 .5 1) | 115-144 | 0 B | 0.21 (0.69x) | 0.50 (0.18x) | 0.98 (0.15x) |
| kuwahara_oil | Kuwahara Oil (extra) | candidate | 2 (.5 1) | 195-247 | 0 B | 0.27 (0.91x) | 0.77 (0.27x) | 1.45 (0.22x) |

Source flicker for reference: rtmp 0.30, noise3 2.79, noise8 6.68. The emulator clip (`emulator-rec.mp4`) is a perfectly static synthetic room: 8 fps samples are
byte-identical frames (flicker 0.0 for every material), so it proves nothing about temporal behaviour; it is only used as a still room source.
All 12 materials: 0 differing bytes when the same pose is rendered twice (fixed `uSeed`, no per-display-frame animation).
Compile: every pass compiles and links in a WebGL1 context and a WebGL2 context (both ANGLE/SwiftShader), mediump default + common.glsl prepended, 0 failures.

Raw data: `docs/material_worlds/contact/results.json`. Reproduce: `node tools/materials/contact.mjs` (needs `D:/Repos/myr5-e2e` playwright, ffmpeg on PATH or `FFMPEG=`).

### Contact sheets
`docs/material_worlds/contact/sheet_<source>_720x1280.jpg` and `_1080x1920.jpg` (12 tiles each, labelled, IDENTICAL source frame per sheet; 6 columns x 2 rows; JPEG q78).
Sources: `emulator`, `rtmp` (frames from docs/evidence videos, an empty emulated living room with a TV, no person) and five CC0 photos `p1..p5` (face, hands, room):

| key | work | licence | URL |
|---|---|---|---|
| p1_smiling_pink_shirt | Smiling woman pink shirt.jpg, Joshua McKnight | CC0 (Wikimedia Commons) | https://commons.wikimedia.org/wiki/File:Smiling_woman_pink_shirt.jpg |
| p2_man_mirror | Man taking whole body selfie in mirror..., Pittigrilli | CC0 | https://commons.wikimedia.org/wiki/File:Man_taking_whole_body_selfie_in_mirror_and_looking_strangely_due_to_status_of_high_concentration.jpg |
| p3_woman_phone | Smiling woman with a phone (Unsplash).jpg, rawpixel.com | CC0 (as marked on Commons) | https://commons.wikimedia.org/wiki/File:Smiling_woman_with_a_phone_(Unsplash).jpg |
| p4_woman_window | Smiling woman by a window (Unsplash NoRsyXmHGpI).jpg, Brooke Cagle | CC0 (as marked on Commons) | https://commons.wikimedia.org/wiki/File:Smiling_woman_by_a_window_(Unsplash_NoRsyXmHGpI).jpg |
| p5_sitting_smiling | Sitting And Smiling (Unsplash).jpg, Brooke Cagle | CC0 (as marked on Commons) | https://commons.wikimedia.org/wiki/File:Sitting_And_Smiling_(Unsplash).jpg |

Downloaded at 1800 px wide to `D:/Research/lbf-materials/photos/` (not committed). The two Unsplash-origin files are labelled CC0 on Commons; the original Unsplash page licence was not
re-checked, so treat them as "CC0 per Commons" and do not redistribute outside this repo without that check.
Sheets contain real people's faces from these CC0 photos only; no private camera footage was used or uploaded.

### 1b. Tune pass (after the emulator run in the pink dollhouse frame)
Evidence: `D:/lbf-work/materials-native/docs/material_worlds/evidence/0[1-4,7]*.png`. The aperture shows the 720x1280 held pose at roughly 0.43 scale, in a dark room,
so everything was judged on **phone-size tiles**: each material rendered at 720x1280 then downscaled to 300 px wide (~ the aperture on a 412-wide screen), on a crop of 07_original.png
(`aperture07`), the emulator still and CC0 photos p1/p3/p4. Sheets (rows original / before m1 / after): `docs/material_worlds/contact/tune_graphite.jpg`, `tune_soft_pixel.jpg`,
`tune_paper_cutout.jpg`. Reproduce: `node tools/materials/tune.mjs graphite,soft_pixel,paper_cutout` (before = shaders at commit d091139, staged in `D:/Research/lbf-materials/before`).

| id | what failed at phone size | change | flicker rtmp before -> after | ms SwiftShader before -> after |
|---|---|---|---|---|
| graphite | one dominant horizontal hatch direction over everything: the dark room put every wall at mid/dark tone, tiles at 1.8 ref-px lines | pass chain now base_h, base_v (bilateral flatten) -> `graphite_blur2` (wider sigma 1.7/3.6) -> `graphite`; tone gamma-lifted (pow .5) so walls are clean paper; hatch only below tone ~.6: layer A +35 deg (hatch_a), layer B -35 deg joins in darker tones, dense cross tile (hatch_b) only in the darkest; tile scale 3 ref px; softer, gated XDoG contour (a noise-level ridge fades out) | 1.61x -> 1.01x (noise3 0.80x -> 0.11x, noise8 0.77x -> 0.07x) | 84-108 -> 132 |
| soft_pixel | 180 columns became ~2 px cells | 96 columns (171 rows for 9:16, ~3.3 css px on a phone; 120 untested because 96 already reads and 120 would be ~2.6), 1 ref-px soft edge, faint cell seam + 5% in-cell bevel, contrast/saturation nudge, 9 levels per channel palette | 0.76x -> 0.85x (noise3 0.23x -> 0.27x) | 53-70 -> 41 |
| paper_cutout | patches and shadows too subtle | 4 broad bands (was 5), offset shade 3/6 ref px at 0.42 strength (was 1.5/3 at .30), light rim on the lit edge, paper tooth at half tile size and 0.55 amplitude (was .20); kept the 2-pass base (4-pass flatten lost mouth/eyes) | 0.76x -> 0.83x (noise3 0.24x -> 0.29x) | 58-72 -> 66 |

**Pencil round 2** (faces had lost eyes/mouth): added a fine feature layer. `graphite_blur2` now also writes the small dark-ridge strength (ring mean at 3.6 ref px minus centre luma on the bilateral base, x8) into the ALPHA channel of its RGBA8 output (the runtime must not premultiply or blend pass outputs); `graphite` gates it on absolute contrast 0.022..0.056, so eyes/brows/nostrils/lips always draw while wall/compression noise (< ~0.02) does not, and darkens the darkest small features (pupils, nostrils, mouth interior) to solid graphite. Large dark areas have a dark ring, so hair/shadow are unaffected. The ridge is computed at half scale to keep cost flat. Result: 1.07x flicker on the compressed clip (target 1.05; pass 1 was 1.01x without the face layer), 143 ms vs 132 SwiftShader. Verdicts on the 5 tiles: p1 eyes, brows, nose, mouth, jaw and hair outline all drawn; p3 mouth, hair line and jaw drawn, eyes light but present; p4 face outline, mouth and fringe drawn, eyes faint; walls unchanged. Sheet now has a 4th row 'round 2'.

Notes (round 1): Pencil faces keep contours but eyes get light; contour strength vs the 1.0x flicker budget is a direct trade-off (a stronger gate gave clean 0.93x but lost facial lines). Soft Pixel
flicker rose a little because cell colours now sit near quantisation steps; still below the source. Pencil's extra bilateral passes raise cost about 30% on SwiftShader: set pass scales to 0.33 if a phone misses budget.
Not rechecked on a device: the aperture's own lens blur/vignette (not in the harness) will soften hatch and cell edges further.

## 2. Recommendation per material

Rules used for `ship`: must pass the handoff section 3 "Reject if" column on the contact sheets AND have no unresolved technical risk I can see from a desktop. `ship` only means
"selectable in release builds"; nothing here is a performance claim for a phone, and no blind identification test (handoff section 5) has been run: owner approval on the sheets is still
the gate.

| id | verdict | why |
|---|---|---|
| anime_cel | ship | Flat colour islands, 6 soft luma bands on the bilateral base, chroma kept (relight, never RGB-quantised), thin grey ink (0.20,0.19,0.23) only from the flattened base so skin/hair texture never reaches the line. Eyes stay readable on p1/p4/p5. Hair edges get a slightly thick ink ring on very dark hair (p1): the one thing to look at on device. Lowest flicker of the line-art looks (0.19x at sigma 8). |
| graphite (Pencil) | ship | Reads as pencil on every source: XDoG-lite lines (`xdogRel`, only local dark ridges become lines, flat dark areas do not turn into solid black), 6 nested hatch tones from spite/cross-hatching, off-white paper tooth, grey graphite (0.20) not black. Highlights show paper. Watch: the line mask is a threshold, so it is the noisiest material: 1.6x source flicker on the compressed rtmp clip (but still 0.8x at sensor noise 3 and 8). Dark skin renders light because tone uses pow(luma, .72); that is a style choice to tune on device. |
| soft_pixel | ship | 180x320 cells for 9:16 (row count follows the output aspect so cells stay square), grid anchored to the frame so it cannot move between poses, area-average 2x2 taps per cell, 0.7 ref-px soft cell edges, 24 level quantise, 2% in-cell shading. Cheapest ship look. Reads as pixel art, not a privacy mosaic, faces stay recognisable at 180 columns. 120/240 variants not built: change `CELLS_X`. |
| paper_cutout | ship | 5 flat bands with a 1.5/3 ref-px offset shadow cast by lighter bands, paper tooth, no outline, no frame-wide drop shadow. A bit blotchy on faces (orange cheek patches on p1/p5) which is what cut paper does; promote only if the owner likes it on skin. |
| felt | candidate | Fuzzy edge-selective boundary + soft fibre modulation reads as wool on shirts/backgrounds and keeps eyes. Risks left: bright flat backgrounds (white wall, sky) become grey speckle, the "random speckle" reject item, and there is no real felt reference/blind test. Fibre atlas is one CC0 felt (Fabric034), two scales. Needs a real wool swatch comparison (R-D). |
| clay | candidate | Matte, soft-knee highlight compression, no ink, cavity+light shading cue limited to +-6%. Fingerprint whorls (sparse, 2800 ref-px period, only on flat mid-tone areas) are visible as concentric rings on large flat shirt areas on p5, which is exactly the "obvious fingerprint" risk. Smoothing is strongest here, so skin can look airbrushed (reject item). Needs the blind material test; consider dropping the fingerprint layer. |
| printed_comic | candidate | Ink 2.5 ref-px + 45 degree halftone at 7 ref-px pitch, analytic AA. Strong and clearly "print". Not shippable yet: moire/compression behaviour of the dot grid is untested on the encoder (R-F), the whole image darkens on bright scenes (lifted once, still dim on p5), and 4.7 px dots at 720p are borderline. |
| gouache | candidate | Opaque, no black, brush texture follows edge flow snapped to 45 degrees. On flat bright areas (shirt, wall) the streaks look like noise, and the angle blend leaves a visible seam near sharp luma gradients (face cheek on p3). Static so it cannot crawl, but fails "unstable blocks". |
| crosshatch_ink (extra) | candidate | Pencil recipe in blue-black ink on cream paper, bolder line. Distinct and cheap (shares both Pencil passes' cost). Same flicker profile as Pencil. Good second "ink" option once Pencil ships. |
| watercolor (extra) | candidate | Pastel wash + simplex-warped wet edges + pooled pigment at contours. Warp is still too visible on window frames/hands (double edge), and faces get slight nose/lip glitches. Needs smaller warp or edge-weighted warp. |
| kuwahara_oil (extra) | candidate | Classic 4-sector Kuwahara (radius 3, 49 taps at half scale). Looks like paint and is the most expensive material by 2x (195-247 ms SwiftShader vs 53-186 for the rest). Smears facial detail, so matches the handoff's "heavy oil smears" reject; kept as the R-C comparison point only. |

## 3. Library facts the native/web runtime must honour

- Files: `materials.json` (generated from `tools/materials/add_materials.py`), `common.glsl`, 17 pass files, `textures/*.png` (7), `NOTICE.md`.
- Assembly exactly as the contract: `precision mediump float;` + `common.glsl` + pass. Pass files declare their own `varying vec2 vUv;` and only the uniforms they use. Final passes that
  compute screen-space tile/grid coordinates start with `#ifdef GL_FRAGMENT_PRECISION_HIGH / precision highp float; / #endif` (mediump is fp16 on most phones and a 1000+ px coordinate would
  jitter by about a pixel). The desktop harness cannot see fp16 errors (SwiftShader is fp32), so on-device pixel-compare of soft_pixel, printed_comic and graphite versus the PC sheets is required.
- `scale` in `materials.json` = fraction of the held output width/height (0.5 = half-size pass). Only exact output resolution matters to soft_pixel, which derives its 180 columns from `uSize.x`
  (any output aspect works, cell count along the short side follows).
- All `textures/*.png`: POT RGBA8, `REPEAT`, `LINEAR` mag + `LINEAR_MIPMAP_LINEAR` min with generated mipmaps (hatch/paper/felt alias badly without them). `felt.glsl` uses
  `texture2D(sampler, uv, bias)` (legal in ES 1.00 fragment shaders). Texture index = array order = `uTex0..3`; hatch_a/hatch_b each pack 3 tone tiles in R,G,B.
- No derivatives, no `texture2DLod`, no extensions, no float targets, constant loop bounds, no dynamic array indexes: the same files compile in WebGL1 and WebGL2.
- Pass chain is read-only on `uSrc` (the held pose); `uPassN` only from earlier passes of the same material. 'original' has zero passes.
- Cost (taps per output pixel, order of magnitude): anime 7+7 taps (x2 guide) at 1/4 area + 15; graphite 50 at 1/4 area + about 12; soft_pixel 4 taps (+12 only in the 40% soft-edge band);
  clay 4 bilateral passes at 1/4 area + about 25; kuwahara 49 at 1/4 area. Half-scale passes are where the budget goes: set them to 0.33 first if a phone misses its gate.

## 4. Inventory of open-source GLSL reviewed

### 4.1 R-Dilipkumar/photo-art-filters-android @ c491aee (MIT, (c) 2026 Dilipkumar R)
134 fragment shaders in `app/src/main/assets/shaders/*.frag`, each a `vec3 effect(vec2 uv)` body that a shared prelude (`assets/glsl/prelude.glsl`) wraps. The prelude is `#version 300 es`
and every blur/neighbourhood read is `textureLod(uTexture, uv, log2(spacing))` on a mipmapped source ("pre-blurred pyramid"), plus builtin `tanh`.
**Portable to GLES2/WebGL1 as written: no for all 134** (ES 3.0, textureLod). Algorithms are portable after a rewrite to explicit taps/extra passes; that is what was done for the ones used.

| category (count) | shaders | use here |
|---|---|---|
| Paint (14) | acrylic_snn, anisotropic_kuwahara, expressionist, fauvism, generalized_kuwahara, **gouache**, impasto, impressionist, **kuwahara_oil**, palette_knife, pointillism, seurat_dots, smear_paint, van_gogh | idea for gouache (flow-aligned brush), kuwahara_oil (re-implemented); SNN/anisotropic Kuwahara not tried (need structure-tensor pass) |
| Comic & Pop (10) | anime_scenery, cartoon, **cel_shading**, comic_book, lichtenstein, manga, poster, sin_city, vector_art, warhol_pop | cel_shading reference for anime (quantise HSV V + Sobel line); ours quantises luma only with chroma kept |
| Mosaic (12) | ascii_art, ceramic_tiles, cross_stitch, crystallize, dot_grid, hex_mosaic, knitting, lego_bricks, low_poly, **pixel_art**, stained_glass, triangle_mosaic | pixel_art is a hard-cell mip-average posterize; ours is a soft-edged stable grid |
| Sketch (12) | ballpoint_pen, blueprint, chalkboard, charcoal, colored_pencil, **graphite_sketch**, pastel_chalk, sanguine, scribble, silverpoint, soft_pencil, wax_crayon | reference only (procedural noise hatching; we use real hatch tiles) |
| Ink (12) | banknote_engraving, **cross_hatch**, etching, ink_bleed, line_art, linocut_color, pen_stipple, scratchboard, stencil, sumi_e, woodcut, **xdog_ink** | xdog_ink formula = XDoG reference for our `xdog*` |
| Print (11) | **ben_day_dots**, cmyk_halftone, duotone, **halftone**, line_halftone, lithograph, mezzotint, newsprint, risograph, rubber_stamp, screen_print | halftone ideas (printed_comic dots written analytically, own code) |
| Film (16) | bleach_bypass, cross_process, cyanotype, daguerreotype, film_negative, film_noir, infrared, light_leak, lomo, orton_glow, polaroid, sepia, solarize, technicolor, tilt_shift, vintage_film | not material looks; not used |
| Stylize (10) | bokeh, emboss, gold_relief, gradient_map, oil_slick, **paper_cutout**, **posterize**, silhouette, threshold, topographic | paper_cutout/posterize read as references (their cutout is a bands+drop shadow; ours adds the up-left offset test) |
| Retro (10) | c64, cga, console_8bit, crt_monitor, game_boy, led_matrix, one_bit, ordered_dither, teletext, vhs_tape | palette looks, not used |
| Glitch & Neon (10) | digital_rain, glitch_blocks, holographic, neon_glow, night_vision, pixel_sort, rgb_split, synthwave, thermal, x_ray | not used |
| Watercolor (8) | dry_brush, loose_watercolor, pastel_wash, splatter_watercolor, urban_sketch, watercolor_pencil, wet_in_wet, wet_watercolor | reference for our watercolor extra |
| Distort (9) | fisheye, frosted_glass, glass_blocks, kaleidoscope, mirror, ripple, swirl, tiny_planet, wave_warp | geometry, not material looks |

Also: `AUDIT.md` (the repo's own audit) documents their earlier GLES-2 shaders being too heavy and compile-broken, which is why the shipped set moved to the mip prelude; I did not rely on any of it.
Per-file code reuse: none copied. Formula-level reuse only (XDoG). Recorded in NOTICE.md.

### 4.2 cats-oss/android-gpuimage @ ceea576 (Apache-2.0, (c) 2018 CyberAgent, Inc.; no LICENSE file at this commit, licence stated in README + file headers)
GLES2 strings embedded in `library/src/main/java/.../filter/GPUImage*Filter.java`, uniform names `inputImageTexture`, varyings `textureCoordinate`/`leftTextureCoordinate`... from
`GPUImage3x3TextureSamplingFilter`. 69 filters carry a `*_FRAGMENT_SHADER`; no derivatives, **GLES2-portable: yes** (precision lines are `highp`/`mediump` mix, so each needs the
contract's uniform renaming and the shared vertex shader). Relevant ones:

| filter | what it does | portable | taken |
|---|---|---|---|
| Toon | Sobel edge threshold (black border) + luminance quantise | yes | pattern only (we quantise luma softly, edge thin grey) |
| SmoothToon | Gaussian blur then Toon | yes | the "blur before edge" order |
| Sketch | Sobel on grayscale, inverted | yes | **Sobel kernel -> `sobelLuma`** |
| Sobel / DirectionalSobel / ThresholdEdge / Laplacian / NonMaximumSuppression / WeakPixelInclusion | edge pipeline (Canny pieces) | yes | not needed |
| Kuwahara | 4-sector Kuwahara (radius uniform, dynamic loops) | yes (dynamic loop bound is a GLES2 limitation on some drivers) | algorithm reference for `kuwahara.glsl` (re-written with constant loops) |
| Halftone | square dot mask in screen space (hard edge) | yes | idea only; ours is rotated and anti-aliased |
| Crosshatch | luma-driven diagonal line grid, 4 threshold bands | yes | reference only; real hatch tiles chosen instead (nested tones, softer) |
| Pixelation | hard cell snap (`floor`) | yes | reference; ours area-averages and softens |
| Posterize | `floor(c * n)/n` per RGB | yes | rejected for anime (RGB quantise shifts hue; handoff says luma) |
| Emboss | 3x3 convolution relief | yes | not used (clay uses a gentler cavity cue) |
| BilateralBlur | 2-pass bilateral with distance normalisation (dynamic loop) | yes | idea for separable bilateral; ours has constant 7 taps, guide input |
| GaussianBlur, BoxBlur, Sharpen, Vignette, Haze, ToneCurve, Lookup, color/blend filters (~45) | utility | yes | not material looks |

### 4.3 stegu/webgl-noise @ 22434e0 (MIT, (C) 2011 Ashima Arts / Stefan Gustavson)
`src/`: noise2D, noise3D, noise4D (simplex), classicnoise2D/3D/4D (Perlin), cellular2D/2x2/2x2x2/3D (Worley), noise3Dgrad, psrdnoise2D. All GLSL 1.20-style
(ES 1.00 compatible, no textures, need highp for the permute hash). **Used: `noise2D.glsl` -> `snoise`**, in `common.glsl`, driven by `watercolor.glsl` (screen-space wobble). Cellular
2D is a candidate for a future crystal/stipple look; not used.

### 4.4 spite/cross-hatching @ d567949 (MIT, (c) 2012-2016 Jaume Sanchez Elias)
WebGL1 demo (three.js). `assets/hatch_0..5.jpg` = six 256x256 nested hatch tones (tone 0 lightest 225 mean luma .. tone 5 darkest 34), `paper.jpg` and `paper2/4/5/6.jpg`, `brown.jpg`. The
shader (inline in `index.html`) mixes the six tiles by Blinn-Phong shading, so it is 3D-shading driven; not extractable as a post filter. **Used: the six hatch tiles** (packed 3 per RGB
PNG, grayscale) for `graphite`/`crosshatch_ink`. The repo carries no separate licence text for the images; the repo MIT licence is the only statement (risk noted in NOTICE.md).
Textures are hatch-line art after Hoppe, Praun et al. "Real-Time Hatching" (the demo's own credit).

### 4.5 ambientCG (CC0 1.0, https://docs.ambientcg.com/license/)
Downloaded 1K-JPG sets via `https://ambientcg.com/api/v2/full_json?...` + `https://ambientcg.com/get?file=<id>_1K-JPG.zip`: **Fabric034** (tagged `felt`, grey felt),
**Clay005** (hand-smoothed clay with tool marks), **Paper001** (white watercolour-like paper), plus Paper006/Fabric085 looked at and not used. Reduced to 512 grayscale POT tiles with the
low-frequency component removed (`tools/materials/make_textures.py`), so the tile edge does not show. There is no ambientCG "fingerprint" or "wool fibre" set, so `fingerprints.png` and
`brush.png` are generated by that script (our code).

## 5. What I could not use, and why

- **photo-art-filters-android shaders as code**: `#version 300 es` + `textureLod` mip pyramid + builtin `tanh`: not compilable in GLES2/WebGL1 (contract). Only formulas were reused.
- **android-gpuimage as a library or as whole filters**: names/uniforms differ from the contract, many are dynamic-loop; only the Sobel kernel was taken (Apache-2.0: header + NOTICE kept).
  No LICENSE file in the pinned commit: I relied on the README + per-file headers (Apache-2.0, CyberAgent). If strict provenance is required, ask upstream or avoid the one extracted kernel (a Sobel
  is a textbook kernel; replacing it is a 3-line change).
- **spite/cross-hatching 3D shader**: tied to a Blinn-Phong mesh pipeline; only its tile textures were usable.
- **Any "fingerprint atlas" / "wool fibre atlas"**: none found as CC0, generated instead (fingerprints, brush) or reduced from an ambientCG felt photo.
- **Neural cartoonisers (R-I)**: not touched, nothing escalated.

## 6. Not done / caveats

- No phone run. GPU timing and fp16 (mediump) behaviour of every pass is unmeasured; SwiftShader timing is only a relative ranking. `EXT_disjoint_timer_query` is exposed by ANGLE/SwiftShader but it times
  CPU work, so wall time was reported instead.
- No encoder/compression (R-F) or blind-recognition (handoff section 5) test; `ship` = "passes my read of the contact sheets" and still needs Ian's approval on a real device.
- Soft Pixel 120x213 / 240x427 variants and a Kuwahara-based gouache variant were not built.
- `emulator-rec.mp4` is a static synthetic room (identical frames at 8 fps); temporal numbers come from `rtmp-received.mp4` and the synthetic-noise sequences.
- Windows git warns about LF/CRLF on the new files; GLSL is insensitive to it.


## 7. Round 2: new looks
Branch `w/materials-new` off `w/materials-lab` @ 592759f. Owner asked for more looks, stained glass first. Added only new files plus appends (`common.glsl` + `hash22/sdSeg/sdRBox`, registry entries at the end, NOTICE rows). Existing shaders and registry entries are untouched, so this merges next to the tuning branch. `docs/material_worlds/contact/*` sheets and `results.json` were regenerated by the full `contact.mjs` run and WILL conflict with the other branch's regenerated copies (binary jpg / json): re-run `contact.mjs` after merging instead of resolving by hand.
New tool: `tools/materials/lookdev.mjs` (+ `lookdev_compose.py`): phone-size sheet for chosen ids (rows: original / look at 300 px tiles on aperture07, emulator, p1, p3, p4; then a close row p1 | p3 at 480 px). Output dir `D:/Research/lbf-materials/tmp_new` (not `tune_tmp`). Reproduce: `node tools/materials/lookdev.mjs stained_glass,knit --tag=rX`. The final judged sheets are copied to `docs/material_worlds/contact/lookdev_<id>.jpg`.

All numbers as in section 1 (SwiftShader, 1080x1920, NOT phone numbers; flicker ratio vs source in static blocks). Every pass compiles in WebGL1 and WebGL2, repeat-render diff is 0 bytes for all 7. None reads `uSeed`; all patterns are anchored to frame coordinates, so nothing moves between held poses.

| id | name | verdict | passes | ms SwiftShader | flicker rtmp | noise3 | noise8 |
|---|---|---|---|---|---|---|---|
| stained_glass | Stained Glass | **ship** (owner approval still the gate) | 3 (.5 .5 1) | 197 (heaviest look; about 1.4x Pencil) | 0.24 (0.80x) | 0.34x | 0.29x |
| mosaic_tiles | Mosaic | candidate | 1 (1) | 35 | 0.22 (0.73x) | 0.19x | 0.18x |
| cross_stitch | Cross-Stitch | **ship** | 1 (1) | 26 | 0.23 (0.77x) | 0.18x | 0.16x |
| knit | Knitted | **ship** | 1 (1) | 34 | 0.25 (0.84x) | 0.23x | 0.21x |
| toy_bricks | Toy Bricks | **ship** | 1 (1) | 34 | 0.21 (0.71x) | 0.21x | 0.18x |
| wax_crayon | Crayon | **ship** | 3 (.5 .5 1) | 96 | 0.22 (0.74x) | 0.28x | 0.23x |
| linocut | Linocut | candidate | 3 (.5 .5 1) | 94 | 0.11 (0.36x) | 0.24x | 0.19x |

Look-and-fix rounds (render on aperture07 / emulator / p1 / p3 / p4 at 300 px, look, fix): stained_glass 4, mosaic 3, cross_stitch 2 (after a first size round), knit 3, toy_bricks 3, wax_crayon 2, linocut 3.

### Per look: recipe, what failed at phone size, "Reject if", verdict
- **stained_glass.** Chain base_h, base_v (bilateral) then `stained_glass`. Voronoi cells of 28 ref px on a grid fixed to the frame (hash of cell id, never `uSeed`), constant 3x3 search plus a second 3x3 for the exact distance to the nearest bisector, so lead width is uniform. Pane colour = flattened base at the seed (5 taps); pixels across a strong contour from the seed take their own flattened colour so a pane never smears over an edge. Saturated 1.7x, luma remapped to keep deep darks deep, backlit glow strongest mid-pane, darker toward the pane edge, static simplex ripple + fine streaks + seedy bubbles in about 40% of panes. Lead = pane borders (4 ref px, 3.2 in busy panes) + Sobel contours of the base (grey-black, 1.9 ref px ring). Round 1 (22 ref px panes, bare white panes): cracked-plaster look, panes about 4 px in a 300 px tile, walls read as paper. Round 2: bigger panes and a per-pane random tint made confetti and drowned faces. Round 3: tint limited to four pale glass tints applied only to near-neutral panes (amber/ice/mint/blush), walls read as pale glass. Round 4: pane lead thins in busy panes and contour lead is stronger, so eyes/mouth/brows return on p1, p3, p4. **Reject if:** faces unreadable, panes shimmering/jumping, muddy grey panes, lead too thin to read at 300 px, rainbow confetti backgrounds. Verdict ship: faces readable (p3 eyes are the weakest), no jump (fixed layout), flicker 0.80x / 0.34x / 0.29x. Not done: smaller panes in edge-dense regions (needs a pane hierarchy; the thinner lead in busy panes is the cheap substitute). Cost: 197 ms on SwiftShader is the most expensive look; the three snoise calls and two Sobel rings are the knobs (drop the streak snoise first, or run the base passes at 0.33).
- **mosaic_tiles.** One pass, 26 ref px tesserae on a frame grid, 5-tap area colour, soft 8-level glaze palette, per-tile tone/hue jitter, wobbly rounded tile, upper-left bevel, glaze highlight, dark grout with a joint shadow. The first size (19) was a screen-door grid; 26 reads as mosaic. **Reject if:** reads as a grid overlay / pixelation, grout dominates bright walls, dull skin. Candidate, not ship: faces are soft at 26 ref px (p3) and the grout on the white walls still looks like a mesh.
- **cross_stitch.** One pass, 26 ref px Aida cell, X from two capsule threads with ply shading, soft thread shadow, corner holes, 5-level thread palette, bare cloth where the source is bright. At 18 ref px the X was not visible at phone size, so it went to 26. **Reject if:** X not readable, thread colours washed out, cloth missing, face lost. Ship: X and cloth read at 300 px, p1/p3 faces ok (soft), highlights become cloth. Pastel shirts are a known cost of the 5-level palette.
- **knit.** One pass, 28 x 32 ref px stitches in columns, V of two leaning legs, cylinder shading, twisted-ply stripes, fuzzy rim, gap shadow. First size (19 x 22) gave tiny triangles and a heavy dark gap on walls. **Reject if:** reads as felt/fabric noise, dirty grey walls, V not visible. Ship: regular V columns visible, faces readable, clearly different from the matted `felt`.
- **toy_bricks.** One pass, 19 ref px bricks, 21-colour plastic palette (nearest RGB after a saturation/contrast nudge and a fixed +-2.5% per-cell dither), seam, bevel, stud with drop shadow / rim light / specular dot. The first palette flattened every skin tone to tan/brown/black; added two browns and two skin tones plus the dither. No brand names anywhere. **Reject if:** faces become unrecognisable blobs, off-palette colours, studs invisible. Ship: p1/p3 faces read, studs visible in the 480 px row and as texture at 300 px. Check on device: palette snaps flip colour on small light changes (0.71x on the clips, fine).
- **wax_crayon.** Chain base_h, base_v then `wax_crayon`; flattened colour, 7-level soft palette, coverage = pressure + elongated streaks (two stroke angles picked by a low-frequency field) + `paper_tooth.png` grain, bold soft outline. In round 1 the outline on every facial wrinkle made skin look dirty; thresholds raised (0.14..0.42, max 0.85) so only real contours draw. **Reject if:** plain posterised filter, dirty/outlined skin, no paper grain, outline thicker than features. Ship: paper grain and directional strokes clearly visible on walls, outline clean on p1/p3.
- **linocut.** Chain base_h, base_v then `linocut`; one ink on cream paper: solid in the darks, 11 ref-px parallel gouge lines (32 deg) in the mid tones whose width grows with darkness, broken into short cuts by static noise, key contour ink, a few nicks in the lights. Round 1 pitch of 6.5 ref px was speckle; 11 ref px reads as cuts. **Reject if:** speckle instead of lines, dark skin lost as paper, room goes black. Candidate: the carved look reads on faces, but dim rooms (aperture07, emulator) go mostly black ink and mid-tone skin on p1 is the weakest area.

### What I could not check
No phone and no encoder test (same limits as section 1): fp16 behaviour of the highp-guarded coordinate maths, real GPU cost, and H.264 behaviour of the fine patterns (stained-glass lead, cross-stitch holes, crayon grain) are unverified. SwiftShader ms are only relative. No blind identification test and no owner review of these looks yet. The real aperture's lens blur/vignette is not in the harness. Faces came from five CC0 photos, not live camera footage.
## 8. Round 2: candidate promotion

Date 2026-11-24. Branch `w/materials-promote` off `w/materials-lab` @ 592759f. Six candidates tuned at phone size (720x1280 render, downscaled to 300 px wide = about the
aperture on a 412-wide screen) on `aperture07`, `emulator_still` and CC0 photos p1/p3/p4, at least two look-and-fix rounds each (most had three to five). Before = shaders at 592759f
(staged in `D:/Research/lbf-materials/before_r2`). Sheets (rows: original / before / after): `docs/material_worlds/contact/tune_r2_<id>.jpg`. Tools: `tools/materials/tune_r2.mjs`
(sheets), `flick.mjs` (flicker + repeat + timing without touching results.json), `comp_check.mjs` (H.264 round trip). Full `contact.mjs` re-run at the end: every pass of every material
compiles in WebGL1 and WebGL2, held-pose repeat diff 0 B for all 12, `results.json` + sheets regenerated.
Numbers are SwiftShader (CPU) at 1080x1920, +-25% run to run, NOT phone timings. Flicker = rtmp clip, x source (source 0.301). No new third-party code (NOTICE.md updated).

| id | what failed | change | ms before -> after | flicker rtmp before -> after | verdict |
|---|---|---|---|---|---|
| clay | fingerprint whorls = concentric rings on flat walls/shirts; skin airbrushed | whorl layer removed (texture no longer bound); added hand lumps (broad static simplex height, slope-lit from upper left, frame anchored) + clay micro and a 3x-scale tool-mark layer, all edge-masked so eyes/mouth keep their contour; highlight knee 0.6 -> 0.68 so white walls are light clay, not grey | 148 -> 168 | 0.62x -> 0.62x | **ship** |
| felt | white wall / sky = grey speckle and topographic contour lines; fibres were isotropic grain | base is now the 4-pass strong flatten (as clay); new generated strand atlas `felt_wool.png` (9000 short curved strands); strands follow a static direction field that snaps to 4 directions and cross-fades two (a smooth per-pixel rotation of the atlas swirled it into whorls); tonal band edges dithered by the strands; strand strength fades on bright flat areas and on fine detail (eyes) | 152 -> 216 | 0.64x -> 0.60x | **ship** |
| printed_comic | image darkened on bright scenes; 4.7 px dots; ink heavy on mouths | tone gamma-lifted (pow .72) before banding, brighter relight, dots start only in real shadows (dark > .16) and are multiplied lighter; pitch 7 -> 12 ref px (8 px at 720p, 12 px at 1080p); ink thresholds .14/.34 -> .17/.40 and wide ring weight .85 -> .70 | 105 -> 106 | 0.53x -> 0.78x | **ship** (see compression) |
| gouache | streaks read as noise on flat bright areas; seam near sharp gradients | seam cause: gradient angle flips by 180 deg across a ridge, and the m1 brush atlas was neither 180-degree symmetric nor periodic (tile edge showed as straight seams once rotated/magnified). Atlas rebuilt as FFT-filtered periodic streaks; strokes sampled symmetric (two taps); direction from a 5 ref-px Sobel; linear cross-fade; strokes wider (2x scale), amplitude .40 -> .15 and faded on bright and on flat areas | 95 -> 119 | 0.69x -> 0.70x | **ship** |
| crosshatch_ink | 1.56x flicker (lines + tone from the raw photo) | pass chain is now Pencil's (base_h, base_v, graphite_blur2) so lines/tone come from the flattened base; gated line mask and fine feature layer as Pencil; hatch tone range widened | 84 -> 138 | 1.56x -> 1.03x (noise3 .78x -> .25x, noise8 .82x -> .20x) | **ship** (eyes faint on p3) |
| watercolor | warp gave double edges on window frames/hands, nose/lip glitches | warp is edge-weighted (strong/fine edges keep their position) and lower frequency; pooled pigment is a one-sided ring (centre darker than ring mean) instead of a symmetric Sobel that drew two bands on thin bars; granulation .22 -> .28 | 117 -> 130 | 0.69x -> 0.65x | **ship** |

Flicker side note (crosshatch): the metric is dominated by the high-contrast checker TV in the rtmp room; ink pixel count matters more than gate strength. A wider custom blur pass and a quarter-scale
tone pass both made it worse (1.15-1.27x) and were dropped; the shipped config is the Pencil chain with soft hatch range (measured 1.03x, reproducible).

**Compression check (printed_comic, handoff R-F):** 20 rendered 720x1280 poses (16 rtmp frames at 8 fps + aperture07, p1, p3, p4), each held 4 frames (30 fps output, 8 poses/s), x264 medium, yuv420p,
`-b:v 5M` (effective 5.38 Mbps) and `4M` (4.54 Mbps), decoded back to PNG. Dots survive intact; no beat/moire stripes in the decoded frames. Metric: 9 px low-pass luma difference decoded vs rendered is
1.2-1.3 levels mean (max 3-5), PSNR 31.5-35 dB. Evidence: `docs/material_worlds/contact/comp_printed_comic_h264_5mbps.png` (top raw, bottom decoded, 4 crops 1:1).
Dot pitch is also tied to `uRef` (short edge / 1080), so 1080p output keeps the same on-screen size. Not tested: x264 is not the phone's MediaCodec encoder; other bitrates/hardware encoders may differ.

**Verdicts** (status in `tools/materials/add_materials.py`; all six now `ship`, selectable in release builds): all six passed their HANDOFF "Reject if" list on the phone-size sheets, flicker <= 1.05x
on the rtmp clip (worst crosshatch_ink 1.03x) and 0 differing bytes on a repeated pose. kuwahara_oil stays `candidate` (comparison point, untouched).
Things to look at on a device: printed_comic puts a heavy ink "moustache" under the nose on p3 and black mouths on p4 (ink on lip shadow); crosshatch_ink hatches lit faces on p3 (eyes faint); clay skin
is matte but mottled, not smooth plastic; felt fibre size was judged on a 300 px tile, a real screen may want it a little finer or coarser.
**Not checked: no phone.** No GPU/fp16 (mediump) check (SwiftShader is fp32; all the changed final passes keep the highp guard, but `snoise` in clay/felt/watercolor needs highp to be exact, the old
watercolor risk now applies to two more materials), no thermal/battery, no hardware-encoder moire test, no blind recognition test with other people, no real-camera footage (CC0 photos + the emulator/rtmp clips only).

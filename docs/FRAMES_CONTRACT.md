# Photo frames — build contract (conductor, 24 Nov 2026)

Branch `w/photo-frames` off live 0.6.0 (`w/local-gen` @ 19c7fc9). Handoffs: `docs/FRAMES_HANDOFF.md` and
`docs/FRAMES_CROP_CORRECTION.md` (the correction WINS on conflicts). Source art (unmodified): `art/frames/source/`.
Real sizes (differ from the handoff text): 7324/7332/7338 = 941x1672, 7328 = 941x1671, tall crops 7339–7342 = 891x2000 (RGB).

## Decisions (conductor)
- Coach housing, rail and its five buttons stay exactly as they are. No themed buttons. Baked art buttons never appear.
- Frames are drawn inside the existing 9:16 viewfinder window, in `GlassFilter` (so preview = photo = recording, same as today's surround).
- Live camera fills the WHOLE window behind the frame (it is no longer a small rectangle); the frame is a foreground overlay with a
  transparent aperture. Tilt-shift (MiniatureFilter, upstream) is untouched.
- Neutral view = the wide source with the baked control bar cropped off, filling the 9:16 window by height, centred horizontally.
  Leftover width each side = horizontal motion reserve. Vertical reserve comes from a fixed 1.04 overscan.
  (The tall crops are 0.445 aspect, the window is 0.5625, so neutral shows a bit more side material than the tall refs. Documented, accepted.)
- Recording/photo include the frame (same as the current surround). No new export option.
- The old procedural CARDBOARD / DOLLHOUSE styles stay selectable; default style becomes the photo dollhouse.

## Runtime assets: `app/src/main/assets/frames/<id>/`  (ids: `dollhouse`, `birdhouse`, `mason_jar`, `cardboard_box`)
| file | content |
|---|---|
| `frame.webp` | RGBA, straight (non-premultiplied) alpha, the wide source cropped to rows `[0, cropBottom)` (full source width). Alpha 0 in the center-connected aperture, soft real coverage on the aperture edge (frayed gingham kept), 255 on all material (fix the 252–253). RGB of partially covered edge pixels = cleaned material colour (no black/red fringe). Lossless or q≥95. |
| `blur.webp` | Same size. Near-field defocus of `frame` done in PREMULTIPLIED space: Gaussian sigma = 1.6% of width on premultiplied RGB and alpha together, then un-premultiply for storage. Lossy q90 ok. |
| `mask.png` | Same size, RGB 8-bit. R = recolourable material in the sharp frame (0..255 soft), G = the same mask blurred with the same sigma, B = 0. Materials: dollhouse = pink plastic/shutter/roof (NOT flowers, leaves, planters, hinges' screws ok either way); birdhouse = wood + perch (NOT seeds, metal knobs, sky/trees); mason_jar = red gingham threads only (NOT white checks, NOT metal); cardboard_box = duct tape only (NOT cardboard). |
| `layout.json` | `{"id","srcFile","srcW","srcH","cropBottom","w","h","aperture":{"cx","cy","rx","ry"},"neutral":{"u0","u1"},"reserveX","notes"}` — aperture centre/half-extents normalised to frame.webp (0..1, y down); neutral u-range of the 9:16 view at 1.04 overscan; reserveX = (1-(u1-u0))/2. |

## GL contract (GlassFilter, final pass)
- Frame uv for an output pixel `o` (0..1, y down): `fu = neutralCentre + (o - 0.5) * viewSize + shift`, `viewSize = (u1-u0, 1/1.04)`,
  `shift` = pose parallax clamped softly so `fu` never leaves `[0,1]` (both axes; vertical reserve = (1-1/1.04)/2).
- `fg = mix(sharp, blurred, b)` with premultiplied samples; `b = mix(edgeBlur, outerBlur, smoothstep(1.0, 1.8, apertureDist))`,
  `apertureDist = length((fu - c) / r)`. Recolour (hue shift, sat mul, lightness, strength) applied by mask R to sharp and mask G to blurred, before mixing.
- `out = fg.rgb + scene.rgb * (1 - fg.a)` where `scene` = the existing frosted/zoomed live composite. The frame is NEVER hit by the startup/hold defocus.
- Startup in frame mode: photo AND frame zoom out together, rigidly, like the original drawn reveal (log-lerp of `RevealMath` progress). Start: magnified by `mStart` (aperture ellipse covers the whole screen, ~1.05x margin, clamped 1..3) about the aperture centre; end (FOCUSED): m = 1 about the screen centre = the neutral framing (saved photos unchanged). Both passes sample `p = Cz + (o - 0.5)/m`; `FrameMath.revealZoomStart/revealZoom/zoomCentre`. Plus the existing defocus fade.

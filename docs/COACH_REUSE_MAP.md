# Coach MYR5 frame reuse map (Gate A)

Audit date 2026-11-23. Read-only audit; no Coach repo was modified. Screenshots rendered from copies of the files.

## 1. Source revision

- Authoritative tree: `D:/myr5-work/coach-run-hud-1029` (newest; files dated 2026-10-29 19:05). `D:/myr5-work/nvidia-unified-1029` has identical frame files. Later than `D:/coach-live` (older: no shell, 7 boards).
- Branch / SHA: **not recoverable.** Every worktree `.git` points to a deleted gitdir (`C:/Users/ianmy/Documents/Codex/.../work/coach-app/.git/worktrees/...`), so `git log` fails. `D:/Repos/coach-app` is a stale clone (f1b6b5d4, 2026-09-11, branch codex/material-redesign) and lacks these files. Remote: GitHub `MomInc-MBS/coach-app`.
- Identity is pinned by content instead (first 8 hex of md5): portal-look.mjs `37adc248`, standalone-housing.mjs `e7d56a63`, portal.css `bf4ecab5`. Frame geometry is unchanged across R99 (`w/cockpit-r4`, `C:/myr5-work/dfo-v8`) and this tree; only helper exports were added later.
- All paths below are relative to `D:/myr5-work/coach-run-hud-1029`.

## 2. What exists (and what does not)

Web only: HTML/CSS/JS, no three.js for the frame. The "frame" is the MOM INC metal housing `.portal-frame`:
- a brushed-metal rail (15 px) around a rectangular window
- 8 hex bolts: 4 corners plus 2 per long side, at y = 0.33 and 0.67
- an engraved "MOM INC" plate in the top rail
- four recessed LED channels (the **light strip**) inside the rail, with a neon stripe flowing clockwise
- a soft glow ("aura") feathered inside the edge

The camera workout screen already reuses it as camera chrome: `camera-workout.mjs` lines 15-23 (`showHousing`, "metal housing + feathered strip AROUND the edge, middle clear, ignores pointers") and `camera-workout.css` lines 13-15. That is the closest analogue to the Android viewfinder.

Differences from the plan's assumptions (do not paper over):
1. **No curved-glass aperture in the frame.** The window is a flat rounded-rect (`border-radius:3px`). The "glass" in Coach is a separate portal-dialog effect (`modules/portal/cracked-glass-core.mjs`, MIT, kossik). Curved glass must be built new for Android.
2. **No discrete "cycle through N colours" button and no named strip modes.** Colour is stored free-form as hex: `input type=color` in the portal menu (`portal.mjs:245`) and a 24-step hue knob on the pod console (`pod/console-instruments.mjs`). The strip has one animation whose four-colour sequence derives from the one picked colour. An Android "cycle" button must step through a palette we define. The 24-step hue table below is the nearest existing table.

## 3. Geometry and style (source ranges)

| What | File:lines |
|---|---|
| Frame markup + 8 bolt positions, energy constants | `modules/portal/portal-look.mjs:28-33` (`frameHtml`, `FRAME_BOLTS`, `ENERGY`, `ENERGY_MOVES`, `energyStops`) |
| Metal shades from one colour | `modules/portal/portal.css:12` |
| Frame box, rail 15 px, shadows | `portal.css:15` |
| Rail gradient (`:before`) | `portal.css:16` |
| Inner lip / bevel (`:after`) | `portal.css:18` |
| Bolts (hex clip-path, radial gradients) | `portal.css:20-21` |
| LED channels | `portal.css:25-36` |
| Nameplate | `portal.css:41-44` (mask `pod/mom-inc-engrave.png`) |
| Standalone aura | `modules/portal/standalone-housing.css:7` |
| Standalone wiring, `paintHousing` | `modules/portal/standalone-housing.mjs:5-8` |
| Full-screen shell variant (top band, dock) | `modules/shell/shell.css:14-30`, `modules/shell/owner.mjs` |

Metal gradient (`pm` = chosen metal, default `#4d3d4f`):
- `mh = pm 62% mixed with #fff`
- `md = pm 75% mixed with #000`
- `mx = pm 55% mixed with #000`
- `me = pm 90% mixed with #fff`
- Rail: `linear-gradient(160deg, mh, pm 26%, md 52%, mx 78%, me)`, over fine 3px vertical and 2px horizontal grain stripes (`#ffffff06`, `#00000010`).
- Bevel: `inset 0 1px #e6d2da99, inset 1px 0 #d6c0cc44, inset 0 -2px #000a, inset -1px 0 #0007`.
- Outer: `0 0 0 16px #0e0a12, 0 8px 16px 13px #000b`.
- Bolt: 10 px disc, `radial-gradient(#3a2d3e, #150f19 70%)`; hex head `radial-gradient(circle at 34% 28%, #f4e8dd, #bca6b2 32%, #6d5a6b 68%, #3a2d3e)`.
- Channel: 4 px wide, background `#0d0a10`, glow `0 0 5px <strip>40`.

## 4. Colours and state

Defaults: metal `#4d3d4f`, strip `#b026ff`. Persisted in `localStorage` as `myr5.portalMetal` and `myr5.portalStrip`; the default value removes the key (`portal-look.mjs:2-3,8,10`). The shell variant uses a single JSON key `myr5-appearance-v1` `{metal,glow}` (`modules/shell/appearance.mjs`).

Hue cycle (the only enumerated palette), `pod/console-instruments.mjs:23`:
- 24 steps, index 0 to 23.
- Colour = `hsl(index*15deg, 65%, L)` converted to `#rrggbb`.
- L = 40% for metal, 60% for glow.
- A key press moves the index by +1 or -1 (PageUp/PageDown move 4). It clamps at 0 and 23; it does not wrap.

Strip colour sequence (`portal-look.mjs:12`), given strip colour `c`: `[c, c mixed 60% toward #000, c, c mixed 55% toward #fff]`.

Derived text tint `dimTint` (`portal-look.mjs:15-20`): lighten the strip toward white in 5% steps until contrast against the plate `#5d4a5b` is at least 4.5:1.

## 5. Light-strip animation (exact timing)

`ENERGY = {px:360, loopMs:9000, surge:4, dive:10}`; the `surge` and `dive` rates are used by the portal-transition code (`portal.mjs:1799,1862`).

- The four channels (top, right, bottom, left) each hold an element showing a repeating hard-stop gradient. It is a stripe of the 4 sequence colours, 90 px each (`360/4`), so one cycle is 360 px.
- Each element translates linearly for 9000 ms, infinite, from `-360px` to `0` or the reverse: top and right move toward positive, bottom and left toward negative (`ENERGY_MOVES = [X,+1],[Y,+1],[X,-1],[Y,-1]`), which reads as a clockwise flow.
- Rest opacity 0.55. When `.hot` (portal opening or closing), opacity 1 with a 0.4 s transition and playback rate x4 (surge) or x10 (dive).
- Reduced motion: no animation, static.
- Aura: a 2 px edge line plus a 48 px feather inward, peak 30% opacity (`--pk`), colour = the strip colour; overall opacity 0.95 (`standalone-housing.css:7`).

## 6. Assets

| File | Size | Use |
|---|---|---|
| `pod/mom-inc-engrave.png` | 11,485 B | nameplate mask (ink = cut) |
| `pod/mom-inc-mark.png` | 181,293 B | logo (not needed) |

No SVG, GLB or other image is used for the frame. It is pure CSS gradients plus the PNG.

## 7. Licence / third-party

- The repo `LICENSE` is **AGPL-3.0** (Coach is MOM Inc. / Ian's own code). Porting to the Little Boyfriend app is the owner's choice, but AGPL copyleft applies if the source is shared. Confirm the intended licence for the Android app.
- `modules/portal/cracked-glass-core.mjs` is MIT (c) 2026 kossik; not needed for the frame.
- The "MOM INC" mark is MOM Inc. branding: confirm whether it should appear in the Little Boyfriend app, or omit the plate.

## 8. Android port (thin, native views)

Nothing needs a WebView. Suggested mapping:

- **Rail and metal:** a custom `View` (or a `Drawable`) that draws an even-odd path (outer rounded rect minus the window rect), filled with a `LinearGradient` at 160 degrees using the five stops from section 3 (`mh, pm, md, mx, me`). Add grain as two thin repeated-line passes at about 2% alpha. For the bevel and shadow use 1-2 px stroked lines and a blur-paint or `setShadowLayer`.
- **Bolts:** 8 hex-clipped circles (paths) at the positions in `FRAME_BOLTS`, drawn with `RadialGradient`.
- **Window/aperture:** the flat rounded-rect window is the clip region. The curved-glass vignette, blur and zoom are Gate B/C new work (not in Coach).
- **Light strip:** a 4 px wide channel per side, clipped. Draw the 4-colour repeating hard-stop stripe using `BitmapShader` (360 px period, scale by density) or `LinearGradient` with `TileMode.REPEAT`. Drive it with one `ValueAnimator.ofFloat(0f,1f)`: duration 9000 ms, `LinearInterpolator`, `RESTART`, `INFINITE`. Set the shader local matrix translation to `fraction * 360dp * direction`. Pause it in `onPause` and when the frame is hidden. Honour the system animator-duration-scale of 0 as static.
- **Aura:** edge line plus 48 dp feather gradients inside the window, in the strip colour.
- **Colour buttons:**
  - Frame colour: a table of `hsl(i*15, 65%, 40%)` for i in 0..23 (wrapping on the Android button), plus the default `#4d3d4f`.
  - Strip colour: the same hue table at 60% lightness, plus the default `#b026ff`.
  - Persist the two indexes or hex values in `SharedPreferences`. Derive `mh/md/mx/me` and the 4-colour strip sequence with the formulas above.
- **Parity differences to document:** no `color-mix` (compute with `ColorUtils.blendARGB`); no CSS mask-composite (use a Path with `FillType.EVEN_ODD`); no nameplate unless Ian wants it (then `PorterDuff` mask of the PNG).

## 9. Evidence

Rendered from the real `portal.css`, `standalone-housing.css` and `portal-look.mjs` (copies in a scratchpad, 390x800 viewport, flat gradient placeholder behind the window; the shell and nameplate were not mounted, so the plate is absent):
- `docs/evidence/coach-frame-default.png` (metal `#4d3d4f`, strip `#b026ff`)
- `docs/evidence/coach-frame-teal-cyan.png` (metal `#2a7f62`, strip `#00e5ff`)

Strip motion was not captured; the timing in section 5 is from source.

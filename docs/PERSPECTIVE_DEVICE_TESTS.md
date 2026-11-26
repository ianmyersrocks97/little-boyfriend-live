# Perspective: device tests for Ian's Pixel 10 (APK 0.14.0)

Everything below is UNVERIFIED until you run it: no phone was available. The switch is OFF by default; the app behaves exactly as 0.13.0 until step 2.

**Install:** `adb install -r LittleBoyfriendLIVE-0.14.0-debug.apk`, open the app, grant camera + mic.

1. **Baseline still works (switch off).** Open the app, look at the Camera. Gear > Diag: the line says `Perspective: off`. Look, record 10 s, frames, 8 fps mode: same as 0.13.0.
2. **Turn it on.** Gear > Diag > tap `Perspective: off`. If ARCore is missing, Play offers to install it (this tap is the only thing that ever starts that). Expected: the picture blinks once and comes back. Diag > Refresh: `Perspective: on · AR tracking · tracking yes · depth live <N> ms WxH · cam 30 fps · tier Q0/Q1 · ...`. If it says why it can't (not supported, no depth), the camera stays the normal one: tell me the reason text.
3. **Depth debug view.** Diag > tap `Debug: OFF` once = DEPTH. Move the phone slowly for 2-3 s (depth needs a little motion). Expected: a colour map where near things are warm/bright and far things cool/blue, black/purple = no depth. Point at a table edge, a person, a doorway: the colour edges must sit exactly on the real object edges (not shifted sideways, not upside down, not mirrored). Pan left: the colour map pans with the picture. **Any offset, flip or stretch = report which and by how much.**
4. **Validity and normals.** Tap Debug again: VALIDITY (green = depth, red = none; should be mostly green after a second), then NORMALS (flat floor/wall = uniform colour, edges = dark outlines). Tap until `Debug: OFF`.
5. **Aligned edges, blur.** With the look on (default), aim at a near object (arm's length) with a far background. Expected: blur follows real distance (near object in front of the band gets soft, far background softens), sharp foreground edges without a halo. Diag shows `focus x.x m`. Toggle `Depth focus` off/on in the same tab to compare (A/B). Subtle darkening in creases/corners should be barely noticeable.
6. **8 fps mode.** Motion tab: Extreme 8 Live. Move a hand across the shot: depth effects stay coherent with the held picture (no blur that lags a different frame). Diag `Q1` stays.
7. **Record a clip.** Record 15 s with Perspective on, walking slowly. Play it back in Gallery: same look as the preview, no black/green frames, audio in sync. Try a photo too.
8. **Controls note.** Gear > Camera: it says the ARCore camera is active and zoom/AE/AF are unavailable (expected). Turn Perspective off, they come back.
9. **Front camera.** With Perspective on tap `⟲ Cam`: it should leave ARCore and show the front camera within about 3 s. Tap again: back camera (normal camera, Perspective stays "on" in settings but no AR until you toggle it off/on).
10. **Background/resume.** Perspective on (ARCore active), press Home for 10 s, come back: the picture returns within ~2 s and Diag shows tracking again. Then lock the screen and unlock.
11. **Thermal.** After 10 min of recording at 1080 with Perspective on: Diag `Thermal status` rises; if it reaches 3 (severe) the tier must drop to Q0 on its own and the picture look as before.
12. **Toggle off = original.** Diag > `Perspective: ON` to turn it off. Camera is the normal Camera2 again, Diag says `Perspective: off`, the status line has no AR text, zoom works. Force-stop and reopen: still off.
13. **Refusals.** While recording (or LIVE) try the toggle: it must say `Stop recording/stream first` and not switch.

## Phases 2-5 (only after steps 1-5 look right)
14. **Mesh at identity.** Diag: `Depth mesh` ON, `Virtual lift` OFF. The picture must look the same as step 5 (same framing, no shimmer, no black outlines on edges). Diag shows a `Mesh:` line with `id` and `cov` near 95-100%. Debug VALIDITY: thin red lines only along real depth edges.
15. **Virtual lift.** `Virtual lift` ON. Hold the phone low (looking almost straight ahead) at a table with objects: the view should tilt a little more top-down (a few degrees, never a flip), tops of objects show slightly more. Diag `Mesh:` line: `pitch NN lift a/b`. Point steeply down (>60 deg): lift goes to 0, no warping. Fast pan or a hand in front: lift drops back quickly, no smeared stretching.
16. **Textures 3D.** `Textures 3D` ON, pick Toy Bricks, Cross-Stitch, Crosshatch Ink, Knitted, then the new Woven Burlap / Corduroy / Embroidery / Crochet / Corrugated Cardboard. On a table and a wall the pattern should lie along the surface (foreshortened on the table, upright on the wall), same size as before at the focus distance. Turn it OFF: every old look identical to 0.13.0.
17. **Surface cache.** `Surface cache` ON (with mesh + lift). Sweep the phone gently side to side over a still tabletop for 2 s, then hold low: coverage (`cov`) should be higher than with cache OFF and the lift can go a bit higher. Wave a hand through and pull it away: no ghost hand left behind after ~3 s.

Report: phone model, steps that failed, a screen recording of step 3 (alignment is the key unknown), the Diag line from step 2 and 11.

## LB 0.16.0 Top-down view button (lane C) - ALL BLOCKED until run on the phone
Pixel with ARCore + depth. Install the 0.16.0 debug APK, grant camera + mic. Gear > Diag > turn `Top-down log` ON first (logcat tag `LBF-TD`, ~2 per second: state, tracking, depth age/timestamp, valid-depth %, reprojection quality, pitch/roll/yaw, speed, wanted/applied degrees, generation).
T1. **Button is there, default OFF.** Main camera screen, lower-left corner of the picture (mirror of the gear), dim "armed" icon, ring empty, outside the gear panel, not over the rail. TalkBack reads "Top-down view". Diag says `Perspective: off`; the normal camera is running (no ARCore).
T2. **Tap while off.** Tap it: depth camera starts (same as Diag `Perspective`), toast "hold the phone still". While recording/streaming it must refuse (`Stop recording/stream first`). On a phone without ARCore/depth the button goes dim and a tap says why.
T3. **1.49 s / 1.5 s.** Hold still on a textured table at 40-60 cm: ring fills over ~1.5 s (+ up to 0.2 s start). Tapping before the ring is full only shows a hint and must not activate. When it completes the button lights and the phone gives one short buzz.
T4. **No depth, no ready.** Point at a blank white wall / dark room, hold still 5 s: ring stays short of ready (never lights); log `validDepth` low. Move slowly over the scene: it recovers.
T5. **Active look.** Tap when lit: the view rises toward top-down (max 15 deg added, smoothly, slight crop zoom), box/person tops show more; no holes/tearing/stretched silhouettes; if any appear the lift must shrink or the plain camera show. Log `appliedDeg` <= 15, `out=lift`. Hold the phone already pointing down (>45 deg): applied lift is small/0.
T6. **Recenter 5 deg.** Active, rotate the phone ~5 deg and hold: ring fills (REACQUIRING, plain camera easing in), after 1.5 s it recenters to the NEW direction ONCE (log `recenters` +1, `anchor` +1) and never swings back. Repeat with 12 deg. Slow 10 deg pan over ~5 s: same, one recenter after you stop.
T7. **Tremor / moving person.** Active, phone braced still, someone walks through the frame: no recenter (`recenters` unchanged). Hand tremor only: same.
T8. **Cancel.** Tap off while the ring is refilling (REACQUIRING): view returns to the normal camera at once and does not come back by itself (watch 10 s).
T9. **Focus.** Depth Focus on: after each recenter `focus x.x m` in Diag changes to the new centre distance; Focus Y / band / blur / grade / look / size values are unchanged.
T10. **Fallbacks.** Cover the camera, or shake: view drops to the plain camera, button leaves ACTIVE to the ring; nothing black/frozen. Thermal MODERATE: stage drops to plain camera (Q1).
T11. **Regression.** With the button never touched: Look, record, photo, frames, 8 fps behave as 0.15.0. The `Virtual lift` Diag toggle still works as before (the button then says "Turn off Diag > Virtual lift first").
Report the `LBF-TD` log of T3-T6 and a screen recording of T5/T6.

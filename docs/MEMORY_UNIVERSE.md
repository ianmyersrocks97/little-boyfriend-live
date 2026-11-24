# Memory Universe — build contract (conductor, 24 Nov 2026)

Branch `w/memory-universe` off live 0.7.0 (`w/photo-frames` @ 04c799e). Source request: Ian's
"Little Boyfriend — Memory Universe" handoff (23 Nov). This file is the bounded packet; it wins on conflicts.

## Gate A — findings (verified by conductor)
- **The XP flight simulator = Coach MYR5 "Achievements · XP Flight"** (live as R118), source
  `D:/myr5-work/coach-run-hud-1029` @ `16618a6` (worktree of `D:/Repos/coach-app`, branch `w/r118-recovered`). AGPL, same owner
  as the Coach frame already reused here (see COACH_REUSE_MAP.md). NOT city-flight / cockpit / plank.
- It is a **web 2D scene**, no WebGL, no libraries:
  - `level-map-scene.mjs` — `<canvas>` overlay: pixel ship follows the finger (`aim`), auto-fire lasers (`startFiring`) at asteroids,
    warp streaks (`setWarp`) during hyper-jumps. Run-local arcade points only (`flight-score.mjs`), never XP.
    Needs `space-rocks.mjs` and `/pod/worlds/kenney-meteor-{grey,brown}-tiny1.png` (CC0, license txt beside them).
  - `flight-scroll.mjs` — press-and-hold flight: finger Y vs viewport centre sets scroll speed (quadratic, 1600 px/s at the edge);
    `hyperDuration`/`hyperEase`/`sectionScrollTop`/`FLIGHT_TUNING` for hyper-jumps.
  - `level-map-domain.mjs` — `chapterConstellation(chapter)` = 10 node positions (% of a sector) on a zig-zag route that joins the next
    sector at x=50; `chapterWorld(chapter)` names/intensity. Both clamp to 25 chapters.
  - Glue lives in `battle-pass-page.mjs` lines 49–64 (shell/viewport/route/canvas), 109–156 (`buildArea`/`buildMap`: one
    `.pass-area` section per sector with sky, planet, route-line SVG, nodes at `--node-x/--node-y`), 174–218 (flight start at the
    bottom, `hyperJump`, pointer handling, visibility/resize, open). CSS: `battle-pass-page.css` (`.pass-map-viewport`, `.pass-route`,
    `.pass-area`, `.pass-sky`, `.pass-planet`, `.pass-route-lines`, `.pass-scene`, plus the R118 synthwave block at the end of the file).
  - The "XP objects" are the level rows (`.pass-level`) on the route. Those become media panels.
- **LB already has** a shared catalog + album: `AlbumRepository` (MediaStore, own media only, no storage permission, editable
  album name, rename journal, delete with OS consent) and `GalleryOverlay` (grid + photo/video viewer + share + delete).
  The Coach rail Gallery button calls `MainActivity.openGallery()`, which already refuses while recording/streaming/exporting.

## Decisions
1. **Reuse by vendoring, not rewriting.** Copy `level-map-scene.mjs`, `flight-scroll.mjs`, `flight-score.mjs`, `space-rocks.mjs`,
   `level-map-domain.mjs` **byte-identical** into `app/src/main/assets/universe/coach/`, the two Kenney PNGs + license into
   `app/src/main/assets/universe/pod/worlds/` (served at `/pod/worlds/...` so the vendored scene needs no edit). Record source commit +
   sha256 in `assets/universe/coach/PROVENANCE.md`. Add the AGPL/CC0 lines to `docs/THIRD_PARTY_NOTICES.md`.
   Port only the glue + CSS subset into `assets/universe/index.html`, `universe.mjs`, `universe.css` (keep the original names/values;
   comment which lines they came from). Do not change flight tuning.
2. **Embedding:** plain `android.webkit.WebView` (no new dependency) in a full-screen `MemoryUniverseOverlay` (FrameLayout, same
   pattern as `GalleryOverlay`). Origin `https://lbf.universe/` served from `shouldInterceptRequest`; every other URL → 404 response,
   `shouldOverrideUrlLoading` → true. `allowFileAccess=false`, `allowContentAccess=false`, no remote scripts. `.mjs`/`.js` served as
   `text/javascript`.
3. **Bridge (opaque IDs only):** `GET /catalog.json` → `{album:"<display name>", items:[{slot, type:"photo"|"video", w, h, durMs, t}]}`
   (t = DATE_ADDED seconds). No URI, filename or path ever reaches the page. `GET /thumb/<slot>?s=256` → JPEG from
   `ContentResolver.loadThumbnail(uri, Size(s,s))` (aspect preserved by the system; s clamped 64..1024), decoded on a bounded 2-thread
   pool, never on the UI/render thread. One `@JavascriptInterface` object `LBF` with `open(slot)` and `back()` only.
   Unknown slot → 404 / no-op.
4. **Stable slots:** a pure Kotlin `UniverseSlots` (unit-tested, no Android) maps MediaStore `_ID` → slot, persisted in prefs
   `lbf_universe`. New ids get `max+1` in DATE_ADDED order (oldest first). Deleted ids keep their slot reserved forever (never reflow,
   never reused). Rename keeps `_ID`, so slots survive renames. One global map (the app has exactly one album; never key by
   display name). Multiple albums = later.
5. **Layout:** sector = 10 slots, geometry `chapterConstellation(sector % 25)`, world `chapterWorld(sector % 25)`. Sectors render
   oldest at the top, newest at the bottom; flight starts at the bottom (newest), flying up goes back in time — exactly the XP
   flight's direction. Each node holds a panel: `<button class="mu-panel">` with `<img>` (object-fit: contain, aspect from w/h,
   max ~38% of width, dark frame, gentle glow; no rotation, no strobe). Video panel: small ▶ badge + `m:ss` duration. Sector title
   = date range of its items (from t), e.g. "NOV 2026". Empty slot (deleted) = faint star, no panel.
   Thumbnails load lazily: IntersectionObserver with ~1 screen rootMargin sets `src`; panels far away (>3 screens) drop `src`.
   Never more than ~48 `img` with src at once.
6. **Input = the XP flight's, unchanged:** press-and-hold anywhere to fly (ship aims, scroll speed by finger Y, lasers auto-fire at
   asteroids). Score HUD is NOT shown and `onScore` is ignored (no XP, no score UI). A **tap** on a panel (pointerup < 250 ms and < 12 px
   movement from pointerdown, target inside `.mu-panel`) calls `LBF.open(slot)`; holding over a panel just flies. Flying through
   panels never collects, scores or opens anything.
7. **HUD (minimal, top band like the XP page):** Back (✕), Home (hyperjump to newest), Oldest (hyperjump to top), album name +
   count. Reduced motion → hyperjump is a cut (same as the original).
8. **Gallery entry:** the rail Gallery button opens a small chooser (AlertDialog with two items): **Album** (existing
   `GalleryOverlay`, unchanged) and **Memory Universe**. The existing recording/streaming guard applies to both.
9. **Viewer:** `LBF.open(slot)` opens the SAME photo/video viewer `GalleryOverlay` uses (refactor minimally so the viewer can be shown
   over the universe without the grid — no duplicated viewer code). Video plays with sound only there (user's tap). The WebView is
   `onPause()`d while the viewer is up (stops rAF via visibilitychange) and resumed after; scroll position/pose is kept because the
   WebView is not reloaded. Delete from the viewer → universe reloads the catalog; other panels stay put.
10. **Back:** viewer → universe → camera, via the same `OnBackInvokedCallback` pattern as GalleryOverlay. Universe `hide()` destroys
    nothing; it pauses the WebView and clears thumbnail work. Activity `onPause` → WebView `onPause`.
11. **Empty album:** "No memories yet — take a photo or video first" + "Back to camera" button. No spinner.
12. **Video ambient preview (Gate E) is NOT in this build.** Posters + duration only; tap to watch. Needs a device spike first.
13. Version **0.8.0** (versionCode 8).

## Out of scope now
Ambient muted autoplay on dwell (Gate E), 768–1024 px detail tier (Gate D2), date clusters/star map, multiple albums. No cloud,
no analytics, no logging of names/URIs.

## Evidence required from the worker
- `gradlew testDebugUnitTest assembleDebug` green; APK copied to `dist/LittleBoyfriendLIVE-0.8.0-debug.apk`.
- JVM tests for `UniverseSlots` (new ids, deletion keeps others, rename-stable, determinism) and catalog JSON (no uri/name keys).
- A desktop harness `tools/universe-harness/` that serves `assets/universe/` with a fake `/catalog.json` + generated SVG/PNG thumbs
  at 10 / 100 / 1000 items and runs a Playwright check at 412×915 (use `D:/Repos/myr5-e2e` node_modules): page loads, flight works
  (scrollTop changes on press-hold), tap on a panel calls `LBF.open`, at most 48 imgs with src, no requests leave the origin.
  Screenshots into `docs/evidence/universe/`.

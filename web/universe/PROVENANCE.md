# web/universe provenance

Copied from `app/src/main/assets/universe/` (Coach XP flight, see `coach/PROVENANCE.md`), commit fdcd9b9 = byte-identical to 3b186be.
The APK copy is untouched. This web copy carries these minimal edits (everything else, incl. all `coach/*.mjs` except one line, is unchanged):

| File | Edit | Why |
|---|---|---|
| `universe.mjs` | `bridge()` also looks at `window.parent.LBF`; `load()` uses `bridge().catalog()` when present, else `/catalog.json`; thumbnails use `bridge().thumb(slot,size)` (sync or Promise, object URL) when present, else `/thumb/<slot>`; `drop()` calls `bridge().release?.(slot)` to revoke the object URL | page runs in an iframe of the PWA, catalog/thumbs come from IndexedDB instead of Kotlin |
| `index.html` | `/universe.css`, `/universe.mjs` made relative; CSP `img-src` and new `media-src` allow `blob:` | served under `/little-boyfriend/app/universe/`; blob thumbnails |
| `coach/level-map-scene.mjs` | the two `/pod/worlds/...png` meteor URLs resolved with `new URL(..., import.meta.url)` (the sha256 in `coach/PROVENANCE.md` no longer matches this one file) | absolute paths would hit the site root |

Native behaviour is unchanged when no bridge supplies `catalog`/`thumb`/`release`.
`adapter.mjs` (not vendored) provides the bridge, the slot-based catalog and thumbs from `../store.mjs`, and Gate E (nearby videos play muted/looped/inline, max 2).

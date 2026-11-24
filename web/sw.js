// Little Boyfriend service worker. Scope: /little-boyfriend/app/ only (this file's directory). VERSION + PRECACHE are stamped by
// tools/web/stamp_version.mjs (hash of every file in web/). Unstamped (dev) = empty precache: everything goes to the network.
/*LBF_STAMP_START*/
const VERSION = 'dev';
const PRECACHE = [];
/*LBF_STAMP_END*/
const CACHE = 'lbf-' + VERSION;
const BASE = new URL('./', self.location.href).pathname;

self.addEventListener('install', e => {
  // no skipWaiting here: the page shows "New version ready" and asks us via SKIP_WAITING, so a running session is never swapped silently
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(PRECACHE.map(p => new Request(p, { cache: 'reload' })))));
});
self.addEventListener('activate', e => {
  e.waitUntil((async () => {
    for (const k of await caches.keys()) if (k.startsWith('lbf-') && k !== CACHE) await caches.delete(k);
    await self.clients.claim();
  })());
});
self.addEventListener('message', e => {
  if (e.data === 'SKIP_WAITING') self.skipWaiting();
  else if (e.data === 'GET_VERSION') e.source?.postMessage({ version: VERSION });
});
self.addEventListener('fetch', e => {
  const r = e.request;
  if (r.method !== 'GET') return;
  const u = new URL(r.url);
  if (u.origin !== self.location.origin || !u.pathname.startsWith(BASE)) return; // network for everything else (site's own SW at / is untouched)
  let rel = u.pathname.slice(BASE.length);
  if (rel === '') rel = 'index.html';
  if (!PRECACHE.includes(rel)) return; // not precached -> network
  e.respondWith(caches.open(CACHE).then(c => c.match(rel)).then(hit => hit || fetch(r)));
});

// GALLERY lane e2e (Playwright Chromium, 412x915 touch). No npm install: reuses D:/Repos/myr5-e2e node_modules.
//   node tools/web/e2e/gallery.mjs            all checks     |   node tools/web/e2e/gallery.mjs 10,100   (universe sizes)
// Serves web/ on 127.0.0.1 with a tiny static server; every request must stay on that origin.
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, existsSync, mkdirSync, writeFileSync, statSync} from 'node:fs';
import {resolve, extname, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const WEB = resolve(here, '../../../web'), OUT = resolve(here, '../../../docs/evidence/pwa/gallery');
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, {recursive: true});
const MIME = {'.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.json': 'application/json', '.md': 'text/plain'};
const SIZES = process.argv[2] ? process.argv[2].split(',').map(Number) : [10, 100, 1000];

const server = createServer((q, r) => {
  const p = decodeURIComponent(new URL(q.url, 'http://x').pathname), f = resolve(WEB, '.' + (p.endsWith('/') ? p + 'index.html' : p));
  if (p === '/favicon.ico') { r.writeHead(204).end(); return; }
  if (!f.startsWith(WEB) || !existsSync(f) || statSync(f).isDirectory()) { r.writeHead(404).end(); return; }
  r.writeHead(200, {'content-type': MIME[extname(f)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(f));
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const ORIGIN = `http://127.0.0.1:${server.address().port}`;

const results = [];
const check = (name, ok, detail = '') => { results.push({name, ok: !!ok, detail}); console.log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail !== '' ? '  ' + (typeof detail === 'string' ? detail : JSON.stringify(detail)) : ''}`); };

const browser = await chromium.launch({args: ['--use-gl=swiftshader', '--enable-unsafe-swiftshader', '--autoplay-policy=no-user-gesture-required']});
const ctx = await browser.newContext({viewport: {width: 412, height: 915}, deviceScaleFactor: 1, hasTouch: true});
const page = await ctx.newPage();
const offOrigin = [], consoleErrors = [], downloads = [];
page.on('request', r => { const u = r.url(); if (!/^(data|blob):/.test(u) && !u.startsWith(ORIGIN + '/')) offOrigin.push(u); });
page.on('console', m => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 200)); });
page.on('pageerror', e => consoleErrors.push('pageerror: ' + String(e).slice(0, 200)));
page.on('download', d => downloads.push(d.suggestedFilename()));
const shot = name => page.screenshot({path: `${OUT}/${name}.png`});
const boot = async () => { await page.goto(ORIGIN + '/dev/gallery.html'); await page.waitForFunction(() => window.ready); };
const uframe = () => page.frames().find(f => f.url().includes('universe/index.html'));

await boot();
await page.evaluate(() => window.clearAll());

// ---- 1. store: save / list / get / remove
await page.evaluate(() => window.seed(3));            // photo, photo, video (i%5==2)
let items = await page.evaluate(async () => (await window.store.list()).map(i => ({id: i.id, kind: i.kind, w: i.w, h: i.h, durMs: i.durMs, thumb: i.thumbBlob?.size, blob: i.blob === undefined})));
check('store: save+list 3 items (2 photos, 1 video)', items.length === 3 && items.filter(i => i.kind === 'video').length === 1, items);
check('store: every item has a JPEG thumbnail and list() omits the blob', items.every(i => i.thumb > 100 && i.blob));
const g = await page.evaluate(async id => { const r = await window.store.get(id); return {kind: r.kind, size: r.blob.size, type: r.blob.type}; }, items[2].id);
check('store: get() returns the video Blob', g.kind === 'video' && g.size > 500 && g.type.startsWith('video/'), g);
await page.evaluate(id => window.store.remove(id), items[1].id);
check('store: remove', (await page.evaluate(async () => (await window.store.list()).length)) === 2);

// ---- 2. persistence across reload
await boot();
const after = await page.evaluate(async () => (await window.store.list()).map(i => i.id));
check('persistence: items survive reload', after.join() === [items[0].id, items[2].id].join(), after);

// ---- 3. album name (native rules)
const names = await page.evaluate(async () => {
  const s = window.store, out = {def: await s.getAlbumName()};
  for (const bad of ['', '   ', 'a/b', 'x'.repeat(41), '.hid', 'a..b', 'q?']) { try { await s.setAlbumName(bad); out[bad] = 'ACCEPTED'; } catch (e) { out[bad] = e.message; } }
  out.set = await s.setAlbumName('  My   Trip  '); return out;
});
check('album: default name', names.def === 'My Album', names.def);
check('album: invalid names rejected with native messages', ['', '   ', 'a/b', 'x'.repeat(41), '.hid', 'a..b', 'q?'].every(k => names[k] !== 'ACCEPTED') && names['x'.repeat(41)] === 'Max 40 characters', names);
check('album: trim + collapse spaces', names.set === 'My Trip');
await boot();
check('album: rename persists across reload', (await page.evaluate(() => window.store.getAlbumName())) === 'My Trip');

// ---- 4. slots stable after delete (UniverseSlots semantics)
await page.evaluate(async () => { await window.clearAll(); await window.seed(5, {videos: false}); });
const slotsA = await page.evaluate(async () => { const m = await window.store.slotMap(); return m.items.map(i => [i.id, m.slotOf(i.id)]); });
await page.evaluate(id => window.store.remove(id), slotsA[1][0]);                       // delete slot 2
await page.evaluate(async () => { await window.store.setAlbumName('Renamed'); await window.seed(1, {videos: false}); });
const slotsB = await page.evaluate(async () => { const m = await window.store.slotMap(); return {s: m.items.map(i => [i.id, m.slotOf(i.id)]), max: m.maxSlot}; });
const old = Object.fromEntries(slotsA), now = Object.fromEntries(slotsB.s);
check('slots: initial slots 1..5 in age order', slotsA.map(x => x[1]).join() === '1,2,3,4,5', slotsA);
check('slots: survivors keep their slot after delete + album rename', [0, 2, 3, 4].every(i => now[slotsA[i][0]] === slotsA[i][1]));
check('slots: deleted slot 2 stays reserved, new item gets max+1 = 6', !Object.values(now).includes(2) && Math.max(...Object.values(now)) === 6 && slotsB.max === 6, slotsB);

// ---- 5. gallery UI: chooser, grid, safe-area, viewer, share fallback, delete, rename
await page.evaluate(async () => { await window.clearAll(); await window.seed(8); });
await page.click('#open');
await page.waitForSelector('.lbfg-dialog');
await shot('chooser');
check('chooser: Album | Memory Universe', (await page.locator('.lbfg-opt').allTextContents()).join('|') === 'Album|Memory Universe|Cancel');
await page.locator('.lbfg-opt', {hasText: /^Album$/}).click();
await page.waitForSelector('.lbfg-cell');
await page.waitForTimeout(400);
await shot('album-grid');
check('album: 8 cells, 1-2 video markers', (await page.locator('.lbfg-cell').count()) === 8 && (await page.locator('.lbfg-play').count()) >= 1, await page.locator('.lbfg-count').textContent());
check('album: thumbnails loaded as object URLs', (await page.locator('.lbfg-cell img[src^="blob:"]').count()) === 8);
const sa = await page.evaluate(() => [...document.styleSheets].flatMap(s => [...s.cssRules]).map(r => r.cssText).join('\n'));
check('safe-area: overlay + viewer bar use env(safe-area-inset-top)', /\.lbfg\b[^}]*padding:[^}]*env\(safe-area-inset-top\)/.test(sa) && /\.lbfg-bar\b[^}]*top:\s*env\(safe-area-inset-top\)/.test(sa));
check('album: shows storage estimate', /Stored on this device/.test(await page.locator('.lbfg-store').textContent()), await page.locator('.lbfg-store').textContent());
// rename through the UI
await page.fill('.lbfg-name', 'Grid Test');
await page.getByRole('button', {name: 'Rename'}).click();
await page.waitForTimeout(200);
check('album UI: rename + toast', (await page.evaluate(() => window.store.getAlbumName())) === 'Grid Test' && /Album: Grid Test/.test(await page.locator('.lbfg-toast').textContent()));
await page.fill('.lbfg-name', 'bad/name'); await page.getByRole('button', {name: 'Rename'}).click(); await page.waitForTimeout(200);
check('album UI: invalid name shows native message and reverts', /No \//.test(await page.locator('.lbfg-toast').textContent()) && (await page.inputValue('.lbfg-name')) === 'Grid Test');
// viewer (first cell = newest)
await page.locator('.lbfg-cell:not(:has(.lbfg-play))').first().click();
await page.waitForSelector('.lbfg-viewer img, .lbfg-viewer video');
await shot('viewer-photo');
// share fallback: platforms without file share download via <a download>
await page.evaluate(() => { Object.defineProperty(navigator, 'canShare', {value: undefined, configurable: true}); Object.defineProperty(navigator, 'share', {value: undefined, configurable: true}); });
const dl = page.waitForEvent('download');
await page.getByRole('button', {name: 'Share'}).click();
const d1 = await dl;
check('share: fallback downloads the file (nothing uploaded)', /^Grid_Test-\d+\.jpg$/.test(d1.suggestedFilename()), d1.suggestedFilename());
// share with file support
await page.evaluate(() => { window.__shared = null; Object.defineProperty(navigator, 'canShare', {value: () => true, configurable: true}); Object.defineProperty(navigator, 'share', {value: async d => { window.__shared = d.files.map(f => [f.name, f.type, f.size]); }, configurable: true}); });
const nDl = downloads.length;
await page.getByRole('button', {name: 'Share'}).click(); await page.waitForTimeout(200);
const sh = await page.evaluate(() => window.__shared);
check('share: navigator.share({files}) used when canShare, no download', sh && sh.length === 1 && sh[0][2] > 100 && downloads.length === nDl, sh);
// delete flow
await page.getByRole('button', {name: 'Delete', exact: true}).click();
await page.waitForSelector('.lbfg-dialog');
await page.getByRole('button', {name: 'Cancel'}).click();
check('delete: cancel keeps item', (await page.evaluate(async () => (await window.store.list()).length)) === 8);
await page.getByRole('button', {name: 'Delete', exact: true}).click();
await page.locator('.lbfg-dialog').getByRole('button', {name: 'Delete', exact: true}).click();
await page.waitForFunction(() => !document.querySelector('.lbfg-viewer'));
await page.waitForTimeout(300);
check('delete: item removed and grid refreshed (7)', (await page.evaluate(async () => (await window.store.list()).length)) === 7 && (await page.locator('.lbfg-cell').count()) === 7);
// video viewer
await page.locator('.lbfg-cell:has(.lbfg-play)').first().click();
await page.waitForSelector('.lbfg-viewer video');
await page.waitForTimeout(500);
await shot('viewer-video');
check('viewer: video element plays', await page.evaluate(() => { const v = document.querySelector('.lbfg-viewer video'); return v.readyState >= 2 && v.videoWidth > 0; }));
await page.getByRole('button', {name: 'Close viewer'}).click();
await page.getByRole('button', {name: 'Close gallery'}).click();

// ---- 6. Memory Universe at 10 / 100 / 1000, thumbs budget, fps, tap -> viewer
for (const n of SIZES) {
  await boot();
  await page.evaluate(() => window.clearAll());
  const t0 = Date.now();
  await page.evaluate(n => window.seed(n), n);
  const seedMs = Date.now() - t0;
  await page.click('#uni');
  const f0 = await (async () => { for (let i = 0; i < 100; i++) { const f = uframe(); if (f) return f; await page.waitForTimeout(50); } })();
  await f0.waitForSelector('.mu-panel', {timeout: 30000});
  await page.waitForTimeout(1200);
  const imgs = () => f0.evaluate(() => document.querySelectorAll('img[src]').length);
  const R = {n, seedMs, panels: await f0.locator('.mu-panel').count()};
  R.imgsAtStart = await imgs();
  await shot(`n${n}-1-start`);
  // press-and-hold flight toward the past, sample img budget + fps
  await f0.evaluate(() => { window.__fr = []; const l = t => { window.__fr.push(t); requestAnimationFrame(l); }; requestAnimationFrame(l); });
  const top0 = await f0.evaluate(() => document.getElementById('viewport').scrollTop);
  await page.mouse.move(206, 160); await page.mouse.down();
  let maxImgs = 0, objUrlsOk = true;
  for (let i = 0; i < 10; i++) { await page.waitForTimeout(250); maxImgs = Math.max(maxImgs, await imgs()); if (i === 4) await shot(`n${n}-2-flight`); }
  await page.mouse.up();
  const top1 = await f0.evaluate(() => document.getElementById('viewport').scrollTop);
  const fr = await f0.evaluate(() => { const f = window.__fr, d = []; for (let i = 1; i < f.length; i++) d.push(f[i] - f[i - 1]); return {frames: f.length, fps: +(f.length / (d.reduce((a, b) => a + b, 0) / 1000)).toFixed(1), longestMs: Math.round(Math.max(...d))}; });
  await page.waitForTimeout(500); maxImgs = Math.max(maxImgs, await imgs());
  Object.assign(R, {flightMoved: top1 < top0, maxImgsWithSrc: maxImgs, ...fr, imgsSettled: await imgs(), srcAreBlob: await f0.evaluate(() => [...document.querySelectorAll('img[src]')].every(i => i.src.startsWith('blob:')))});
  // tap a panel -> viewer in the host page
  const tgt = await f0.evaluate(() => {
    const v = document.getElementById('viewport'), vr = v.getBoundingClientRect();
    const ps = [...document.querySelectorAll('.mu-panel')].map(p => ({r: p.getBoundingClientRect(), slot: p.dataset.slot})).filter(o => o.r.top > vr.top + 120 && o.r.bottom < vr.bottom - 80 && o.r.height > 20)
      .sort((a, b) => Math.abs(a.r.top + a.r.height / 2 - 457) - Math.abs(b.r.top + b.r.height / 2 - 457));
    const o = ps[0]; return o && {x: o.r.left + o.r.width / 2, y: o.r.top + o.r.height / 2};
  });
  await page.mouse.click(tgt.x, tgt.y);
  R.tapOpensViewer = !!(await page.waitForSelector('.lbfg-viewer img, .lbfg-viewer video', {timeout: 4000}).catch(() => null));
  if (R.tapOpensViewer) { await shot(`n${n}-3-viewer`); await page.getByRole('button', {name: 'Close viewer'}).click(); }
  console.log('universe', JSON.stringify(R));
  check(`universe ${n}: ${n} panels, flight moves, thumbs are blob URLs`, R.panels === n && R.flightMoved && R.srcAreBlob, {panels: R.panels, flightMoved: R.flightMoved});
  check(`universe ${n}: <=48 imgs with src (max ${R.maxImgsWithSrc}); fps readout ${R.fps} (longest frame ${R.longestMs} ms)`, R.maxImgsWithSrc <= 48 && R.maxImgsWithSrc > 0 && R.fps > 0);
  check(`universe ${n}: tap opens viewer`, R.tapOpensViewer);
  await page.keyboard.press('Escape'); // close universe
  await page.waitForTimeout(200);
  check(`universe ${n}: close removes iframe + window.LBF`, !uframe() && !(await page.evaluate(() => 'LBF' in window)));
}

// ---- 7. Gate E (needs ~30 items: videos at every 5th)
await boot();
await page.evaluate(async () => { await window.clearAll(); await window.seed(30); });
await page.click('#uni');
const uf = await (async () => { for (let i = 0; i < 100; i++) { const f = uframe(); if (f) return f; await page.waitForTimeout(50); } })();
await uf.waitForSelector('.mu-panel');
const playing = () => uf.evaluate(() => [...document.querySelectorAll('.mu-panel video')].filter(v => !v.paused && v.currentTime > 0).length);
const mounted = () => uf.evaluate(() => document.querySelectorAll('.mu-panel video').length);
const inView = () => uf.evaluate(() => { const vr = document.getElementById('viewport').getBoundingClientRect(); return [...document.querySelectorAll('.mu-panel video')].every(v => { const r = v.getBoundingClientRect(); return r.bottom > vr.top && r.top < vr.bottom; }); });
// dwell: stationary at the newest sector, video panels in view
await page.waitForTimeout(2000);
const dwellPlaying = await playing(); await shot('gateE-dwell');
const t1 = await uf.evaluate(() => [...document.querySelectorAll('.mu-panel video')].map(v => v.currentTime));
await page.waitForTimeout(700);
const t2 = await uf.evaluate(() => [...document.querySelectorAll('.mu-panel video')].map(v => v.currentTime));
check('gate E dwell: 1-2 in-view videos play after ~600 ms stationary (muted, looped, inline)', dwellPlaying >= 1 && dwellPlaying <= 2 && t2.some((t, i) => t !== t1[i]) && await uf.evaluate(() => [...document.querySelectorAll('.mu-panel video')].every(v => v.muted && v.loop && v.playsInline)), {dwellPlaying, t1, t2});
// hide app -> all paused/removed
await page.evaluate(() => { Object.defineProperty(document, 'hidden', {value: true, configurable: true}); document.dispatchEvent(new Event('visibilitychange')); });
await page.waitForTimeout(300);
check('gate E: app hidden -> no video playing', (await mounted()) === 0 && (await playing()) === 0);
await page.evaluate(() => { Object.defineProperty(document, 'hidden', {value: false, configurable: true}); document.dispatchEvent(new Event('visibilitychange')); });
// off-screen: hyperjump to the oldest sector, videos at the bottom must not play
await uf.click('#oldest'); await page.waitForTimeout(3200);
check('gate E: videos leave play when off-screen after a jump (all mounted ones in view, <=2)', (await inView()) && (await mounted()) <= 2, {mounted: await mounted()});
// approach: fly toward the future (finger below centre) and sample while scrolling
await uf.click('#home'); await page.waitForTimeout(500);
await uf.click('#oldest'); await page.waitForTimeout(3200); await page.waitForTimeout(900);
let maxPlay = 0, movingPlay = 0, sawMoving = false, lastTop = await uf.evaluate(() => document.getElementById('viewport').scrollTop);
await page.mouse.move(206, 780); await page.mouse.down();
for (let i = 0; i < 30; i++) {
  await page.waitForTimeout(180);
  const top = await uf.evaluate(() => document.getElementById('viewport').scrollTop), p = await playing(), m = await mounted();
  maxPlay = Math.max(maxPlay, m, p);
  if (Math.abs(top - lastTop) > 4) { sawMoving = true; movingPlay = Math.max(movingPlay, p); }
  lastTop = top;
  if (i === 14) await shot('gateE-approach');
}
await page.mouse.up();
check('gate E approach: video plays while flight approaches it, never more than 2 mounted/playing', sawMoving && movingPlay >= 1 && maxPlay <= 2, {sawMoving, movingPlay, maxPlay});
await page.keyboard.press('Escape');

// many videos in view at once: exactly 2 play (cap), the rest stay posters
await boot();
await page.evaluate(async () => { await window.clearAll(); await window.seed(20, {every: 1}); });
await page.click('#uni');
const um = await (async () => { for (let i = 0; i < 100; i++) { const f = uframe(); if (f) return f; await page.waitForTimeout(50); } })();
await um.waitForSelector('.mu-panel'); await page.waitForTimeout(2500);
const cap = await um.evaluate(() => { const vr = document.getElementById('viewport').getBoundingClientRect(); return {inViewVideoPanels: [...document.querySelectorAll('.mu-panel')].filter(p => { const r = p.getBoundingClientRect(); return r.bottom > vr.top && r.top < vr.bottom; }).length, mounted: document.querySelectorAll('.mu-panel video').length, playing: [...document.querySelectorAll('.mu-panel video')].filter(v => !v.paused && v.currentTime > 0).length}; });
await shot('gateE-cap2');
check('gate E cap: with many videos in view exactly 2 play', cap.inViewVideoPanels > 2 && cap.mounted === 2 && cap.playing === 2, cap);
await page.keyboard.press('Escape');

// ---- 8. quota error keeps existing items (simulated)
await boot();
await page.evaluate(async () => { await window.clearAll(); await window.seed(2, {videos: false}); });
const q = await page.evaluate(async () => {
  const orig = IDBObjectStore.prototype.add; let err = null;
  IDBObjectStore.prototype.add = function () { throw new DOMException('quota', 'QuotaExceededError'); };
  try { await window.seed(1, {videos: false}); } catch (e) { err = {code: e.code, msg: e.message}; }
  IDBObjectStore.prototype.add = orig;
  return {err, count: (await window.store.list()).length};
});
check('quota: clear message, existing items kept', q.err?.code === 'quota' && /Not enough storage/.test(q.err.msg) && q.count === 2, q);

// ---- global: origin + console
check('no request left the origin', offOrigin.length === 0, offOrigin);
check('no console errors', consoleErrors.length === 0, consoleErrors);

await browser.close(); server.close();
writeFileSync(`${OUT}/results.json`, JSON.stringify({origin: 'http://127.0.0.1:<port>', viewport: '412x915 touch', results}, null, 1));
const bad = results.filter(r => !r.ok);
console.log(bad.length ? `FAIL ${bad.length}/${results.length}: ${bad.map(b => b.name).join(' | ')}` : `ALL ${results.length} CHECKS PASS`);
process.exit(bad.length ? 1 : 0);

// APP e2e (integration): node tools/web/e2e/app.mjs
// The whole app with REAL modules (no stubs): render + store + gallery + hw + voice + SW. Serves a stamped copy of web/ (minus dev/) at /little-boyfriend/app/.
// Chromium (headless, swiftshader WebGL2), fake camera+mic, 412x915 touch. Evidence in docs/evidence/pwa/app/.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFileSync, existsSync, mkdirSync, cpSync, rmSync, writeFileSync, mkdtempSync } from 'node:fs';
import { resolve, extname, dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const here = dirname(fileURLToPath(import.meta.url));
const WEB = resolve(here, '../../../web'), OUT = resolve(here, '../../../docs/evidence/pwa/app');
const { chromium } = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, { recursive: true });

const SERVE = mkdtempSync(join(tmpdir(), 'lbf-app-'));
cpSync(WEB, SERVE, { recursive: true });
rmSync(join(SERVE, 'dev'), { recursive: true, force: true });
console.log(execFileSync(process.execPath, [resolve(here, '../stamp_version.mjs'), SERVE], { encoding: 'utf8' }).trim());
// test-only shaders (written AFTER stamping: not precached, not in dist)
writeFileSync(join(SERVE, 'materials/_e2e_bad.glsl'), 'varying vec2 vUv; void main() { this is not glsl }');

const MIME = { '.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.png': 'image/png', '.webp': 'image/webp', '.glsl': 'text/plain', '.txt': 'text/plain' };
const PREFIX = '/little-boyfriend/app/';
const server = createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  if (!u.pathname.startsWith(PREFIX)) { res.writeHead(404); return res.end('nope'); }
  const f = resolve(SERVE, u.pathname.slice(PREFIX.length) || 'index.html');
  if (!f.startsWith(SERVE) || !existsSync(f)) { res.writeHead(404); return res.end(); }
  res.writeHead(200, { 'content-type': MIME[extname(f)] || 'application/octet-stream', 'cache-control': 'no-cache' });
  res.end(readFileSync(f));
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const ORIGIN = `http://localhost:${server.address().port}`;
const URL0 = `${ORIGIN}${PREFIX}?test=1`;

let fails = 0, total = 0;
const ok = (name, cond, detail = '') => { total++; console.log(`${cond ? 'PASS' : 'FAIL'} ${name}${detail !== '' ? ': ' + detail : ''}`); if (!cond) fails++; };
const sleep = ms => new Promise(r => setTimeout(r, ms));

const browser = await chromium.launch({ headless: true, args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required'] });
const ctx = await browser.newContext({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 1, hasTouch: true, isMobile: true, permissions: ['camera', 'microphone'] });
await ctx.addInitScript(() => { window.__lbfNoReload = true; });
const allReq = [], errs = [];
ctx.on('request', r => allReq.push(r.url()));
const page = await ctx.newPage();
page.on('console', m => { if (m.type() === 'error') errs.push(m.text().slice(0, 240)); });
page.on('pageerror', e => errs.push('pageerror: ' + String(e).slice(0, 240)));
const ev = (fn, arg) => page.evaluate(fn, arg);
const shot = n => page.screenshot({ path: `${OUT}/${n}.png` });
const list = () => ev(async () => (await window.__lbf.store.list()).map(i => ({ id: i.id, kind: i.kind, w: i.w, h: i.h, durMs: i.durMs })));
const until = async (fn, ms = 20000) => { const t = Date.now(); while (Date.now() - t < ms) { if (await fn()) return true; await sleep(150); } return false; };
const stats = () => ev(() => window.__lbf.renderer.stats());
const boot = async () => {
  await page.waitForFunction(() => window.__lbf?.renderer && window.__lbf?.cam, null, { timeout: 30000 });
  await page.waitForFunction(() => window.__lbf.renderer.haveCam, null, { timeout: 20000 });
  await page.waitForFunction(() => window.__lbf.renderer.stats().presented > 8, null, { timeout: 30000 });
};
// canvas stats: std-dev of luma + a 16x16 thumbnail signature (to tell two renders apart)
const pix = () => ev(() => {
  const c = window.__lbf.renderer.outputCanvas, t = document.createElement('canvas'); t.width = 48; t.height = 85;
  const x = t.getContext('2d', { willReadFrequently: true }); x.drawImage(c, 0, 0, 48, 85);
  const d = x.getImageData(0, 0, 48, 85).data; let s = 0, s2 = 0; const n = d.length / 4;
  for (let i = 0; i < d.length; i += 4) { const l = d[i] * .3 + d[i + 1] * .59 + d[i + 2] * .11; s += l; s2 += l * l; }
  const m = s / n; return { std: Math.sqrt(Math.max(0, s2 / n - m * m)), mean: m, sig: Array.from(d) };
});
const diff = (a, b) => { let s = 0; for (let i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]); return s / a.length; };

// 1. boot -----------------------------------------------------------------------------------------------------------------
await page.goto(URL0);
await boot();
await sleep(1500);
ok('boot: no console errors', errs.length === 0, errs.join(' | '));
const cam = await ev(() => { const c = window.__lbf.cam, r = window.__lbf.renderer, t = c.stream.getVideoTracks()[0]; return { rs: c.video.readyState, w: c.video.videoWidth, track: t.readyState, src: r.source === c.video, haveCam: r.haveCam, canvas: [r.outputCanvas.width, r.outputCanvas.height] }; });
ok('camera live in the WebGL window (renderer source = the live <video>)', cam.rs >= 2 && cam.w > 0 && cam.track === 'live' && cam.src && cam.haveCam, JSON.stringify(cam));
const p0 = await pix(); await sleep(600); const p1 = await pix();
ok('window is non-blank and moving (live camera, not a test card)', p0.std > 12 && diff(p0.sig, p1.sig) > 0.05, `std ${p0.std.toFixed(1)}, frame-to-frame diff ${diff(p0.sig, p1.sig).toFixed(2)}`);
ok('no test-card banner while the camera is live', await ev(() => document.getElementById('testcard').hidden));
await shot('app-live');

// 2. reveal ---------------------------------------------------------------------------------------------------------------
const rv = await ev(() => new Promise(res => {
  const r = window.__lbf.renderer, seen = new Set(); const t0 = performance.now();
  const iv = setInterval(() => { seen.add(r.stats().reveal); if (r.stats().reveal === 'focused' || performance.now() - t0 > 40000) { clearInterval(iv); res([...seen]); } }, 100);
}));
ok('reveal runs after the camera is stable (scanning -> revealing -> focused)', rv.includes('focused'), rv.join('>'));
await shot('app-focused-dollhouse');

// 3. each frame selectable ------------------------------------------------------------------------------------------------
await page.click('#b-gear'); await page.click('#tabs >> text=Scene');
const FR = [['Birdhouse', 'birdhouse'], ['Mason jar', 'mason_jar'], ['Cardboard box', 'cardboard_box'], ['Pink dollhouse', 'dollhouse']];
const sigs = {};
for (const [label, id] of FR) {
  await page.click(`#panel >> text=${label}`);
  await page.waitForFunction(i => window.__lbf.renderer.fsGpu?.id === i && window.__lbf.renderer.stats().reveal === 'focused', id, { timeout: 40000 }).catch(() => {});
  await sleep(500);
  const st = await ev(() => ({ want: window.__lbf.renderer.frameWanted, gpu: window.__lbf.renderer.fsGpu?.id, reveal: window.__lbf.renderer.stats().reveal }));
  const px = await pix(); sigs[id] = px.sig;
  ok(`frame ${id} selectable: loaded + revealed + drawn`, st.want === id && st.gpu === id && st.reveal === 'focused' && px.std > 12, JSON.stringify(st) + ` std ${px.std.toFixed(1)}`);
  await shot(`app-frame-${id}`);
}
ok('frames look different from each other', diff(sigs.birdhouse, sigs.mason_jar) > 3 && diff(sigs.mason_jar, sigs.cardboard_box) > 3, `${diff(sigs.birdhouse, sigs.mason_jar).toFixed(1)} / ${diff(sigs.mason_jar, sigs.cardboard_box).toFixed(1)}`);
await page.click('#panel >> text=None (drawn)');
ok('frame None selectable', await ev(() => window.__lbf.renderer.frameWanted === null));
await page.click('#panel >> text=Pink dollhouse');
await page.waitForFunction(() => window.__lbf.renderer.stats().reveal === 'focused' && window.__lbf.renderer.fsGpu?.id === 'dollhouse', null, { timeout: 40000 }).catch(() => {});

// 4. tempo Extreme 8 Live -------------------------------------------------------------------------------------------------
await page.click('#tabs >> text=Motion'); await page.click('#panel >> text=Extreme 8 Live');
const t0s = await stats(); await sleep(5000); const t1s = await stats();
const mode = await ev(() => window.__lbf.renderer.tempoMode);
const up = (t1s.unique_poses - t0s.unique_poses) / 5;
ok('tempo Extreme 8 Live selected, ~8 unique poses/s while presenting far more frames', mode === 'Extreme 8 Live' && up >= 4 && up <= 10 && (t1s.presented - t0s.presented) / 5 > up * 1.5, `mode ${mode}, unique ${up.toFixed(1)}/s, presented ${((t1s.presented - t0s.presented) / 5).toFixed(1)}/s`);
await page.click('#panel >> text=Natural');
await page.click('#sheet-close');

// 5. photo -> gallery ------------------------------------------------------------------------------------------------------
await page.click('#b-photo');
await until(async () => (await list()).length >= 1);
let L = await list();
ok('photo saved to store (jpeg, window size)', L.length === 1 && L[0].kind === 'photo' && L[0].w > 100 && L[0].h > L[0].w, JSON.stringify(L));
await page.click('#b-gal'); await page.click('.lbfg-opt >> text=Album');
await page.waitForSelector('.lbfg-cell', { timeout: 10000 });
ok('photo appears in the Gallery album grid', (await page.locator('.lbfg-cell').count()) === 1);
await shot('app-gallery-1');
await page.click('[aria-label="Close gallery"]');
ok('gallery closes back to the camera', !(await page.isVisible('#overlay .lbfg')));

// 6. 3 s recording with audio ---------------------------------------------------------------------------------------------
await page.click('#b-rec'); await sleep(800);
const adaptiveDuring = await ev(() => window.__lbf.renderer.adaptive);
await sleep(3100);
await page.click('#b-rec');
await until(async () => (await list()).length >= 2);
L = await list();
const vid = L.find(i => i.kind === 'video');
const tracks = await ev(async () => {
  const it = (await window.__lbf.store.list()).find(i => i.kind === 'video'), rec = await window.__lbf.store.get(it.id);
  const buf = new Uint8Array(await rec.blob.arrayBuffer()), txt = new TextDecoder('latin1').decode(buf);
  return { size: rec.blob.size, type: rec.blob.type, video: /V_VP[89]|V_MPEG4|avc1/.test(txt), audio: /A_OPUS|mp4a|A_VORBIS/.test(txt), mime: window.__lbf.lastRec?.mime };
});
ok('3 s recording has VIDEO and AUDIO tracks', tracks.video && tracks.audio && tracks.size > 10000, JSON.stringify(tracks));
ok('recording duration saved is sane (2.9-4.5 s, from the recorder not the webm header)', vid && vid.durMs >= 2900 && vid.durMs <= 4500, `durMs ${vid?.durMs}`);
ok('adaptive quality frozen during recording, re-armed after', adaptiveDuring === false && (await ev(() => window.__lbf.renderer.adaptive)) === true, `during=${adaptiveDuring}`);
await page.click('#b-gal'); await page.click('.lbfg-opt >> text=Album');
await page.waitForSelector('.lbfg-cell');
ok('video appears in the Gallery (2 items, 1 with play badge)', (await page.locator('.lbfg-cell').count()) === 2 && (await page.locator('.lbfg-play').count()) === 1);
await shot('app-gallery-2');
await page.click('[aria-label="Close gallery"]');

// 7. persistence + Memory Universe ------------------------------------------------------------------------------------------
await page.reload(); await boot();
L = await list();
ok('gallery persists across reload', L.length === 2 && L.some(i => i.kind === 'photo') && L.some(i => i.kind === 'video'), JSON.stringify(L.map(i => i.kind)));
await page.click('#b-gal'); await page.click('.lbfg-opt >> text=Memory Universe');
await page.waitForSelector('iframe', { timeout: 10000 });
const uf = page.frames().find(f => f.url().includes('/universe/'));
await uf.waitForSelector('.mu-panel', { timeout: 20000 });
await sleep(2500);
const panels = await uf.locator('.mu-panel').count();
ok('Memory Universe opens with the saved items as panels', panels === 2, `panels ${panels}`);
await shot('app-universe');
await page.keyboard.press('Escape'); await sleep(400);
if (await page.isVisible('#overlay iframe')) await page.evaluate(() => document.querySelector('#overlay .lbfg-uni [aria-label*=lose]')?.click());
await page.waitForFunction(() => !document.querySelector('#overlay iframe'), null, { timeout: 5000 }).catch(() => {});
ok('Universe closes', !(await page.isVisible('#overlay iframe')));

// 8. Material Worlds ---------------------------------------------------------------------------------------------------------
const MATDIR = resolve(OUT, '../materials'); mkdirSync(MATDIR, { recursive: true });
const SHIP = ['anime_cel', 'graphite', 'soft_pixel', 'clay', 'felt', 'paper_cutout', 'printed_comic', 'gouache', 'crosshatch_ink', 'watercolor', 'stained_glass', 'cross_stitch', 'knit', 'toy_bricks', 'wax_crayon'], CAND = ['kuwahara_oil', 'mosaic_tiles', 'linocut'];
const mats = await ev(() => window.__lbf.renderer.listMaterials());
ok('registry from the lab commit: Original + 15 ship + 3 candidates', mats.length === 19 && mats[0].id === 'original' && SHIP.every(i => mats.find(m => m.id === i)?.status === 'ship') && CAND.every(i => mats.find(m => m.id === i)?.status === 'candidate'), mats.map(m => m.id + ':' + m.status).join(' '));
await page.click('#b-gear'); await page.click('#tabs >> text=Scene');
const shownBtns = await page.locator('#panel .btn').allTextContents();
ok('settings Material item: Original + the 15 ship looks (no lab entries without ?lab=1)', ['Original', 'Anime', 'Pencil', 'Soft Pixel', 'Paper Cutout', 'Claymation', 'Stained Glass', 'Toy Bricks', 'Crayon'].every(n => shownBtns.some(t => t.replace('✓ ', '') === n)) && !shownBtns.some(t => t.includes('(lab)') || /Kuwahara|Mosaic|Linocut/.test(t)), shownBtns.join(' | '));
await page.click('#panel >> text=Anime');
await until(async () => (await stats()).material === 'anime_cel', 15000);
ok('choosing Anime in settings persists the id and activates it', (await ev(() => JSON.parse(localStorage.getItem('lbf.prefs')).material)) === 'anime_cel' && (await stats()).material === 'anime_cel');
await page.click('#sheet-close');
await ev(() => { const r = window.__lbf.renderer; r.setQuality('low'); r.setTempo('Exp 8'); r.setMaterial('original'); });
await sleep(800);

// every material compiles in WebGL2 and runs once per unique pose inside the dollhouse frame
const shots = [];
for (const m of mats.filter(m => m.id !== 'original')) {
  const m0 = await stats();
  const ret = await ev(id => window.__lbf.renderer.setMaterial(id), m.id);
  await sleep(2500);
  const m1 = await stats();
  const ex = m1.material_executions - m0.material_executions, poses = m1.unique_poses - m0.unique_poses, sws = m1.material_switches - m0.material_switches, presented = m1.presented - m0.presented;
  const url = await ev(() => { const r = window.__lbf.renderer; r.frame(performance.now(), true); return r.outputCanvas.toDataURL('image/png'); });
  const lum = await pix();
  writeFileSync(`${MATDIR}/${m.id}.png`, Buffer.from(url.split(',')[1], 'base64')); shots.push({ id: m.id, name: m.name, url });
  ok(`material ${m.id} (${m.status}): compiles, runs in dollhouse + Exp 8, executions <= unique poses + switches`, ret === m.id && m1.material === m.id && m1.material_status === '' && ex > 0 && ex <= poses + sws && ex <= presented && lum.std > 8, `exec ${ex}, poses ${poses}, switches ${sws}, presented ${presented}, std ${lum.std.toFixed(0)}`);
}
const contact = await ev(async list => {
  const cols = 4, cw = 270, ch = 480 + 24, rows = Math.ceil(list.length / cols), c = document.createElement('canvas'); c.width = cols * cw; c.height = rows * ch;
  const x = c.getContext('2d'); x.fillStyle = '#111'; x.fillRect(0, 0, c.width, c.height); x.font = '16px sans-serif'; x.fillStyle = '#fff';
  for (const [i, m] of list.entries()) { const img = new Image(); img.src = m.url; await img.decode(); const gx = (i % cols) * cw, gy = Math.floor(i / cols) * ch; x.drawImage(img, gx, gy + 24, cw, 480); x.fillText(m.id, gx + 6, gy + 17); }
  return c.toDataURL('image/png');
}, shots);
writeFileSync(`${MATDIR}/contact.png`, Buffer.from(contact.split(',')[1], 'base64'));
ok('contact image of all materials written', shots.length === SHIP.length + CAND.length, `${MATDIR}/contact.png`);

// failure paths: missing file, real GLSL compile error, unknown id -> Original, never black
const fail = await ev(async () => {
  const r = window.__lbf.renderer;
  r.matReg.materials.push({ id: 'e2e_missing', name: 'Missing', status: 'candidate', passes: [{ frag: 'nope.glsl' }] }, { id: 'e2e_bad', name: 'Bad', status: 'candidate', passes: [{ frag: '_e2e_bad.glsl' }] });
  const out = [];
  for (const id of ['e2e_missing', 'e2e_bad', 'does_not_exist']) {
    const ret = await r.setMaterial(id); await new Promise(res => setTimeout(res, 400));
    const t = document.createElement('canvas'); t.width = 48; t.height = 85; const x = t.getContext('2d'); x.drawImage(r.outputCanvas, 0, 0, 48, 85);
    const d = x.getImageData(0, 0, 48, 85).data; let s = 0; for (let i = 0; i < d.length; i += 4) s += d[i] + d[i + 1] + d[i + 2];
    out.push({ id, ret, active: r.stats().material, status: r.stats().material_status, disabled: r.listMaterials().find(m => m.id === id)?.disabled, meanLuma: s / (d.length / 4) / 3 });
  }
  r.matReg.materials.length -= 2;
  return out;
});
ok('compile/load failure or unknown id -> Original stays, picture never black', fail.every(f => f.ret === 'original' && f.active === 'original' && f.meanLuma > 20) && fail[0].disabled && fail[1].disabled && fail[1].status.includes('disabled'), JSON.stringify(fail.map(f => [f.id, f.ret, f.status.slice(0, 60)])));

// switching back to Original is an exact bypass; the material changes the picture (same pose, grain off)
const exact = await ev(async () => {
  const r = window.__lbf.renderer, c = r.outputCanvas;
  r.setLook({ grain: 0 }); r.setTempo('Natural');
  const grab = () => { r.frame(performance.now(), true); const t = document.createElement('canvas'); t.width = 135; t.height = 240; const x = t.getContext('2d', { willReadFrequently: true }); x.drawImage(c, 0, 0, 135, 240); return Array.from(x.getImageData(0, 0, 135, 240).data); };
  await r.setMaterial('original'); grab();
  const a0 = grab(); await r.setMaterial('graphite'); const a1 = grab(); await r.setMaterial('original'); const a2 = grab();
  const d = (p, q) => { let s = 0, mx = 0; for (let i = 0; i < p.length; i++) { const e = Math.abs(p[i] - q[i]); s += e; if (e > mx) mx = e; } return { mean: s / p.length, max: mx }; };
  return { origVsMat: d(a0, a1), origVsOrig: d(a0, a2) };
});
ok('Pencil changes the picture; back to Original is an exact bypass (0 diff)', exact.origVsMat.mean > 3 && exact.origVsOrig.max === 0, JSON.stringify(exact));
const e0 = (await stats()).material_executions; await sleep(1500); const e1 = await stats();
ok('Original: no material pass runs at all', e1.material === 'original' && e1.material_executions === e0, `${e0} -> ${e1.material_executions}`);

// Pencil (4 passes, alpha feature layer in pass 3): the final material texture and the picture inside the aperture are fully opaque
const op = await ev(async () => {
  const r = window.__lbf.renderer, gl = r.gl;
  r.setTempo('Natural'); await r.setMaterial('graphite'); r.frame(performance.now(), true);
  const m = r.matActive, last = m.passes[m.passes.length - 1].target, mid = m.passes[2].target;
  const readA = t => { const w = t.w, h = t.h, b = new Uint8Array(w * h * 4); gl.bindFramebuffer(gl.FRAMEBUFFER, t.fbo); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, b); let mn = 255, mx = 0; for (let i = 3; i < b.length; i += 4) { if (b[i] < mn) mn = b[i]; if (b[i] > mx) mx = b[i]; } return [mn, mx]; };
  const lastA = readA(last), midA = readA(mid);
  // composited output: canvas alpha (alpha:false context) and a pixel check that nothing in the aperture shows the clear colour / frame background
  const c = r.outputCanvas, t = document.createElement('canvas'); t.width = 120; t.height = 213; const x = t.getContext('2d', { willReadFrequently: true }); x.fillStyle = '#ff00ff'; x.fillRect(0, 0, 120, 213); x.drawImage(c, 0, 0, 120, 213);
  const d = x.getImageData(36, 70, 48, 80).data; let magenta = 0; for (let i = 0; i < d.length; i += 4) if (d[i] > 200 && d[i + 1] < 60 && d[i + 2] > 200) magenta++;
  gl.bindFramebuffer(gl.FRAMEBUFFER, null);
  return { passes: m.passes.length, finalAlpha: lastA, pass3Alpha: midA, seeThroughPx: magenta, aperturePx: d.length / 4 };
});
ok('Pencil has 4 passes; its alpha feature layer is real (pass 3) but the final texture and the aperture are fully opaque', op.passes === 4 && op.finalAlpha[0] === 255 && op.pass3Alpha[1] > op.pass3Alpha[0] && op.seeThroughPx === 0, JSON.stringify(op));
await ev(() => window.__lbf.renderer.setMaterial('original'));

// photo with Anime: filtered inside the aperture, frame art outside it untouched
const ph = await ev(async () => {
  const r = window.__lbf.renderer, fx = r.fx.frames.find(f => f.id === 'dollhouse'), a = fx.aperture, vw = fx.neutral.u1 - fx.neutral.u0, vh = 1 / 1.04;
  const gi = r.Look.idx('grain'), g0 = r.lookValues[gi];
  r.setLook({ grain: 0 }); r.setTempo('Natural');
  const px = async blob => { const bmp = await createImageBitmap(blob), c = document.createElement('canvas'); c.width = bmp.width; c.height = bmp.height; const x = c.getContext('2d', { willReadFrequently: true }); x.drawImage(bmp, 0, 0); return { w: bmp.width, h: bmp.height, d: x.getImageData(0, 0, bmp.width, bmp.height).data }; };
  await r.setMaterial('original'); const A = await px(await r.photo());
  await r.setMaterial('anime_cel'); const B = await px(await r.photo());
  const ax = 0.5 + (a.cx - (fx.neutral.u0 + fx.neutral.u1) / 2) / vw, ay = 1 - (0.5 + (a.cy - 0.5) / vh), rx = a.rx / vw, ry = a.ry / vh;
  let inS = 0, inN = 0, outS = 0, outN = 0;
  for (let y = 0; y < A.h; y += 2) for (let x = 0; x < A.w; x += 2) {
    const e = ((x / A.w - ax) / (rx * 1.2)) ** 2 + ((y / A.h - ay) / (ry * 1.2)) ** 2, i = (y * A.w + x) * 4;
    const diff = (Math.abs(A.d[i] - B.d[i]) + Math.abs(A.d[i + 1] - B.d[i + 1]) + Math.abs(A.d[i + 2] - B.d[i + 2])) / 3;
    if (e < 0.7) { inS += diff; inN++; } else if (e > 1) { outS += diff; outN++; }
  }
  r.setLook({ grain: g0 }); await r.setMaterial('original');
  return { inside: inS / inN, outside: outS / outN, outsidePx: outN, w: A.w, h: A.h };
});
ok('photo with Anime: filtered inside the aperture, frame art outside it unchanged', ph.inside > 4 && ph.outside < 1.5 && ph.outsidePx > 100, JSON.stringify(ph));
await ev(() => window.__lbf.renderer.setTempo('Natural'));
// the same through the UI: Anime on -> Photo button -> saved to the gallery
await ev(() => window.__lbf.renderer.setMaterial('anime_cel')); await sleep(500);
const nBefore = (await list()).length;
await page.click('#b-photo'); await until(async () => (await list()).length > nBefore);
ok('Photo button with Anime on saves to the gallery', (await list()).length === nBefore + 1);

// 3 s recording with Pencil on
await ev(() => window.__lbf.renderer.setMaterial('graphite')); await sleep(800);
const nV = (await list()).length;
await page.click('#b-rec'); await sleep(3100); await page.click('#b-rec');
await until(async () => (await list()).length > nV);
const pv = await ev(async () => {
  const items = (await window.__lbf.store.list()).filter(i => i.kind === 'video'), it = items[items.length - 1], rec = await window.__lbf.store.get(it.id);
  const txt = new TextDecoder('latin1').decode(new Uint8Array(await rec.blob.arrayBuffer()));
  return { size: rec.blob.size, durMs: it.durMs, video: /V_VP[89]|V_MPEG4|avc1/.test(txt), audio: /A_OPUS|mp4a|A_VORBIS/.test(txt), material: window.__lbf.renderer.stats().material };
});
ok('3 s recording with Pencil on has video + audio', pv.video && pv.audio && pv.size > 10000 && pv.durMs >= 2900 && pv.durMs <= 4500 && pv.material === 'graphite', JSON.stringify(pv));
await ev(() => window.__lbf.renderer.setMaterial('original'));

// ?lab=1 shows candidates (labelled), without it they stay hidden; a persisted hidden candidate falls back to Original
const lab = await ctx.newPage();
await lab.goto(URL0 + '&lab=1'); await lab.waitForFunction(n => window.__lbf?.renderer?.listMaterials().length === n, 1 + SHIP.length + CAND.length, { timeout: 30000 });
await lab.click('#b-gear'); await lab.click('#tabs >> text=Scene');
const labBtns = await lab.locator('#panel .btn').allTextContents();
ok('?lab=1: the candidates appear labelled "(lab)" next to the ship materials', labBtns.filter(t => t.includes('(lab)')).length === CAND.length && labBtns.some(t => t.includes('Mosaic (lab)')) && labBtns.some(t => t.replace('✓ ', '') === 'Pencil'), labBtns.join(' | '));
await lab.click('#panel >> text=Mosaic (lab)');
const labOn = await until(async () => (await lab.evaluate(() => window.__lbf.renderer.stats().material)) === 'mosaic_tiles', 20000);
ok('?lab=1: a candidate (Mosaic) can be selected and runs', labOn);
await lab.close();
await page.reload(); await boot();
ok('without ?lab=1 a persisted candidate id falls back to Original', (await stats()).material === 'original' && (await ev(() => window.__lbf.renderer.stats().material_status)) === '');
await page.click('#b-gear'); await page.click('#tabs >> text=Scene');
ok('no "(lab)" items in the normal settings list', (await page.locator('#panel .btn >> text=(lab)').count()) === 0);
await page.click('#sheet-close');
await ev(() => { const p = JSON.parse(localStorage.getItem('lbf.prefs')); p.material = 'graphite'; localStorage.setItem('lbf.prefs', JSON.stringify(p)); });
await page.reload(); await boot(); await until(async () => (await stats()).material === 'graphite');
ok('a persisted ship material (Pencil) is restored after reload', (await stats()).material === 'graphite');

// 9. service worker offline ------------------------------------------------------------------------------------------------
const swInfo = await ev(async () => { await navigator.serviceWorker.ready; const keys = await caches.keys(); const c = await caches.open(keys[0]); return { ctrl: !!navigator.serviceWorker.controller, keys, n: (await c.keys()).length, version: window.__lbf.swVersion() }; });
ok('service worker registered, stamped, precache populated', swInfo.ctrl && swInfo.keys.length === 1 && /^lbf-[0-9a-f]{12}$/.test(swInfo.keys[0]) && swInfo.n > 40, JSON.stringify(swInfo));
const needed = await ev(async () => { const keys = await caches.keys(), c = await caches.open(keys[0]), have = (await c.keys()).map(r => new URL(r.url).pathname.replace('/little-boyfriend/app/', '')); return have; });
const mustHave = ['index.html', 'app.mjs', 'app.css', 'render.mjs', 'tempo.mjs', 'depth.mjs', 'effects.v1.json', 'gen/shaders.mjs', 'frames/dollhouse/frame.webp', 'gallery.css', 'store.mjs', 'gallery.mjs', 'universe/index.html', 'materials/materials.json', 'materials/common.glsl', 'materials/anime_cel.glsl', 'materials/graphite.glsl', 'materials/textures/hatch_a.png', 'materials/textures/paper_tooth.png', 'manifest.webmanifest'];
ok('precache covers everything the app loads', mustHave.every(f => needed.includes(f)) && !needed.some(f => f.startsWith('dev/')), mustHave.filter(f => !needed.includes(f)).join(',') || 'complete, no dev/');
await page.reload(); await boot();   // now controlled by the SW
await ctx.setOffline(true);
errs.length = 0;
await page.reload();
await boot();
await sleep(1200);
const off2 = await ev(async () => ({ ctrl: !!navigator.serviceWorker.controller, online: navigator.onLine, gal: (await window.__lbf.store.list()).length, reveal: window.__lbf.renderer.stats().reveal }));
ok('offline reload boots from the SW cache: camera live, renderer running, gallery readable', off2.ctrl && !off2.online && off2.gal === 4 && (await pix()).std > 12, JSON.stringify(off2));
await until(async () => (await stats()).material === 'graphite');
ok('offline: Pencil material (shaders + textures from the precache) restored and running', (await stats()).material === 'graphite' && (await stats()).material_status === '' && (await pix()).std > 8, JSON.stringify(await stats()).slice(0, 200));
await page.click('#b-gal'); await page.click('.lbfg-opt >> text=Memory Universe');
const uf2 = page.frames().find(f => f.url().includes('/universe/')) || (await page.waitForEvent('framenavigated').then(() => page.frames().find(f => f.url().includes('/universe/'))));
await uf2.waitForSelector('.mu-panel', { timeout: 20000 });
ok('offline: Memory Universe (universe/**) loads from cache', (await uf2.locator('.mu-panel').count()) === 4);
await page.keyboard.press('Escape'); await sleep(300);
ok('offline: no console errors', errs.length === 0, errs.join(' | '));
await ctx.setOffline(false);

// 10. safe areas ------------------------------------------------------------------------------------------------------------
await page.evaluate(() => document.querySelector('#overlay iframe') && (document.getElementById('overlay').innerHTML = ''));
await page.evaluate(() => { document.getElementById('overlay').hidden = true; });
const geo = () => ev(() => { const r = id => document.querySelector(id).getBoundingClientRect(); const w = r('#win'), d = r('#rail'); return { winTop: w.top, winBottom: w.bottom, dockBottom: d.bottom, dockTop: d.top }; });
const g0 = await geo();
const st = await page.addStyleTag({ content: ':root{--o-it:47px;--o-ib:34px}' });
await ev(() => window.dispatchEvent(new Event('resize'))); await sleep(300);
const g1 = await geo();
ok('safe-area insets respected by the real app (window below top inset, dock above bottom inset)', g1.winTop >= 62 - 0.5 && g1.dockBottom <= 915 - 34 + 0.5 && g1.dockTop >= g1.winBottom + 14, `winTop ${g0.winTop.toFixed(0)} -> ${g1.winTop.toFixed(0)}, dockBottom ${g1.dockBottom.toFixed(0)}`);
await shot('app-safe-area'); await st.evaluate(n => n.remove());

// 11. network + console ---------------------------------------------------------------------------------------------------
const off3 = allReq.filter(u => !/^(blob:|data:)/.test(u) && !u.startsWith(ORIGIN));
ok('no request left the origin', off3.length === 0, `${allReq.length} requests, off-origin: ${off3.join(', ') || 'none'}`);
ok('no request outside /little-boyfriend/app/', allReq.filter(u => u.startsWith(ORIGIN) && !u.startsWith(ORIGIN + PREFIX)).length === 0);

await browser.close(); server.close(); rmSync(SERVE, { recursive: true, force: true });
console.log(fails ? `\n${fails} FAILED of ${total}` : `\nALL PASSED: ${total}/${total}`);
process.exit(fails ? 1 : 0);

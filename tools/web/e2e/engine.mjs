// Playwright e2e for the ENGINE lane (web/render.mjs). Headless Chromium + SwiftShader is NOT a phone: it proves correctness, not speed.
//   node tools/web/e2e/engine.mjs            (reuses D:/Repos/myr5-e2e node_modules, like tools/universe-harness/run.mjs)
// Proves: shaders compile+link, each frame renders non-blank, reveal animation runs, Extreme 8 Live holds then catches up,
// photo() is a decodable 9:16 JPEG, no console errors, nothing leaves the origin. Writes docs/evidence/pwa/engine/*.
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync} from 'node:fs';
import {resolve, extname, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(here, '../../..');
const WEB = ROOT + '/web', DOCS = ROOT + '/docs';
const OUT = DOCS + '/evidence/pwa/engine';
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, {recursive: true});

const MIME = {'.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.json': 'application/json', '.png': 'image/png', '.webp': 'image/webp', '.css': 'text/css'};
const server = createServer((req, res) => {
  const u = decodeURIComponent(new URL(req.url, 'http://x').pathname);
  const f = resolve(u.startsWith('/docs/') ? ROOT + u : WEB + (u === '/' ? '/dev/engine.html' : u));
  if (!f.startsWith(ROOT) || !existsSync(f) || !statSync(f).isFile()) { res.writeHead(404); return res.end(); }
  res.writeHead(200, {'content-type': MIME[extname(f)] || 'application/octet-stream', 'cache-control': 'no-store'});
  res.end(readFileSync(f));
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const ORIGIN = `http://127.0.0.1:${server.address().port}`;

const results = []; let failed = 0;
const check = (name, ok, detail = '') => { results.push({name, ok, detail}); if (!ok) failed++; console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  ' + detail : ''}`); };

const browser = await chromium.launch({args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--ignore-gpu-blocklist', '--autoplay-policy=no-user-gesture-required']});
const ctx = await browser.newContext({viewport: {width: 412, height: 915}, deviceScaleFactor: 1, hasTouch: true, permissions: ['camera']});
const requests = [], offOrigin = [], consoleErrors = [];
await ctx.route('**/*', r => { const u = r.request().url(); if (!u.startsWith(ORIGIN + '/') && !u.startsWith('blob:') && !u.startsWith('data:')) { offOrigin.push(u); return r.abort(); } return r.fallback(); });
const newPage = async () => {
  const p = await ctx.newPage();
  p.on('request', r => { if (!r.url().startsWith('data:') && !r.url().startsWith('blob:')) requests.push(r.url()); });
  p.on('console', m => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 300)); else if (/LBF:/.test(m.text())) console.log('      [page] ' + m.text()); });
  p.on('pageerror', e => consoleErrors.push('pageerror: ' + String(e).slice(0, 300)));
  return p;
};
const open = async (qs = '') => { const p = await newPage(); await p.goto(`${ORIGIN}/dev/engine.html?${qs}`); await p.waitForFunction(() => window.__ready === true, null, {timeout: 20000}); return p; };
const png = async (p, name) => { const b64 = await p.evaluate(() => document.getElementById('out').toDataURL('image/png').split(',')[1]); const buf = Buffer.from(b64, 'base64'); writeFileSync(`${OUT}/${name}.png`, buf); return buf; };
/** mean luma, stddev, distinct-colour count of a 54x96 thumbnail */
const thumbStats = p => p.evaluate(() => {
  const c = document.getElementById('out'), t = document.createElement('canvas'); t.width = 54; t.height = 96;
  const x = t.getContext('2d'); x.drawImage(c, 0, 0, 54, 96); const d = x.getImageData(0, 0, 54, 96).data;
  let s = 0, s2 = 0; const set = new Set();
  for (let i = 0; i < d.length; i += 4) { const l = 0.2126 * d[i] + 0.7152 * d[i + 1] + 0.0722 * d[i + 2]; s += l; s2 += l * l; set.add((d[i] >> 4) << 8 | (d[i + 1] >> 4) << 4 | d[i + 2] >> 4); }
  const n = d.length / 4, m = s / n; return {mean: m, std: Math.sqrt(Math.max(0, s2 / n - m * m)), colours: set.size};
});
const waitFrames = (p, n = 3) => p.evaluate(n => new Promise(r => { let k = 0; const f = () => (++k >= n ? r() : requestAnimationFrame(f)); requestAnimationFrame(f); }), n);

// ------------------------------------------------------------ 0. parity gate (also run standalone)
{
  const {execFileSync} = await import('node:child_process');
  let ok = true, out = '';
  try { out = execFileSync(process.execPath, [ROOT + '/tools/web/check_parity.mjs'], {encoding: 'utf8'}); } catch (e) { ok = false; out = String(e.stdout || e); }
  check('check_parity passes', ok, out.trim().split('\n').pop());
}

// ------------------------------------------------------------ 1. shaders compile + link, renderer builds
{
  const p = await open('adaptive=0&quality=low');
  const all = await p.evaluate(async () => (await import('/render.mjs')).compileAll());
  const bad = all.filter(a => !a.ok);
  check('all shaders compile + link', bad.length === 0 && all.length === 10, `${all.length} programs (${all.map(a => a.group + '.' + a.name).join(' ')})${bad.length ? ' BAD: ' + JSON.stringify(bad) : ''}`);
  const progs = await p.evaluate(() => window.__r.debug.programs);
  check('renderer programs linked', progs.length === 8, progs.join(', '));
  await p.close();
}

// ------------------------------------------------------------ 2. each frame renders non-blank; reveal animation runs
const FRAMES = ['dollhouse', 'birdhouse', 'mason_jar', 'cardboard_box'];
const finalHash = {};
for (const id of FRAMES) {
  const p = await open(`frame=${id}&adaptive=0&quality=low`);
  await p.waitForFunction(() => window.__r.debug.glass.frameReady, null, {timeout: 20000});
  await p.waitForTimeout(300);
  const frosted = await thumbStats(p);                      // before reveal(): frosted, frame at its start scale
  const frostedBuf = await png(p, `${id}_0_frosted`);
  // reveal animation: sample the output during the timeline
  const trace = await p.evaluate(() => new Promise(res => {
    const r = window.__r, c = document.getElementById('out'), t = document.createElement('canvas'); t.width = 54; t.height = 96;
    const x = t.getContext('2d'); const samples = []; let t0 = null;
    r.reveal();
    const f = now => {
      if (r.stats().reveal === 'revealing' && t0 === null) t0 = now;
      x.drawImage(c, 0, 0, 54, 96);
      samples.push({ms: t0 === null ? -1 : Math.round(now - t0), state: r.stats().reveal, d: Array.from(x.getImageData(0, 0, 54, 96).data)});
      if (samples.length > 400 || (t0 !== null && now - t0 > 1800)) return res(samples);
      requestAnimationFrame(f);
    };
    requestAnimationFrame(f);
  }));
  const last = trace[trace.length - 1].d;
  const dist = s => { let a = 0; for (let i = 0; i < last.length; i += 4) a += Math.abs(s.d[i] - last[i]) + Math.abs(s.d[i + 1] - last[i + 1]) + Math.abs(s.d[i + 2] - last[i + 2]); return a / (last.length / 4 * 3); };
  const early = trace.find(s => s.ms >= 0), mid = trace.find(s => s.ms >= 400), late = trace.filter(s => s.ms >= 1200).pop();
  const dE = early ? dist(early) : 0, dM = mid ? dist(mid) : 0, dL = late ? dist(late) : 99;
  check(`${id}: reveal animation runs (state scanning->revealing->focused, image converges)`, early && dE > 3 && dE > dM && dM > dL && trace[trace.length - 1].state === 'focused', `meanAbsDiffToFinal early=${dE.toFixed(1)} 400ms=${dM.toFixed(1)} 1200ms=${dL.toFixed(2)} samples=${trace.length} final=${trace[trace.length - 1].state}`);
  await p.waitForTimeout(300);
  const st = await thumbStats(p);
  const buf = await png(p, `${id}_1_revealed`);
  finalHash[id] = buf.length;
  check(`${id}: renders non-blank`, st.std > 12 && st.colours > 30 && Math.abs(st.mean - frosted.mean) > 0.5, `std=${st.std.toFixed(1)} mean=${st.mean.toFixed(1)} colours=${st.colours} (frosted mean=${frosted.mean.toFixed(1)} std=${frosted.std.toFixed(1)}) png=${buf.length}B vs frosted ${frostedBuf.length}B`);
  // filmstrip for the evidence folder: 0/150/300/500/950 ms
  const picks = [0, 150, 300, 500, 950].map(ms => trace.reduce((b, s) => (s.ms >= 0 && Math.abs(s.ms - ms) < Math.abs(b.ms - ms) ? s : b), trace.find(s => s.ms >= 0)));
  await p.close();
}
check('frame renders differ between frame ids', new Set(Object.values(finalHash)).size === FRAMES.length, JSON.stringify(finalHash));

// ------------------------------------------------------------ 2b. reveal filmstrip evidence (deterministic: manual frame clock), 0/150/300/500/950 ms
for (const id of FRAMES) {
  const p = await open('manual=1&adaptive=0&quality=balanced');
  const strip = await p.evaluate(async id => {
    const r = window.__r, c = document.getElementById('out');
    r.setFrame(id); for (let i = 0; i < 300 && !r.debug.glass.frameReady; i++) await new Promise(x => setTimeout(x, 50));
    let t = 1000; for (let i = 0; i < 10; i++) { r.frame(t); t += 33; }
    r.reveal(); const t0 = t; const W = 270, H = 480, sh = document.createElement('canvas'); sh.width = W * 6; sh.height = H; const x = sh.getContext('2d');
    r.frame(t0); x.drawImage(c, 0, 0, W, H);
    [0, 150, 300, 500, 950].forEach((ms, i) => { for (let k = 0; k < 5; k++) { r.frame(t0 + ms - 30 + k * 7.5); } x.drawImage(c, i * W, 0, W, H); });
    for (let k = 0; k < 3; k++) r.frame(t0 + 1400 + k * 33); x.drawImage(c, 5 * W, 0, W, H);
    x.font = '14px sans-serif'; x.fillStyle = '#0f0'; ['0 ms', '150', '300', '500', '950', 'focused'].forEach((l, i) => x.fillText(l, i * W + 6, 16));
    return {png: sh.toDataURL('image/png').split(',')[1], state: r.stats().reveal};
  }, id);
  writeFileSync(`${OUT}/${id}_reveal_strip.png`, Buffer.from(strip.png, 'base64'));
  check(`${id}: reveal filmstrip saved, ends focused`, strip.state === 'focused', `docs/evidence/pwa/engine/${id}_reveal_strip.png`);
  await p.close();
}

// ------------------------------------------------------------ 2c. pose: parallax moves the frame inside its reserve; beyond the hold zone the picture frosts
{
  const p = await open('manual=1&adaptive=0&quality=balanced');
  const r = await p.evaluate(async () => {
    const r = window.__r, c = document.getElementById('out'), t2 = document.createElement('canvas'); t2.width = 135; t2.height = 240; const x = t2.getContext('2d', {willReadFrequently: true});
    const img = new Image(); img.src = '/docs/fixtures/fixture-lb.png'; await img.decode(); r.setSource(img); r.setLook({preset: 'Strong Miniature', intensity: 0});   // still source: only the pose moves pixels
    r.setFrame('dollhouse'); for (let i = 0; i < 300 && !r.debug.glass.frameReady; i++) await new Promise(y => setTimeout(y, 50));
    let t = 1000; r.reveal(); for (let i = 0; i < 80; i++) { r.frame(t); t += 20; }
    const snap = () => { x.drawImage(c, 0, 0, 135, 240); return x.getImageData(0, 0, 135, 240).data.slice(); };
    const drive = (n, pose) => { for (let i = 0; i < n; i++) { if (pose !== undefined) r.setPose(pose, t); r.frame(t); t += 20; } };
    const deg = d => d * Math.PI / 180;
    drive(60, {yaw: 0, pitch: 0, roll: 0}); const A = snap(), relA = {...r.rel};
    drive(80, {yaw: deg(8), pitch: 0, roll: 0}); const B = snap(), relB = {...r.rel};
    drive(80, {yaw: deg(40), pitch: 0, roll: 0}); const C = snap(), relC = {...r.rel};
    drive(60, null); const D = snap();
    const sd = a => { let s = 0, s2 = 0, n = 0; for (let i = 0; i < a.length; i += 4) { const px = (i / 4) % 135, py = Math.trunc(i / 4 / 135); if (px < 45 || px > 90 || py < 85 || py > 155) continue; n++; const l = 0.2126 * a[i] + 0.7152 * a[i + 1] + 0.0722 * a[i + 2]; s += l; s2 += l * l; } const m = s / n; return Math.sqrt(s2 / n - m * m); };
    const diff = (a, b) => { let s = 0; for (let i = 0; i < a.length; i += 4) s += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]); return s / (a.length / 4 * 3); };
    return {relA, relB, relC, dAB: diff(A, B), stdA: sd(A), stdC: sd(C), dAD: diff(A, D), shift: [r.shiftX, r.shiftY]};
  });
  check('pose: lock at reveal, +8 deg yaw shifts the frame (parallax), +40 deg frosts the picture, null pose returns to rest', r.relB.yaw > 7.9 && r.relB.yaw < 8.1 && r.dAB > 1 && r.stdC < r.stdA * 0.85 && r.dAD < 1.5, JSON.stringify({relA: r.relA, relB: r.relB, tiltC: +r.relC.tilt.toFixed(1), diffA_B: +r.dAB.toFixed(2), stdA: +r.stdA.toFixed(1), stdC_frosted: +r.stdC.toFixed(1), diffA_afterNull: +r.dAD.toFixed(2)}));
  await p.close();
}

// ------------------------------------------------------------ 2d. WebGL context loss + restore: renderer rebuilds and keeps the frame
{
  const p = await open('adaptive=0&quality=balanced&frame=mason_jar&reveal=1&cam=fake');
  await p.waitForFunction(() => window.__r.stats().reveal === 'focused', null, {timeout: 20000});
  await p.evaluate(() => { const gl = window.__r.gl, e = gl.getExtension('WEBGL_lose_context'); window.__lose = e; e.loseContext(); });
  await p.waitForTimeout(300);
  await p.evaluate(() => window.__lose.restoreContext());
  await p.waitForFunction(() => window.__r.debug.glass.frameReady, null, {timeout: 20000});
  await waitFrames(p, 30);
  const st = await thumbStats(p), info = await p.evaluate(() => ({lost: window.__r.debug.lostCount, state: window.__r.stats().reveal}));
  check('webgl context loss + restore: renderer rebuilds, frame reloads, output non-blank', info.lost === 1 && st.std > 12 && st.colours > 30, `lost=${info.lost} reveal=${info.state} std=${st.std.toFixed(1)} colours=${st.colours}`);
  await p.close();
}

// ------------------------------------------------------------ 2e. material colours: recolour (CPU, MaterialColor) changes the frame, index 0 restores the original, per-frame palette sizes
{
  const p = await open('manual=1&adaptive=0&quality=balanced');
  const r = await p.evaluate(async () => {
    const r = window.__r, c = document.getElementById('out'), t2 = document.createElement('canvas'); t2.width = 135; t2.height = 240; const x = t2.getContext('2d', {willReadFrequently: true});
    const img = new Image(); img.src = '/docs/fixtures/fixture-lb.png'; await img.decode(); r.setSource(img); r.setLook({preset: 'Strong Miniature', intensity: 0});
    r.setFrame('dollhouse'); for (let i = 0; i < 300 && !r.debug.glass.frameReady; i++) await new Promise(y => setTimeout(y, 50));
    let t = 1000; r.reveal(); for (let i = 0; i < 90; i++) { r.frame(t); t += 20; }
    const snap = () => { for (let i = 0; i < 4; i++) { r.frame(t); t += 20; } x.drawImage(c, 0, 0, 135, 240); const d = x.getImageData(0, 0, 135, 240).data; let R = 0, G = 0, B = 0, n = 0; for (let i = 0; i < 135 * 25 * 4; i += 4) { R += d[i]; G += d[i + 1]; B += d[i + 2]; n++; } return {px: d.slice(), roof: [R / n, G / n, B / n]}; };   // top 25 rows = roof (plastic)
    const diff = (a, b) => { let s = 0; for (let i = 0; i < a.length; i += 4) s += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]); return s / (a.length / 4 * 3); };
    const waitMat = async () => { const before = r.fsGpu; for (let i = 0; i < 200 && r.fsGpu === before; i++) await new Promise(y => setTimeout(y, 50)); };
    const A = snap();
    const i1 = r.setMaterialColor(1); await waitMat(); const B = snap();
    const i0 = r.setMaterialColor(0); await waitMat(); const C = snap();
    const wrap = r.setMaterialColor(-1);   // wraps like MaterialColor.clamp (floorMod)
    return {i1, i0, wrap, dAB: diff(A.px, B.px), dAC: diff(A.px, C.px), roofA: A.roof, roofB: B.roof};
  });
  check('material colour: index 1 recolours the dollhouse plastic (pink -> teal), index 0 restores the original, index wraps', r.i1 === 1 && r.i0 === 0 && r.wrap === 5 && r.dAB > 8 && r.dAC < 1.5 && r.roofB[2] > r.roofB[0] && r.roofA[0] > r.roofA[2], JSON.stringify({diffOriginalToTeal: +r.dAB.toFixed(1), diffOriginalToRestored: +r.dAC.toFixed(2), roofRGB_original: r.roofA.map(Math.round), roofRGB_teal: r.roofB.map(Math.round), wrapIndex: r.wrap}));
  await p.close();
}

// ------------------------------------------------------------ 3. Extreme 8 Live: hold then 1.5x catch-up (pattern source has still stretches + sweeps)
{
  const p = await open('adaptive=0&quality=low&tempo=Extreme%208%20Live');
  await p.evaluate(() => window.__r.debug.setSize(270, 480));
  await p.waitForTimeout(11000);
  const L = await p.evaluate(() => ({u: window.__r.log.unique.slice(), info: window.__r.debug.ringInfo, stats: window.__r.stats(), lost: window.__r.debug.lostCount, tm: window.__r.tempoMode, have: window.__r.haveCam}));
  console.log('      tempo page state: ' + JSON.stringify({errs: consoleErrors.slice(-3), lost: L.lost, tm: L.tm, have: L.have, info: L.info, stats: L.stats}));
  const u = L.u.filter(e => e.state !== null);
  const rows = []; for (let i = 1; i < u.length; i++) rows.push({t: u[i].t, dt: u[i].t - u[i - 1].t, dsrc: u[i].src - u[i - 1].src, state: u[i].state});
  writeFileSync(`${OUT}/tempo_log.json`, JSON.stringify({uniqueCount: u.length, info: L.info, stats: L.stats, rows: rows.map(r => ({...r, t: +r.t.toFixed(3), dt: +r.dt.toFixed(3), dsrc: +r.dsrc.toFixed(3)}))}, null, 1));
  const span = u.length > 1 ? u[u.length - 1].t - u[0].t : 1;
  const rate = (u.length - 1) / span;
  const normal = rows.filter(r => r.state === 'NORMAL' && r.dt < 0.2);
  const holdGap = rows.filter(r => r.dt >= 0.28);
  const catchUp = rows.filter(r => r.state === 'CATCH_UP' && r.dt > 0.05 && r.dsrc / r.dt > 1.25);
  check('Extreme 8 Live: ~8 unique frames/s', rate > 6.5 && rate < 9.5, `${u.length} unique over ${span.toFixed(1)} s = ${rate.toFixed(2)}/s; normal steps dt=${avg(normal.map(r => r.dt)).toFixed(3)} dsrc=${avg(normal.map(r => r.dsrc)).toFixed(3)}`);
  check('Extreme 8 Live: anticipation hold (frozen >= 280 ms gap in unique frames)', L.info.events >= 1 && holdGap.length >= 1, `model hold events=${L.info.events}, gaps>=0.28s: ${holdGap.map(r => r.dt.toFixed(2)).join(', ') || 'none'}`);
  check('Extreme 8 Live: 1.5x catch-up after the hold (source time advances faster than wall time)', catchUp.length >= 1, `catch-up steps: ${catchUp.slice(0, 6).map(r => `dt=${r.dt.toFixed(3)} dsrc=${r.dsrc.toFixed(3)} x${(r.dsrc / r.dt).toFixed(2)}`).join(' | ') || 'none'}`);
  const seq = L.u.map(e => e.state).filter((s, i, a) => s && s !== a[i - 1]).join('>');
  console.log('      state sequence of unique frames: ' + seq);
  await p.close();
}
function avg(a) { return a.length ? a.reduce((x, y) => x + y, 0) / a.length : NaN; }

// ------------------------------------------------------------ 4. photo(): decodable 9:16 JPEG; real <video> path with the fake camera
{
  const p = await open('frame=dollhouse&reveal=1&adaptive=0&quality=balanced&cam=fake');
  await p.waitForFunction(() => window.__r.stats().reveal === 'focused', null, {timeout: 20000});
  await waitFrames(p, 5);
  const photo = await p.evaluate(async () => {
    const b = await window.__r.photo(); const u8 = new Uint8Array(await b.arrayBuffer());
    const bm = await createImageBitmap(b);
    return {type: b.type, size: b.size, head: Array.from(u8.slice(0, 3)), tail: Array.from(u8.slice(-2)), w: bm.width, h: bm.height};
  });
  check('photo(): decodable JPEG, 9:16 window', photo.type === 'image/jpeg' && photo.head.join() === '255,216,255' && photo.tail.join() === '255,217' && Math.abs(photo.w / photo.h - 9 / 16) < 0.005 && photo.size > 5000, JSON.stringify(photo));
  const real = await p.evaluate(() => { const v = document.getElementById('cam'); return {w: v.videoWidth, h: v.videoHeight, t: v.currentTime, st: window.__r.stats()}; });
  check('fake camera <video> drives the renderer (rVFC upload)', real.w > 0 && real.t > 0 && real.st.fps > 1, JSON.stringify({video: `${real.w}x${real.h}`, fps: +real.st.fps.toFixed(1), uniqueFps: +real.st.uniqueFps.toFixed(1)}));
  await png(p, 'fakecam_dollhouse');
  await p.screenshot({path: `${OUT}/harness_412x915.png`});
  // setters smoke: every setter runs, output stays valid
  const smoke = await p.evaluate(async () => {
    const r = window.__r, errs = [];
    const t = (n, f) => { try { f(); } catch (e) { errs.push(n + ': ' + e.message); } };
    t('look', () => r.setLook({preset: 'Extreme', intensity: 0.8, bw: true, grain: 2})); t('frame', () => r.setFrame('birdhouse')); t('mat', () => r.setMaterialColor(2));
    t('tempo', () => r.setTempo('Exp 8')); t('pose', () => { r.setPose({yaw: 0.1, pitch: -0.05, roll: 0}); r.setPose({yaw: 0.12, pitch: -0.04, roll: 0}); }); t('quality', () => r.setQuality('low'));
    t('tune', () => r.setFrameTune({hue: 40, sat: 1.3})); t('depth', () => r.setDepth({camStart: 1.3})); t('bypass', () => r.setBypass(true)); t('bypass off', () => r.setBypass(false));
    await new Promise(r => setTimeout(r, 1500));
    t('pose null', () => r.setPose(null)); t('dispose-safe frame', () => r.frame(performance.now()));
    return {errs, stats: r.stats()};
  });
  check('every setter runs without throwing', smoke.errs.length === 0, smoke.errs.join('; ') || JSON.stringify(smoke.stats));
  await p.close();
}

// ------------------------------------------------------------ 5. web vs native
// Reference = an independent, hand-wired single-step render of the Kotlin shaders (steady state, neutral look) in the style of
// tools/frame-zoom-render/render.js, but with PREMULTIPLIED frame uploads like Android (render.js uploads straight, which leaves
// pink RGB inside the alpha-0 aperture; docs/evidence/ms-depth shows that wash). Same fixture photo goes through web/render.mjs.
{
  const FIX = '/docs/fixtures/fixture-lb.png';
  const refFn = async ({id, FIX}) => {
    const {shaders: S} = await import('/gen/shaders.mjs');
    const fx = await (await fetch('/effects.v1.json')).json(), L = fx.frames.find(f => f.id === id);
    const W = 360, H = 640, cv = document.createElement('canvas'); cv.width = W; cv.height = H;
    const gl = cv.getContext('webgl2', {preserveDrawingBuffer: true});
    const prog = (v, f) => { const mk = (t, s) => { const x = gl.createShader(t); gl.shaderSource(x, s); gl.compileShader(x); if (!gl.getShaderParameter(x, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(x)); return x; };
      const p = gl.createProgram(); gl.attachShader(p, mk(gl.VERTEX_SHADER, v)); gl.attachShader(p, mk(gl.FRAGMENT_SHADER, f)); gl.bindAttribLocation(p, 0, 'aPosition'); gl.bindAttribLocation(p, 1, 'aTextureCoord'); gl.linkProgram(p); if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error('link'); return p; };
    const pc = prog(S.glass.VERT, S.glass.COMPOSE_FRAG), pf = prog(S.glass.VERT, S.glass.FINAL_FRAG), pb = prog(S.glass.VERT, S.glass.BLUR_FRAG);
    const vb = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, vb); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 16, 0); gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 2, gl.FLOAT, false, 16, 8);
    const load = async (u, o) => createImageBitmap(await (await fetch(u)).blob(), {colorSpaceConversion: 'none', ...o});
    const tex = (b, flip) => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, flip); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, b); for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v); return t; };
    const d = `/frames/${id}/`;
    const tl = tex(await load(FIX, {premultiplyAlpha: 'none', imageOrientation: 'flipY'}), false), ts = tex(await load(d + 'frame.webp', {premultiplyAlpha: 'premultiply'}), false), tb = tex(await load(d + 'blur.webp', {premultiplyAlpha: 'premultiply'}), false);
    const tm = tex(await load(d + 'mask.png', {premultiplyAlpha: 'none'}), false), tD = tex(await load(d + 'sdf.png', {premultiplyAlpha: 'none'}), false);
    const mk = (w, h) => { const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null); for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v); const f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); return {t, f, w, h}; };
    const cf = mk(W, H), lv = []; let lw = W, lh = H; for (let i = 0; i < 4; i++) { lw >>= 1; lh >>= 1; lv.push([mk(lw, lh), mk(lw, lh)]); }
    const u = (p, n) => gl.getUniformLocation(p, n), anc = (m, a) => a * (1 - 1 / m) + 0.5 / m;
    const fvx = L.neutral.u1 - L.neutral.u0, fvy = 1 / 1.04, fcx = (L.neutral.u0 + L.neutral.u1) / 2, ax = 0.5 + (L.aperture.cx - fcx) / fvx, ay = 0.5 + (L.aperture.cy - 0.5) / fvy;
    const apW = 2 * L.aperture.rx / fvx, apShort = Math.min(2 * L.aperture.rx, 2 * L.aperture.ry * L.h / L.w), capW = 0.03 * apShort, cover = 1 / (1 - 2 * 0.03 * 0.2 * apW);
    gl.useProgram(pc); gl.bindFramebuffer(gl.FRAMEBUFFER, cf.f); gl.viewport(0, 0, W, H);
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tl); gl.uniform1i(u(pc, 'uLive'), 0);
    gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, tl); gl.uniform1i(u(pc, 'uScene'), 1);
    gl.uniform1f(u(pc, 'uFrame'), 1); gl.uniform2f(u(pc, 'uC'), 0.5, 0.46); gl.uniform2f(u(pc, 'uCz'), anc(cover, ax), anc(cover, ay)); gl.uniform1f(u(pc, 'uS'), 0.6); gl.uniform1f(u(pc, 'uZ'), cover);
    gl.uniform1f(u(pc, 'uAspect'), W / H); gl.uniform1f(u(pc, 'uK'), 0.1); gl.uniform1f(u(pc, 'uR2Max'), 0.25 * (W / H) ** 2 + 0.25); gl.uniform1f(u(pc, 'uHas'), 0); gl.uniform2f(u(pc, 'uPar'), 0, 0); gl.uniform2f(u(pc, 'uCamSh'), 0, 0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    let src = cf.t; gl.useProgram(pb);
    for (const [a, b] of lv) { for (const [dst, tx, dx, dy] of [[a, src, 2 / a.w, 0], [b, a.t, 0, 2 / a.h]]) { gl.bindFramebuffer(gl.FRAMEBUFFER, dst.f); gl.viewport(0, 0, dst.w, dst.h); gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tx); gl.uniform1i(u(pb, 'uTex'), 0); gl.uniform2f(u(pb, 'uDir'), dx, dy); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); } src = b.t; }
    gl.useProgram(pf); gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.viewport(0, 0, W, H);
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, cf.t); gl.uniform1i(u(pf, 's0'), 0);
    lv.forEach(([a, b], k) => { gl.activeTexture(gl.TEXTURE1 + k); gl.bindTexture(gl.TEXTURE_2D, b.t); gl.uniform1i(u(pf, 's' + (k + 1)), 1 + k); });
    [[5, ts, 'fS'], [6, tb, 'fB'], [7, tm, 'fM'], [8, tD, 'fD']].forEach(([k, tx, n]) => { gl.activeTexture(gl.TEXTURE0 + k); gl.bindTexture(gl.TEXTURE_2D, tx); gl.uniform1i(u(pf, n), k); });
    gl.uniform1f(u(pf, 'uF'), 0); gl.uniform1f(u(pf, 'uD'), 0); gl.uniform1f(u(pf, 'uAspect'), W / H); gl.uniform1f(u(pf, 'uFr'), 1);
    gl.uniform2f(u(pf, 'uFc'), fcx, 0.5); gl.uniform2f(u(pf, 'uFv'), fvx, fvy); gl.uniform2f(u(pf, 'uFsh'), 0, 0); gl.uniform2f(u(pf, 'uZc'), 0.5, 0.5); gl.uniform1f(u(pf, 'uZ'), 1);
    gl.uniform4f(u(pf, 'uAp'), L.aperture.cx, L.aperture.cy, L.aperture.rx, L.aperture.ry); gl.uniform2f(u(pf, 'uBl'), 0.75, 0.2); gl.uniform4f(u(pf, 'uTint'), 0, 1, 0, 0);
    gl.uniform1f(u(pf, 'uDp'), 1); gl.uniform1f(u(pf, 'uWz'), 1); gl.uniform2f(u(pf, 'uWc'), 0.5, 0.5); gl.uniform2f(u(pf, 'uWsh'), 0, 0);
    gl.uniform4f(u(pf, 'uDa'), 0.07, 0.5 * 18 * (Math.min(W, H) / 720), 0.10, capW / apShort + 0.02); gl.uniform4f(u(pf, 'uDb'), 0.5, 0.045, 0.4, 0.20); gl.uniform4f(u(pf, 'uDc'), apShort, L.w / L.h, 1, Math.min(1, 6 * fvx / (0.016 * 720)));
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    return cv.toDataURL('image/png').split(',')[1];
  };
  const rows = [];
  for (const id of FRAMES) {
    const p = await open('adaptive=0&quality=low');
    const res = await p.evaluate(async ({id, FIX}) => {
      const r = window.__r;
      const img = new Image(); img.src = FIX; await img.decode();
      r.debug.setSize(360, 640);
      r.setSource(img); r.setLook({preset: 'Strong Miniature', intensity: 0}); r.setFrame(id);
      for (let i = 0; i < 200 && !r.debug.glass.frameReady; i++) await new Promise(x => setTimeout(x, 100));
      r.reveal();
      await new Promise(x => setTimeout(x, 2200));
      return {state: r.stats().reveal};
    }, {id, FIX});
    const web = await png(p, `${id}_web_neutral_360x640`);
    const refB64 = await p.evaluate(refFn, {id, FIX});
    writeFileSync(`${OUT}/${id}_reference_360x640.png`, Buffer.from(refB64, 'base64'));
    const cmp = await p.evaluate(async ({id, webB64, refB64}) => {
      const load = async src => { const i = new Image(); i.src = src; await i.decode(); return i; };
      const [w, n, ref, old] = await Promise.all([load('data:image/png;base64,' + webB64), load('data:image/png;base64,' + refB64), load(`/docs/evidence/frames/${id}_neutral_scene.png`), load(`/docs/evidence/ms-depth/${id}_t950.png`)]);
      const W = 360, H = 640, c = document.createElement('canvas'); c.width = W * 5; c.height = H; const x = c.getContext('2d', {willReadFrequently: true});
      x.fillStyle = '#000'; x.fillRect(0, 0, c.width, H);
      x.drawImage(ref, 0, 0, W, H); x.drawImage(old, W, 0, W, H); x.drawImage(n, W * 2, 0, W, H); x.drawImage(w, W * 3, 0, W, H);
      const a = x.getImageData(W * 2, 0, W, H).data, b = x.getImageData(W * 3, 0, W, H).data, dd = x.createImageData(W, H);
      let sum = 0, big = 0, cnt = 0, mx = 0;
      for (let i = 0; i < a.length; i += 4) {
        const d = (Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2])) / 3; sum += d; cnt++; if (d > 4) big++; if (d > mx) mx = d;
        const v = Math.min(255, d * 16); dd.data[i] = v; dd.data[i + 1] = v; dd.data[i + 2] = v; dd.data[i + 3] = 255;
      }
      x.putImageData(dd, W * 4, 0);
      x.font = '13px sans-serif'; x.fillStyle = '#0f0'; ['frames ref (neutral scene)', 'old ms-depth harness t950 (straight upload)', 'native shaders, hand-wired ref', 'web renderer (render.mjs)', 'abs diff x16 web vs ref'].forEach((t, i) => x.fillText(t, i * W + 6, 16));
      return {sheet: c.toDataURL('image/png').split(',')[1], meanAbsDiff: sum / cnt, pctOver4: 100 * big / cnt, max: mx};
    }, {id, webB64: web.toString('base64'), refB64});
    writeFileSync(`${OUT}/compare_${id}.png`, Buffer.from(cmp.sheet, 'base64'));
    rows.push({id, state: res.state, meanAbsDiff: +cmp.meanAbsDiff.toFixed(3), pctOver4: +cmp.pctOver4.toFixed(3), max: Math.round(cmp.max)});
    await p.close();
  }
  console.log('      web vs hand-wired native shaders (steady state, neutral look, same fixture):', JSON.stringify(rows));
  check('web render == hand-wired native-shader reference (mean abs diff < 1.5/255, <2% of pixels off by >4)', rows.every(r => r.state === 'focused' && r.meanAbsDiff < 1.5 && r.pctOver4 < 2), rows.map(r => `${r.id}: mean ${r.meanAbsDiff}, >4: ${r.pctOver4}%, max ${r.max}`).join('; '));
}

// ------------------------------------------------------------ 6. look/finish: grain + B&W + preset move pixels as expected
{
  const p = await open('adaptive=0&quality=balanced');
  const a = await thumbStats(p);
  await p.evaluate(() => window.__r.setLook({preset: 'Strong Miniature', bw: true})); await waitFrames(p, 20);
  const bw = await p.evaluate(() => { const c = document.getElementById('out'), t = document.createElement('canvas'); t.width = 54; t.height = 96; const x = t.getContext('2d'); x.drawImage(c, 0, 0, 54, 96); const d = x.getImageData(0, 0, 54, 96).data; let m = 0; for (let i = 0; i < d.length; i += 4) m = Math.max(m, Math.abs(d[i] - d[i + 1]), Math.abs(d[i + 1] - d[i + 2])); return m; });
  check('B&W look gives a grayscale picture', bw <= 3, `max channel spread ${bw}`);
  await p.evaluate(() => window.__r.setLook({bw: false, grain: 3})); await waitFrames(p, 10);
  const g1 = await png(p, 'look_grain3'); await waitFrames(p, 30);
  check('look presets/grain render', (await thumbStats(p)).std > 10, `std ${(await thumbStats(p)).std.toFixed(1)}`);
  await p.close();
}

// ------------------------------------------------------------ 7. adaptive quality: synthetic frame clock (the page loop is off with manual=1), so it is deterministic
{
  const p = await open('manual=1&quality=high');
  const r = await p.evaluate(async () => {
    const r = window.__r, log = () => r.log.states.filter(s => s.tier).map(s => s.tier + ':' + s.why);
    let t = 1000; const out = {};
    for (let i = 0; i < 200; i++) { r.frame(t); t += 40; }            // 25 fps: sustained misses
    out.afterSlow = {tier: r.stats().quality, steps: log()};
    for (let i = 0; i < 400; i++) { r.frame(t); t += 40; }
    out.afterMoreSlow = {tier: r.stats().quality, steps: log()};
    const cap = r.stats().quality;                                      // low tier is capped at 30 fps: a 60 Hz caller gets every other tick
    let drawn = 0; for (let i = 0; i < 120; i++) { if (r.frame(t)) drawn++; t += 1000 / 60; }
    out.lowDrawn = drawn;
    Object.assign(r.W.quality, {upGpuMs: 1e6, settleMs: 0, upAfterMs: 0, upSamples: 1, sampleEvery: 2});   // pretend the GPU has lots of headroom
    for (let i = 0; i < 100; i++) { r.frame(t); t += 1000 / 60; }
    out.afterHeadroom = {tier: r.stats().quality, steps: log()};
    return out;
  });
  check('adaptive quality: steps high -> balanced -> low on sustained misses', r.afterSlow.steps[0] === 'balanced:misses' && r.afterMoreSlow.tier === 'low' && r.afterMoreSlow.steps.join() === 'balanced:misses,low:misses', JSON.stringify({afterSlow: r.afterSlow, afterMoreSlow: r.afterMoreSlow}));
  check('adaptive quality: low tier caps the draw rate at 30 fps', r.lowDrawn >= 55 && r.lowDrawn <= 65, `${r.lowDrawn} of 120 ticks drawn at 60 Hz input`);
  check('adaptive quality: steps back up when there is headroom (up to the user ceiling)', r.afterHeadroom.tier === 'high', JSON.stringify(r.afterHeadroom));
  await p.close();
}

// ------------------------------------------------------------ 8. no errors, nothing off-origin
check('no console errors / page errors', consoleErrors.length === 0, consoleErrors.slice(0, 3).join(' | '));
check('no off-origin requests', offOrigin.length === 0 && requests.every(u => u.startsWith(ORIGIN + '/')), `${requests.length} requests, off-origin: ${offOrigin.length}`);

await browser.close(); server.close();
writeFileSync(`${OUT}/results.json`, JSON.stringify({date: new Date().toISOString(), results}, null, 1));
console.log(`\n${failed ? 'FAILED' : 'ALL PASSED'}: ${results.length - failed}/${results.length}`);
process.exit(failed ? 1 : 0);

// SHELL e2e: node tools/web/e2e/shell.mjs   (uses ?stubs=1 so it runs without ENGINE/GALLERY code)
// Chromium, fake camera+mic, 412x915 touch. Serves a stamped COPY of web/ under /little-boyfriend/app/.
import { createRequire } from 'node:module';
import { createServer } from 'node:http';
import { readFileSync, existsSync, mkdirSync, cpSync, rmSync, appendFileSync, mkdtempSync } from 'node:fs';
import { resolve, extname, dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const here = dirname(fileURLToPath(import.meta.url));
const WEB = resolve(here, '../../../web'), OUT = resolve(here, '../../../docs/evidence/pwa/shell');
const STAMP = resolve(here, '../stamp_version.mjs');
const { chromium } = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, { recursive: true });

const SERVE = mkdtempSync(join(tmpdir(), 'lbf-shell-'));
cpSync(WEB, SERVE, { recursive: true });
const stamp = () => execFileSync(process.execPath, [STAMP, SERVE, '--with-dev'], { encoding: 'utf8' }).trim();
console.log(stamp());

const MIME = { '.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.png': 'image/png', '.txt': 'text/plain' };
const PREFIX = '/little-boyfriend/app/';
const server = createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  if (!u.pathname.startsWith(PREFIX)) { res.writeHead(404); return res.end('nope'); }
  const rel = u.pathname.slice(PREFIX.length) || 'index.html';
  const f = resolve(SERVE, rel);
  if (!f.startsWith(SERVE) || !existsSync(f)) { res.writeHead(404); return res.end(); }
  res.writeHead(200, { 'content-type': MIME[extname(f)] || 'application/octet-stream', 'cache-control': 'no-cache' });
  res.end(readFileSync(f));
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const ORIGIN = `http://localhost:${server.address().port}`;
const URL0 = `${ORIGIN}${PREFIX}?stubs=1`;

let fails = 0;
const ok = (name, cond, detail = '') => { console.log(`${cond ? 'PASS' : 'FAIL'} ${name}${detail !== '' ? ': ' + detail : ''}`); if (!cond) fails++; };
const sleep = ms => new Promise(r => setTimeout(r, ms));

const browser = await chromium.launch({ headless: true, args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'] });
const ctx = await browser.newContext({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 2, hasTouch: true, isMobile: true, permissions: ['camera', 'microphone'] });
const allReq = [], errs = [];
ctx.on('request', r => allReq.push(r.url()));
const bad = [];
ctx.on('response', r => { if (r.status() >= 400) bad.push(r.status() + ' ' + r.url()); });
const page = await ctx.newPage();
page.on('console', m => { if (m.type() === 'error') errs.push(m.text().slice(0, 200)); });
page.on('pageerror', e => errs.push('pageerror: ' + String(e).slice(0, 200)));
const shot = (n, p = page) => p.screenshot({ path: `${OUT}/${n}.png` });
const ev = (fn, arg) => page.evaluate(fn, arg);
const prefs = () => ev(() => JSON.parse(localStorage.getItem('lbf.prefs') || '{}'));

// 1. load, camera live ---------------------------------------------------------------------------------------------------
await page.goto(URL0);
await page.waitForFunction(() => window.__lbf?.cam, null, { timeout: 15000 });
await sleep(800);
ok('load: no console errors so far', errs.length === 0, errs.join(' | '));
const camInfo = await ev(() => { const c = window.__lbf.cam, t = c.stream.getVideoTracks()[0]; return { rs: c.video.readyState, w: c.video.videoWidth, h: c.video.videoHeight, track: t.readyState, facing: c.facing }; });
ok('camera live', camInfo.rs >= 2 && camInfo.w > 0 && camInfo.track === 'live', JSON.stringify(camInfo));
const frames = await ev(() => window.__stub.calls.filter(c => c[0] === 'setSource').map(c => c[1]));
ok('renderer got the live <video> source', frames.includes(true), JSON.stringify(frames));
await shot('shell-default');

// 2. rail ----------------------------------------------------------------------------------------------------------------
const pm0 = await ev(() => getComputedStyle(document.getElementById('app')).getPropertyValue('--pm'));
await page.click('#b-frame');
const pm1 = await ev(() => getComputedStyle(document.getElementById('app')).getPropertyValue('--pm'));
ok('Frame cycles colour (persisted)', pm0 !== pm1 && (await prefs()).frameIdx === 1, `${pm0.trim()} -> ${pm1.trim()}`);
for (let i = 0; i < 4; i++) await page.click('#b-frame'); // idx 5 = hsl(180deg) teal/cyan
await shot('shell-frame-teal-cyan');
for (let i = 0; i < 4; i++) await page.click('#b-frame'); // wraps to 0 (9 steps)
ok('Frame wraps to default plum', (await prefs()).frameIdx === 0);
const lbl = () => ev(() => document.querySelector('#b-strip .lb').textContent);
const seq = [await lbl()]; await page.click('#b-strip'); seq.push(await lbl());
const tinted = await ev(() => getComputedStyle(document.getElementById('app')).getPropertyValue('--c0'));
await page.click('#b-strip'); seq.push(await lbl());
const off = await ev(() => document.getElementById('coach').classList.contains('stripoff'));
ok('Strip cycles COACH / TINTED / OFF (persisted)', seq.join('|') === 'Strip|Strip tint|Strip off' && off && (await prefs()).stripMode === 'OFF', seq.join('|'));
await shot('shell-strip-off');
await page.click('#b-strip');
ok('Strip returns to COACH purple', (await lbl()) === 'Strip' && /176, ?38, ?255/.test(await ev(() => getComputedStyle(document.getElementById('app')).getPropertyValue('--c0'))));
const anim = await ev(() => { const a = getComputedStyle(document.querySelector('.ch.t'), '::after'); return { name: a.animationName, dur: a.animationDuration, n: a.animationIterationCount }; });
ok('strip animation 9000 ms linear loop', anim.dur === '9s' && anim.n === 'infinite', JSON.stringify(anim));
const bolts = await ev(() => document.querySelectorAll('#bolts i').length);
ok('8 bolts, 4 channels', bolts === 8 && (await ev(() => document.querySelectorAll('.ch').length)) === 4);

await page.click('#b-photo');
await page.waitForFunction(() => window.__stub.saved.length >= 1);
const ph = await ev(() => { const s = window.__stub.saved[0]; return { kind: s.kind, w: s.w, h: s.h, size: s.size, type: s.type }; });
ok('Photo -> store.save called (jpeg blob)', ph.kind === 'photo' && ph.size > 2000 && ph.type === 'image/jpeg', JSON.stringify(ph));

// recording, raw mic
await page.click('#b-rec');
await sleep(3100);
const recLabel = await ev(() => document.querySelector('#b-rec .lb').textContent);
await shot('shell-recording');
await page.click('#b-rec');
await page.waitForFunction(() => window.__stub.saved.length >= 2, null, { timeout: 10000 });
const trackScan = () => ev(async () => {
  const s = window.__stub.saved[window.__stub.saved.length - 1], buf = new Uint8Array(await s.blob.arrayBuffer());
  const txt = new TextDecoder('latin1').decode(buf);
  return { kind: s.kind, size: s.size, durMs: s.durMs, type: s.type, video: /V_VP[89]|V_MPEG4|avc1/.test(txt), audio: /A_OPUS|mp4a|A_VORBIS/.test(txt), mime: window.__lbf.lastRec.mime };
});
const v1 = await trackScan();
ok('REC clock ticks', /^REC 0:0[2-4]$/.test(recLabel), recLabel);
ok('3 s recording -> blob with VIDEO and AUDIO track (raw mic)', v1.kind === 'video' && v1.size > 10000 && v1.durMs >= 2900 && v1.video && v1.audio, JSON.stringify(v1));
ok('record label resets', (await ev(() => document.querySelector('#b-rec .lb').textContent)) === 'Record');

// gallery
await page.click('#b-gal');
ok('Gallery opens (host overlay)', await page.isVisible('#overlay #stub-count'));
await page.click('#stub-close');
ok('Gallery closes', !(await page.isVisible('#overlay')));

// 3. settings ------------------------------------------------------------------------------------------------------------
await page.click('#b-gear');
const tabs = await ev(() => [...document.querySelectorAll('#tabs .btn')].map(b => b.textContent));
ok('gear opens settings with all tabs', tabs.join() === 'Look,Motion,Voice,Scene,Camera,Presets,Output,Diag', tabs.join());
await shot('shell-settings-look');
await page.click('#panel .tg input'); // B&W
ok('Look: B&W toggle reaches renderer', await ev(() => window.__stub.state.look?.bw === true));
await page.evaluate(() => { const i = document.querySelector('#panel input[type=range]'); i.value = 0.5; i.dispatchEvent(new Event('input')); });
ok('Look: intensity slider reaches renderer', await ev(() => window.__stub.state.look?.intensity === 0.5));
await page.click('#panel .tg input'); await page.evaluate(() => { const i = document.querySelector('#panel input[type=range]'); i.value = 1; i.dispatchEvent(new Event('input')); });
const grain = await ev(() => typeof window.__stub.state.look?.grain);
ok('Look: grain param present', grain === 'number');
await page.click('#tabs >> text=Motion');
await page.click('#panel >> text=Extreme 8 Live');
ok('Motion: tempo mode Extreme 8 Live reaches renderer', await ev(() => window.__stub.state.tempo === 'Extreme 8 Live'));
await page.click('#panel >> text=Natural');
await page.click('#tabs >> text=Scene');
await page.click('#panel >> text=Birdhouse');
ok('Scene: frame select', await ev(() => window.__stub.state.frame === 'birdhouse'));
await page.click('#panel >> text=/^Color:/');
ok('Scene: Color button cycles material colour', await ev(() => window.__stub.state.mat === 1));
await shot('shell-settings-scene');
await page.click('#tabs >> text=Presets'); await page.click('#panel >> text=Classic');
ok('Presets: Classic applies', await ev(() => window.__stub.state.look?.preset === 'Classic' && window.__stub.state.look?.cadence === 15));
await page.click('#tabs >> text=Presets'); await page.click('#panel >> text=Strong Miniature');
for (const t of ['Camera', 'Output', 'Diag']) { await page.click(`#tabs >> text=${t}`); ok(`tab ${t} renders`, (await ev(() => document.getElementById('panel').textContent.length)) > 20); }
ok('APK link visible in sheet', await page.isVisible('#sheetfoot a.apk') && (await page.getAttribute('#sheetfoot a.apk', 'href')) === '/games/lilboyfriend/');
await page.click('#install-link');
ok('install help text (desktop/Android branch)', (await ev(() => document.getElementById('install-text').textContent)).length > 20);
await page.click('#install-x');

// 4. voice on/off: real pitch measurement through the worklet -------------------------------------------------------------
await page.click('#tabs >> text=Voice');
await page.click('#panel >> text=Miniature Voice OFF');
await page.waitForFunction(() => window.__lbf.voice, null, { timeout: 15000 });
const vs = await ev(() => ({ failed: window.__lbf.voice.failed, lat: window.__lbf.voice.latencyMs, tracks: window.__lbf.voice.stream.getAudioTracks().length, err: window.__lbf.voice.error }));
ok('voice: Signalsmith worklet loaded', !vs.failed && vs.lat > 20 && vs.lat < 120 && vs.tracks === 1, JSON.stringify(vs));
const peak = (on) => ev(async on => {
  const v = window.__lbf.voice, ctx = v.ctx; await ctx.resume();
  if (!window.__t) {
    v.srcNodes.forEach(n => n.disconnect()); // silence the fake mic for a clean tone test
    const o = ctx.createOscillator(); o.frequency.value = 220; o.connect(v.input); o.start();
    const an = ctx.createAnalyser(); an.fftSize = 8192; v.out.connect(an); window.__t = { an };
  }
  v.setEnabled(on); await new Promise(r => setTimeout(r, 2500));
  const a = window.__t.an, d = new Float32Array(a.frequencyBinCount); a.getFloatFrequencyData(d);
  let bi = 0; for (let i = 10; i < d.length; i++) if (d[i] > d[bi || 10]) bi = i;
  return { hz: bi * ctx.sampleRate / a.fftSize, state: ctx.state };
}, on);
const pOn = await peak(true), pOff = await peak(false);
ok('voice ON: 220 Hz tone comes out ~x16 (+4 oct = 3520 Hz)', Math.abs(pOn.hz - 3520) / 3520 < 0.04, `${pOn.hz.toFixed(0)} Hz`);
ok('voice OFF: tone passes unshifted (220 Hz)', Math.abs(pOff.hz - 220) / 220 < 0.05, `${pOff.hz.toFixed(0)} Hz`);
await page.evaluate(() => window.__lbf.voice.setEnabled(true));
await page.click('#sheet-close');
await page.click('#b-rec'); await sleep(2200); await page.click('#b-rec');
await page.waitForFunction(() => window.__stub.saved.length >= 3, null, { timeout: 10000 });
const v2 = await trackScan();
ok('recording with voice ON -> video + audio track from processed graph', v2.video && v2.audio && v2.size > 8000, JSON.stringify(v2));
await page.evaluate(() => window.__lbf.voice.setEnabled(false));

// 5. safe areas ----------------------------------------------------------------------------------------------------------
const geo = () => ev(() => { const r = id => document.querySelector(id).getBoundingClientRect(); const w = r('#win'), d = r('#rail'), g = r('#b-gear'); return { winTop: w.top, winBottom: w.bottom, winW: w.width, winH: w.height, dockBottom: d.bottom, dockTop: d.top, gearIn: g.right <= w.right + 0.5 && g.bottom <= w.bottom + 0.5 }; });
const g0 = await geo();
ok('9:16 window', Math.abs(g0.winH / g0.winW - 16 / 9) < 0.01, `${g0.winW.toFixed(1)}x${g0.winH.toFixed(1)} top ${g0.winTop.toFixed(1)} dock ${g0.dockTop.toFixed(1)}-${g0.dockBottom.toFixed(1)}`);
const insetStyle = await page.addStyleTag({ content: ':root{--o-it:47px;--o-ib:34px}' });
await ev(() => window.dispatchEvent(new Event('resize'))); // real devices fire resize/orientationchange when insets change
await sleep(300);
const g1 = await geo();
ok('safe area top: window sits below inset + rail (>= 62)', g1.winTop >= 62 - 0.5, `winTop ${g1.winTop.toFixed(1)} (was ${g0.winTop.toFixed(1)})`);
ok('safe area bottom: dock ends above bottom inset (<= 881)', g1.dockBottom <= 915 - 34 + 0.5, `dockBottom ${g1.dockBottom.toFixed(1)}`);
ok('dock does not overlap window + rail gap', g1.dockTop >= g1.winBottom + 14, `${g1.dockTop.toFixed(1)} vs ${g1.winBottom.toFixed(1)}`);
await page.click('#b-gal');
ok('gallery host padded by insets (not under notch)', (await ev(() => getComputedStyle(document.getElementById('overlay')).paddingTop)) === '47px');
await shot('shell-gallery-host-insets');
await page.click('#stub-close');
await shot('shell-safe-area');
await insetStyle.evaluate(n => n.remove());
await ev(() => window.dispatchEvent(new Event('resize')));

// 6. long-press Frame -> Scene tab
await page.locator('#b-frame').dispatchEvent('pointerdown'); await sleep(750); await page.locator('#b-frame').dispatchEvent('pointerup');
ok('Frame long-press opens Scene settings', (await page.isVisible('#sheet')) && (await ev(() => document.querySelector('#tabs .on')?.textContent)) === 'Scene');
await page.click('#sheet-close');

// 7. service worker: install, offline reload, update --------------------------------------------------------------------------
await page.waitForFunction(() => navigator.serviceWorker?.controller, null, { timeout: 15000 });
await ev(() => window.__lbf.swVersion()); await sleep(400);
const v1ver = await ev(() => window.__lbf.swVersion());
const swInfo = await ev(async () => { const k = await caches.keys(); const c = await caches.open(k[0]); return { keys: k, n: (await c.keys()).length, scope: (await navigator.serviceWorker.getRegistration()).scope, hasApp: !!(await c.match('app.mjs')) }; });
ok('SW installed + controlling, scope is /little-boyfriend/app/', swInfo.scope === URL0.split('?')[0] && swInfo.hasApp, JSON.stringify(swInfo));
ok('precache cache named by version', swInfo.keys.length === 1 && swInfo.keys[0] === 'lbf-' + v1ver, `${swInfo.keys} vs ${v1ver}`);
await ctx.setOffline(true);
await page.reload();
await page.waitForFunction(() => window.__lbf?.cam && document.getElementById('b-photo'), null, { timeout: 15000 });
ok('offline reload still boots (SW cache) and camera live', await ev(() => window.__lbf.cam.video.readyState >= 2 && !!window.__lbf.store));
await shot('shell-offline-boot');
await ctx.setOffline(false);
await page.waitForFunction(() => navigator.serviceWorker.controller);

appendFileSync(join(SERVE, 'app.css'), '\n/* v2 */\n');
const v2stamp = stamp();
await ev(() => window.__lbf.checkUpdate());
await page.waitForSelector('#update:not([hidden])', { timeout: 15000 });
const upText = await page.textContent('#update-btn');
ok('update prompt shown', upText === 'New version ready — tap to reload', upText);
await shot('shell-update-prompt');
const before = await ev(() => window.__lbf.swVersion());
await Promise.all([page.waitForNavigation({ timeout: 15000 }), page.click('#update-btn')]);
await page.waitForFunction(() => window.__lbf?.swVersion && navigator.serviceWorker.controller);
await sleep(600);
const after = await ev(() => window.__lbf.swVersion());
const caches2 = await ev(() => caches.keys());
ok('update swaps version, old cache deleted', after && after !== before && caches2.length === 1 && caches2[0] === 'lbf-' + after, `${before} -> ${after}; caches ${caches2}`);

// 8. off-origin ---------------------------------------------------------------------------------------------------------
const offOrigin = allReq.filter(u => !u.startsWith(ORIGIN + '/') && !u.startsWith('data:') && !u.startsWith('blob:'));
ok('no off-origin requests', offOrigin.length === 0, `${allReq.length} requests, off-origin: ${offOrigin.join(', ') || 'none'}`);
ok('no console errors (main page, whole run)', errs.length === 0, errs.join(' | ') + ' ' + bad.join(' | '));

// 9. permission denial + recovery ---------------------------------------------------------------------------------------------
const ctx2 = await browser.newContext({ viewport: { width: 412, height: 915 }, deviceScaleFactor: 2, hasTouch: true, isMobile: true, permissions: ['camera', 'microphone'] });
await ctx2.addInitScript(() => {
  const real = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices); window.__deny = true;
  navigator.mediaDevices.getUserMedia = c => (window.__deny && c.video ? Promise.reject(new DOMException('denied', 'NotAllowedError')) : real(c));
});
const p2 = await ctx2.newPage(); const errs2 = [];
p2.on('console', m => { if (m.type() === 'error') errs2.push(m.text().slice(0, 200)); });
await p2.goto(URL0 + '&nosw=1');
await p2.waitForSelector('#msg:not([hidden])');
const msg = await p2.textContent('#msg-text');
ok('camera denied: retry banner with per-OS instructions', /blocked/.test(msg) && /Retry/.test(await p2.textContent('#msg-retry')) && (await p2.isVisible('#msg-retry')), msg.slice(0, 80));
ok('camera denied: test card + APK link', (await p2.isVisible('#testcard')) && (await p2.isVisible('#msg a.apk')));
await p2.click('#b-photo'); await p2.waitForFunction(() => window.__stub.saved.length === 1);
ok('camera denied: rest of app works (photo of test card saves)', true);
await shot('shell-camera-denied', p2);
await p2.evaluate(() => { window.__deny = false; });
await p2.click('#msg-retry');
await p2.waitForFunction(() => window.__lbf.cam && window.__lbf.cam.video.readyState >= 2, null, { timeout: 10000 });
ok('retry after granting: camera live, banner gone', !(await p2.isVisible('#msg')));
await p2.evaluate(() => window.__lbf.cam.stream.getVideoTracks()[0].dispatchEvent(new Event('ended')));
await p2.waitForSelector('#msg:not([hidden])');
ok('track ended (interrupted): banner + retry', /in use|interrupted/.test(await p2.textContent('#msg-text')));
await p2.click('#msg-retry');
await p2.waitForFunction(() => window.__lbf.cam && window.__lbf.cam.video.readyState >= 2, null, { timeout: 10000 });
ok('retry after interruption: camera live', true);
const stopped = await p2.evaluate(async () => {
  const t = window.__lbf.cam.stream.getVideoTracks()[0];
  Object.defineProperty(document, 'hidden', { value: true, configurable: true }); document.dispatchEvent(new Event('visibilitychange'));
  await new Promise(r => setTimeout(r, 300));
  const r = { camNull: window.__lbf.cam === null, trackEnded: t.readyState === 'ended' };
  Object.defineProperty(document, 'hidden', { value: false, configurable: true }); document.dispatchEvent(new Event('visibilitychange'));
  return r;
});
await p2.waitForFunction(() => window.__lbf.cam && window.__lbf.cam.video.readyState >= 2, null, { timeout: 10000 });
ok('background: tracks stopped on hidden, camera restarts on visible', stopped.camNull && stopped.trackEnded, JSON.stringify(stopped));
ok('no console errors (denial page)', errs2.length === 0, errs2.join(' | '));
await ctx2.close();

await browser.close(); server.close(); rmSync(SERVE, { recursive: true, force: true });
console.log(fails ? `\n${fails} FAILED` : '\nALL PASS');
process.exit(fails ? 1 : 0);

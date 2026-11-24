// Desktop harness for the Memory Universe page (no npm install: reuses D:/Repos/myr5-e2e node_modules).
//   node tools/universe-harness/run.mjs            -> 10 / 100 / 1000 fake items at 412x915
// Serves app/src/main/assets/universe at https://lbf.universe/ through Playwright routes (same origin as the app),
// fakes /catalog.json + /thumb/<slot> (generated SVG) and a window.LBF bridge that records open()/back() calls.
import {createRequire} from 'node:module';
import {readFileSync, writeFileSync, mkdirSync, existsSync} from 'node:fs';
import {resolve, extname, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const ASSETS = resolve(here, '../../app/src/main/assets/universe');
const OUT = resolve(here, '../../docs/evidence/universe');
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, {recursive: true});

const ORIGIN = 'https://lbf.universe';
const MIME = {'.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png'};
const SIZES = (process.argv[2] ? process.argv[2].split(',').map(Number) : [10, 100, 1000]);

// deterministic fake album: ~every 13th slot deleted (gap), mix of aspects, ~20% videos
function fakeCatalog(n) {
  const aspects = [[1080, 1920], [1920, 1080], [1080, 1440], [1080, 1080], [1440, 1080], [1080, 2400]];
  const items = [];
  let slot = 0;
  for (let k = 0; k < n; k++) {
    slot++;
    if (slot % 13 === 0) slot++; // deleted slot stays reserved
    const [w, h] = aspects[(k * 7 + 3) % aspects.length];
    const video = k % 5 === 2;
    items.push({slot, type: video ? 'video' : 'photo', w, h, durMs: video ? 4000 + (k * 7919) % 90000 : 0, t: 1704067200 + k * 40000});
  }
  return {album: 'My Album', maxSlot: slot, items};
}
const thumbSvg = (slot, it) => {
  const hue = (slot * 47) % 360;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${it.w / 4} ${it.h / 4}"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="hsl(${hue} 70% 55%)"/><stop offset="1" stop-color="hsl(${(hue + 80) % 360} 70% 30%)"/></linearGradient></defs><rect width="100%" height="100%" fill="url(#g)"/><text x="50%" y="52%" font-size="${Math.min(it.w, it.h) / 4 / 2.4}" font-family="sans-serif" fill="#fff" text-anchor="middle">${slot}</text></svg>`;
};

async function runOne(browser, n) {
  const cat = fakeCatalog(n);
  const bySlot = new Map(cat.items.map(i => [i.slot, i]));
  const ctx = await browser.newContext({viewport: {width: 412, height: 915}, deviceScaleFactor: 1, hasTouch: false});
  const page = await ctx.newPage();
  const requests = [], offOrigin = [], consoleErrors = [];
  page.on('request', r => { if (!r.url().startsWith('data:')) requests.push(r.url()); });
  page.on('console', m => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 200)); });
  page.on('pageerror', e => consoleErrors.push('pageerror: ' + String(e).slice(0, 200)));
  await ctx.route('**/*', r => { if (!r.request().url().startsWith(ORIGIN + '/')) { offOrigin.push(r.request().url()); return r.abort(); } return r.fallback(); });
  await ctx.route(ORIGIN + '/**', r => {
    const u = new URL(r.request().url());
    if (u.pathname === '/catalog.json') return r.fulfill({contentType: 'application/json', body: JSON.stringify(cat)});
    if (u.pathname.startsWith('/thumb/')) {
      const slot = Number(u.pathname.slice(7)), it = bySlot.get(slot);
      return it ? r.fulfill({contentType: 'image/svg+xml', body: thumbSvg(slot, it)}) : r.fulfill({status: 404, body: ''});
    }
    const rel = u.pathname === '/' ? 'index.html' : u.pathname.slice(1);
    const f = resolve(ASSETS, rel);
    if (!f.startsWith(ASSETS) || !existsSync(f)) return r.fulfill({status: 404, body: ''});
    return r.fulfill({contentType: MIME[extname(f)] || 'application/octet-stream', body: readFileSync(f)});
  });
  await page.addInitScript(() => {
    window.__calls = [];
    window.LBF = {open: s => window.__calls.push(['open', s]), back: () => window.__calls.push(['back'])};
    window.__frames = [];
    const loop = t => { window.__frames.push(t); requestAnimationFrame(loop); };
    requestAnimationFrame(loop);
  });
  await page.goto(ORIGIN + '/index.html');
  await page.waitForSelector('.mu-panel');
  await page.waitForTimeout(700);

  const res = {items: n, maxSlot: cat.maxSlot};
  const imgsWithSrc = () => page.evaluate(() => document.querySelectorAll('img[src]').length);
  const scrollTop = () => page.evaluate(() => document.getElementById('viewport').scrollTop);
  const shot = name => page.screenshot({path: `${OUT}/${name}.png`});

  res.panels = await page.locator('.mu-panel').count();
  res.stars = await page.locator('.mu-star').count();
  res.sectors = await page.locator('.mu-area').count();
  res.imgsAtStart = await imgsWithSrc();
  res.startAtBottom = await page.evaluate(() => { const v = document.getElementById('viewport'); return Math.abs(v.scrollHeight - v.clientHeight - v.scrollTop) < 4; });
  await shot(`n${n}-1-start`);

  // press-and-hold flight toward the past (finger above centre), sampling img count and frame times
  const s0 = await scrollTop();
  await page.evaluate(() => { window.__frames.length = 0; });
  await page.mouse.move(206, 140);
  await page.mouse.down();
  let maxImgs = 0;
  for (let i = 0; i < 12; i++) {
    await page.waitForTimeout(250);
    maxImgs = Math.max(maxImgs, await imgsWithSrc());
    if (i === 4) await shot(`n${n}-2-flight`);
  }
  await page.mouse.up();
  const s1 = await scrollTop();
  res.flight = {scrollTopDelta: Math.round(s1 - s0), moved: s1 < s0};
  const frames = await page.evaluate(() => { const f = window.__frames, d = []; for (let i = 1; i < f.length; i++) d.push(f[i] - f[i - 1]); return d; });
  res.frames = {count: frames.length, fps: +(frames.length / (frames.reduce((a, b) => a + b, 0) / 1000)).toFixed(1), longestMs: Math.round(Math.max(...frames))};
  await page.waitForTimeout(300);
  maxImgs = Math.max(maxImgs, await imgsWithSrc());
  res.maxImgsWithSrc = maxImgs;
  res.imgsAfterSettle = await imgsWithSrc();

  // tap on a panel -> LBF.open(slot); hold over a panel -> flies, no open
  await page.evaluate(() => { window.__calls.length = 0; });
  const target = await page.evaluate(() => {
    const v = document.getElementById('viewport'), vr = v.getBoundingClientRect();
    const ps = [...document.querySelectorAll('.mu-panel')].map(p => ({slot: p.dataset.slot, r: p.getBoundingClientRect()}))
      .filter(o => o.r.top > vr.top + 120 && o.r.bottom < vr.bottom - 80 && Math.abs(o.r.top + o.r.height / 2 - (vr.top + vr.height / 2)) < 140);
    ps.sort((a, b) => Math.abs(a.r.top + a.r.height / 2 - 457) - Math.abs(b.r.top + b.r.height / 2 - 457));
    const o = ps[0];
    return o && {slot: Number(o.slot), x: o.r.left + o.r.width / 2, y: o.r.top + o.r.height / 2};
  });
  await page.mouse.click(target.x, target.y);
  await page.waitForTimeout(150);
  const calls = await page.evaluate(() => window.__calls.slice());
  res.tap = {expected: target.slot, calls};
  await page.waitForTimeout(600); // clear the double-tap guard
  await page.evaluate(() => { window.__calls.length = 0; });
  await page.mouse.move(target.x, target.y); await page.mouse.down(); await page.waitForTimeout(500); await page.mouse.up();
  res.holdOpensNothing = (await page.evaluate(() => window.__calls.length)) === 0;

  // HUD: Oldest / Home hyperjump, back
  await page.click('#oldest'); await page.waitForTimeout(150); await shot(`n${n}-3-warp`);
  await page.waitForTimeout(2200);
  res.oldestAtTop = (await scrollTop()) === 0;
  await shot(`n${n}-4-oldest`);
  await page.click('#home'); await page.waitForTimeout(2200);
  res.homeAtBottom = await page.evaluate(() => { const v = document.getElementById('viewport'); return Math.abs(v.scrollHeight - v.clientHeight - v.scrollTop) < 4; });
  await page.evaluate(() => { window.__calls.length = 0; });
  await page.click('#back');
  res.backCalls = await page.evaluate(() => window.__calls.slice());

  // a page-initiated request to another origin must never leave (route aborts it; we only count attempts from the page code)
  res.requestsOutsideOrigin = requests.filter(u => !u.startsWith(ORIGIN + '/'));
  res.abortedOffOrigin = offOrigin.length;
  res.distinctOrigins = [...new Set(requests.map(u => new URL(u).origin))];
  res.consoleErrors = consoleErrors;
  await ctx.close();
  return res;
}

async function runEmpty(browser) {
  const ctx = await browser.newContext({viewport: {width: 412, height: 915}});
  const page = await ctx.newPage();
  await ctx.route(ORIGIN + '/**', r => {
    const u = new URL(r.request().url());
    if (u.pathname === '/catalog.json') return r.fulfill({contentType: 'application/json', body: JSON.stringify({album: 'My Album', maxSlot: 0, items: []})});
    const f = resolve(ASSETS, u.pathname === '/' ? 'index.html' : u.pathname.slice(1));
    return existsSync(f) ? r.fulfill({contentType: MIME[extname(f)] || 'application/octet-stream', body: readFileSync(f)}) : r.fulfill({status: 404, body: ''});
  });
  await page.addInitScript(() => { window.__calls = []; window.LBF = {open() {}, back: () => window.__calls.push('back')}; });
  await page.goto(ORIGIN + '/index.html');
  await page.waitForSelector('#empty:not([hidden])');
  await page.waitForTimeout(300);
  await page.screenshot({path: `${OUT}/empty.png`});
  await page.click('#emptyBack');
  const out = {emptyVisible: true, backCalls: await page.evaluate(() => window.__calls)};
  await ctx.close();
  return out;
}

const browser = await chromium.launch({args: ['--use-gl=swiftshader', '--enable-unsafe-swiftshader']});
const results = {browser: browser.version(), viewport: '412x915', runs: []};
for (const n of SIZES) { results.runs.push(await runOne(browser, n)); console.log(JSON.stringify(results.runs.at(-1))); }
results.empty = await runEmpty(browser);
await browser.close();
writeFileSync(`${OUT}/results.json`, JSON.stringify(results, null, 1));
const bad = results.runs.filter(r => !r.flight.moved || r.tap.calls.length !== 1 || r.tap.calls[0][1] !== r.tap.expected || r.maxImgsWithSrc > 48 || r.requestsOutsideOrigin.length || !r.holdOpensNothing || !r.oldestAtTop || !r.homeAtBottom || r.consoleErrors.length || r.panels !== r.items);
console.log(bad.length ? 'FAIL ' + bad.map(r => r.items) : 'ALL CHECKS PASS');
process.exit(bad.length ? 1 : 0);

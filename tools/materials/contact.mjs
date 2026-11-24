// Material contact-sheet + checks harness.  node tools/materials/contact.mjs [--only=id,id] [--sources=a,b] [--fast]
// Serves the repo + D:/Research/lbf-materials at 127.0.0.1, drives harness.js in Chromium (SwiftShader), writes
// docs/material_worlds/contact/* and results.json. Reuses D:/Repos/myr5-e2e playwright (no npm install).
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, statSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';

const here = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(here, '../..');
const RES = 'D:/Research/lbf-materials';
const OUT = join(ROOT, 'docs/material_worlds/contact');
const FRAMES = join(RES, 'frames');
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
mkdirSync(OUT, {recursive: true}); mkdirSync(FRAMES, {recursive: true});
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const arg = k => (process.argv.find(a => a.startsWith('--' + k + '=')) || '').slice(k.length + 3);
const only = arg('only'), onlySrc = arg('sources'), fast = process.argv.includes('--fast');
const FFMPEG = process.env.FFMPEG || 'ffmpeg';

// ---- source frames
const vids = {emulator: 'docs/evidence/emulator-rec.mp4', rtmp: 'docs/evidence/rtmp-received.mp4'};
let sources = [];
for (const [n, v] of Object.entries(vids)) {
  const f = join(FRAMES, `${n}_still.png`);
  if (!existsSync(f)) execFileSync(FFMPEG, ['-v', 'error', '-y', '-ss', n === 'emulator' ? '6' : '8', '-i', join(ROOT, v), '-frames:v', '1', f]);
  sources.push({name: n, file: f});
}
for (const f of readdirSync(join(RES, 'photos')).filter(f => f.endsWith('.jpg')).sort()) sources.push({name: f.replace(/\.jpg$/, ''), file: join(RES, 'photos', f)});
if (onlySrc) sources = sources.filter(s => onlySrc.split(',').includes(s.name));
// 16 consecutive frames at 8 fps from each video (temporal check)
const seqs = {};
for (const [n, v] of Object.entries(vids)) {
  const d = join(FRAMES, `seq_${n}`); mkdirSync(d, {recursive: true});
  if (!existsSync(join(d, 's_16.png'))) execFileSync(FFMPEG, ['-v', 'error', '-y', '-ss', '3', '-i', join(ROOT, v), '-vf', 'fps=8', '-frames:v', '16', join(d, 's_%02d.png')]);
  seqs[n] = Array.from({length: 16}, (_, i) => `/res/frames/seq_${n}/s_${String(i + 1).padStart(2, '0')}.png`);
}

// ---- static server: / = repo, /res/ = research dir
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const port = srv.address().port, base = `http://127.0.0.1:${port}`;
const rel = f => '/res/' + f.slice(RES.length + 1).replace(/\\/g, '/');

const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist', '--enable-webgl']});
const page = await (await browser.newContext({viewport: {width: 800, height: 600}})).newPage();
page.on('console', m => { if (m.type() === 'error') console.log('[page]', m.text().slice(0, 300)); });
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 400)));
await page.goto(base + '/tools/materials/harness.html');
await page.waitForFunction(() => window.H);
const reg = await page.evaluate(() => H.loadLib());
const results = {generated: new Date().toISOString(), registryVersion: reg.version};
results.gl = await page.evaluate(() => H.info());
results.compile = await page.evaluate(() => H.compileAll());
const bad = Object.entries(results.compile).flatMap(([v, o]) => Object.entries(o).filter(([, r]) => r !== 'ok').map(([f, r]) => `${v} ${f}: ${r}`));
console.log('compile failures:', bad.length ? '\n' + bad.join('\n') : 'none', '| renderer:', results.gl.renderer2);
if (bad.length) { await browser.close(); srv.close(); process.exit(1); }

const ids = only ? ['original', ...only.split(',')] : reg.materials.map(m => m.id);
const labels = Object.fromEntries(reg.materials.map(m => [m.id, m.status === 'ship' ? '' : '(' + m.status + ')']));
const sizes = fast ? [[720, 1280]] : [[720, 1280], [1080, 1920]];
results.sheets = [];
for (const s of sources) {
  for (const [w, h] of sizes) {
    const data = await page.evaluate(([u, w, h, ids, l]) => H.sheet(u, w, h, ids, l), [base + rel(s.file), w, h, ids, labels]);
    const f = `sheet_${s.name}_${w}x${h}.jpg`; writeFileSync(join(OUT, f), Buffer.from(data.split(',')[1], 'base64')); results.sheets.push(f);
  }
  console.log('sheet', s.name);
}
if (fast) { await browser.close(); srv.close(); process.exit(0); }
const mid = ids.filter(i => i !== 'original');
const photo = base + rel(sources[sources.length - 1].file);
results.stability = await page.evaluate(([u, ids]) => H.stability(u, ids, 720, 1280), [photo, ids]);
results.timing1080 = await page.evaluate(([u, ids]) => H.timing(u, ids, 1080, 1920, 30), [photo, mid]);
results.temporal = {};
for (const [n, urls] of Object.entries(seqs)) results.temporal[n] = await page.evaluate(([u, ids]) => H.temporal(u.map(x => location.origin + x), ids, 720, 1280), [urls, mid]);
for (const sg of [3, 8]) results.temporal['noise_sigma' + sg + '_pose_p3'] = await page.evaluate(([u, sg, ids]) => H.temporalNoise(u, sg, ids, 720, 1280), [base + rel(join(RES, 'photos/p3_woman_phone.jpg')), sg, mid]);
writeFileSync(join(OUT, 'results.json'), JSON.stringify(results, null, 1));
console.log(JSON.stringify({stability: results.stability, timing: results.timing1080, temporal: results.temporal}, null, 1));
await browser.close(); srv.close();

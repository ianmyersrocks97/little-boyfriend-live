// Quick flicker + held-pose repeat + timing for chosen ids (does NOT touch results.json).  node tools/materials/flick.mjs id[,id] [--lib=before_r2]
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, existsSync, statSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..'), RES = 'D:/Research/lbf-materials';
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const ids = process.argv[2].split(','), lib = (process.argv.find(a => a.startsWith('--lib=')) || '').slice(6);
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const page = await (await browser.newContext()).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
const libPath = lib ? `/res/${lib}/app/src/main/assets/shaders/material/` : '/app/src/main/assets/shaders/material/';
await page.goto(base + '/tools/materials/harness.html?lib=' + encodeURIComponent(libPath)); await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
const urls = Array.from({length: 16}, (_, i) => `${base}/res/frames/seq_rtmp/s_${String(i + 1).padStart(2, '0')}.png`);
const photo = base + '/res/photos/p3_woman_phone.jpg';
const quick = process.argv.includes('--quick');
const r = {};
r.rtmp = await page.evaluate(([u, ids]) => H.temporal(u, ids, 720, 1280), [urls, ids]);
if (quick) { for (const id of ids) console.log(id, 'rtmp', r.rtmp.mats[id].ratioVsSource + 'x'); await browser.close(); srv.close(); process.exit(0); }
r.noise3 = await page.evaluate(([u, ids]) => H.temporalNoise(u, 3, ids, 720, 1280), [photo, ids]);
r.noise8 = await page.evaluate(([u, ids]) => H.temporalNoise(u, 8, ids, 720, 1280), [photo, ids]);
r.repeatDiffBytes = await page.evaluate(([u, ids]) => H.stability(u, ids, 720, 1280), [photo, ids]);
r.ms1080 = await page.evaluate(([u, ids]) => H.timing(u, ids, 1080, 1920, 20), [photo, ids]);
for (const id of ids) console.log(id, 'rtmp', JSON.stringify(r.rtmp.mats[id]), 'src', r.rtmp.sourceFlicker, '| noise3', r.noise3.mats[id].ratioVsSource + 'x', '| noise8', r.noise8.mats[id].ratioVsSource + 'x', '| repeat diff', r.repeatDiffBytes[id], 'B | ms', r.ms1080[id].median + '/p95 ' + r.ms1080[id].p95);
await browser.close(); srv.close();

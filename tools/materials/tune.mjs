// Before/after phone-size sheet.  node tools/materials/tune.mjs id[,id] [--tile=300]
// before = shaders from D:/Research/lbf-materials/before (commit d091139), after = working tree. Writes docs/material_worlds/contact/tune_<id>.jpg
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, existsSync, statSync, readdirSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..'), RES = 'D:/Research/lbf-materials';
const OUT = join(ROOT, 'docs/material_worlds/contact');
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const ids = process.argv[2].split(','), tile = +((process.argv.find(a => a.startsWith('--tile=')) || '--tile=300').slice(7));
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const srcs = ['frames/aperture07.png', 'frames/emulator_still.png', 'photos/p1_smiling_pink_shirt.jpg', 'photos/p3_woman_phone.jpg', 'photos/p4_woman_window.jpg'].map(f => base + '/res/' + f);
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const tmp = join(RES, 'tune_tmp'); try { execFileSync('mkdir', ['-p', tmp]); } catch {}
for (const [tag, lib] of [['before', '/res/before/app/src/main/assets/shaders/material/'], ['r1', '/res/before_r1/app/src/main/assets/shaders/material/'], ['after', '/app/src/main/assets/shaders/material/']]) {
  const page = await (await browser.newContext()).newPage();
  page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
  await page.goto(base + '/tools/materials/harness.html?lib=' + encodeURIComponent(lib));
  await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
  const rows = await page.evaluate(([u, ids, t]) => H.tuneRows(u, ['original', ...ids], 720, 1280, t), [srcs, ids, tile]);
  for (const [id, d] of Object.entries(rows)) writeFileSync(join(tmp, `${tag}_${id}.png`), Buffer.from(d.split(',')[1], 'base64'));
}
await browser.close(); srv.close();
for (const id of ids) execFileSync('python', ['-I', join(here, 'tune_compose.py'), id, tmp, join(OUT, `tune_${id}.jpg`)]);

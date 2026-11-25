// Phone-size look-dev sheet for NEW looks.  node tools/materials/lookdev.mjs id[,id] [--tile=300] [--tag=r1] [--out=D:/Research/lbf-materials/tmp_new]
// Per id writes <out>/<id>_<tag>.jpg: row 'original', row '<id>' (tiles aperture07 | emulator | p1 | p3 | p4 at --tile px wide, rendered at 720x1280 then
// downscaled) and a second, bigger row (p1 | p3 at 480 px) for close inspection. Independent of tune_tmp.
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, existsSync, statSync, mkdirSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..'), RES = 'D:/Research/lbf-materials';
const arg = (k, d) => (process.argv.find(a => a.startsWith('--' + k + '=')) || '').slice(k.length + 3) || d;
const OUT = arg('out', join(RES, 'tmp_new')), tag = arg('tag', 'r1'), tile = +arg('tile', '300'), PW = +arg('w', '720'), PH = +arg('h', '1280');
const ids = process.argv[2].split(',');
mkdirSync(OUT, {recursive: true});
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const f = n => base + '/res/' + n;
const small = ['frames/aperture07.png', 'frames/emulator_still.png', 'photos/p1_smiling_pink_shirt.jpg', 'photos/p3_woman_phone.jpg', 'photos/p4_woman_window.jpg'].map(f);
const big = ['photos/p1_smiling_pink_shirt.jpg', 'photos/p3_woman_phone.jpg'].map(f);
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const page = await (await browser.newContext()).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
page.on('console', m => { if (m.type() === 'error') console.log('[page]', m.text().slice(0, 300)); });
await page.goto(base + '/tools/materials/harness.html');
await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
const a = await page.evaluate(([u, ids, t, PW, PH]) => H.tuneRows(u, ['original', ...ids], PW, PH, t), [small, ids, tile, PW, PH]);
const b = await page.evaluate(([u, ids, PW, PH]) => H.tuneRows(u, ['original', ...ids], PW, PH, 480), [big, ids, PW, PH]);
await browser.close(); srv.close();
const sv = (o, n) => { const p = join(OUT, n); writeFileSync(p, Buffer.from(o.split(',')[1], 'base64')); return p; };
for (const id of ids) {
  const p = ['a_o', 'a_i', 'b_o', 'b_i'].map((k, i) => sv([a.original, a[id], b.original, b[id]][i], `_${k}.png`));
  execFileSync('python', ['-I', join(here, 'lookdev_compose.py'), id, ...p, join(OUT, `${id}_${tag}.jpg`)]);
  console.log(join(OUT, `${id}_${tag}.jpg`));
}

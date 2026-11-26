// LB 0.16 lane B proof sheets.  node tools/materials/weave_proof.mjs <outfile.jpg> --ids=a,b --photos=p1_smiling_pink_shirt.jpg,frames/aperture07.png
//   [--lib=<dir under D:/Research/lbf-materials holding app/src/main/assets/shaders/material>] [--size=1] [--amt=1] [--tile=360]
//   [--crop=x,y,w,h --zoom=3]  [--sizes=0.25,1,4 (one row per photo/id, tiles = sizes)]  [--orig]
// Layout: one row per photo; tiles = [original?] + ids (or, with --sizes, + one tile per size for each id).
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync} from 'node:fs';
import {join, extname, resolve, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../..'), RES = 'D:/Research/lbf-materials';
const arg = (k, d) => (process.argv.find(a => a.startsWith('--' + k + '=')) || '').slice(k.length + 3) || d;
const OUT = process.argv[2], ids = arg('ids', 'knit').split(','), photos = arg('photos', 'photos/p1_smiling_pink_shirt.jpg').split(',');
const lib = arg('lib', ''), size = +arg('size', '1'), amt = +arg('amt', '1'), tile = +arg('tile', '360'), sizes = arg('sizes', '').split(',').filter(Boolean).map(Number);
const crop = arg('crop', '').split(',').filter(Boolean).map(Number), zoom = +arg('zoom', '3'), orig = !process.argv.includes('--noorig');
mkdirSync(dirname(OUT), {recursive: true});
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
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
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 400)));
const libPath = lib ? `/res/${lib}/app/src/main/assets/shaders/material/` : '/app/src/main/assets/shaders/material/';
await page.goto(base + '/tools/materials/harness.html?lib=' + encodeURIComponent(libPath));
await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
const data = await page.evaluate(async ([base, ids, photos, size, amt, tile, sizes, crop, zoom, orig]) => {
  const W = 720, Hh = 1280;
  const cw = crop.length ? crop[2] * zoom : tile, ch = crop.length ? crop[3] * zoom : Math.round(tile * Hh / W);
  const cols = (orig ? 1 : 0) + (sizes.length ? ids.length * sizes.length : ids.length), pad = 4;
  const c = document.createElement('canvas'); c.width = cols * (cw + pad); c.height = photos.length * (ch + pad);
  const x = c.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, c.width, c.height); x.imageSmoothingQuality = 'high';
  const draw = (cv, col, row) => { if (crop.length) { x.imageSmoothingEnabled = false; x.drawImage(cv, crop[0], crop[1], crop[2], crop[3], col * (cw + pad), row * (ch + pad), cw, ch); } else { x.imageSmoothingEnabled = true; x.drawImage(cv, col * (cw + pad), row * (ch + pad), cw, ch); } };
  for (let r = 0; r < photos.length; r++) {
    const u = base + '/res/' + photos[r]; let col = 0;
    H.amt = amt; H.matSize = 1;
    if (orig) draw(await H.renderCanvas(u, 'original', W, Hh), col++, r);
    for (const id of ids) for (const s of (sizes.length ? sizes : [size])) { H.matSize = s; draw(await H.renderCanvas(u, id, W, Hh), col++, r); }
  }
  return c.toDataURL('image/jpeg', 0.9);
}, [base, ids, photos, size, amt, tile, sizes, crop, zoom, orig]);
writeFileSync(OUT, Buffer.from(data.split(',')[1], 'base64')); console.log('wrote', OUT);
await browser.close(); srv.close();

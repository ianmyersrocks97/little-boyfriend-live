// Material Size proof (lane A, LB 0.16.0).
//   node tools/materials/size_proof.mjs dump <outdir> [--size=1] [--ids=a,b] [--photos=p1_smiling_pink_shirt,p3_woman_phone]
//        writes <outdir>/<photo>__<id>.rgba (raw 720x1280 RGBA) for every material (H.size = --size, default 1)
//   node tools/materials/size_proof.mjs diff <dirBefore> <dirAfter>   -> max / mean abs channel diff per file, JSON on stdout
//   node tools/materials/size_proof.mjs sheet <outdir> [--ids=a,b] [--sizes=0.25,0.5,1,2,4] [--photo=p1_smiling_pink_shirt] [--tile=240]
//        writes <outdir>/size_<id>.jpg: one row per look, one column per size (+ original first)
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync, readdirSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..'), RES = 'D:/Research/lbf-materials';
const [mode, outDir, extra] = process.argv.slice(2);
const arg = (k, d) => (process.argv.find(a => a.startsWith('--' + k + '=')) || '').slice(k.length + 3) || d;
if (mode === 'diff') {
  const a = outDir, b = extra, res = {}; let worst = 0;
  for (const f of readdirSync(a).filter(f => f.endsWith('.rgba'))) {
    const x = readFileSync(join(a, f)), y = readFileSync(join(b, f)); let mx = 0, sum = 0, n = 0;
    for (let i = 0; i < x.length; i++) { if (i % 4 === 3) continue; const d = Math.abs(x[i] - y[i]); if (d > mx) mx = d; sum += d; n++; }
    res[f.replace('.rgba', '')] = {max: mx, mean: +(sum / n).toFixed(5)}; worst = Math.max(worst, mx);
  }
  console.log(JSON.stringify({worstMax: worst, files: res}, null, 1)); process.exit(0);
}
mkdirSync(outDir, {recursive: true});
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist', '--enable-webgl']});
const page = await (await browser.newContext({viewport: {width: 800, height: 600}})).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 400)));
page.on('console', m => { if (m.type() === 'error') console.log('[page]', m.text().slice(0, 300)); });
await page.goto(base + '/tools/materials/harness.html');
await page.waitForFunction(() => window.H);
const reg = await page.evaluate(() => H.loadLib());
const comp = await page.evaluate(() => H.compileAll());
const bad = Object.entries(comp).flatMap(([v, o]) => Object.entries(o).filter(([, r]) => r !== 'ok').map(([f, r]) => v + ' ' + f + ': ' + r));
console.log('compile', bad.length ? bad.join('\n') : 'all ok (webgl1+2)');
if (bad.length) { await browser.close(); srv.close(); process.exit(1); }
const ids = (arg('ids', '') ? arg('ids', '').split(',') : reg.materials.map(m => m.id)).filter(i => i !== 'original');
if (mode === 'dump') {
  const size = +arg('size', '1'), photos = arg('photos', 'p1_smiling_pink_shirt,p3_woman_phone').split(',');
  for (const ph of photos) for (const id of ids) {
    const b64 = await page.evaluate(async ([u, id, size]) => {
      H.size = size; const r = await H.render(u, id, 720, 1280); H.size = 1;
      let s = ''; const d = r.data; for (let i = 0; i < d.length; i += 8192) s += String.fromCharCode.apply(null, d.subarray(i, i + 8192)); return btoa(s);
    }, [base + '/res/photos/' + ph + '.jpg', id, size]);
    writeFileSync(join(outDir, `${ph}__${id}.rgba`), Buffer.from(b64, 'base64'));
  }
  console.log('dumped', ids.length * photos.length, 'renders at size', size, 'to', outDir);
} else if (mode === 'sheet') {
  const sizes = arg('sizes', '0.25,0.5,1,2,4').split(',').map(Number), ph = arg('photo', 'p1_smiling_pink_shirt'), tile = +arg('tile', '240');
  for (const id of ids) {
    const data = await page.evaluate(async ([u, id, sizes, tile]) => {
      const W = 720, Hh = 1280, th = Math.round(tile * Hh / W), cols = sizes.length + 1, pad = 4, lab = 18;
      const c = document.createElement('canvas'); c.width = cols * (tile + pad) + pad; c.height = th + lab + 2 * pad;
      const x = c.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, c.width, c.height); x.font = '13px sans-serif'; x.fillStyle = '#fff';
      x.imageSmoothingQuality = 'high';
      H.size = 1; x.fillText('original', pad + 4, lab - 4); x.drawImage(await H.renderCanvas(u, 'original', W, Hh), pad, lab + pad, tile, th);
      for (let i = 0; i < sizes.length; i++) { H.size = sizes[i]; const cx = pad + (i + 1) * (tile + pad); x.fillText(id + ' ' + sizes[i] + 'x', cx + 4, lab - 4); x.drawImage(await H.renderCanvas(u, id, W, Hh), cx, lab + pad, tile, th); }
      H.size = 1; return c.toDataURL('image/jpeg', 0.82);
    }, [base + '/res/photos/' + ph + '.jpg', id, sizes, tile]);
    writeFileSync(join(outDir, `size_${id}.jpg`), Buffer.from(data.split(',')[1], 'base64'));
    console.log('sheet', id);
  }
}
await browser.close(); srv.close();

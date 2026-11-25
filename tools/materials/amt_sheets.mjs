// Strength sheets: node tools/materials/amt_sheets.mjs <outdir> <tag> [ids=clay,felt,watercolor] [amts=0,1,2] [photos=p1_smiling_pink_shirt,p3_woman_phone]
// Renders `original` + each id at each uAmt, one row of 720x1280 tiles per (photo,id).
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync} from 'node:fs';
import {join, extname, resolve, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../..'), RES = 'D:/Research/lbf-materials';
const [OUT, TAG, ids = 'clay,felt,watercolor', amts = '0,1,2', photos = 'p1_smiling_pink_shirt,p3_woman_phone'] = process.argv.slice(2);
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
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist', '--enable-webgl']});
const page = await (await browser.newContext({viewport: {width: 800, height: 600}})).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 400)));
await page.goto(base + '/tools/materials/harness.html');
await page.waitForFunction(() => window.H);
await page.evaluate(() => H.loadLib());
const comp = await page.evaluate(() => H.compileAll());
const bad = Object.entries(comp).flatMap(([v, o]) => Object.entries(o).filter(([, r]) => r !== 'ok').map(([f, r]) => v + ' ' + f + ': ' + r));
console.log('compile', bad.length ? bad.join('\n') : 'all ok');
if (bad.length) process.exit(1);
for (const ph of photos.split(',')) for (const id of ids.split(',')) {
  const data = await page.evaluate(async ([u, id, amts]) => {
    const W = 720, Hh = 1280, r = amts.length + 1, c = document.createElement('canvas'); c.width = r * W; c.height = Hh;
    const x = c.getContext('2d');
    H.amt = 1; x.drawImage(await H.renderCanvas(u, 'original', W, Hh), 0, 0);
    for (let i = 0; i < amts.length; i++) { H.amt = amts[i]; x.drawImage(await H.renderCanvas(u, id, W, Hh), (i + 1) * W, 0); }
    H.amt = 1; return c.toDataURL('image/jpeg', 0.85);
  }, [base + '/res/photos/' + ph + '.jpg', id, amts.split(',').map(Number)]);
  writeFileSync(join(OUT, `${id}_${ph}_${TAG}.jpg`), Buffer.from(data.split(',')[1], 'base64'));
  console.log('wrote', id, ph, TAG);
}
await browser.close(); srv.close();

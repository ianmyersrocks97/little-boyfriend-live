// Old APK unit layout (uTex at 4+k) vs fixed (5+k) through the lab harness. node units_proof.mjs <outdir>
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, existsSync, statSync} from 'node:fs';
import {join, extname} from 'node:path';
const ROOT = 'D:/lbf-work/materials-native', RES = 'D:/Research/lbf-materials', OUT = process.argv[2];
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  let body = readFileSync(p);
  if (u.endsWith('harness.js') && q.url.includes('old=1')) {
    const t = body.toString(); if (!t.includes("bind(5 + i, this.loadTex(f), 'uTex' + i)")) throw new Error('patch target missing');
    body = t.replace("bind(5 + i, this.loadTex(f), 'uTex' + i)", "bind(4 + i, this.loadTex(f), 'uTex' + i)");
  }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(body);
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist', '--enable-webgl']});
for (const mode of ['old', 'fixed']) {
  const page = await (await browser.newContext({viewport: {width: 800, height: 600}})).newPage();
  page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
  if (mode === 'old') await page.route('**/harness.js', r => r.continue({url: r.request().url() + '?old=1'}));
  await page.goto(base + '/tools/materials/harness.html');
  await page.waitForFunction(() => window.H);
  await page.evaluate(() => H.loadLib());
  const data = await page.evaluate(([u]) => H.sheet(u, 720, 1280, ['original', 'clay', 'felt', 'watercolor'], {}), [base + '/res/photos/p1_smiling_pink_shirt.jpg']);
  writeFileSync(join(OUT, `units_${mode}.jpg`), Buffer.from(data.split(',')[1], 'base64'));
  console.log('wrote', mode);
}
await browser.close(); srv.close();

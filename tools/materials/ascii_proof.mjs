// Digital Mosaic pixel proof.  node tools/materials/ascii_proof.mjs [outDir]   (default D:/lbf-work/proof)
// 1. ascii_ref.py writes synthetic fixtures + CPU expected glyph ids; 2. the REAL shaders run in Chromium/WebGL1 (SwiftShader) via harness.js;
// 3. ascii_ref.py check compares ids, final pixels (ink vs atlas coverage, diagonal orientation, hue). Exit code = result.
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync, spawnSync} from 'node:child_process';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..');
const OUT = process.argv[2] || 'D:/lbf-work/proof';
mkdirSync(OUT, {recursive: true});
execFileSync('python', ['-I', join(here, 'ascii_ref.py'), 'fixtures', OUT], {stdio: 'inherit'});
const exp = JSON.parse(readFileSync(join(OUT, 'expected.json'), 'utf8'));
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/fx/') ? join(OUT, u.slice(4)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const page = await (await browser.newContext()).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
page.on('console', m => { if (m.type() === 'error') console.log('[page]', m.text().slice(0, 300)); });
await page.goto(base + '/tools/materials/harness.html');
await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
for (const n of Object.keys(exp.fx)) {
  const r = await page.evaluate(([u, w, h]) => H.asciiRun(u, w, h), [`${base}/fx/${n}.png`, exp.w, exp.h]);
  writeFileSync(join(OUT, `gpu_${n}.json`), JSON.stringify(r));
}
await browser.close(); srv.close();
const c = spawnSync('python', ['-I', join(here, 'ascii_ref.py'), 'check', OUT], {encoding: 'utf8'});
console.log(c.stdout, c.stderr); process.exit(c.status);

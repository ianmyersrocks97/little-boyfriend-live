// Compression check.  node tools/materials/comp_check.mjs id [--mbps=5]
// Renders 20 held poses at 720x1280 (16 rtmp frames at 8 fps + 4 photos), repeats each pose 4x (30 fps output, 8 poses/s hold),
// encodes H.264 (libx264, yuv420p, ~mbps, maxrate=1.5x), decodes back to PNG. Outputs in D:/Research/lbf-materials/tmp_promote/comp_<id>/.
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, existsSync, statSync, mkdirSync, rmSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..'), RES = 'D:/Research/lbf-materials';
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const id = process.argv[2], mbps = +((process.argv.find(a => a.startsWith('--mbps=')) || '--mbps=5').slice(7));
const out = join(RES, 'tmp_promote', 'comp_' + id); rmSync(out, {recursive: true, force: true}); mkdirSync(join(out, 'raw'), {recursive: true}); mkdirSync(join(out, 'dec'), {recursive: true});
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png', '.jpg': 'image/jpeg'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/res/') ? join(RES, u.slice(5)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream', 'cache-control': 'no-store'}).end(readFileSync(p));
}).listen(0);
const base = `http://127.0.0.1:${srv.address().port}`;
const urls = [...Array.from({length: 16}, (_, i) => `/res/frames/seq_rtmp/s_${String(i + 1).padStart(2, '0')}.png`), '/res/frames/aperture07.png', '/res/photos/p1_smiling_pink_shirt.jpg', '/res/photos/p3_woman_phone.jpg', '/res/photos/p4_woman_window.jpg'].map(u => base + u);
const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const page = await (await browser.newContext()).newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
await page.goto(base + '/tools/materials/harness.html'); await page.waitForFunction(() => window.H); await page.evaluate(() => H.loadLib());
let n = 0;
for (const u of urls) {
  const png = await page.evaluate(async ([u, id]) => {
    const r = await H.render(u, id, 720, 1280), c = document.createElement('canvas'); c.width = r.w; c.height = r.h;
    c.getContext('2d').putImageData(new ImageData(r.data, r.w, r.h), 0, 0); return c.toDataURL('image/png');
  }, [u, id]);
  const buf = Buffer.from(png.split(',')[1], 'base64');
  for (let k = 0; k < 4; k++) writeFileSync(join(out, 'raw', `f_${String(++n).padStart(3, '0')}.png`), buf);
}
await browser.close(); srv.close();
const FF = process.env.FFMPEG || 'ffmpeg';
execFileSync(FF, ['-v', 'error', '-y', '-framerate', '30', '-i', join(out, 'raw', 'f_%03d.png'), '-c:v', 'libx264', '-preset', 'medium', '-pix_fmt', 'yuv420p', '-b:v', mbps + 'M', '-maxrate', (mbps * 1.5) + 'M', '-bufsize', (mbps * 2) + 'M', '-g', '30', join(out, 'clip.mp4')]);
execFileSync(FF, ['-v', 'error', '-y', '-i', join(out, 'clip.mp4'), join(out, 'dec', 'f_%03d.png')]);
const sz = statSync(join(out, 'clip.mp4')).size;
console.log(`frames ${n}, clip ${(sz / 1024).toFixed(0)} KB, ${(sz * 8 / (n / 30) / 1e6).toFixed(2)} Mbps effective`);

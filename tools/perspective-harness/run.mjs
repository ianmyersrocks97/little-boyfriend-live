// WebGL1 (swiftshader) check of the depth mesh shaders. Run: node tools/perspective-harness/run.mjs  (writes docs/evidence/perspective-mesh/)
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, existsSync, statSync, mkdirSync, writeFileSync} from 'node:fs';
import {extname, join, dirname, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
const OUT = join(ROOT, 'docs', 'evidence', 'perspective-mesh');
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.vert': 'text/plain', '.frag': 'text/plain'};
const srv = createServer((q, s) => {
  const p = join(ROOT, decodeURIComponent(new URL(q.url, 'http://x').pathname));
  if (!p.startsWith(ROOT) || !existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream'}).end(readFileSync(p));
}).listen(0);
const b = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const pg = await b.newPage();
pg.on('console', m => { if (m.type() === 'error') console.log('page:', m.text()); });
pg.on('pageerror', e => console.log('pageerror:', e.message));
await pg.goto(`http://127.0.0.1:${srv.address().port}/tools/perspective-harness/harness.html`);
await pg.waitForFunction(() => window.H, null, {timeout: 20000});
const {results, images} = await pg.evaluate(() => H.run());
mkdirSync(OUT, {recursive: true});
for (const [k, v] of Object.entries(images)) writeFileSync(join(OUT, k + '.png'), Buffer.from(v, 'base64'));

// ---- pass/fail on what the synthetic scenes can actually measure
const checks = [];
const chk = (name, ok, detail) => { checks.push({name, ok: !!ok, detail}); };
for (const [k, c] of Object.entries(results.cases)) {
  const i = c.identity;
  chk(`${k} identity RGB mean abs error <= 4 (0..255)`, i.mae.rgb <= 4, i.mae.rgb);
  chk(`${k} identity depth code error <= 2`, i.mae.depthCodes <= 2, i.mae.depthCodes);
  chk(`${k} identity not flipped/mirrored (flip error >= 5x)`, i.maeFlippedV.rgb >= 5 * Math.max(i.mae.rgb, 1) && i.maeMirroredH.rgb >= 5 * Math.max(i.mae.rgb, 1), [i.maeFlippedV.rgb, i.maeMirroredH.rgb]);
  for (const [n, o] of Object.entries(c.orbits)) {
    chk(`${k} ${n} pivot analytic shift < 0.01 px`, o.pivotAnalyticShiftPx < 0.01, o.pivotAnalyticShiftPx);
    if (o.pivotDotShiftPx) chk(`${k} ${n} pivot dot stays put (<= 2 px)`, Math.hypot(o.pivotDotShiftPx.dx, o.pivotDotShiftPx.dy) <= 2, o.pivotDotShiftPx);
    if (o.pivotDotVsTruthPx !== undefined) chk(`${k} ${n} pivot dot vs ground truth <= 2 px`, o.pivotDotVsTruthPx <= 2, o.pivotDotVsTruthPx);
    chk(`${k} ${n} debug validity view is two-colour`, o.debugValidityTwoColour !== false, o.debugValidityTwoColour);
    if (o.boxTop) {
      chk(`${k} ${n} differential parallax box top vs table >= 3 px`, o.differentialParallaxPx >= 3, o.differentialParallaxPx);
      chk(`${k} ${n} box top centroid vs ray-cast ground truth <= 3 px`, o.boxTop.errVsTruthPx <= 3, [o.boxTop.errVsTruthPx, o.boxTop.truthShiftPx]);
      chk(`${k} ${n} disocclusion strip left invalid (ring holes grow)`, o.holesRingAroundBox.orbit > o.holesRingAroundBox.identity + 20, o.holesRingAroundBox);
      chk(`${k} ${n} no stretch: box-coloured pixels do not grow > 15%`, o.noStretch.boxColouredPixels.orbit <= 1.15 * o.noStretch.boxColouredPixels.source, o.noStretch.boxColouredPixels);
    }
  }
}
results.checks = checks;
writeFileSync(join(OUT, 'results.json'), JSON.stringify(results, null, 2));
const bad = checks.filter(c => !c.ok);
for (const c of checks) console.log(c.ok ? 'PASS' : 'FAIL', c.name, JSON.stringify(c.detail));
console.log(`${checks.length - bad.length}/${checks.length} checks passed on ${results.renderer}`);
await b.close(); srv.close(); process.exit(bad.length ? 1 : 0);

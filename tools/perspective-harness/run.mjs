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

// ---- Phase 5 keyframe cache (docs/evidence/perspective-cache)
const OUT2 = join(ROOT, 'docs', 'evidence', 'perspective-cache');
const cr = await pg.evaluate(() => H.runCache());
mkdirSync(OUT2, {recursive: true});
for (const [k, v] of Object.entries(cr.images)) writeFileSync(join(OUT2, k + '.png'), Buffer.from(v, 'base64'));
const cc = [], cchk = (name, ok, detail) => { cc.push({name, ok: !!ok, detail}); };
{
  const a = cr.results.cases.static, m = cr.results.cases.moving, L = cr.results.cases.largeMotion;
  cchk('cache static: combined coverage > live-only at the same lifted pose (>= +0.5 points)', a.gain >= 0.005, [a.liveOnlyCoverage, a.combinedCoverage]);
  cchk('cache static: cache fills >= 300 px', a.cacheFill.filledPixels >= 300, a.cacheFill.filledPixels);
  cchk('cache static: filled pixels match ray-cast truth (same colour within one 5 px grid cell: MAE <= 6, <= 5% over 40)', a.cacheFill.rgbMaeWithinCell <= 6 && a.cacheFill.fracOver40WithinCell <= 0.05, a.cacheFill);
  cchk('cache static: valid live pixels are never touched', a.cacheFill.liveValidPixelsChanged === 0, a.cacheFill.liveValidPixelsChanged);
  cchk('cache static: no stale box pixels (ghost <= 10 px)', a.ghostPixels <= 10, a.ghostPixels);
  cchk('cache static: a keyframe with one observation draws nothing', a.unconfirmedDrawn === 0, a.unconfirmedDrawn);
  cchk('cache static: coverage debug view shows live, cache and hole in three colours', a.debugClassPixels.live > 0 && a.debugClassPixels.cache > 0 && a.debugClassPixels.hole > 0 && a.debugClassMatchMin >= 0.99, [a.debugClassPixels, a.debugClassMatchMin]);
  cchk('cache static: controller probe (live OR cache, 64 px) agrees with the full render within 2 points', Math.abs(a.probeUnionCoverage64 - a.combinedCoverage) <= 0.02, [a.probeUnionCoverage64, a.combinedCoverage]);
  cchk('cache static: epoch change (cache dropped) renders exactly the live result', a.afterEpochClearEqualsLive, a.afterEpochClearCoverage);
  cchk('cache static: at 12 deg (above the 0.15 cap) cache still adds coverage with correct colours', a.lift12.combined > a.lift12.live && a.lift12.cacheFill.rgbMaeWithinCell <= 6, a.lift12);
  cchk('cache moving: rejection OFF control shows a ghost (>= 100 px), so the test discriminates', m.ghostRejectionOff >= 100, m.ghostRejectionOff);
  cchk('cache moving: no ghost with rejection (<= 10 px)', m.ghostWithRejection <= 10, [m.ghostWithRejection, m.liveOnlyGhost]);
  cchk('cache moving: live-only has no ghost either', m.liveOnlyGhost <= 10, m.liveOnlyGhost);
  // looser than the static case on purpose: keyframes from before the move show table where the moved box's silhouette now is, so the one-grid-cell halo around the box is table-coloured (documented)
  cchk('cache moving: the strip is still filled by the correct (non-stale) keyframe (within-cell MAE <= 10, <= 12% over 40)', m.coverage.combinedWithRejection > m.coverage.live && m.cacheFill.rgbMaeWithinCell <= 10 && m.cacheFill.fracOver40WithinCell <= 0.12, [m.coverage, m.cacheFill]);
  cchk('cache large motion: free-space share trips the motion gate (> 25%)', L.suppressed, L);
}
cr.results.checks = cc;
writeFileSync(join(OUT2, 'results.json'), JSON.stringify(cr.results, null, 2));
for (const c of cc) console.log(c.ok ? 'PASS' : 'FAIL', c.name, JSON.stringify(c.detail));
const cbad = cc.filter(c => !c.ok);
console.log(`${cc.length - cbad.length}/${cc.length} cache checks passed`);
bad.push(...cbad);


// ---- LB 0.16.0 lane C: top-down synthetic warp proof (docs/evidence/topdown)
const OUT3 = join(ROOT, 'docs', 'evidence', 'topdown');
const td = await pg.evaluate(() => H.runTopDown());
mkdirSync(OUT3, {recursive: true});
for (const [k, v] of Object.entries(td.images)) writeFileSync(join(OUT3, k + '.png'), Buffer.from(v, 'base64'));
const tc = [], tchk = (name, ok, detail) => { tc.push({name, ok: !!ok, detail}); };
for (const [k, c] of Object.entries(td.results.cases)) {
  const a = c.lifts['0deg'], b = c.lifts['5deg'], d = c.lifts['15deg'];
  tchk(`topdown ${k}: 0 deg is identity (diff vs identity < 0.5)`, a.meanAbsDiffVsIdentity < 0.5, a.meanAbsDiffVsIdentity);
  tchk(`topdown ${k}: 5 deg visibly changes the picture (diff > 2)`, b.meanAbsDiffVsIdentity > 2, b.meanAbsDiffVsIdentity);
  tchk(`topdown ${k}: 15 deg changes it more than 5 deg`, d.meanAbsDiffVsIdentity > b.meanAbsDiffVsIdentity, [b.meanAbsDiffVsIdentity, d.meanAbsDiffVsIdentity]);
  tchk(`topdown ${k}: applied angles are 0 / 5 / 15`, a.appliedDeg === 0 && b.appliedDeg === 5 && d.appliedDeg === 15, [a.appliedDeg, b.appliedDeg, d.appliedDeg]);
  tchk(`topdown ${k}: crop zoom never loses coverage (cropped >= uncropped - 0.5 pt)`, [b, d].every(x => x.coverageCropped >= x.coverageNoCrop - 0.005), [b, d].map(x => [x.coverageNoCrop, x.coverageCropped, x.cropZoom]));
  if (k === 'B') for (const [n, x] of [['5', b], ['15', d]]) {
    // the red CENTROID moves with the whole box (top + front face), so compare direction, not exact analytic top-point px; truth check is the real one
    tchk(`topdown B ${n} deg: box moves down in frame like the analytic top point (same sign, dx ~ 0)`, x.boxTopShiftPx.measured.dy > 5 && x.boxTopShiftPx.analytic.dy > 5 && Math.abs(x.boxTopShiftPx.measured.dx) < 3, x.boxTopShiftPx);
    tchk(`topdown B ${n} deg: box vs ray-cast truth (identity-bias corrected) <= 4 px`, x.boxTopVsTruthPx <= 4, x.boxTopVsTruthPx);
  }
}
td.results.checks = tc;
writeFileSync(join(OUT3, 'results.json'), JSON.stringify(td.results, null, 2));
const badTd = tc.filter(c => !c.ok);
for (const c of tc) console.log(c.ok ? 'PASS' : 'FAIL', c.name, JSON.stringify(c.detail));
console.log(`topdown: ${tc.length - badTd.length}/${tc.length} checks passed`);
await b.close(); srv.close(); process.exit(bad.length || badTd.length ? 1 : 0);

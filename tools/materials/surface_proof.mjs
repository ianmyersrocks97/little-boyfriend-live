// Phase 4 proof: node tools/materials/surface_proof.mjs [--only=id,id] [--out=dir] [--quick]
// Serves the repo (and the BASE commit's shader folder at /base/) to Chromium + SwiftShader, renders legacy vs surface variants on synthetic
// RGB+depth fixtures, proves the flag-off path is pixel-identical to the base commit, compiles every shader (WebGL1 strict + WebGL2).
// Writes docs/evidence/perspective-materials/* and results.json. Reuses D:/Repos/myr5-e2e playwright (no npm install).
import {createRequire} from 'node:module';
import {createServer} from 'node:http';
import {readFileSync, writeFileSync, mkdirSync, existsSync, statSync, readdirSync} from 'node:fs';
import {resolve, extname, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';
import {tmpdir} from 'node:os';

const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..');
const arg = k => (process.argv.find(a => a.startsWith('--' + k + '=')) || '').slice(k.length + 3);
const OUT = arg('out') || join(ROOT, 'docs/evidence/perspective-materials'), only = arg('only'), quick = process.argv.includes('--quick'), SCENES = arg('scenes');
const BASE = process.env.BASE_COMMIT || 'a5d594d';
const W = 720, H = 1280, SC = +(arg('scale') || 0.42);
mkdirSync(OUT, {recursive: true});
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');

// base commit shaders (the "before" side of the regression proof)
const baseDir = join(tmpdir(), 'lbf-base-' + BASE); mkdirSync(baseDir, {recursive: true});
execFileSync('git', ['-C', ROOT, 'archive', BASE, '--format=tar', '-o', join(baseDir, 'base.tar'), 'app/src/main/assets/shaders/material'], {stdio: 'inherit'});
execFileSync('tar', ['-xf', 'base.tar'], {cwd: baseDir}); // relative: GNU tar reads `C:` as a remote host
const baseLib = '/base/app/src/main/assets/shaders/material/';
const MIME = {'.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json', '.glsl': 'text/plain', '.png': 'image/png'};
const srv = createServer((q, s) => {
  const u = decodeURIComponent(new URL(q.url, 'http://x').pathname);
  const p = u.startsWith('/base/') ? join(baseDir, u.slice(6)) : join(ROOT, u);
  if (!existsSync(p) || statSync(p).isDirectory()) { s.writeHead(404).end(); return; }
  s.writeHead(200, {'content-type': MIME[extname(p)] || 'application/octet-stream'}).end(readFileSync(p));
}).listen(0);
const port = srv.address().port;
const b = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const open = async lib => { const pg = await b.newPage(); pg.on('pageerror', e => console.log('pageerror:', e.message)); pg.on('console', m => { if (m.type() === 'error') console.log('page:', m.text()); });
  await pg.goto(`http://127.0.0.1:${port}/tools/materials/surface.html${lib ? '?lib=' + lib : ''}`); await pg.waitForFunction(() => window.H && window.P && window.F, null, {timeout: 30000}); return pg; };

const results = {commit: execFileSync('git', ['-C', ROOT, 'rev-parse', '--short', 'HEAD']).toString().trim(), base: BASE, size: [W, H], renderer: '', compile: {}, regression: {}, scale: {}, diff: {}, timing: {}};
const pg = await open('');
await pg.evaluate(() => H.loadLib());
const reg = JSON.parse(readFileSync(join(ROOT, 'app/src/main/assets/shaders/material/materials.json'), 'utf8')).materials;
const baseReg = JSON.parse(execFileSync('git', ['-C', ROOT, 'show', `${BASE}:app/src/main/assets/shaders/material/materials.json`]).toString()).materials;
results.renderer = (await pg.evaluate(() => H.info())).renderer2;

// 1. compile everything (legacy assembly of legacy passes, dual in screen mode, every surface variant), WebGL1 strict + WebGL2
const comp = await pg.evaluate(() => H.compileAll());
let bad = 0, n = 0; for (const [v, o] of Object.entries(comp)) for (const [f, x] of Object.entries(o)) { n++; if (x !== 'ok') { bad++; console.log('COMPILE FAIL', v, f, x); } }
results.compile = {combos: n, failures: bad, detail: comp};
console.log('compile combos', n, 'failures', bad);

// 2. regression: every pre-existing look, flag-off assembly, base commit vs this tree, same fixtures, hash + mean abs diff
const scenes = await pg.evaluate(() => P.scenes());
const baseIds = baseReg.filter(m => m.passes.length).map(m => m.id);
const cur = await pg.evaluate(([ids, sc, w, h]) => P.legacyHashes(ids, sc, w, h), [baseIds, scenes, W, H]);
const pgB = await open(baseLib); await pgB.evaluate(() => H.loadLib());
const old = await pgB.evaluate(([ids, sc, w, h]) => P.legacyHashes(ids, sc, w, h), [baseIds, scenes, W, H]);
let same = 0, total = 0; const mism = [];
for (const id of baseIds) for (const sc of scenes) { total++; if (cur[id][sc] === old[id][sc]) same++; else mism.push(`${id}/${sc}`); }
results.regression = {baseCommit: BASE, looks: baseIds.length, scenes: scenes, renders: total, identical: same, mismatches: mism, hashesBase: old, hashesNow: cur,
  note: 'flag-off = legacy assembly (PRECISION + common + pass) of every pre-existing look; FNV-1a of the 720x1280 RGBA readback, base commit vs this tree'};
console.log(`regression: ${same}/${total} renders pixel-identical to ${BASE}`, mism.length ? mism : '');
await pgB.close();

// 3. surface vs legacy evidence
const withSurf = reg.filter(m => m.surface && (!only || only.split(',').includes(m.id)));
const ids = withSurf.map(m => m.id), names = withSurf.map(m => m.name);
writeFileSync(join(OUT, '00_inputs_rgb_and_depth.jpg'), Buffer.from((await pg.evaluate(([s, w, h]) => P.inputs(s, w, h), [scenes, W, H])).split(',')[1], 'base64'));
for (const m of withSurf) {
  const sc = SCENES ? SCENES.split(',') : quick ? ['box', 'wall'] : scenes;
  const url = await pg.evaluate(([id, s, w, h, label, k]) => P.sbs(id, s, w, h, k, label), [m.id, sc, W, H, m.name, SC]);
  writeFileSync(join(OUT, `sbs_${m.id}.jpg`), Buffer.from(url.split(',')[1], 'base64'));
  results.diff[m.id] = {};
  for (const s of scenes) {
    results.diff[m.id][s] = await pg.evaluate(([id, s, w, h]) => P.meanAbsDiff(P.render(s, id, 'legacy', w, h).data, P.render(s, id, 'surf', w, h).data), [m.id, s, W, H]);
  }
  // scale at the focal plane: on-screen cell period on the fronto wall at the focus depth, legacy vs surface
  const pr = await pg.evaluate(([id, w, h]) => ({l: P.period(P.render('wall', id, 'legacy', w, h).data, w, h), s: P.period(P.render('wall', id, 'surf', w, h).data, w, h)}), [m.id, W, H]);
  const periodic = Math.min(pr.l.corr, pr.s.corr) >= 0.5; // felt / hatch have no regular cell: autocorrelation is noise
  results.scale[m.id] = periodic ? {legacyPeriodPx: pr.l.lag, surfacePeriodPx: pr.s.lag, ratio: +(pr.s.lag / Math.max(pr.l.lag, 1)).toFixed(2), corr: [pr.l.corr, pr.s.corr]} : {note: 'not periodic (texture-driven), no cell period to compare', corr: [pr.l.corr, pr.s.corr]};
  results.timing[m.id] = {legacyMs: await pg.evaluate(([id, w, h]) => P.timing('box', id, 'legacy', w, h), [m.id, W, H]), surfaceMs: await pg.evaluate(([id, w, h]) => P.timing('box', id, 'surf', w, h), [m.id, W, H]),
    note: 'SwiftShader CPU wall time at 720x1280, NOT a phone GPU number'};
  console.log(m.id, 'scale', JSON.stringify(results.scale[m.id]), 'ms', JSON.stringify(results.timing[m.id]));
}
if (ids.length) {
  const url = await pg.evaluate(([i, nm, w, h]) => P.contact(i, nm, 'box', w, h), [ids, names, W, H]);
  writeFileSync(join(OUT, 'contact_sheet_box.jpg'), Buffer.from(url.split(',')[1], 'base64'));
  const url2 = await pg.evaluate(([i, nm, w, h]) => P.contact(i, nm, 'round', w, h), [ids, names, W, H]);
  writeFileSync(join(OUT, 'contact_sheet_round.jpg'), Buffer.from(url2.split(',')[1], 'base64'));
}
if (!only) writeFileSync(join(OUT, 'results.json'), JSON.stringify(results, null, 1));
await b.close(); srv.close();
process.exit(bad || mism.length ? 1 : 0);

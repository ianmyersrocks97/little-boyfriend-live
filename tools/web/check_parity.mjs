// Fails if web/effects.v1.json, web/gen/shaders.mjs, the JS math modules or web/frames drift from the Kotlin source of truth.
//   node tools/web/check_parity.mjs            -> check (exit 1 on any drift)
//   node tools/web/check_parity.mjs --write    -> regenerate the Kotlin-derived parts of web/effects.v1.json (the "web" section is kept)
import {readFileSync, writeFileSync, existsSync, readdirSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import {resolve, dirname} from 'node:path';
import {fileURLToPath, pathToFileURL} from 'node:url';
import {extractAll} from './extract_shaders.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const KT = root + '/app/src/main/java/com/mominc/lbf/';
const ASSETS = root + '/app/src/main/assets/frames/';
const kt = f => readFileSync(KT + f, 'utf8').replace(/\r\n/g, '\n');
const num = s => { s = s.replace(/_/g, '').replace(/[fFL]$/, ''); const v = Number(s); if (!Number.isFinite(v)) throw new Error('bad number ' + s); return v; };
const NUM = String.raw`-?[\d_]*\.?\d+(?:[eE][-+]?\d+)?[fL]?`;
const must = (m, what) => { if (!m) throw new Error('cannot parse Kotlin: ' + what); return m; };
const body = (src, open, what) => { const i = src.indexOf(open); if (i < 0) throw new Error('missing ' + what); return src.slice(i); };
const floats = text => text.split(',').map(t => t.trim()).filter(Boolean);

function constVal(src, name, what = name) { return num(must(src.match(new RegExp(String.raw`const val ${name} = (${NUM})`)), what)[1]); }
function varVal(src, name) { return num(must(src.match(new RegExp(String.raw`va[lr] ${name}(?::\s*\w+)? = (${NUM})`)), name)[1]); }

// ---------------------------------------------------------------- derive from Kotlin
export function derive() {
  const look = kt('Look.kt'), cad = kt('Cadence.kt'), tempo = kt('TempoModel.kt'), depth = kt('DepthMath.kt'), fm = kt('FrameMath.kt');
  const mat = kt('MaterialColor.kt'), pal = kt('FramePalette.kt'), glass = kt('GlassFilter.kt'), mini = kt('MiniatureFilter.kt'), fin = kt('FinishFilter.kt');
  const stab = kt('Stability.kt'), vc = kt('ViewfinderCoordinator.kt');

  // ---- Look params + presets
  const params = [...look.matchAll(new RegExp(String.raw`Param\("(\w+)", "([^"]*)", (${NUM}), (${NUM}), (null|${NUM})(?:, since = (\d+))?(?:, def = (${NUM}))?\)`, 'g'))]
    .map(m => ({key: m[1], label: m[2], min: num(m[3]), max: num(m[4]), neutral: m[5] === 'null' ? null : num(m[5]), since: m[6] ? Number(m[6]) : 1, def: m[7] != null ? num(m[7]) : (m[5] === 'null' ? 0 : num(m[5]))}));
  if (params.length !== 20) throw new Error('expected 20 look params, got ' + params.length);
  const v1tail = floats(must(look.match(/private fun v1\(vararg v: Float\) = v \+ floatArrayOf\(([^)]*)\)/), 'v1 tail')[1]).map(num);
  const strongBody = must(look.match(/private fun strong\(grain: Float\) = floatArrayOf\(([^)]*)\)/), 'strong')[1];
  const mapBody = must(look.match(/val BUILT_IN: LinkedHashMap<String, FloatArray> = linkedMapOf\(([\s\S]*?)\n  \)\n/), 'BUILT_IN')[1];
  const presets = {};
  for (const m of mapBody.matchAll(/"([^"]+)" to (strong|floatArrayOf|v1)\(([^)]*)\)/g)) {
    let vals;
    if (m[2] === 'strong') vals = floats(strongBody).map(t => (t === 'grain' ? num(m[3]) : num(t)));
    else if (m[2] === 'v1') vals = [...floats(m[3]).map(num), ...v1tail];
    else vals = floats(m[3]).map(num);
    if (vals.length !== params.length) throw new Error(`preset ${m[1]} has ${vals.length} values`);
    presets[m[1]] = Object.fromEntries(params.map((p, i) => [p.key, vals[i]]));
  }
  const speeds = floats(must(look.match(/val SPEEDS = floatArrayOf\(([^)]*)\)/), 'SPEEDS')[1]).map(num);
  const lookOut = {
    schema: constVal(look, 'SCHEMA'), default: must(look.match(/const val DEFAULT = "([^"]+)"/), 'DEFAULT')[1], params, presets, speeds, grainAmp: constVal(fin, 'GRAIN_AMP'),
  };

  // ---- tempo modes + model
  const modesBody = must(cad.match(/val PRESETS = linkedMapOf\(([^)]*)\)/), 'Cadence.PRESETS')[1];
  const LIVE = must(cad.match(/const val LIVE = "([^"]+)"/), 'LIVE')[1];
  const modes = {};
  for (const t of floats(modesBody)) { const m = must(t.match(/^(?:"([^"]+)"|(LIVE)) to (\S+)$/), 'preset ' + t); modes[m[2] ? LIVE : m[1]] = num(m[3]); }
  const half = must(cad.match(/const val HALF_TICK_NS = 1_000_000_000L \/ (\d+)/), 'HALF_TICK_NS');
  const tm = tempo.match(/var targetDelay = ([\d.]+); var maxDelay = ([\d.]+); var holdSec = ([\d.]+); var speed = ([\d.]+)/);
  const tm2 = tempo.match(/var safety = ([\d.]+); var minSpacing = ([\d.]+)/);
  const mo = must(tempo.match(/class MotionOnset\(private val need: Int = (\d+), private val quiet: Double = ([\d.]+), private val floorHi: Float = ([\d.]+f)\)/), 'MotionOnset');
  const tempoOut = {
    modes, live: LIVE,
    cadence: {HALF_TICK_MS: 1000 / Number(half[1]), LIVE},
    model: {targetDelay: num(tm[1]), maxDelay: num(tm[2]), holdSec: num(tm[3]), speed: num(tm[4]), safety: num(tm2[1]), minSpacing: num(tm2[2]),
      maxAge: varVal(tempo, 'maxAge'), MIN_HOLD: constVal(tempo, 'MIN_HOLD')},
    onset: {need: Number(mo[1]), quiet: num(mo[2]), floorHi: num(mo[3])},
    frameDiff: {CENTRE_WEIGHT: constVal(stab, 'CENTRE_WEIGHT')},
  };

  // ---- depth
  const dpHead = must(depth.match(/data class DepthParams\(([\s\S]*?)\n\) \{/), 'DepthParams')[1];
  const dpDefaults = Object.fromEntries([...dpHead.matchAll(new RegExp(String.raw`val (\w+): Float = (${NUM})`, 'g'))].map(m => [m[1], num(m[2])]));
  const dpRanges = Object.fromEntries([...depth.matchAll(new RegExp(String.raw`f\("(\w+)", d\.\w+, (${NUM}), (${NUM})\)`, 'g'))].map(m => [m[1], [num(m[2]), num(m[3])]]));
  const lay = (re, what) => must(depth.match(re), what);
  const rimL = lay(/val rim get\(\) = Layer\(rimStart, (\S+), (\S+), (\S+)\)/, 'rim layer'), wallL = lay(/val wall get\(\) = Layer\(max\((\S+), rimStart \+ (\S+)\), (\S+), (\S+), (\S+)\)/, 'wall layer');
  const camL = lay(/val cam get\(\) = Layer\(camStart, (\S+), camDelayMs, camDurMs\)/, 'cam layer'), blurL = lay(/val blur get\(\) = Layer\(DepthMath\.BLUR_START_PX, (\S+), (\S+), (\S+)\)/, 'blur layer');
  const dmBody = body(depth, 'object DepthMath {', 'DepthMath');
  const dm = Object.fromEntries(['BLUR_START_PX', 'PARALLAX_CAP', 'RESP_RIM', 'RESP_WALL', 'RESP_CAM', 'PARALLAX_TAU', 'SDF_RANGE'].map(k => [k, constVal(dmBody, k)]));
  const depthOut = {
    params: dpDefaults, ranges: dpRanges,
    layers: {rim: {end: num(rimL[1]), delayMs: num(rimL[2]), durMs: num(rimL[3])}, wall: {minStart: num(wallL[1]), rimPlus: num(wallL[2]), end: num(wallL[3]), delayMs: num(wallL[4]), durMs: num(wallL[5])},
      cam: {end: num(camL[1])}, blur: {end: num(blurL[1]), delayMs: num(blurL[2]), durMs: num(blurL[3])}},
  };

  // ---- frame math + tune
  const fmc = {OVERSCAN: constVal(fm, 'OVERSCAN'), SIGN_X: constVal(fm, 'SIGN_X'), SIGN_Y: constVal(fm, 'SIGN_Y'), RESERVE_USE: constVal(fm, 'RESERVE_USE')};
  const tuneHead = must(fm.match(/data class FrameTune\(([\s\S]*?)\n\) \{/), 'FrameTune')[1];
  const tuneDefaults = Object.fromEntries([...tuneHead.matchAll(new RegExp(String.raw`val (\w+): Float = (${NUM})`, 'g'))].map(m => [m[1], num(m[2])]));
  const tuneRanges = Object.fromEntries([...fm.matchAll(new RegExp(String.raw`f\("(\w+)", d\.\w+, (${NUM}), (${NUM})\)`, 'g'))].map(m => [m[1], [num(m[2]), num(m[3])]]));

  // ---- material + frame palette
  const palettes = Object.fromEntries([...mat.matchAll(/"(\w+)" to intArrayOf\(([^)]*)\)/g)].map(m => [m[1], floats(m[2]).map(t => Number(t.replace(/_/g, '')))]));
  const defMetal = must(pal.match(/DEFAULT_METAL = 0xFF([0-9A-Fa-f]{6})\.toInt\(\)/), 'DEFAULT_METAL')[1], defStrip = must(pal.match(/DEFAULT_STRIP = 0xFF([0-9A-Fa-f]{6})\.toInt\(\)/), 'DEFAULT_STRIP')[1];
  const hs = must(pal.match(/val HUE_STEPS = IntArray\((\d+)\) \{ it \* (\d+) \}/), 'HUE_STEPS');
  const metalHsl = must(pal.match(/IntArray\(HUE_STEPS\.size\) \{ hsl\(HUE_STEPS\[it\] \* (\S+), (\S+), (\S+)\) \}/), 'METAL hsl');
  const stripHsl = must(pal.match(/else hsl\(HUE_STEPS\[clamp\(metalIdx\) - 1\] \* (\S+), (\S+), (\S+)\)/), 'tintedStrip hsl');
  const sh = must(pal.match(/fun shades\(pm: Int\) = intArrayOf\(mix\(pm, (\S+), 0xFFFFFF\), mix\(pm, (\S+), 0x000000\), mix\(pm, (\S+), 0x000000\), mix\(pm, (\S+), 0xFFFFFF\)\)/), 'shades');
  const ss = must(pal.match(/fun stripSeq\(c: Int\) = intArrayOf\(c, mix\(c, (\S+), 0x000000\), c, mix\(c, (\S+), 0xFFFFFF\)\)/), 'stripSeq');
  const palOut = {defaultMetal: '#' + defMetal.toUpperCase(), defaultStrip: '#' + defStrip.toUpperCase(), hueSteps: Array.from({length: Number(hs[1])}, (_, i) => i * Number(hs[2])),
    metal: {hueDeg: num(metalHsl[1]), s: num(metalHsl[2]), l: num(metalHsl[3])}, strip: {hueDeg: num(stripHsl[1]), s: num(stripHsl[2]), l: num(stripHsl[3])},
    shades: [1, 2, 3, 4].map(i => num(sh[i].replace(/,$/, ''))), stripSeq: [num(ss[1].replace(/,$/, '')), num(ss[2].replace(/,$/, ''))]};

  // ---- GL/pipeline constants
  const gc = body(glass, 'companion object {', 'Glass companion'), mc = body(mini, 'companion object {', 'Miniature companion');
  const ringM = must(mc.match(/const val RING_BUDGET = (\d+)L \* (\d+) \* (\d+)/), 'RING_BUDGET');
  const constants = {
    depthMath: dm, frameMath: fmc,
    glass: {GLASS_K: constVal(gc, 'GLASS_K'), PARALLAX: constVal(gc, 'PARALLAX'), PARALLAX_TAU: constVal(gc, 'PARALLAX_TAU'), STEP: constVal(gc, 'STEP'), SW: constVal(gc, 'SW'), SH: constVal(gc, 'SH'), RW: constVal(gc, 'RW'), RH: constVal(gc, 'RH')},
    miniature: {STEP: constVal(mc, 'STEP'), RING_BUDGET_BYTES: Number(ringM[1]) * Number(ringM[2]) * Number(ringM[3]), LUMA_W: varVal(mini, 'lumaW')},
    pose: {GYRO_THR: constVal(stab, 'GYRO_THR'), safeDeg: varVal(vc, 'safeDeg'), limitDeg: varVal(vc, 'limitDeg')},
    reveal: {finalScale: varVal(vc, 'finalScale'), revealMs: varVal(vc, 'revealMs')},
  };

  // ---- frames: layout.json per id, in the order of MaterialColor palettes (= SceneStyle picker order)
  const frames = Object.keys(palettes).map(id => {
    const L = JSON.parse(readFileSync(ASSETS + id + '/layout.json', 'utf8'));
    return {id, w: L.w, h: L.h, aperture: L.aperture, neutral: L.neutral, reserveX: L.reserveX};
  });
  return {look: lookOut, tempo: tempoOut, depth: depthOut, frameTune: {defaults: tuneDefaults, ranges: tuneRanges}, material: {palettes},
    framePalette: palOut, constants, frames};
}

// ---------------------------------------------------------------- web-only knobs (not in Kotlin)
const WEB_DEFAULT = {
  quality: {start: 'high', sampleEvery: 45, settleMs: 3000, slowDtMs: 22, slowGpuMs: 20, downAfterMs: 1500, upGpuMs: 9, upSamples: 5, upAfterMs: 8000,
    tiers: [{name: 'high', w: 720, h: 1280, fpsCap: 60}, {name: 'balanced', w: 540, h: 960, fpsCap: 60}, {name: 'low', w: 360, h: 640, fpsCap: 30}]},
  tempo: {ringBudgetBytes: 100663296},
  testPattern: {sweepPeriodS: 4, sweepStart: 0.72, sweepEnd: 0.95},
};

function build() {
  const d = derive();
  return {schemaVersion: 1, ...d, web: WEB_DEFAULT};
}

// ---------------------------------------------------------------- tiny JSON-schema validator (type/required/properties/items/enum/const/minimum/maximum/additionalProperties)
let ROOT = null;
function validate(schema, v, path, errs) {
  if (schema.$ref) schema = schema.$ref.split('/').slice(1).reduce((a, k) => a[k], ROOT);
  const is = (t, x) => (t === 'array' ? Array.isArray(x) : t === 'integer' ? Number.isInteger(x) : t === 'null' ? x === null : t === 'object' ? x && typeof x === 'object' && !Array.isArray(x) : typeof x === t);
  const t = schema.type;
  const ok = !t || (Array.isArray(t) ? t.some(k => is(k, v)) : is(t, v));
  if (!ok) { errs.push(`${path}: expected ${t}`); return; }
  if (Array.isArray(t)) return;
  if ('const' in schema && v !== schema.const) errs.push(`${path}: expected const ${schema.const}`);
  if (schema.enum && !schema.enum.includes(v)) errs.push(`${path}: not in enum`);
  if (typeof v === 'number') { if ('minimum' in schema && v < schema.minimum) errs.push(`${path}: < minimum`); if ('maximum' in schema && v > schema.maximum) errs.push(`${path}: > maximum`); }
  if (t === 'array') { if (schema.minItems && v.length < schema.minItems) errs.push(`${path}: too few items`); v.forEach((x, i) => schema.items && validate(schema.items, x, `${path}[${i}]`, errs)); }
  if (t === 'object') {
    for (const r of schema.required || []) if (!(r in v)) errs.push(`${path}: missing ${r}`);
    for (const [k, x] of Object.entries(v)) {
      const sub = schema.properties?.[k] ?? (typeof schema.additionalProperties === 'object' ? schema.additionalProperties : null);
      if (sub) validate(sub, x, `${path}.${k}`, errs); else if (schema.additionalProperties === false) errs.push(`${path}: unexpected ${k}`);
    }
  }
}

// ---------------------------------------------------------------- compare
const f32 = Math.fround;
function diff(a, b, path, out) {
  if (typeof a === 'number' && typeof b === 'number') { if (f32(a) !== f32(b) && a !== b) out.push(`${path}: ${a} != ${b}`); return; }
  if (a && b && typeof a === 'object' && typeof b === 'object') {
    const ks = new Set([...Object.keys(a), ...Object.keys(b)]);
    for (const k of ks) { if (!(k in a)) out.push(`${path}.${k}: only in second`); else if (!(k in b)) out.push(`${path}.${k}: only in first`); else diff(a[k], b[k], `${path}.${k}`, out); }
    return;
  }
  if (a !== b) { const sh = x => { const j = JSON.stringify(x) ?? 'undefined'; return j.length > 90 ? j.slice(0, 90) + '...' : j; }; out.push(`${path}: ${sh(a)} != ${sh(b)}`); }
}
const sha = f => createHash('sha256').update(readFileSync(f)).digest('hex');

async function main() {
  const wantWrite = process.argv.includes('--write');
  const jsonPath = root + '/web/effects.v1.json';
  if (wantWrite) {
    const prev = existsSync(jsonPath) ? JSON.parse(readFileSync(jsonPath, 'utf8')) : null;
    const out = build(); if (prev?.web) out.web = prev.web;
    writeFileSync(jsonPath, JSON.stringify(out, null, 1) + '\n');
    console.log('wrote web/effects.v1.json');
  }
  const errs = [];
  const fx = JSON.parse(readFileSync(jsonPath, 'utf8'));
  const want = build();

  // 1) effects.v1.json == Kotlin
  const d = []; const {web, schemaVersion, ...kotlinPart} = fx; const {web: _w, schemaVersion: _s, ...wantPart} = want;
  diff(kotlinPart, wantPart, 'effects', d);
  if (schemaVersion !== 1) d.push('schemaVersion != 1');
  errs.push(...d);
  console.log(d.length ? `FAIL effects.v1.json vs Kotlin: ${d.length} differences` : 'OK   effects.v1.json == Kotlin constants/presets/palettes/layouts (look, tempo, depth, frame, material, palette, constants, frames)');

  // 2) effects.v1.json validates against its schema
  const schema = ROOT = JSON.parse(readFileSync(root + '/web/effects.schema.json', 'utf8')); const se = [];
  validate(schema, fx, 'effects', se); errs.push(...se);
  console.log(se.length ? `FAIL schema: ${se.slice(0, 5).join('; ')}` : 'OK   effects.v1.json validates against effects.schema.json');

  // 3) generated shaders == Kotlin raw strings
  const shaderMod = (await import(pathToFileURL(root + '/web/gen/shaders.mjs').href)).shaders;
  const sd = []; diff(shaderMod, extractAll(), 'shaders', sd); errs.push(...sd);
  const n = Object.values(shaderMod).reduce((a, g) => a + Object.keys(g).length, 0);
  console.log(sd.length ? `FAIL web/gen/shaders.mjs drifted from Kotlin (${sd.slice(0, 3).join('; ')}); run node tools/web/extract_shaders.mjs` : `OK   web/gen/shaders.mjs == Kotlin shader strings (${n} strings, ${Object.keys(shaderMod).length} files)`);

  // 4) JS modules (the 1:1 ports) carry the same constants/defaults as the Kotlin
  const depth = await import(pathToFileURL(root + '/web/depth.mjs').href), tempo = await import(pathToFileURL(root + '/web/tempo.mjs').href);
  const md = [];
  diff(depth.CONSTANTS.depthMath, want.constants.depthMath, 'depth.mjs.depthMath', md); diff(depth.CONSTANTS.frameMath, want.constants.frameMath, 'depth.mjs.frameMath', md);
  diff(depth.DEPTH_DEFAULTS, want.depth.params, 'depth.mjs.DEPTH_DEFAULTS', md); diff(depth.DEPTH_RANGES, want.depth.ranges, 'depth.mjs.DEPTH_RANGES', md);
  diff(depth.FRAME_TUNE_DEFAULTS, want.frameTune.defaults, 'depth.mjs.FRAME_TUNE_DEFAULTS', md); diff(depth.FRAME_TUNE_RANGES, want.frameTune.ranges, 'depth.mjs.FRAME_TUNE_RANGES', md);
  diff(depth.PALETTES, want.material.palettes, 'depth.mjs.PALETTES', md);
  const L = want.depth.layers, dpj = depth.depthParams();
  diff({rim: dpj.rim, wall: dpj.wall, cam: dpj.cam, blur: dpj.blur}, {
    rim: {start: want.depth.params.rimStart, end: L.rim.end, delayMs: L.rim.delayMs, durMs: L.rim.durMs},
    wall: {start: Math.max(L.wall.minStart, want.depth.params.rimStart + L.wall.rimPlus), end: L.wall.end, delayMs: L.wall.delayMs, durMs: L.wall.durMs},
    cam: {start: want.depth.params.camStart, end: L.cam.end, delayMs: want.depth.params.camDelayMs, durMs: want.depth.params.camDurMs},
    blur: {start: want.constants.depthMath.BLUR_START_PX, end: L.blur.end, delayMs: L.blur.delayMs, durMs: L.blur.durMs}}, 'depth.mjs layers', md);
  const P = want.framePalette, hex = n => '#' + n.toString(16).padStart(6, '0').toUpperCase(), FP = depth.FramePalette;
  diff([hex(FP.DEFAULT_METAL), hex(FP.DEFAULT_STRIP), FP.HUE_STEPS, FP.METAL.slice(1).map(hex)], [P.defaultMetal, P.defaultStrip, P.hueSteps, P.hueSteps.map(h => hex(FP.hsl(h * P.metal.hueDeg, P.metal.s, P.metal.l)))], 'depth.mjs.FramePalette', md);
  diff({a: FP.tintedStrip(1), b: FP.shades(0x808080), c: FP.stripSeq(0xB026FF)}, {a: FP.hsl(P.hueSteps[0] * P.strip.hueDeg, P.strip.s, P.strip.l), b: [FP.mix(0x808080, P.shades[0], 0xFFFFFF), FP.mix(0x808080, P.shades[1], 0), FP.mix(0x808080, P.shades[2], 0), FP.mix(0x808080, P.shades[3], 0xFFFFFF)],
    c: [0xB026FF, FP.mix(0xB026FF, P.stripSeq[0], 0), 0xB026FF, FP.mix(0xB026FF, P.stripSeq[1], 0xFFFFFF)]}, 'depth.mjs.FramePalette.derived', md);
  diff(tempo.CONSTANTS.cadence, want.tempo.cadence, 'tempo.mjs.cadence', md); diff(tempo.CONSTANTS.tempoModel, want.tempo.model, 'tempo.mjs.tempoModel', md);
  diff(tempo.CONSTANTS.motionOnset, want.tempo.onset, 'tempo.mjs.motionOnset', md); diff(tempo.CONSTANTS.frameDiff, want.tempo.frameDiff, 'tempo.mjs.frameDiff', md); diff(tempo.PRESETS, want.tempo.modes, 'tempo.mjs.PRESETS', md);
  errs.push(...md);
  console.log(md.length ? `FAIL JS ports drifted: ${md.slice(0, 5).join('; ')}` : 'OK   web/depth.mjs + web/tempo.mjs constants == Kotlin (DepthMath, FrameMath, FrameTune, palettes, layers, Cadence, TempoModel, MotionOnset, FrameDiff)');

  // 5) frame assets byte-identical
  const fd = [];
  for (const id of readdirSync(ASSETS)) for (const f of readdirSync(ASSETS + id)) {
    const w = `${root}/web/frames/${id}/${f}`;
    if (!existsSync(w)) fd.push(`missing web/frames/${id}/${f}`); else if (sha(w) !== sha(ASSETS + id + '/' + f)) fd.push(`differs web/frames/${id}/${f}`);
  }
  errs.push(...fd);
  console.log(fd.length ? `FAIL frames: ${fd.slice(0, 4).join('; ')}` : `OK   web/frames == app/src/main/assets/frames (${readdirSync(ASSETS).length} frames, byte-identical)`);

  // 6) Material Worlds library == the pinned lab commit, byte for byte (web/materials/SOURCE.txt names it)
  {
    const COMMIT = '93218dd', DIR = 'app/src/main/assets/shaders/material/', md2 = [];
    const files = execFileSync('git', ['ls-tree', '-r', '--name-only', COMMIT, DIR], {cwd: root, encoding: 'utf8'}).split('\n').filter(Boolean);
    for (const f of files) {
      const rel = f.slice(DIR.length), w = `${root}/web/materials/${rel}`;
      if (!existsSync(w)) { md2.push('missing web/materials/' + rel); continue; }
      const want = execFileSync('git', ['show', `${COMMIT}:${f}`], {cwd: root, maxBuffer: 1 << 26});
      if (!want.equals(readFileSync(w))) md2.push('differs web/materials/' + rel);
    }
    errs.push(...md2);
    console.log(md2.length ? `FAIL materials: ${md2.slice(0, 4).join('; ')}` : `OK   web/materials == ${COMMIT}:${DIR} (${files.length} files, byte-identical)`);
  }

  if (errs.length) { console.error(`\nPARITY FAILED (${errs.length} problems)`); for (const e of errs.slice(0, 30)) console.error('  ' + e); process.exit(1); }
  console.log('\nPARITY OK');
}
main().catch(e => { console.error(e); process.exit(1); });

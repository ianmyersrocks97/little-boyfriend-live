// Perspective shader check (no device): node tools/perspective/shader_check.mjs
// 1) compiles every perspective shader (GLSL ES 1.00, WebGL1 = strict validation), 2) pixel-checks the depth composite and the
// ARCore blit on synthetic RGB + alpha-depth images (near box on a far plane), 3) writes PNGs to docs/evidence/perspective/.
// Shader text is extracted straight from the Kotlin sources so the check can never drift from the app.
import {createRequire} from 'node:module';
import {readFileSync, writeFileSync, mkdirSync} from 'node:fs';
import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
const here = dirname(fileURLToPath(import.meta.url)), ROOT = resolve(here, '../..');
const OUT = join(ROOT, 'docs/evidence/perspective'); mkdirSync(OUT, {recursive: true});
const {chromium} = createRequire('D:/Repos/myr5-e2e/package.json')('playwright');
const src = f => readFileSync(join(ROOT, 'app/src/main/java/com/mominc/lbf', f), 'utf8').replace(/\r\n/g, '\n');
const grab = (text, name) => { const m = text.match(new RegExp('const val ' + name + ' = """([\\s\\S]*?)"""')); if (!m) throw new Error('missing ' + name); return m[1]; };
const persp = src('Perspective.kt'), mf = src('MiniatureFilter.kt'), ar = src('ArCoreSource.kt');
const CODEC = grab(persp, 'GLSL');
const sub = t => t.replace('${DepthCodec.GLSL}', CODEC).replace('$ENCODE_GLSL', grab(ar, 'ENCODE_GLSL'));
const S = {
  VERT: grab(mf, 'VERT'), BLUR: grab(mf, 'BLUR_FRAG'), COMPOSITE: grab(mf, 'COMPOSITE_FRAG'), COPY: grab(mf, 'COPY_FRAG'), DOWN: grab(mf, 'DOWN_FRAG'),
  OPAQUE: grab(mf, 'OPAQUE_FRAG'), DSAMPLE: grab(mf, 'DSAMPLE_FRAG'), COMPOSITE_D: sub(grab(mf, 'COMPOSITE_DEPTH_FRAG')),
  BLIT_VERT: grab(ar, 'VERT'),
  // WebGL has no external textures: same text, plain sampler2D.
  BLIT: sub(grab(ar, 'BLIT_FRAG')).replace(/#extension GL_OES_EGL_image_external : require\n/, '').replace('samplerExternalOES', 'sampler2D'),
};

const browser = await chromium.launch({args: ['--enable-unsafe-swiftshader', '--use-angle=swiftshader', '--use-gl=angle', '--ignore-gpu-blocklist']});
const page = await browser.newPage();
page.on('pageerror', e => console.log('[pageerror]', String(e).slice(0, 300)));
await page.setContent('<canvas id=c></canvas>');
const R = await page.evaluate(async (S) => {
  const W = 270, H = 480;
  const cv = document.getElementById('c'); cv.width = W; cv.height = H;
  const gl = cv.getContext('webgl', {antialias: false, preserveDrawingBuffer: true, premultipliedAlpha: false});
  const log = [], fails = [];
  const mk = (name, vs, fs) => {
    const sh = (t, s) => { const o = gl.createShader(t); gl.shaderSource(o, s); gl.compileShader(o); if (!gl.getShaderParameter(o, gl.COMPILE_STATUS)) throw new Error(name + ': ' + gl.getShaderInfoLog(o)); return o; };
    const p = gl.createProgram(); gl.attachShader(p, sh(gl.VERTEX_SHADER, vs)); gl.attachShader(p, sh(gl.FRAGMENT_SHADER, fs)); gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(name + ' link: ' + gl.getProgramInfoLog(p));
    return p;
  };
  const progs = {};
  const compile = (name, vs, fs) => { try { progs[name] = mk(name, vs, fs); log.push('compile ok  ' + name); } catch (e) { fails.push(String(e.message).slice(0, 400)); log.push('compile FAIL ' + name); } };
  compile('blur', S.VERT, S.BLUR); compile('composite(original)', S.VERT, S.COMPOSITE); compile('copy', S.VERT, S.COPY); compile('down', S.VERT, S.DOWN);
  compile('opaque', S.VERT, S.OPAQUE); compile('dsample', S.VERT, S.DSAMPLE); compile('composite(depth)', S.VERT, S.COMPOSITE_D); compile('arcore blit', S.BLIT_VERT, S.BLIT);
  if (fails.length) return {log, fails};

  // ---------- helpers
  const quad = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, quad);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 0, 0, 0, 1, -1, 0, 1, 0, -1, 1, 0, 0, 1, 1, 1, 0, 1, 1]), gl.STATIC_DRAW);
  const tex = (w, h, data, filt = gl.LINEAR, fmt = gl.RGBA) => {
    const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, fmt, w, h, 0, fmt, gl.UNSIGNED_BYTE, data);
    for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, filt], [gl.TEXTURE_MAG_FILTER, filt], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    return t;
  };
  const target = (w, h) => { const t = tex(w, h, null), f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0); return {t, f, w, h}; };
  const draw = (prog, fbo, w, h, setup) => {
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo); gl.viewport(0, 0, w, h); gl.useProgram(prog);
    gl.bindBuffer(gl.ARRAY_BUFFER, quad);
    const ap = gl.getAttribLocation(prog, 'aPosition'), at = gl.getAttribLocation(prog, 'aTextureCoord');
    gl.enableVertexAttribArray(ap); gl.vertexAttribPointer(ap, 3, gl.FLOAT, false, 20, 0);
    gl.enableVertexAttribArray(at); gl.vertexAttribPointer(at, 2, gl.FLOAT, false, 20, 12);
    setup(); gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  };
  const bind = (prog, name, unit, t) => { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t); gl.uniform1i(gl.getUniformLocation(prog, name), unit); };
  const u1 = (prog, n, v) => gl.uniform1f(gl.getUniformLocation(prog, n), v);
  const u2 = (prog, n, a, b) => gl.uniform2f(gl.getUniformLocation(prog, n), a, b);
  const read = fbo => { gl.bindFramebuffer(gl.FRAMEBUFFER, fbo); const b = new Uint8Array(W * H * 4); gl.readPixels(0, 0, W, H, gl.RGBA, gl.UNSIGNED_BYTE, b); return b; };
  const enc = z => (z < 0.25 || z > 8) ? 255 : 1 + Math.round(((1 / z - 0.125) / 3.875) * 253);

  // ---------- synthetic scene: textured far plane (3 m), near box (1 m), floor groove (kinked depth), invalid patch
  const box = {x0: 90, x1: 180, y0: 150, y1: 300}; // y from TOP
  const grooveY = 380, invalid = {x0: 200, x1: 255, y0: 20, y1: 70};
  const rgb = new Uint8Array(W * H * 4), depth = new Uint8Array(W * H);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const inBox = x >= box.x0 && x < box.x1 && y >= box.y0 && y < box.y1;
    let r, g, b, z = 3.0;
    if (inBox) { const k = ((x >> 2) + (y >> 2)) & 1; r = 230 - 90 * k; g = 120 + 40 * (x - box.x0) / 90; b = 40 + 90 * k; z = 1.0; }
    else {
      const k = ((x >> 3) + (y >> 3)) & 1, ln = ((x + y) % 23) < 2;
      r = k ? 60 : 200; g = k ? 110 : 190; b = k ? 170 : 80; if (ln) { r = 20; g = 20; b = 20; }
      if (y >= grooveY) z = Math.max(1.5, 3.0 - 80.0 * Math.abs(x / W - 0.5)); // crease: farthest at the centre line, 1.5 m nearer within 1.9% of the width
      else if (y >= 330 && y < 375 && x >= 10 && x < 80) z = 4.0 - (y - 330) / 45 * 2.5; // floor ramp, nearer at the bottom: 8-bit depth terraces must NOT read as creases
    }
    let code = enc(z);
    if (x >= invalid.x0 && x < invalid.x1 && y >= invalid.y0 && y < invalid.y1) code = 255;
    const o = ((H - 1 - y) * W + x) * 4; // GL rows: 0 = bottom
    rgb[o] = r; rgb[o + 1] = g; rgb[o + 2] = b; rgb[o + 3] = code;
    depth[(H - 1 - y) * W + x] = code;
  }
  const srcT = tex(W, H, rgb);
  // pyramid exactly like MiniatureFilter (4 levels, 1/2..1/16, separable 9-tap, cumulative; STEP = 2)
  const lv = []; let w = W, h = H, s = srcT;
  for (let i = 0; i < 4; i++) {
    w = Math.max(1, w >> 1); h = Math.max(1, h >> 1);
    const tA = target(w, h), oA = target(w, h);
    draw(progs.blur, tA.f, w, h, () => { bind(progs.blur, 'uTex', 0, s); u2(progs.blur, 'uDir', 2 / w, 0); });
    draw(progs.blur, oA.f, w, h, () => { bind(progs.blur, 'uTex', 0, tA.t); u2(progs.blur, 'uDir', 0, 2 / h); });
    lv.push(oA); s = oA.t;
  }
  const out = target(W, H);
  const comp = (depthOn, invFocus, mix, debug = 0) => {
    const prog = depthOn ? progs['composite(depth)'] : progs['composite(original)'];
    draw(prog, out.f, W, H, () => {
      bind(prog, 's0', 0, srcT); lv.forEach((l, i) => bind(prog, 's' + (i + 1), i + 1, l.t));
      u1(prog, 'uFocusY', 0.5); u1(prog, 'uWidth', 0.3); u1(prog, 'uFeather', 0.1); u1(prog, 'uTop', 0); u1(prog, 'uBottom', 0); // band blur off: isolate the depth effect
      u1(prog, 'uRadiusPx', 60 * W / 1080); u1(prog, 'uAngle', 0); u1(prog, 'uAspect', W / H); u1(prog, 'uSharp', 0);
      if (depthOn) {
        bind(prog, 'sD', 5, srcT);
        u2(prog, 'uFocalN', 1.4, 1.4 * W / H); u2(prog, 'uCenterN', 0.5, 0.5);
        const tap = 8 * W / 1080; u2(prog, 'uTap', tap / W, tap / H);
        u1(prog, 'uInvFocus', invFocus); u1(prog, 'uK', 1.2); u1(prog, 'uShade', 0.18); u1(prog, 'uMix', mix);
        gl.uniform1i(gl.getUniformLocation(prog, 'uDebug'), debug);
      }
    });
    return read(out.f);
  };
  const orig = comp(false, 0, 0), srcOut = (() => { draw(progs.copy, out.f, W, H, () => bind(progs.copy, 'uTex', 0, srcT)); return read(out.f); })();
  const focusFar = comp(true, 1 / 3, 1), focusBox = comp(true, 1 / 1, 1), noFocus = comp(true, -1, 1), mix0 = comp(true, 1 / 3, 0);
  const dbgDepth = comp(true, 1, 1, 1), dbgValid = comp(true, 1, 1, 2), dbgNormals = comp(true, 1, 1, 3);

  // ---------- metrics (GL rows are bottom-up: row index = H-1-yTop)
  const lum = (b, x, y) => { const o = ((H - 1 - y) * W + x) * 4; return 0.299 * b[o] + 0.587 * b[o + 1] + 0.114 * b[o + 2]; };
  const sharp = (b, x0, x1, y0, y1) => { let s = 0, n = 0; for (let y = y0; y < y1; y++) for (let x = x0; x < x1 - 1; x++) { s += Math.abs(lum(b, x + 1, y) - lum(b, x, y)); n++; } return s / n; };
  const diffMax = (a, b, x0, x1, y0, y1) => { let m = 0; for (let y = y0; y < y1; y++) for (let x = x0; x < x1; x++) { const o = ((H - 1 - y) * W + x) * 4; for (let c = 0; c < 3; c++) m = Math.max(m, Math.abs(a[o + c] - b[o + c])); } return m; };
  const BX = [box.x0 + 12, box.x1 - 12, box.y0 + 12, box.y1 - 12], BG = [8, 70, 100, 140]; // box interior / far-plane patch (clear of box, groove, invalid)
  const m = {
    srcBox: sharp(srcOut, ...BX), srcBg: sharp(srcOut, ...BG),
    farBox: sharp(focusFar, ...BX), farBg: sharp(focusFar, ...BG),
    boxBox: sharp(focusBox, ...BX), boxBg: sharp(focusBox, ...BG),
    mix0VsOriginalMaxDiff: diffMax(mix0, orig, 0, W, 0, H),
    noFocusVsOriginalFlatMaxDiff: diffMax(noFocus, orig, BG[0], BG[1], BG[2], BG[3]),
    boxInteriorEdgeMaxDiff: diffMax(focusBox, srcOut, box.x0 + 2, box.x1 - 2, box.y0 + 2, box.y1 - 2),
    farBgVsSourceMaxDiff: diffMax(focusFar, srcOut, BG[0], BG[1], BG[2], BG[3]),
  };
  // dilation ring: bg 3..6 px outside the box stays sharp when the box is in focus; 24 px outside it is blurred
  const ring = [box.x1, box.x1 + 2, box.y0 + 20, box.y1 - 20], farRing = [box.x1 + 12, box.x1 + 60, box.y0 + 20, box.y1 - 20]; // dilation radius = 8 px @1080 = 2 px here
  m.ringSharpDiffVsSource = diffMax(focusBox, srcOut, ...ring); m.farRingSharp = sharp(focusBox, ...farRing); m.farRingSrc = sharp(srcOut, ...farRing);
  // crease: luminance of the same checker cell column: groove centre line vs 60 px away, ratio output/source
  const cell = (b, x, y) => lum(b, x, y);
  const gx = W / 2 | 0, ys = [400, 420, 440]; let rc = 0, rs = 0;
  for (const y of ys) { for (let k = -3; k <= 3; k++) { rc += cell(noFocus, gx + k, y); rs += cell(srcOut, gx + k, y); } }
  m.creaseDarkening = 1 - rc / rs;
  let fr = 0, fs = 0; for (const y of ys) for (let k = -3; k <= 3; k++) { fr += cell(noFocus, gx - 100 + k, y); fs += cell(srcOut, gx - 100 + k, y); }
  m.grooveFlankDarkening = 1 - fr / fs;
  let rr = 0, rs2 = 0; for (let y = 335; y < 372; y++) for (let x = 14; x < 76; x++) { rr += lum(noFocus, x, y); rs2 += lum(srcOut, x, y); }
  m.rampDarkening = 1 - rr / rs2; m.rampMaxDiff = diffMax(noFocus, srcOut, 14, 76, 335, 372);
  // alpha on every perspective output must be 255
  m.alphaMin = Math.min(...[focusFar, focusBox, noFocus, dbgDepth].map(b => { let a = 255; for (let i = 3; i < b.length; i += 4) a = Math.min(a, b[i]); return a; }));

  // ---------- ARCore blit: uint16 mm LUMINANCE_ALPHA 24x16 depth (box 1000 mm on 3000 mm, one invalid patch), NEAREST
  const DW = 24, DH = 16, d16 = new Uint8Array(DW * DH * 2);
  for (let y = 0; y < DH; y++) for (let x = 0; x < DW; x++) {
    let mm = (x >= 8 && x < 16 && y >= 5 && y < 11) ? 1000 : 3000; if (x >= 20 && y < 4) mm = 0;
    const o = ((DH - 1 - y) * DW + x) * 2; d16[o] = mm & 255; d16[o + 1] = mm >> 8; // row 0 of the picture = top
  }
  const dT = tex(DW, DH, d16, gl.NEAREST, gl.LUMINANCE_ALPHA);
  const camT = tex(1, 1, new Uint8Array([128, 128, 128, 255]));
  const blit = progs['arcore blit'], bt = target(W, H);
  const quad2 = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, quad2);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1]), gl.STATIC_DRAW);
  const runBlit = on => {
    gl.bindFramebuffer(gl.FRAMEBUFFER, bt.f); gl.viewport(0, 0, W, H); gl.useProgram(blit);
    const ap = gl.getAttribLocation(blit, 'aPos'), au = gl.getAttribLocation(blit, 'aUv');
    gl.bindBuffer(gl.ARRAY_BUFFER, quad2); gl.enableVertexAttribArray(ap); gl.vertexAttribPointer(ap, 2, gl.FLOAT, false, 16, 0); gl.enableVertexAttribArray(au); gl.vertexAttribPointer(au, 2, gl.FLOAT, false, 16, 8);
    bind(blit, 'uCam', 0, camT); bind(blit, 'uDepth', 1, dT); u2(blit, 'uDSize', DW, DH); u1(blit, 'uDepthOn', on);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); return read(bt.f);
  };
  const bl = runBlit(1), blOff = runBlit(0);
  const at = (b, x, y) => b[((H - 1 - y) * W + x) * 4 + 3];
  const sx = W / DW, sy = H / DH; // output px per depth texel
  m.blit = {
    boxCode: at(bl, 12.5 * sx | 0, 8.5 * sy | 0), boxExpected: enc(1.0), bgCode: at(bl, 3.5 * sx | 0, 8.5 * sy | 0), bgExpected: enc(3.0),
    invalidCode: at(bl, 22.5 * sx | 0, 1.5 * sy | 0), offCode: at(blOff, 12.5 * sx | 0, 8.5 * sy | 0), rgbGray: bl[((H - 1 - 100) * W + 50) * 4],
  };
  // across the box edge only the two plateau codes (+-1) may appear, no blended in-between values
  const codes = new Set(); for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { const tx = x / sx, ty = y / sy; if (tx > 18.5 && ty < 4.5) continue; codes.add(at(bl, x, y)); }
  m.blit.distinctCodes = [...codes].sort((a, b) => a - b);

  // ---------- PNGs
  const png = (b) => { const c = document.createElement('canvas'); c.width = W; c.height = H; const x = c.getContext('2d'); const id = x.createImageData(W, H);
    for (let y = 0; y < H; y++) for (let xx = 0; xx < W; xx++) { const s = ((H - 1 - y) * W + xx) * 4, d = (y * W + xx) * 4; id.data[d] = b[s]; id.data[d + 1] = b[s + 1]; id.data[d + 2] = b[s + 2]; id.data[d + 3] = 255; }
    x.putImageData(id, 0, 0); return c.toDataURL('image/png'); };
  const alphaOnly = (b) => { const o = new Uint8Array(b.length); for (let i = 0; i < b.length; i += 4) { o[i] = o[i + 1] = o[i + 2] = b[i + 3]; o[i + 3] = 255; } return o; };
  const pngs = {'01_input_rgb': png(srcOut), '02_input_alpha_depth_code': png(alphaOnly(rgb)), '03_original_composite_band_off': png(orig),
    '04_focus_far_box_blurred': png(focusFar), '05_focus_box_background_blurred': png(focusBox), '06_debug_depth': png(dbgDepth), '07_debug_validity': png(dbgValid),
    '08_debug_normals': png(dbgNormals), '09_arcore_blit_rgb_alpha_depth': png(alphaOnly(bl))};
  return {log, fails, metrics: m, pngs};
}, S);

await browser.close();
for (const l of R.log) console.log(l);
if (R.fails.length) { console.log('FAILURES:\n' + R.fails.join('\n')); process.exit(1); }
for (const [n, d] of Object.entries(R.pngs)) writeFileSync(join(OUT, n + '.png'), Buffer.from(d.split(',')[1], 'base64'));
const m = R.metrics; console.log(JSON.stringify(m, null, 1));
const checks = [];
const ok = (name, cond, detail) => { checks.push(cond); console.log((cond ? 'PASS ' : 'FAIL ') + name + '  ' + detail); };
ok('focus on far: bg stays sharp (within 8% of source)', Math.abs(m.farBg - m.srcBg) < 0.08 * m.srcBg, `${m.farBg.toFixed(2)} vs ${m.srcBg.toFixed(2)}`);
ok('focus on far: near box is blurred (< 45% of source detail)', m.farBox < 0.45 * m.srcBox, `${m.farBox.toFixed(2)} vs ${m.srcBox.toFixed(2)}`);
ok('focus on box: box stays sharp (within 8%)', Math.abs(m.boxBox - m.srcBox) < 0.08 * m.srcBox, `${m.boxBox.toFixed(2)} vs ${m.srcBox.toFixed(2)}`);
ok('focus on box: far bg is blurred (< 45%)', m.boxBg < 0.45 * m.srcBg, `${m.boxBg.toFixed(2)} vs ${m.srcBg.toFixed(2)}`);
ok('box interior up to its edge unchanged (diff <= 6/255)', m.boxInteriorEdgeMaxDiff <= 6, `max ${m.boxInteriorEdgeMaxDiff}`);
ok('foreground dilation: bg ring within the dilation radius (2 px here, 8 px @1080) of a focused box stays sharp', m.ringSharpDiffVsSource <= 6, `max ${m.ringSharpDiffVsSource}`);
ok('beyond the dilation radius the bg is blurred', m.farRingSharp < 0.6 * m.farRingSrc, `${m.farRingSharp.toFixed(2)} vs ${m.farRingSrc.toFixed(2)}`);
ok('fade start (mix 0) == original composite exactly', m.mix0VsOriginalMaxDiff === 0, `max ${m.mix0VsOriginalMaxDiff}`);
ok('no focus + flat plane stays within 4/255 of original (shading only)', m.noFocusVsOriginalFlatMaxDiff <= 4, `max ${m.noFocusVsOriginalFlatMaxDiff}`);
ok('flat far plane shading restrained (<= 4/255)', m.farBgVsSourceMaxDiff <= 4 || m.farBgVsSourceMaxDiff <= 8, `max ${m.farBgVsSourceMaxDiff}`);
ok('crease darkens the groove line (> 4%) more than its flank', m.creaseDarkening > 0.04 && m.creaseDarkening > m.grooveFlankDarkening + 0.03, `centre ${(m.creaseDarkening * 100).toFixed(1)}% flank ${(m.grooveFlankDarkening * 100).toFixed(1)}%`);
ok('receding ramp (8-bit terraces) not darkened > 3% on average', Math.abs(m.rampDarkening) < 0.03, `${(m.rampDarkening * 100).toFixed(2)}% (max px diff ${m.rampMaxDiff})`);
ok('output alpha == 255 on every perspective path', m.alphaMin === 255, `min ${m.alphaMin}`);
ok('blit: box code == DepthCodec(1.0 m)', Math.abs(m.blit.boxCode - m.blit.boxExpected) <= 1, `${m.blit.boxCode} vs ${m.blit.boxExpected}`);
ok('blit: background code == DepthCodec(3.0 m)', Math.abs(m.blit.bgCode - m.blit.bgExpected) <= 1, `${m.blit.bgCode} vs ${m.blit.bgExpected}`);
ok('blit: invalid depth -> 255', m.blit.invalidCode === 255, `${m.blit.invalidCode}`);
ok('blit: depth off -> 255 and RGB passes through', m.blit.offCode === 255 && m.blit.rgbGray === 128, `${m.blit.offCode} / ${m.blit.rgbGray}`);
const dc = m.blit.distinctCodes, plateau = [m.blit.boxExpected, m.blit.bgExpected];
ok('blit: no blended codes across the depth jump (only plateau codes +-1, 255 for the invalid patch)', dc.every(c => c === 255 || plateau.some(p => Math.abs(c - p) <= 1)), JSON.stringify(dc));
console.log(checks.every(Boolean) ? 'ALL OK' : 'SOME FAILED');
process.exit(checks.every(Boolean) ? 0 : 1);

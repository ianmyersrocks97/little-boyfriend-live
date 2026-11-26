// Browser side of contact.mjs: the SAME pass-assembly rules as MATERIALS_CONTRACT.md, in WebGL1 or WebGL2.
const LIB = new URLSearchParams(location.search).get('lib') || '/app/src/main/assets/shaders/material/';
const VERT = 'attribute vec2 aPos; varying vec2 vUv; void main(){ vUv = aPos*0.5+0.5; gl_Position = vec4(aPos,0.,1.); }';
const PREC = 'precision mediump float;\n';   // runtime precision line (mediump; highp guarded inside common.glsl)
const txt = async u => { const r = await fetch(u); if (!r.ok) throw new Error(u + ' ' + r.status); return r.text(); };

const H = window.H = {};
let lib = null;
H.loadLib = async () => {
  const reg = JSON.parse(await txt(LIB + 'materials.json'));
  const common = await txt(LIB + 'common.glsl');
  const frags = {};
  for (const m of reg.materials) for (const p of m.passes.concat(m.surface ? [{frag: m.surface}] : [])) if (!frags[p.frag]) frags[p.frag] = await txt(LIB + p.frag);
  // Phase 4: surface libs, assembled exactly like MaterialShaderSource.surfaceFragment
  const opt = u => txt(u).catch(() => ''), sLib = await opt(LIB + 'surface.glsl'), sMain = await opt(LIB + 'surface_main.glsl'); // absent on pre-Phase-4 libs
  const texFiles = new Set(reg.materials.flatMap(m => m.textures || []));
  const imgs = {};
  for (const f of texFiles) imgs[f] = await new Promise((res, rej) => { const i = new Image(); i.onload = () => res(i); i.onerror = () => rej(new Error(f)); i.src = LIB + f; });
  lib = {reg, common, frags, imgs, sLib, sMain};
  return reg;
};

class R {
  constructor(version, w = 64, h = 64) {
    this.version = version;
    this.canvas = document.createElement('canvas'); this.canvas.width = w; this.canvas.height = h;
    this.gl = this.canvas.getContext(version === 2 ? 'webgl2' : 'webgl', {antialias: false, preserveDrawingBuffer: true, premultipliedAlpha: false});
    if (!this.gl) throw new Error('no webgl' + version);
    const gl = this.gl;
    this.progs = new Map(); this.texs = new Map(); this.targets = new Map();
    this.buf = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, this.buf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    this.vs = this.shader(gl.VERTEX_SHADER, VERT).sh;
    this.timer = gl.getExtension('EXT_disjoint_timer_query_webgl2') || gl.getExtension('EXT_disjoint_timer_query');
    const dbg = gl.getExtension('WEBGL_debug_renderer_info');
    this.renderer = dbg ? gl.getParameter(dbg.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
  }
  shader(type, src) {
    const gl = this.gl, sh = gl.createShader(type); gl.shaderSource(sh, src); gl.compileShader(sh);
    const ok = gl.getShaderParameter(sh, gl.COMPILE_STATUS);
    return {sh, ok, log: ok ? '' : gl.getShaderInfoLog(sh)};
  }
  // mode: undefined = legacy (byte-identical assembly); 'dual' = LBF_SURFACE 0; 'surf' = LBF_SURFACE 1
  prog(frag, mode) {
    const key = frag + '|' + (mode || '');
    if (this.progs.has(key)) return this.progs.get(key);
    const gl = this.gl, src = mode ? PREC + '#define LBF_SURFACE ' + (mode === 'surf' ? 1 : 0) + '\n' + lib.common + '\n' + lib.sLib + '\n' + lib.frags[frag] + '\n' + lib.sMain : PREC + lib.common + '\n' + lib.frags[frag];
    const fs = this.shader(gl.FRAGMENT_SHADER, src);
    let res = {ok: false, log: fs.log, frag};
    if (fs.ok) {
      const p = gl.createProgram(); gl.attachShader(p, this.vs); gl.attachShader(p, fs.sh);
      gl.bindAttribLocation(p, 0, 'aPos'); gl.linkProgram(p);
      if (gl.getProgramParameter(p, gl.LINK_STATUS)) res = {ok: true, p, log: '', frag, loc: {}};
      else res.log = 'link: ' + gl.getProgramInfoLog(p);
    }
    this.progs.set(key, res); return res;
  }
  loadTex(name) {
    if (this.texs.has(name)) return this.texs.get(name);
    const gl = this.gl, t = gl.createTexture();
    gl.activeTexture(gl.TEXTURE15);   // scratch unit: never clobber a unit a pass is about to sample
    gl.bindTexture(gl.TEXTURE_2D, t); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, lib.imgs[name]);
    const atlas = /(^|\/)atlas_/.test(name);   // glyph sheets: no mips, clamped (same rule as MaterialGrid.isAtlas)
    if (!atlas) gl.generateMipmap(gl.TEXTURE_2D);      // POT only -> legal in WebGL1; REPEAT + trilinear is the runtime requirement
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, atlas ? gl.LINEAR : gl.LINEAR_MIPMAP_LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    const wrap = atlas ? gl.CLAMP_TO_EDGE : gl.REPEAT;
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap);
    this.texs.set(name, t); return t;
  }
  target(key, w, h) {
    const k = key + ':' + w + 'x' + h;
    if (this.targets.has(k)) return this.targets.get(k);
    const gl = this.gl, t = gl.createTexture(), f = gl.createFramebuffer();
    gl.activeTexture(gl.TEXTURE15);
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    for (const [p, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, p, v);
    gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0);
    const o = {t, f, w, h}; this.targets.set(k, o); return o;
  }
  // source: canvas already at output size, sRGB RGBA8, uploaded upright (uv origin bottom-left)
  setSource(canvas) {
    const gl = this.gl, w = canvas.width, h = canvas.height;
    if (!this.src) this.src = gl.createTexture();
    gl.activeTexture(gl.TEXTURE15);
    gl.bindTexture(gl.TEXTURE_2D, this.src); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, canvas);
    for (const [p, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, p, v);
    this.srcSize = [w, h];
  }
  // Phase 4 fixtures: RGB (alpha forced 255) = colour source, RGBA with the depth code in alpha = depth texture. rgba = Uint8Array w*h*4, row 0 = bottom.
  setSourceRaw(rgba, w, h) {
    const gl = this.gl, up = (t, d) => { gl.activeTexture(gl.TEXTURE15); gl.bindTexture(gl.TEXTURE_2D, t); gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false); gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, d);
      for (const [pp, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, pp, v); };
    if (!this.src) this.src = gl.createTexture();
    if (!this.dep) this.dep = gl.createTexture();
    const opaque = new Uint8Array(rgba); for (let i = 3; i < opaque.length; i += 4) opaque[i] = 255;
    up(this.src, opaque); up(this.dep, rgba); this.srcSize = [w, h];
  }
  // returns {tex, fbo, w, h} of the held material texture. 'original' returns the source untouched (no pass, no copy).
  run(mat, outW, outH, seed = 0.37, surf = null) {
    const gl = this.gl, m = lib.reg.materials.find(x => x.id === mat);
    if (!m.passes.length) return {tex: this.src, fbo: null, w: outW, h: outH};
    gl.bindBuffer(gl.ARRAY_BUFFER, this.buf); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    const outs = [];
    // cell materials (MaterialGrid): cell px at this pose, grid passes render one texel per cell
    const sh = Math.min(outW, outH), msz = H.size === undefined ? 1 : H.size;
    // MaterialGrid.cellPx(cell, short, size): size scales both axes, floor 4 px, cap 2/15 of the short edge (96 px at 720)
    const cpx = m.cell ? m.cell.map(c => Math.max(4, Math.min(Math.round(c * sh / 1080 * msz), Math.max(4, Math.round(sh * 2 / 15))))) : null;
    const grid = cpx ? [Math.ceil(outW / cpx[0]), Math.ceil(outH / cpx[1])] : null;
    m.passes.forEach((ps, k) => {
      const useSurf = !!(surf && m.surface && k === m.passes.length - 1);
      const pr = useSurf ? this.prog(m.surface, 'surf') : this.prog(ps.frag, ps.surf ? 'dual' : undefined); if (!pr.ok) throw new Error('compile ' + ps.frag + ': ' + pr.log);
      const w = grid && ps.grid ? grid[0] : Math.max(1, Math.round(outW * ps.scale)), h = grid && ps.grid ? grid[1] : Math.max(1, Math.round(outH * ps.scale));
      const tg = this.target(mat + '#' + k, w, h);
      gl.bindFramebuffer(gl.FRAMEBUFFER, tg.f); gl.viewport(0, 0, w, h); gl.useProgram(pr.p);
      const u = n => { if (!(n in pr.loc)) pr.loc[n] = gl.getUniformLocation(pr.p, n); return pr.loc[n]; };
      const bind = (unit, tex, name) => { const l = u(name); if (l) { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, tex); gl.uniform1i(l, unit); } };
      bind(0, this.src, 'uSrc');
      for (let i = 0; i < k; i++) bind(1 + i, outs[i].t, 'uPass' + i);
      (m.textures || []).forEach((f, i) => bind(5 + i, this.loadTex(f), 'uTex' + i));
      let l;
      if ((l = u('uTexel'))) gl.uniform2f(l, 1 / outW, 1 / outH);
      if ((l = u('uSize'))) gl.uniform2f(l, w, h);
      if ((l = u('uRef'))) gl.uniform1f(l, Math.min(outW, outH) / 1080);
      if ((l = u('uSeed'))) gl.uniform1f(l, seed);
      if ((l = u('uMatSize'))) gl.uniform1f(l, msz);
      if (cpx) { if ((l = u('uCell'))) gl.uniform2f(l, cpx[0], cpx[1]); if ((l = u('uGrid'))) gl.uniform2f(l, grid[0], grid[1]); }
      if ((l = u('uAmt'))) gl.uniform1f(l, H.amt === undefined ? 1 : H.amt);
      if ((l = u('uMatSize'))) gl.uniform1f(l, H.matSize === undefined ? 1 : H.matSize);   // LB 0.16 Material Size multiplier, 1 = authored
      if (useSurf) {
        bind(9, surf.tex, 'uDepth');
        if ((l = u('uK'))) gl.uniform4f(l, surf.fx, surf.fy, surf.cx, surf.cy);
        if ((l = u('uDepthSize'))) gl.uniform2f(l, outW, outH);
        if ((l = u('uUp'))) gl.uniform3f(l, surf.up[0], surf.up[1], surf.up[2]);
        if ((l = u('uZf'))) gl.uniform1f(l, surf.zf);
      }
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      outs.push(tg);
    });
    this.outs = outs;
    const last = outs[outs.length - 1];
    return {tex: last.t, fbo: last.f, w: last.w, h: last.h};
  }
  // read held texture as upright RGBA bytes (row 0 = top)
  read(res, outW, outH) {
    const gl = this.gl;
    if (!res.fbo) { // original: draw source through a temp fbo
      const tg = this.target('__copy', outW, outH);
      const pr = this.copyProg(); gl.bindFramebuffer(gl.FRAMEBUFFER, tg.f); gl.viewport(0, 0, outW, outH); gl.useProgram(pr);
      gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, res.tex); gl.uniform1i(gl.getUniformLocation(pr, 'uSrc'), 0);
      gl.bindBuffer(gl.ARRAY_BUFFER, this.buf); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4); res = {fbo: tg.f, w: outW, h: outH};
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, res.fbo);
    const px = new Uint8Array(res.w * res.h * 4); gl.readPixels(0, 0, res.w, res.h, gl.RGBA, gl.UNSIGNED_BYTE, px);
    const out = new Uint8ClampedArray(px.length), row = res.w * 4;
    for (let y = 0; y < res.h; y++) out.set(px.subarray((res.h - 1 - y) * row, (res.h - y) * row), y * row);
    return {data: out, w: res.w, h: res.h};
  }
  copyProg() {
    if (this._copy) return this._copy;
    const gl = this.gl, fs = this.shader(gl.FRAGMENT_SHADER, PREC + 'uniform sampler2D uSrc; varying vec2 vUv; void main(){ gl_FragColor = texture2D(uSrc, vUv); }');
    const p = gl.createProgram(); gl.attachShader(p, this.vs); gl.attachShader(p, fs.sh); gl.bindAttribLocation(p, 0, 'aPos'); gl.linkProgram(p);
    return (this._copy = p);
  }
}

const loadImg = u => new Promise((res, rej) => { const i = new Image(); i.onload = () => res(i); i.onerror = () => rej(new Error(u)); i.src = u; });
// cover-crop any image to w x h (9:16 held pose)
function cover(img, w, h) {
  const c = document.createElement('canvas'); c.width = w; c.height = h; const x = c.getContext('2d', {willReadFrequently: true});
  const s = Math.max(w / img.width, h / img.height), dw = img.width * s, dh = img.height * s;
  x.imageSmoothingQuality = 'high'; x.drawImage(img, (w - dw) / 2, (h - dh) / 2, dw, dh); return c;
}
const rs = {};
const getR = v => rs[v] || (rs[v] = new R(v));
H.getR = getR; H.toCanvas = o => toCanvas(o);
H.info = () => { const r1 = getR(1), r2 = getR(2); return {renderer1: r1.renderer, renderer2: r2.renderer, timerExt1: !!r1.timer, timerExt2: !!r2.timer, maxTex: r1.gl.getParameter(r1.gl.MAX_TEXTURE_SIZE)}; };

H.compileAll = () => {
  const out = {};
  const mats = lib.reg.materials;
  const dual = new Set(mats.flatMap(m => m.passes.filter(p => p.surf).map(p => p.frag))), surf = new Set(mats.filter(m => m.surface).map(m => m.surface));
  const plain = new Set(mats.flatMap(m => m.passes.filter(p => !p.surf).map(p => p.frag)));
  for (const v of [1, 2]) {
    const r = new R(v); out['webgl' + v] = {};
    const put = (k, p) => { out['webgl' + v][k] = p.ok ? 'ok' : p.log; };
    for (const f of plain) put(f, r.prog(f));                                   // legacy assembly of every legacy pass
    for (const f of dual) put(f + ' [LBF_SURFACE 0]', r.prog(f, 'dual'));       // new looks in screen space
    for (const f of surf) put(f + ' [LBF_SURFACE 1]', r.prog(f, 'surf'));       // every surface variant
  }
  return out;
};

const toCanvas = ({data, w, h}) => { const c = document.createElement('canvas'); c.width = w; c.height = h; c.getContext('2d').putImageData(new ImageData(data, w, h), 0, 0); return c; };

H.render = async (url, mat, w, h) => {
  const r = getR(2); r.setSource(cover(await loadImg(url), w, h));
  return r.read(r.run(mat, w, h), w, h);
};

H.renderCanvas = async (url, mat, w, h) => toCanvas(await H.render(url, mat, w, h));

H.sheet = async (url, w, h, ids, title) => {
  const img = await loadImg(url), r = getR(2); r.setSource(cover(img, w, h));
  const cols = Math.ceil(ids.length / 2), pad = Math.round(w * 0.012), lab = Math.round(w * 0.07);
  const c = document.createElement('canvas'); c.width = cols * (w + pad) + pad; c.height = 2 * (h + lab + pad) + pad;
  const x = c.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, c.width, c.height);
  x.font = `bold ${Math.round(lab * 0.6)}px sans-serif`; x.fillStyle = '#fff'; x.textBaseline = 'middle';
  ids.forEach((id, i) => {
    const cx = pad + (i % cols) * (w + pad), cy = pad + Math.floor(i / cols) * (h + lab + pad);
    x.fillStyle = '#fff'; x.fillText(id + (title && title[id] ? '  ' + title[id] : ''), cx + 6, cy + lab / 2);
    x.drawImage(toCanvas(r.read(r.run(id, w, h), w, h)), cx, cy + lab);
  });
  return c.toDataURL('image/jpeg', 0.78);
};

H.stability = async (url, ids, w, h) => {
  const r = getR(2); r.setSource(cover(await loadImg(url), w, h)); const out = {};
  for (const id of ids) {
    const a = r.read(r.run(id, w, h), w, h).data, b = r.read(r.run(id, w, h), w, h).data;
    let diff = 0; for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) diff++;
    out[id] = diff;
  }
  return out;
};

H.timing = async (url, ids, w, h, n = 30) => {
  const r = getR(2); r.setSource(cover(await loadImg(url), w, h)); const gl = r.gl, out = {};
  const px = new Uint8Array(4);
  for (const id of ids) {
    if (id === 'original') continue;
    const sync = () => { gl.finish(); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px); };
    for (let i = 0; i < 3; i++) { r.run(id, w, h); sync(); }
    const ts = [];
    for (let i = 0; i < n; i++) { const t0 = performance.now(); r.run(id, w, h); sync(); ts.push(performance.now() - t0); }
    ts.sort((a, b) => a - b);
    out[id] = {median: +ts[n >> 1].toFixed(2), p95: +ts[Math.floor(n * 0.95)].toFixed(2), min: +ts[0].toFixed(2), kind: 'wall(gl.finish+readPixels)'};
  }
  return out;
};

// 16 consecutive frames: flicker in static regions of the SOURCE (block-mean diff < thr over all pairs).
H.temporal = async (urls, ids, w, h) => {
  const imgs = [];
  for (const u of urls) imgs.push(cover(await loadImg(u), w, h));
  return H.temporalCanvases(imgs, ids, w, h);
};
H.temporalCanvases = async (imgs, ids, w, h) => {
  const r = getR(2);
  const lumaOf = d => { const o = new Float32Array(d.length / 4); for (let i = 0; i < o.length; i++) o[i] = 0.299 * d[i * 4] + 0.587 * d[i * 4 + 1] + 0.114 * d[i * 4 + 2]; return o; };
  const srcL = imgs.map(c => lumaOf(c.getContext('2d').getImageData(0, 0, w, h).data));
  const B = 8, bw = w / B | 0, bh = h / B | 0;
  const blockMean = L => { const o = new Float32Array(bw * bh); for (let by = 0; by < bh; by++) for (let bx = 0; bx < bw; bx++) { let s = 0; for (let y = 0; y < B; y++) for (let x = 0; x < B; x++) s += L[(by * B + y) * w + bx * B + x]; o[by * bw + bx] = s / (B * B); } return o; };
  const bm = srcL.map(blockMean);
  const mask = new Uint8Array(bw * bh).fill(1);
  for (let k = 1; k < bm.length; k++) for (let i = 0; i < mask.length; i++) if (Math.abs(bm[k][i] - bm[k - 1][i]) > 2.5) mask[i] = 0;
  const flick = Ls => { let s = 0, n = 0; for (let k = 1; k < Ls.length; k++) for (let by = 0; by < bh; by++) for (let bx = 0; bx < bw; bx++) if (mask[by * bw + bx]) for (let y = 0; y < B; y++) for (let x = 0; x < B; x++) { const j = (by * B + y) * w + bx * B + x; s += Math.abs(Ls[k][j] - Ls[k - 1][j]); n++; } return s / n; };
  const res = {staticBlocksPct: +(100 * mask.reduce((a, b) => a + b, 0) / mask.length).toFixed(1), sourceFlicker: +flick(srcL).toFixed(3), mats: {}};
  for (const id of ids) {
    const Ls = [];
    for (const c of imgs) { r.setSource(c); Ls.push(lumaOf(r.read(r.run(id, w, h), w, h).data)); }
    const f = flick(Ls); res.mats[id] = {flicker: +f.toFixed(3), ratioVsSource: +(f / Math.max(res.sourceFlicker, 1e-3)).toFixed(2)};
  }
  return res;
};

// synthetic sensor-noise sequence: ONE static pose + independent gaussian noise per frame (sigma in 0..255 levels), 16 frames.
H.temporalNoise = async (url, sigma, ids, w, h, n = 16) => {
  const base = cover(await loadImg(url), w, h), bd = base.getContext('2d').getImageData(0, 0, w, h);
  let seed = 12345; const rnd = () => { seed = (seed * 1664525 + 1013904223) >>> 0; return seed / 4294967296; };
  const gauss = () => Math.sqrt(-2 * Math.log(rnd() + 1e-9)) * Math.cos(2 * Math.PI * rnd());
  const frames = [];
  for (let k = 0; k < n; k++) {
    const c = document.createElement('canvas'); c.width = w; c.height = h; const x = c.getContext('2d', {willReadFrequently: true});
    const id = x.createImageData(w, h);
    for (let i = 0; i < id.data.length; i += 4) { const g = gauss() * sigma; id.data[i] = bd.data[i] + g * 0.8 + gauss() * sigma * 0.4; id.data[i + 1] = bd.data[i + 1] + g + gauss() * sigma * 0.4; id.data[i + 2] = bd.data[i + 2] + g * 0.8 + gauss() * sigma * 0.4; id.data[i + 3] = 255; }
    x.putImageData(id, 0, 0); frames.push(c);
  }
  return H.temporalCanvases(frames, ids, w, h);
};

// Phone-size tiles: render the held pose at w x h (720x1280), downscale to tileW (the aperture's width on a 412-wide screen).
// Returns one PNG data URL per id: a row of tiles, one per source.
H.tuneRows = async (urls, ids, w, h, tileW) => {
  const r = getR(2), tileH = Math.round(tileW * h / w), out = {};
  const srcs = []; for (const u of urls) srcs.push(cover(await loadImg(u), w, h));
  for (const id of ids) {
    const c = document.createElement('canvas'); c.width = tileW * urls.length; c.height = tileH; const x = c.getContext('2d');
    x.imageSmoothingEnabled = true; x.imageSmoothingQuality = 'high';
    srcs.forEach((s, i) => { r.setSource(s); x.drawImage(toCanvas(r.read(r.run(id, w, h), w, h)), i * tileW, 0, tileW, tileH); });
    out[id] = c.toDataURL('image/png');
  }
  return out;
};

// Digital Mosaic pixel proof (ascii_proof.mjs): WebGL1 run of ascii_mosaic on one fixture; returns the pass-B glyph ids (alpha) + foreground, and the final image.
H.asciiRun = async (url, w, h) => {
  const r = getR(1); r.setSource(cover(await loadImg(url), w, h));
  const res = r.run('ascii_mosaic', w, h), g = r.outs[1], px = r.read({fbo: g.f, w: g.w, h: g.h}, g.w, g.h).data;
  const ids = [], fg = []; for (let i = 0; i < px.length; i += 4) { ids.push(px[i + 3]); fg.push(px[i], px[i + 1], px[i + 2]); }
  return {gw: g.w, gh: g.h, ids, fg, final: toCanvas(r.read(res, w, h)).toDataURL('image/png')};
};

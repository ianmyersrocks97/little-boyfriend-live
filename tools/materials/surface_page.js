// Browser side of surface_proof.mjs. Needs window.H (harness.js) and window.F (surface_fixtures.js).
const P = window.P = {};
const fixt = {};
const fixture = (name, w, h) => fixt[name + w + 'x' + h] || (fixt[name + w + 'x' + h] = F.build(name, w, h));
const fnv = d => { let x = 2166136261; for (let i = 0; i < d.length; i++) { x ^= d[i]; x = Math.imul(x, 16777619) >>> 0; } return x.toString(16).padStart(8, '0'); };
P.fnv = fnv;

// legacy | surface render of one look on one fixture. mode 'legacy' = exactly what the app runs with the flag off.
P.render = (scene, id, mode, w, h, ver = 2) => {
  const r = H.getR(ver), f = fixture(scene, w, h);
  r.setSourceRaw(f.rgba, w, h);
  const surf = mode === 'surf' ? {tex: r.dep, fx: f.K.fx, fy: f.K.fy, cx: f.K.cx, cy: f.K.cy, up: f.up, zf: f.zf} : null;
  return r.read(r.run(id, w, h, 0.37, surf), w, h);
};

// Regression: legacy output hash of every look on every fixture (the page serves whichever lib ?lib= points at).
P.legacyHashes = (ids, scenes, w, h) => {
  const out = {};
  for (const id of ids) { out[id] = {}; for (const sc of scenes) out[id][sc] = fnv(P.render(sc, id, 'legacy', w, h).data); }
  return out;
};

const toURL = c => c.toDataURL('image/jpeg', 0.86); // evidence sheets: jpeg keeps the repo small
const srcCanvas = (f) => { const c = document.createElement('canvas'); c.width = f.w; c.height = f.h; const d = new Uint8ClampedArray(f.w * f.h * 4); const row = f.w * 4;
  for (let y = 0; y < f.h; y++) { d.set(f.rgba.subarray((f.h - 1 - y) * row, (f.h - y) * row), y * row); } for (let i = 3; i < d.length; i += 4) d[i] = 255;
  c.getContext('2d').putImageData(new ImageData(d, f.w, f.h), 0, 0); return c; };
const depthCanvas = f => { const c = document.createElement('canvas'); c.width = f.w; c.height = f.h; const d = new Uint8ClampedArray(f.w * f.h * 4), row = f.w * 4;
  for (let y = 0; y < f.h; y++) for (let x = 0; x < f.w; x++) { const a = f.rgba[((f.h - 1 - y) * f.w + x) * 4 + 3], o = y * row + x * 4; if (a === 255 || a === 0) { d[o] = 30; d[o + 1] = 30; d[o + 2] = 40; } else { d[o] = a; d[o + 1] = 255 - Math.abs(a - 128) * 2; d[o + 2] = 255 - a; } d[o + 3] = 255; }
  c.getContext('2d').putImageData(new ImageData(d, f.w, f.h), 0, 0); return c; };

// side-by-side sheet: rows = scenes, cols = [source | legacy | surface]; scaled by `sc`
P.sbs = (id, scenes, w, h, sc = 0.5, label = '') => {
  const cw = Math.round(w * sc), ch = Math.round(h * sc), pad = 6, lab = 22;
  const cvs = document.createElement('canvas'); cvs.width = scenes.length * (cw * 3 + pad * 4) ; cvs.height = ch + lab + pad * 2;
  const x = cvs.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, cvs.width, cvs.height); x.font = 'bold 14px sans-serif'; x.fillStyle = '#fff'; x.textBaseline = 'middle';
  x.imageSmoothingEnabled = true; x.imageSmoothingQuality = 'high';
  scenes.forEach((s, i) => {
    const ox = i * (cw * 3 + pad * 4) + pad, f = fixture(s, w, h);
    x.fillStyle = '#fff'; x.fillText(`${label || id}  ${s}    source | legacy (screen-space) | surface`, ox, lab / 2 + 2);
    x.drawImage(srcCanvas(f), ox, lab + pad, cw, ch);
    x.drawImage(H.toCanvas(P.render(s, id, 'legacy', w, h)), ox + cw + pad, lab + pad, cw, ch);
    x.drawImage(H.toCanvas(P.render(s, id, 'surf', w, h)), ox + 2 * (cw + pad), lab + pad, cw, ch);
  });
  return toURL(cvs);
};

// input sheet: source colour + depth code per scene
P.inputs = (scenes, w, h, sc = 0.4) => {
  const cw = Math.round(w * sc), ch = Math.round(h * sc), pad = 6, cvs = document.createElement('canvas'); cvs.width = scenes.length * (cw * 2 + pad * 3); cvs.height = ch + pad * 2;
  const x = cvs.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, cvs.width, cvs.height);
  scenes.forEach((s, i) => { const f = fixture(s, w, h), ox = i * (cw * 2 + pad * 3) + pad; x.drawImage(srcCanvas(f), ox, pad, cw, ch); x.drawImage(depthCanvas(f), ox + cw + pad, pad, cw, ch); });
  return toURL(cvs);
};

// tile of one scene x many looks for the contact sheet: legacy over surface
P.tile = (id, scene, w, h, sc) => {
  const cw = Math.round(w * sc), ch = Math.round(h * sc), c = document.createElement('canvas'); c.width = cw * 2 + 4; c.height = ch;
  const x = c.getContext('2d'); x.imageSmoothingQuality = 'high';
  x.drawImage(H.toCanvas(P.render(scene, id, 'legacy', w, h)), 0, 0, cw, ch); x.drawImage(H.toCanvas(P.render(scene, id, 'surf', w, h)), cw + 4, 0, cw, ch);
  return c;
};
P.contact = (ids, names, scene, w, h, sc = 0.28, cols = 3) => {
  const cw = Math.round(w * sc), ch = Math.round(h * sc), cellW = cw * 2 + 4 + 10, lab = 20, rows = Math.ceil(ids.length / cols);
  const cvs = document.createElement('canvas'); cvs.width = cols * cellW + 10; cvs.height = rows * (ch + lab + 10) + 10;
  const x = cvs.getContext('2d'); x.fillStyle = '#16151a'; x.fillRect(0, 0, cvs.width, cvs.height); x.font = 'bold 13px sans-serif'; x.fillStyle = '#fff'; x.textBaseline = 'middle';
  ids.forEach((id, i) => { const ox = 10 + (i % cols) * cellW, oy = 10 + Math.floor(i / cols) * (ch + lab + 10); x.fillStyle = '#fff'; x.fillText(`${names[i]}: legacy | surface (${scene})`, ox, oy + lab / 2); x.drawImage(P.tile(id, scene, w, h, sc), ox, oy + lab); });
  return toURL(cvs);
};

// on-screen cell period (px) of the central rows of the wall fixture: autocorrelation peak of high-passed luminance along x
P.period = (data, w, h, minLag = 4, maxLag = 90) => {
  const y0 = Math.round(h * 0.40), y1 = Math.round(h * 0.60), n = w - 40, L = new Float32Array(n);
  for (let y = y0; y < y1; y++) for (let x = 0; x < n; x++) { const o = (y * w + x + 20) * 4; L[x] += 0.299 * data[o] + 0.587 * data[o + 1] + 0.114 * data[o + 2]; }
  const hp = new Float32Array(n), R = 12; for (let x = 0; x < n; x++) { let s = 0, c = 0; for (let k = -R; k <= R; k++) { const j = x + k; if (j >= 0 && j < n) { s += L[j]; c++; } } hp[x] = L[x] - s / c; }
  let best = 0, bl = 0; const ac = [];
  for (let lag = minLag; lag <= maxLag; lag++) { let s = 0, a = 0, b = 0; for (let x = 0; x + lag < n; x++) { s += hp[x] * hp[x + lag]; a += hp[x] * hp[x]; b += hp[x + lag] * hp[x + lag]; } const v = s / Math.sqrt(a * b + 1e-9); ac.push(v); if (v > best) { best = v; bl = lag; } }
  // first strong local peak (the fundamental), not a multiple
  for (let i = 1; i < ac.length - 1; i++) if (ac[i] > ac[i - 1] && ac[i] >= ac[i + 1] && ac[i] > 0.6 * best) { bl = minLag + i; break; }
  return {lag: bl, corr: +best.toFixed(3)};
};

P.meanAbsDiff = (a, b) => { let s = 0; for (let i = 0; i < a.length; i += 4) s += Math.abs(a[i] - b[i]) + Math.abs(a[i + 1] - b[i + 1]) + Math.abs(a[i + 2] - b[i + 2]); return +(s / (a.length / 4 * 3)).toFixed(2); };
P.scenes = () => F.names;
P.timing = (scene, id, mode, w, h, n = 12) => {
  const r = H.getR(2), gl = r.gl, px = new Uint8Array(4), f = fixture(scene, w, h); r.setSourceRaw(f.rgba, w, h);
  const surf = mode === 'surf' ? {tex: r.dep, fx: f.K.fx, fy: f.K.fy, cx: f.K.cx, cy: f.K.cy, up: f.up, zf: f.zf} : null;
  const sync = () => { gl.finish(); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px); };
  for (let i = 0; i < 2; i++) { r.run(id, w, h, 0.37, surf); sync(); }
  const ts = []; for (let i = 0; i < n; i++) { const t0 = performance.now(); r.run(id, w, h, 0.37, surf); sync(); ts.push(performance.now() - t0); }
  ts.sort((a, b) => a - b); return +ts[n >> 1].toFixed(1);
};

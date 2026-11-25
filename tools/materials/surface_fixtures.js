// Synthetic RGB + depth fixtures for the Phase 4 surface-material proof (surface_proof.mjs). Ray-cast in JS, no photos.
// Camera at the world origin, y up, OpenGL camera axes, pitched DOWN by `pitch` degrees. Depth is encoded exactly like DepthCodec
// (8-bit inverse depth in alpha, 255 = invalid). rgba rows are bottom-first (GL texture order). window.F.build(name, w, h).
const rad = d => d * Math.PI / 180;
const codec = z => { if (!(z >= 0.25 && z <= 8)) return 255; const t = (1 / z - 1 / 8) / (4 - 0.125); return 1 + Math.max(0, Math.min(253, Math.round(t * 253))); };
const clamp01 = v => Math.max(0, Math.min(1, v));

// scene objects return {t, n, col} for the nearest hit along ray (o = origin, d = unit-ish world dir)
const SCENES = {
  // tilted tabletop plane receding to the horizon
  plane: {pitch: 35, h: 1.0, floorY: -1.0, objs: []},
  // box on a table (axis-aligned), table 0.8 m below
  box: {pitch: 32, floorY: -0.8, objs: [{k: 'aabb', min: [-0.28, -0.8, -1.65], max: [0.27, -0.5, -1.2], col: [0.82, 0.22, 0.18]}]},
  // sphere + cylinder on a table
  round: {pitch: 30, floorY: -0.8, objs: [
    {k: 'sphere', c: [-0.3, -0.55, -1.35], r: 0.25, col: [0.2, 0.42, 0.85]},
    {k: 'cyl', c: [0.32, -0.8, -1.55], r: 0.2, h: 0.55, col: [0.86, 0.78, 0.25]}]},
  // close-up, steep (near everything: 0.45 m)
  near: {pitch: 52, floorY: -0.45, objs: [{k: 'aabb', min: [-0.12, -0.45, -0.55], max: [0.1, -0.3, -0.38], col: [0.3, 0.7, 0.4]}]},
  // low and far (horizon; far side goes invalid beyond 8 m)
  far: {pitch: 12, floorY: -1.6, objs: [{k: 'aabb', min: [-0.5, -1.6, -5.2], max: [0.6, -0.9, -4.2], col: [0.8, 0.5, 0.2]}]},
  // fronto-parallel wall 2.0 m away: the on-screen scale at the focus depth must equal the legacy screen-space scale
  wall: {pitch: 0, floorY: -99, objs: [{k: 'wall', z: -2.0, col: [0.75, 0.6, 0.45]}]},
};

function floorCol(x, z) { // smooth multi-hue wood/stone-ish field, ~0.35 m features
  const a = Math.sin(x * 2.3 + z * 1.1) * 0.5 + 0.5, b = Math.sin(x * -1.2 + z * 2.7 + 1.3) * 0.5 + 0.5, c = Math.sin(x * 0.9 - z * 1.7 + 2.1) * 0.5 + 0.5;
  return [0.35 + 0.45 * a, 0.28 + 0.4 * b, 0.22 + 0.5 * c];
}

function trace(sc, o, d) {
  let best = {t: Infinity};
  const consider = (t, n, col) => { if (t > 1e-4 && t < best.t) best = {t, n, col}; };
  if (d[1] < -1e-6) { const t = (sc.floorY - o[1]) / d[1]; consider(t, [0, 1, 0], floorCol(o[0] + d[0] * t, o[2] + d[2] * t)); }
  for (const ob of sc.objs) {
    if (ob.k === 'wall') { if (d[2] < -1e-6) { const t = (ob.z - o[2]) / d[2]; const x = o[0] + d[0] * t, y = o[1] + d[1] * t; consider(t, [0, 0, 1], floorCol(x * 1.3, y * 1.3 + 4)); } }
    else if (ob.k === 'aabb') {
      let t0 = 0, t1 = Infinity, nAxis = -1, nSign = 0;
      for (let a = 0; a < 3; a++) {
        if (Math.abs(d[a]) < 1e-9) { if (o[a] < ob.min[a] || o[a] > ob.max[a]) { t1 = -1; } continue; }
        let ta = (ob.min[a] - o[a]) / d[a], tb = (ob.max[a] - o[a]) / d[a], s = -1;
        if (ta > tb) { [ta, tb] = [tb, ta]; s = 1; }
        if (ta > t0) { t0 = ta; nAxis = a; nSign = s; }
        t1 = Math.min(t1, tb);
      }
      if (t0 <= t1 && nAxis >= 0) { const n = [0, 0, 0]; n[nAxis] = nSign; consider(t0, n, ob.col); }
    } else if (ob.k === 'sphere') {
      const oc = [o[0] - ob.c[0], o[1] - ob.c[1], o[2] - ob.c[2]], aa = d[0] ** 2 + d[1] ** 2 + d[2] ** 2, b = oc[0] * d[0] + oc[1] * d[1] + oc[2] * d[2], c = oc[0] ** 2 + oc[1] ** 2 + oc[2] ** 2 - ob.r * ob.r, disc = b * b - aa * c;
      if (disc > 0) { const t = (-b - Math.sqrt(disc)) / aa; const p = [o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t]; consider(t, [(p[0] - ob.c[0]) / ob.r, (p[1] - ob.c[1]) / ob.r, (p[2] - ob.c[2]) / ob.r], ob.col); }
    } else if (ob.k === 'cyl') {
      const ox = o[0] - ob.c[0], oz = o[2] - ob.c[2], a = d[0] ** 2 + d[2] ** 2, b = ox * d[0] + oz * d[2], c = ox * ox + oz * oz - ob.r * ob.r, disc = b * b - a * c;
      if (disc > 0 && a > 1e-9) { const t = (-b - Math.sqrt(disc)) / a, y = o[1] + d[1] * t; if (y >= ob.c[1] && y <= ob.c[1] + ob.h) consider(t, [(ox + d[0] * t) / ob.r, 0, (oz + d[2] * t) / ob.r], ob.col); }
      if (d[1] < -1e-9) { const t = (ob.c[1] + ob.h - o[1]) / d[1], x = o[0] + d[0] * t - ob.c[0], z = o[2] + d[2] * t - ob.c[2]; if (x * x + z * z <= ob.r * ob.r) consider(t, [0, 1, 0], ob.col); }
    }
  }
  return best;
}

window.F = {
  names: Object.keys(SCENES),
  // returns {rgba, w, h, K:{fx,fy,cx,cy}, up:[x,y,z] (world up in camera frame), zf, depthCodes}
  build(name, w, h) {
    const sc = SCENES[name], p = rad(sc.pitch), cs = Math.cos(p), sn = Math.sin(p);
    const ax = {x: [1, 0, 0], y: [0, cs, -sn], z: [0, sn, cs]};   // camera axes in world (same convention as tools/perspective-harness)
    const fy = 0.9 * h, fx = fy, cx = w / 2, cy = h / 2;
    const rgba = new Uint8Array(w * h * 4);
    const light = [-0.4, 0.8, 0.45], ll = Math.hypot(...light); light.forEach((v, i) => light[i] = v / ll);
    for (let j = 0; j < h; j++) for (let i = 0; i < w; i++) {
      const dc = [(i + 0.5 - cx) / fx, (j + 0.5 - cy) / fy, -1];
      const d = [0, 1, 2].map(k => dc[0] * ax.x[k] + dc[1] * ax.y[k] + dc[2] * ax.z[k]);
      const hit = trace(sc, [0, 0, 0], d), q = (j * w + i) * 4;
      if (hit.t === Infinity) { const s = clamp01(0.5 + 0.5 * dc[1] * 0.8); rgba[q] = 150 + 60 * s; rgba[q + 1] = 175 + 50 * s; rgba[q + 2] = 215 + 30 * s; rgba[q + 3] = 255; continue; }
      const lam = 0.5 + 0.5 * Math.max(0, hit.n[0] * light[0] + hit.n[1] * light[1] + hit.n[2] * light[2]);
      rgba[q] = 255 * clamp01(hit.col[0] * lam); rgba[q + 1] = 255 * clamp01(hit.col[1] * lam); rgba[q + 2] = 255 * clamp01(hit.col[2] * lam);
      rgba[q + 3] = codec(hit.t);   // camera-space z distance == t because dc.z = -1
    }
    const up = [ax.x[1], ax.y[1], ax.z[1]];   // world up (0,1,0) expressed in the camera frame
    return {rgba, w, h, K: {fx, fy, cx, cy}, up, zf: name === 'wall' ? 2.0 : name === 'near' ? 0.6 : name === 'far' ? 3.5 : 1.3};
  },
};

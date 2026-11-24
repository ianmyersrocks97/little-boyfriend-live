// Dev/test stubs for the ENGINE + GALLERY interfaces (contract §2). Loaded only with ?stubs=1. Not shipped behaviour.
const log = (window.__stub = window.__stub || { calls: [], saved: [], state: {} });

export async function createRenderer(canvas) {
  canvas.width = 540; canvas.height = 960;
  const g = canvas.getContext('2d');
  let src = null, look = {}, last = 0, frames = 0, t0 = performance.now(), fps = 0;
  const rec = (n, ...a) => { log.calls.push([n, ...a]); };
  const api = {
    setSource(v) { src = v; rec('setSource', !!v); },
    setLook(l) { look = l || {}; log.state.look = look; rec('setLook'); },
    setFrame(id) { log.state.frame = id; rec('setFrame', id); },
    setMaterialColor(i) { log.state.mat = i; rec('setMaterialColor', i); },
    setTempo(m) { log.state.tempo = m; rec('setTempo', m); },
    setPose(p) { log.state.pose = p; },
    reveal() { rec('reveal'); },
    setMirror(on) { rec('setMirror', on); }, setAnticipation(on) { rec('setAnticipation', on); }, setAdaptive(on) { rec('setAdaptive', on); },
    setQuality(q) { log.state.quality = q; },
    frame(now) {
      const W = canvas.width, H = canvas.height;
      g.fillStyle = '#222'; g.fillRect(0, 0, W, H);
      g.filter = look.bw ? 'grayscale(1)' : 'none';
      if (src && src.readyState >= 2 && src.videoWidth) {
        const s = Math.min(W / src.videoWidth, H / src.videoHeight), w = src.videoWidth * s, h = src.videoHeight * s;
        g.drawImage(src, (W - w) / 2, (H - h) / 2, w, h); // letterboxed
      } else {
        const bars = ['#fff', '#ff0', '#0ff', '#0f0', '#f0f', '#f00', '#00f'];
        bars.forEach((c, i) => { g.fillStyle = c; g.fillRect(i * W / 7, 0, W / 7 + 1, H * 0.7); });
        g.fillStyle = '#000'; g.fillRect(0, H * 0.7, W, H * 0.3);
        g.fillStyle = '#fff'; g.font = '28px sans-serif'; g.textAlign = 'center'; g.fillText('TEST CARD', W / 2, H * 0.85);
      }
      g.filter = 'none';
      frames++; last = now;
      if (now - t0 > 1000) { fps = frames * 1000 / (now - t0); frames = 0; t0 = now; }
    },
    stats() { return { fps, uniqueFps: fps, ms: 1, quality: log.state.quality || 'high', w: canvas.width, h: canvas.height }; },
    photo() { return new Promise(r => canvas.toBlob(r, 'image/jpeg', 0.92)); },
    outputCanvas: canvas,
    dispose() {},
  };
  return api;
}

let seq = 0, album = 'My Album';
const items = new Map();
export const store = {
  async save(m) { const id = 's' + (++seq); items.set(id, { ...m, id, createdAt: Date.now(), thumbBlob: null }); log.saved.push({ id, kind: m.kind, w: m.w, h: m.h, durMs: m.durMs, size: m.blob.size, type: m.blob.type, blob: m.blob }); return id; },
  async list() { return [...items.values()].map(({ blob, ...r }) => r); },
  async get(id) { return items.get(id); },
  async remove(id) { items.delete(id); },
  async getAlbumName() { return album; },
  async setAlbumName(s) { album = s; },
};

export function openGallery(host, { onClose }) {
  host.innerHTML = `<div style="color:#fff;padding:12px"><button id="stub-close">Close</button><p id="stub-count">${items.size} items</p></div>`;
  host.querySelector('#stub-close').onclick = () => { host.innerHTML = ''; onClose?.(); };
}
export function openUniverse(host, { onClose }) { openGallery(host, { onClose }); }

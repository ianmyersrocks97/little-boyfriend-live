"""Regenerate runtime frame assets. Run: python -I tools/frames/prep_frames.py  (from repo root, or anywhere).

Source: art/frames/source/*.png (never modified).
Out:    app/src/main/assets/frames/<id>/{frame.webp,blur.webp,mask.png,layout.json}
        docs/evidence/frames/*  (QA composites; skip with --no-qa)
Deterministic: no randomness except a fixed-seed synthetic QA scene.
"""
import json, os, sys, colorsys
import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage as ndi

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
SRC = os.path.join(ROOT, 'art/frames/source')
OUT = os.path.join(ROOT, 'app/src/main/assets/frames')
EVI = os.path.join(ROOT, 'docs/evidence/frames')
OVERSCAN = 1.04
BLUR_SIGMA_FRAC = 0.016

# cropBottom: row just above the baked button plate, measured on the source (plate top edge at the
# sides / centre bump top: dollhouse ~1440 bump, planters overlap the plate so cut above the flowers;
# birdhouse bump ~1425, sides ~1448; jar plate+bolts ~1390; cardboard shelf front + tape tabs ~1345).
# print_plate_probe() below re-measures a vertical-gradient profile so the choice can be re-checked.
FRAMES = {
    'dollhouse':     dict(src='7324', ref='7342', crop=1372, rgba=True,  keep_thr=250),
    'birdhouse':     dict(src='7328', ref='7341', crop=1418, rgba=True,  keep_thr=250),
    'mason_jar':     dict(src='7332', ref='7340', crop=1378, rgba=True,  keep_thr=128),
    'cardboard_box': dict(src='7338', ref='7339', crop=1338, rgba=False, keep_thr=250),
}


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def aperture_rgba(a):
    """center-connected low-alpha region (a<240). Returns bool comp."""
    lab, _ = ndi.label(a < 240, structure=np.ones((3, 3)))
    return lab == lab[a.shape[0] // 2, a.shape[1] // 2]


def aperture_dark(rgb):
    """cardboard: connected dark charcoal from centre. Luma only; never global keying."""
    luma = rgb @ np.array([.299, .587, .114])
    lab, _ = ndi.label(luma < 56, structure=np.ones((3, 3)))
    m = lab == lab[rgb.shape[0] // 2, rgb.shape[1] // 2]
    return ndi.binary_fill_holes(m)


def inpaint(rgb, clean, sigma=3.0):
    """colour for non-clean pixels from nearby clean ones (normalized convolution, nearest fallback);
    deep (>8px from clean) pixels get a smooth field so the webp stays small."""
    w = clean.astype(np.float32)
    num = np.stack([ndi.gaussian_filter(rgb[..., c] * w, sigma) for c in range(3)], -1)
    den = ndi.gaussian_filter(w, sigma)[..., None]
    nc = num / np.maximum(den, 1e-6)
    d, idx = ndi.distance_transform_edt(~clean, return_indices=True)
    near = rgb[idx[0], idx[1]]
    out = np.where(den > 0.03, nc, near)
    deep = d > 8
    sm = np.stack([ndi.gaussian_filter(out[..., c], 6) for c in range(3)], -1)
    out = np.where(deep[..., None], sm, out)
    return np.where(clean[..., None], rgb, out)


def prep_alpha_rgb(name, cfg):
    p = os.path.join(SRC, cfg['src'] + '.png')
    im = Image.open(p)
    full = np.array(im.convert('RGBA')).astype(np.float32)
    H, W = full.shape[:2]
    crop = cfg['crop']
    full = full[:crop]
    rgb, a = full[..., :3], full[..., 3]
    h = crop
    if cfg['rgba']:
        comp = aperture_rgba(a)
        # tiny islands of low alpha elsewhere -> opaque
        alpha = np.where(comp, a, 255.0)
        alpha = np.where(comp & (alpha < 8), 0.0, alpha)          # haze (red remnant) -> clear
        alpha = np.where(~comp | (a >= 240), 255.0, alpha)         # material + accidental holes opaque
        band = ndi.binary_dilation(comp, iterations=2)
        bad = (comp & (a < cfg['keep_thr'])) | band | (~comp & (a < 240))
        ap = comp
    else:
        m = aperture_dark(rgb)
        m[crop:] = False
        alpha = 255.0 * (1 - np.clip(ndi.gaussian_filter(m.astype(np.float32), 0.9), 0, 1))
        alpha = np.where(m & (alpha < 1), 0, alpha)
        bad = ndi.binary_dilation(m, iterations=3)
        ap = m
    clean = ~bad
    rgb2 = inpaint(rgb, clean)
    # keep original colour on opaque non-bad px (inpaint already does); fibres kept when a>=keep_thr
    frame = np.dstack([np.clip(rgb2, 0, 255), alpha]).astype(np.float32)
    return frame, ap


SDF_RANGE = 0.20      # +-frame widths -> 0..1 (DepthMath.SDF_RANGE)
SDF_DOWN = 4


def aperture_sdf(name, cfg):
    """Aperture signed distance (+inside, frame-width units) + inward normal, 1/4 res, RGB: R=0.5+sd/(2*range), GB=0.5+n/2.
    RGBA sources: computed on the FULL uncropped alpha (off-screen continuity), then cropped. Cardboard: the cropped dark region."""
    crop = cfg['crop']
    im = Image.open(os.path.join(SRC, cfg['src'] + '.png'))
    if cfg['rgba']:
        ap = aperture_rgba(np.array(im.convert('RGBA'))[..., 3].astype(np.float32))
    else:
        rgb = np.array(im.convert('RGB')).astype(np.float32)[:crop]
        ap = aperture_dark(rgb)
        ap[crop:] = False
    W = ap.shape[1]
    sd = np.where(ap, ndi.distance_transform_edt(ap) - 0.5, -(ndi.distance_transform_edt(~ap) - 0.5)).astype(np.float32)[:crop]
    g = ndi.gaussian_filter(sd, 2.0)
    gy, gx = np.gradient(g)
    n = np.hypot(gx, gy) + 1e-6
    ch = [0.5 + sd / W / (2 * SDF_RANGE), 0.5 + gx / n / 2, 0.5 + gy / n / 2]
    u8 = lambda x: np.clip(np.rint(x * 255), 0, 255).astype(np.uint8)
    img = Image.fromarray(np.dstack([u8(c) for c in ch]), 'RGB')
    return img.resize((W // SDF_DOWN, crop // SDF_DOWN), Image.BILINEAR)


def blur_frame(frame):
    W = frame.shape[1]
    s = BLUR_SIGMA_FRAC * W
    a = frame[..., 3:4] / 255.0
    pm = np.concatenate([frame[..., :3] * a, a], -1)
    bl = np.stack([ndi.gaussian_filter(pm[..., c], s, mode='nearest') for c in range(4)], -1)
    ba = bl[..., 3:4]
    rgb = np.where(ba > 1e-4, bl[..., :3] / np.maximum(ba, 1e-4), frame[..., :3])
    return np.concatenate([np.clip(rgb, 0, 255), ba * 255], -1), s


def hsv(rgb):
    x = rgb / 255.0
    mx, mn = x.max(-1), x.min(-1)
    d = mx - mn
    s = np.where(mx > 0, d / np.maximum(mx, 1e-6), 0)
    r, g, b = x[..., 0], x[..., 1], x[..., 2]
    h = np.where(d == 0, 0, np.where(mx == r, ((g - b) / np.maximum(d, 1e-6)) % 6,
                 np.where(mx == g, (b - r) / np.maximum(d, 1e-6) + 2, (r - g) / np.maximum(d, 1e-6) + 4))) * 60
    return h, s, mx


def keep_big(m, minpx):
    lab, n = ndi.label(m > 0.5)
    sizes = ndi.sum(np.ones_like(lab), lab, range(1, n + 1))
    ok = np.zeros(n + 1, bool); ok[1:] = sizes >= minpx
    return ok[lab]


def material_mask(name, frame):
    rgb, a = frame[..., :3], frame[..., 3]
    h, s, v = hsv(rgb)
    H, W = a.shape
    yy, xx = np.mgrid[:H, :W]
    if name == 'dollhouse':
        hue = (h > 315) | (h < 12)
        m = hue * smoothstep(0.30, 0.45, s) * smoothstep(0.15, 0.30, v)
        m *= ~((yy > 1360))          # flowers/planters sit below the crop; guard anyway
    elif name == 'birdhouse':
        hue = smoothstep(4, 10, h) * (1 - smoothstep(34, 42, h))
        m = hue * smoothstep(0.55, 0.65, s) * smoothstep(0.18, 0.32, v)
        # seed piles (black seeds, corn, nuts), metal knobs, background trees (top corners, outside the roof)
        ex = (((xx < 112) | (xx > 830)) & (yy > 740) & (yy < 940)) | (((xx < 160) | (xx > 780)) & (yy > 745) & (yy < 880) & (v > 0.6) & (s < 0.8))  # seed piles; ring (x 112..830 at those rows) kept
        for kx, ky in ((95, 1001), (831, 1001)):
            ex |= (xx - kx) ** 2 + (yy - ky) ** 2 < 30 ** 2
        m = m * ~ex
    elif name == 'mason_jar':
        hue = (h > 340) | (h < 12)
        m = hue * smoothstep(0.55, 0.72, s) * smoothstep(0.30, 0.45, v)
    else:  # cardboard: grey tape = low saturation, mid luma; not brown cardboard, not dark shadows/background
        m = (1 - smoothstep(0.17, 0.27, s)) * smoothstep(0.30, 0.38, v) * (1 - smoothstep(0.85, 0.95, v))
        m = m * (yy > 200) * (yy < 1300) * ((xx > 5) & (xx < W - 5))
    m = m * (a > 250)
    m = keep_big(m, 150) * m
    m = ndi.grey_closing(m, size=3)
    m = ndi.gaussian_filter(m.astype(np.float32), 0.8)
    return np.clip(m, 0, 1)


def build(name, cfg, qa):
    frame, ap = prep_alpha_rgb(name, cfg)
    h, W = frame.shape[:2]
    bl, sigma = blur_frame(frame)
    m = material_mask(name, frame)
    mg = ndi.gaussian_filter(m, sigma, mode='nearest')
    d = os.path.join(OUT, name); os.makedirs(d, exist_ok=True)
    u8 = lambda x: np.clip(np.rint(x), 0, 255).astype(np.uint8)
    Image.fromarray(u8(frame), 'RGBA').save(os.path.join(d, 'frame.webp'), lossless=True, exact=True, method=6)
    Image.fromarray(u8(bl), 'RGBA').save(os.path.join(d, 'blur.webp'), quality=90, method=6)
    mk = np.dstack([u8(m * 255), u8(mg * 255), np.zeros((h, W), np.uint8)])
    Image.fromarray(mk, 'RGB').save(os.path.join(d, 'mask.png'), optimize=True)
    ys, xs = np.where(ap & (frame[..., 3] < 128))
    x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
    vw = 0.5625 * (h / OVERSCAN)           # px width of 9:16 view filling height (v span = 1/1.04)
    uw = vw / W
    u0 = 0.5 - uw / 2
    res = (1 - uw) / 2
    lay = dict(id=name, srcFile=cfg['src'] + '.png', srcW=int(Image.open(os.path.join(SRC, cfg['src'] + '.png')).size[0]),
               srcH=int(Image.open(os.path.join(SRC, cfg['src'] + '.png')).size[1]), cropBottom=cfg['crop'], w=W, h=h,
               aperture=dict(cx=round(float((x0 + x1) / 2 / W), 5), cy=round(float((y0 + y1) / 2 / h), 5),
                             rx=round(float((x1 - x0) / 2 / W), 5), ry=round(float((y1 - y0) / 2 / h), 5)),
               neutral=dict(u0=round(float(u0), 5), u1=round(float(u0 + uw), 5)),
               reserveX=round(float(res), 5),
               notes='straight alpha, aperture alpha 0; blur sigma=%.1fpx premultiplied; vertical reserve=(1-1/%.2f)/2; '
                     'mask R=sharp material, G=blurred' % (sigma, OVERSCAN))
    json.dump(lay, open(os.path.join(d, 'layout.json'), 'w'), indent=1)
    aperture_sdf(name, cfg).save(os.path.join(d, 'sdf.png'), optimize=True)
    sz = {f: os.path.getsize(os.path.join(d, f)) for f in ('frame.webp', 'blur.webp', 'mask.png', 'layout.json')}
    print(name, 'crop', cfg['crop'], 'size', W, h, 'aperture bbox px', (x0, y0, x1, y1), lay['aperture'],
          'reserveX %.4f (%.0f px)' % (res, res * W), sz)
    if qa:
        qa_frame(name, cfg, frame, bl, m, lay)
    return sz


# ------------------------------------------------------------------ QA
def scene(w, hgt):
    """synthetic scene with real edges: sky/floor gradient, blocks, stripes, text-like bars."""
    rng = np.random.RandomState(7)
    im = Image.new('RGB', (w, hgt), (170, 200, 230))
    d = ImageDraw.Draw(im)
    for y in range(hgt):
        t = y / hgt
        d.line((0, y, w, y), fill=(int(120 + 100 * t), int(170 + 40 * t), int(235 - 120 * t)))
    d.rectangle((0, int(hgt * .62), w, hgt), fill=(120, 90, 60))
    for i in range(0, w + hgt, 60):
        d.line((i, int(hgt * .62), i - w, hgt), fill=(70, 50, 35), width=3)
    for k in range(14):
        x, y = rng.randint(0, w - 80), rng.randint(0, int(hgt * .6))
        bw, bh = rng.randint(40, 160), rng.randint(60, 220)
        d.rectangle((x, y, x + bw, y + bh), fill=tuple(int(c) for c in rng.randint(30, 255, 3)), outline=(0, 0, 0), width=3)
    for k in range(30):
        x, y = rng.randint(0, w - 100), rng.randint(0, hgt - 10)
        d.rectangle((x, y, x + rng.randint(20, 100), y + 6), fill=(255, 255, 255))
    d.ellipse((w * .35, hgt * .4, w * .65, hgt * .55), fill=(255, 220, 40), outline=(0, 0, 0), width=4)
    arr = np.array(im).astype(np.float32) + rng.normal(0, 6, (hgt, w, 3))
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))


def checker(w, hgt, s=24):
    yy, xx = np.mgrid[:hgt, :w]
    c = (((xx // s) + (yy // s)) % 2) * 60 + 170
    return Image.fromarray(np.dstack([c] * 3).astype(np.uint8))


def over(fg_rgba, bg_rgb):
    f = np.array(fg_rgba).astype(np.float32); b = np.array(bg_rgb).astype(np.float32)
    a = f[..., 3:4] / 255
    return Image.fromarray(np.clip(f[..., :3] * a + b * (1 - a), 0, 255).astype(np.uint8))


def neutral_crop(img, lay):
    W, h = img.size
    x0 = lay['neutral']['u0'] * W; x1 = lay['neutral']['u1'] * W
    y0 = h * (0.5 - 0.5 / OVERSCAN); y1 = h * (0.5 + 0.5 / OVERSCAN)
    return img.crop((int(round(x0)), int(round(y0)), int(round(x1)), int(round(y1))))


def qa_frame(name, cfg, frame, bl, m, lay):
    os.makedirs(EVI, exist_ok=True)
    u8 = lambda x: np.clip(np.rint(x), 0, 255).astype(np.uint8)
    fr = Image.fromarray(u8(frame), 'RGBA')
    nc = neutral_crop(fr, lay)
    vw, vh = nc.size
    bgs = {'checker': checker(vw, vh), 'white': Image.new('RGB', (vw, vh), (255, 255, 255)),
           'black': Image.new('RGB', (vw, vh), (0, 0, 0)), 'magenta': Image.new('RGB', (vw, vh), (255, 0, 255)),
           'scene': scene(vw, vh)}
    outs = [over(nc, b) for b in bgs.values()]
    sc = 960 / vh
    sheet = Image.new('RGB', (int(vw * sc) * 5, 960))
    for i, o in enumerate(outs):
        sheet.paste(o.resize((int(vw * sc), 960), Image.LANCZOS), (i * int(vw * sc), 0))
    sheet.save(os.path.join(EVI, name + '_neutral_backgrounds.png'))
    outs[4].save(os.path.join(EVI, name + '_neutral_scene.png'))
    # 3x zooms: top-left aperture corner region, plus a feature area
    W, h = fr.size
    ap = lay['aperture']
    feat = {'dollhouse': (780, 340), 'birdhouse': (170, 900), 'mason_jar': (60, 650), 'cardboard_box': (850, 1150)}[name]
    tl = (int((ap['cx'] - ap['rx']) * W) + 10, int((ap['cy'] - ap['ry']) * h) + 10)
    # for round apertures the bbox corner is empty: slide along the diagonal until the aperture is hit
    al = frame[..., 3]
    for t in range(0, 400):
        x, y = tl[0] + t, tl[1] + t
        if al[y, x] < 128:
            tl = (x - 6, y - 6); break
    tiles = []
    for cx, cy in (tl, feat):
        box = (max(0, cx - 50), max(0, cy - 50), max(0, cx - 50) + 100, max(0, cy - 50) + 100)
        c = fr.crop(box)
        for bg in ((255, 0, 255), (255, 255, 255), (0, 0, 0)):
            tiles.append(over(c, Image.new('RGB', c.size, bg)).resize((300, 300), Image.NEAREST))
    z = Image.new('RGB', (900, 600))
    for i, t in enumerate(tiles):
        z.paste(t, ((i % 3) * 300, (i // 3) * 300))
    z.save(os.path.join(EVI, name + '_zoom3x.png'))
    # mask overlay (red) on neutral over mid grey scene
    mk = neutral_crop(Image.fromarray(u8(m * 255), 'L'), lay)
    base = np.array(over(nc, Image.new('RGB', (vw, vh), (128, 128, 128)))).astype(np.float32)
    mm = np.array(mk).astype(np.float32)[..., None] / 255
    ov = base * (1 - 0.6 * mm) + np.array([255, 0, 0]) * 0.6 * mm
    Image.fromarray(ov.astype(np.uint8)).resize((int(vw * sc), 960)).save(os.path.join(EVI, name + '_mask_overlay.png'))
    # side by side with tall ref
    ref = Image.open(os.path.join(SRC, cfg['ref'] + '.png')).convert('RGB')
    ref = ref.resize((int(ref.width * 960 / ref.height), 960), Image.LANCZOS)
    n9 = over(nc, bgs['scene']).resize((int(vw * sc), 960), Image.LANCZOS)
    sb = Image.new('RGB', (n9.width + ref.width + 10, 960), (40, 40, 40))
    sb.paste(n9, (0, 0)); sb.paste(ref, (n9.width + 10, 0))
    sb.save(os.path.join(EVI, name + '_vs_ref.png'))
    # blur preview over scene
    over(neutral_crop(Image.fromarray(u8(bl), 'RGBA'), lay), bgs['scene']).resize((int(vw * sc), 960)).save(
        os.path.join(EVI, name + '_blur_scene.png'))
    # mid-view fully extended left/right shift (max reserve) to check no edge issues: just the full cropped frame over checker
    over(fr, checker(W, h)).resize((W // 2, h // 2)).save(os.path.join(EVI, name + '_full_cropped.png'))


def main():
    if '--sdf-only' in sys.argv:       # depth masks only; leaves frame/blur/mask/layout byte-identical
        for n, c in FRAMES.items():
            f = os.path.join(OUT, n, 'sdf.png')
            aperture_sdf(n, c).save(f, optimize=True)
            print(n, 'sdf.png', os.path.getsize(f), 'bytes')
        return
    qa = '--no-qa' not in sys.argv
    tot = {}
    for n, c in FRAMES.items():
        tot[n] = build(n, c, qa)
    total = sum(sum(v.values()) for v in tot.values())
    print('TOTAL bytes', total, '= %.2f MB' % (total / 1e6))
    if qa:
        tiles = [Image.open(os.path.join(EVI, n + '_neutral_scene.png')) for n in FRAMES]
        th = 960
        ims = [t.resize((int(t.width * th / t.height), th), Image.LANCZOS) for t in tiles]
        sheet = Image.new('RGB', (sum(i.width for i in ims) + 10 * 3, th), (30, 30, 30))
        x = 0
        for i in ims:
            sheet.paste(i, (x, 0)); x += i.width + 10
        sheet.save(os.path.join(EVI, 'contact.png'))


if __name__ == '__main__':
    main()

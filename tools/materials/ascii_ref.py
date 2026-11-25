"""CPU reference + pixel-proof checker for Digital Mosaic (docs/ASCII_MOSAIC_PLAN.md Gate 1).  Development-only, NumPy + PIL.
  python -I tools/materials/ascii_ref.py fixtures <dir>   write synthetic fixtures (PNG) + expected.json
  python -I tools/materials/ascii_ref.py check <dir>      compare GPU dumps (written by ascii_proof.mjs) with the reference; exit 1 on failure
The reference is independent of the GLSL: box-average cells (bottom-up like the GPU grid), the same 8-bit stores, atan2 for the edge angle.
"""
import base64, io, json, os, re, sys
import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SHADERS = os.path.join(HERE, '..', '..', 'app/src/main/assets/shaders/material')
W, H = 720, 1280                          # proof pose size
SIDE = json.load(open(os.path.join(HERE, 'ascii_atlas.json')))
N = len(SIDE['ramp'])
DARK, EDGE_M, EDGE_Y, SAT = 0.06, 0.8 - 0.6 * 0.65, 0.12, 1.1

def cell_px(c, short=min(W, H)): return max(4, int(np.floor(c * short / 1080 + 0.5)))
CW, CH = cell_px(8), cell_px(12)          # 5 x 8 at 720

def luma(a): return a @ np.array([0.299, 0.587, 0.114])

def cell_avg(img):
    """img: HxWx3 uint8 (top-down). Returns y-up grid (row 0 = bottom) of 8-bit saturated cell averages, as the GPU pass-A target stores them."""
    up = img[::-1].astype(np.float64) / 255
    gh, gw = -(-up.shape[0] // CH), -(-up.shape[1] // CW)
    pad = np.zeros((gh * CH, gw * CW, 3)); pad[:up.shape[0], :up.shape[1]] = up      # fixtures are cell aligned: no partial cells
    avg = pad.reshape(gh, CH, gw, CW, 3).mean((1, 3))
    l = luma(avg)[..., None]
    return np.floor(np.clip(l + (avg - l) * SAT, 0, 1) * 255 + 0.5) / 255

def glyph_ids(img):
    """Glyph id per cell + 8-bit foreground, y-up grids. Ids: 0..N-1 ramp (0 blank), N.. = - | / \\ ."""
    a = cell_avg(img); y = luma(a); gh, gw = y.shape
    ids = np.where(y >= DARK, np.minimum(1 + np.floor((y - DARK) / (1 - DARK) * (N - 1)), N - 1), 0).astype(int)
    p = np.pad(y, 1, mode='edge')
    gx = (p[2:, 2:] + 2 * p[1:-1, 2:] + p[:-2, 2:]) - (p[2:, :-2] + 2 * p[1:-1, :-2] + p[:-2, :-2])    # axis0 = y (up), axis1 = x
    gy = (p[2:, :-2] + 2 * p[2:, 1:-1] + p[2:, 2:]) - (p[:-2, :-2] + 2 * p[:-2, 1:-1] + p[:-2, 2:])
    m = np.hypot(gx, gy) / 4
    ang = (np.degrees(np.arctan2(gy, gx)) + 90) % 180                  # tangent angle, y-up: 0 '-', 45 '/', 90 '|', 135 '\'
    d = np.floor((ang + 22.5) / 45).astype(int) % 4                    # nearest of 0,45,90,135 (180 wraps to 0)
    edge = (m > EDGE_M) & (y > EDGE_Y)
    ids = np.where(edge, N + np.array([0, 2, 1, 3])[d], ids)           # direction index 0,1,2,3 = '-','/','|','\' -> glyph ids N, N+2, N+1, N+3
    mx = np.maximum(a.max(-1, keepdims=True), 1 / 255)
    fg = np.clip(0.4 * a + 0.6 * a / mx, 0, 1)
    return ids, fg

# ---------------------------------------------------------------- fixtures (720x1280, cell aligned: exact averages)
def cells(f):   # build an image from a function of (cell col, cell row from top) -> rgb
    gw, gh = W // CW, H // CH
    c = np.zeros((gh, gw, 3), np.uint8)
    for r in range(gh):
        for q in range(gw): c[r, q] = f(q, r, gw, gh)
    return np.repeat(np.repeat(c, CH, 0), CW, 1)

def fixtures():
    gw, gh = W // CW, H // CH
    fx = {}
    fx['black'] = np.zeros((H, W, 3), np.uint8)
    fx['ramp'] = cells(lambda q, r, gw, gh: [int(255 * q / (gw - 1))] * 3)                   # gray ramp across cells
    def band(q, r, *_):
        on = lambda lo, hi: lo <= r < hi
        return [230] * 3 if on(40, 44) else [10] * 3                                        # horizontal line 4 cells thick
    fx['hline'] = cells(band)
    fx['vline'] = cells(lambda q, r, *_: [230] * 3 if 70 <= q < 74 else [10] * 3)
    fx['diag_up'] = cells(lambda q, r, gw, gh: [230] * 3 if abs((gh - 1 - r) - (q - 20)) < 3 else [10] * 3)   # '/' : rises to the right on screen
    fx['diag_down'] = cells(lambda q, r, gw, gh: [230] * 3 if abs(r - (q - 20)) < 3 else [10] * 3)            # '\'
    fx['patch'] = cells(lambda q, r, *_: [220, 70, 20] if (40 <= q < 100 and 60 <= r < 100) else [8, 8, 8])   # orange patch on near black
    # anti-aliased (not cell aligned) diagonal lines: orientation must still be right, ids only compared statistically
    yy, xx = np.mgrid[0:H, 0:W]
    ln = lambda dist: (np.clip(5 - np.abs(dist), 0, 1) * 215 + 10).astype(np.uint8)
    fx['aa_up'] = np.repeat(ln(((H - 1 - yy) - (xx - 100) * 1.0) / 1.4142)[..., None], 3, 2)
    fx['aa_down'] = np.repeat(ln((yy - (xx - 100) * 1.0 - 10) / 1.4142)[..., None], 3, 2)
    return fx

def to_topdown(a): return a[::-1]

def cmd_fixtures(d):
    os.makedirs(d, exist_ok=True)
    exp = {}
    for n, img in fixtures().items():
        Image.fromarray(img).save(os.path.join(d, n + '.png'))
        ids, fg = glyph_ids(img)
        exp[n] = {'ids': to_topdown(ids).tolist(), 'fg': np.floor(to_topdown(fg) * 255 + 0.5).astype(int).tolist()}
    json.dump({'w': W, 'h': H, 'cw': CW, 'ch': CH, 'ramp': N, 'fx': exp}, open(os.path.join(d, 'expected.json'), 'w'))
    print('fixtures', list(exp), 'cell', CW, CH, 'grid', W // CW, H // CH)

# ---------------------------------------------------------------- checks
FAILS = []
def ok(cond, msg):
    print(('PASS ' if cond else 'FAIL ') + msg)
    if not cond: FAILS.append(msg)

def cmd_check(d):
    exp = json.load(open(os.path.join(d, 'expected.json')))
    # shader constants must match the atlas sidecar
    gl = open(os.path.join(SHADERS, 'ascii_glyph.glsl')).read(); mo = open(os.path.join(SHADERS, 'ascii_mosaic.glsl')).read()
    num = lambda s, k: float(re.search(k + r'\s*=\s*([\d.]+)', s).group(1))
    ok(num(gl, r'float RAMP') == N, f'shader RAMP == sidecar ramp length ({N})')
    ok(num(mo, r'float ATLAS') == SIDE['size'] and num(mo, r'float COLS') == SIDE['cols'] and num(mo, r'float GUT') == SIDE['gutter'], 'mosaic atlas constants == sidecar')
    ok(re.search(r'ATLAS_CELL\s*=\s*vec2\(\s*%d\.0,\s*%d\.0' % (SIDE['cellW'], SIDE['cellH']), mo) is not None, 'mosaic atlas cell == sidecar')
    cov = SIDE['rampCoverage']
    ok(SIDE['ramp'][0] == ' ' and all(a < b for a, b in zip(cov, cov[1:])), 'atlas ramp: space first, coverage strictly monotonic')
    atlas = np.array(Image.open(os.path.join(SHADERS, 'textures/atlas_ascii.png')).convert('L'), np.float64) / 255
    for i in range(N + 4):                                    # atlas pixels really hold the sidecar coverage at the shader's UV layout
        c, r = i % SIDE['cols'], i // SIDE['cols']; g = SIDE['gutter']
        box = atlas[r * SIDE['cellH']:(r + 1) * SIDE['cellH'], c * SIDE['cellW']:(c + 1) * SIDE['cellW']]
        want = (SIDE['rampCoverage'] + SIDE['edgeCoverage'])[i]
        inner = box[g:-g, g:-g]
        ok(abs(inner.sum() / inner.size - want) < 2e-3 and box.sum() - inner.sum() < 1e-9, f'atlas glyph {i} coverage {want:.3f} inside gutter', ) if i in (0, 5, N - 1, N, N + 2) else None
    gpu = {}
    for n in exp['fx']:
        p = os.path.join(d, 'gpu_' + n + '.json')
        gpu[n] = json.load(open(p))
    cw, ch = exp['cw'], exp['ch']
    shot = lambda n: np.array(Image.open(io.BytesIO(base64.b64decode(gpu[n]['final'].split(',')[1]))).convert('RGB'), np.float64) / 255
    A = lambda n, k: np.array(gpu[n][k]).reshape(gpu[n]['gh'], gpu[n]['gw'], -1)
    for n in ('black', 'ramp', 'hline', 'vline', 'diag_up', 'diag_down', 'patch'):
        e = np.array(exp['fx'][n]['ids']); g = A(n, 'ids')[..., 0]
        ok(e.shape == g.shape, f'{n}: grid {g.shape[1]}x{g.shape[0]} == ref')
        eq = (e == g).mean()
        ok(eq >= 0.995, f'{n}: glyph ids vs CPU reference {100 * eq:.2f}% of {e.size} cells equal (>=99.5%)')
    # black -> every cell blank, final image ~ black
    ok((A('black', 'ids') == 0).all(), 'black: all cells blank')
    ok(shot('black').max() < 0.004, 'black: final pixels black')
    # gray ramp: ids non-decreasing along x, spans blank..top ramp glyph, never an edge glyph in a flat-gradient row except at steps
    r = A('ramp', 'ids')[..., 0][5]
    ok(all(a <= b for a, b in zip(r, r[1:])) and r[0] == 0 and r.max() == N - 1, f'ramp: ids monotonic along the gray ramp ({r.min()}..{r.max()})')
    # measured ink per ramp glyph from the FINAL pixels vs atlas coverage (white-ish ramp cells): proves atlas alignment, ids, and mixing
    im = shot('ramp'); ids = A('ramp', 'ids')[..., 0]; fg = A('ramp', 'fg')
    errs = []
    for q in range(ids.shape[1]):
        i = int(ids[5, q]);  gh_ = ids.shape[0]
        if i == 0 or i >= N: continue
        px = im[5 * ch:(5 + 1) * ch, q * cw:(q + 1) * cw].mean()
        f = fg[5, q, 0] / 255 if fg.shape[-1] else 0
        bgl = 0.035 * (q / (ids.shape[1] - 1)) ; mean_ink = (px - bgl) / max(f - bgl, 1e-3)
        errs.append((i, mean_ink - cov[i]))
    mx = max(abs(e) for _, e in errs)
    ok(len(errs) >= N - 3 and mx < 0.06, f'ramp: measured cell ink vs atlas coverage, {len(errs)} cells, max abs err {mx:.3f} (<0.06; 5x8 px cells resample a 22x34 glyph)')
    # edge glyph orientation from the final pixels: ink imbalance between the two diagonal quadrant pairs (image y-down)
    def quad(n, gid):
        ids = A(n, 'ids')[..., 0]; im = shot(n).mean(-1); sc = []
        for rr, qq in zip(*np.where(ids == gid)):
            c = im[rr * ch:(rr + 1) * ch, qq * cw:(qq + 1) * cw]; h2, w2 = ch // 2, cw // 2
            tl, tr, bl, br = c[:h2, :w2].mean(), c[:h2, -w2:].mean(), c[-h2:, :w2].mean(), c[-h2:, -w2:].mean()
            sc.append((tr + bl) - (tl + br))
        return np.array(sc)
    s = quad('diag_up', N + 2); ok(len(s) > 10 and (s > 0).mean() > 0.9, f"diag_up: '/' cells ({len(s)}) draw ink top-right/bottom-left (not mirrored)")
    s = quad('diag_down', N + 3); ok(len(s) > 10 and (s < 0).mean() > 0.9, f"diag_down: '\\' cells ({len(s)}) draw ink top-left/bottom-right")
    for n, gid, name in (('diag_up', N + 3, "'\\' in /"), ('diag_down', N + 2, "'/' in \\")):
        ok((A(n, 'ids')[..., 0] == gid).sum() == 0, f'{n}: no {name} glyph (diagonals not flipped)')
    ids = A('hline', 'ids')[..., 0]; ok((ids == N).sum() > 100 and (ids == N + 1).sum() == 0, f"hline: '-' glyphs only ({(ids == N).sum()} cells)")
    ids = A('vline', 'ids')[..., 0]; ok((ids == N + 1).sum() > 100 and (ids == N).sum() == 0, f"vline: '|' glyphs only ({(ids == N + 1).sum()} cells)")
    # anti-aliased, not cell aligned: orientation majority
    for n, gid, other in (('aa_up', N + 2, N + 3), ('aa_down', N + 3, N + 2)):
        ids = A(n, 'ids')[..., 0]; a, b = (ids == gid).sum(), (ids == other).sum()
        ok(a > 50 and a > 20 * max(b, 1), f'{n}: non-aligned line -> {a} correct diagonal glyphs vs {b} wrong')
    # hue preserved: orange patch, GPU foreground and final pixels
    import colorsys
    hue = lambda c: colorsys.rgb_to_hsv(*c)[0] * 360
    src_h = hue((220 / 255, 70 / 255, 20 / 255))
    fgp = A('patch', 'fg') / 255; idp = A('patch', 'ids')[..., 0]
    sel = (idp > 0) & (idp < N)
    sel = sel & (np.arange(idp.shape[0])[:, None] > 10)
    hs = [hue(tuple(fgp[r, q])) for r, q in zip(*np.where(sel[:, :] & (idp > 0))) if fgp[r, q].max() > 0.3]
    hs = hs[:400] if hs else [0]
    ok(len(hs) > 50 and max(abs(h - src_h) for h in hs) < 6, f'patch: foreground hue {np.mean(hs):.1f} deg vs source {src_h:.1f} (cells {len(hs)})')
    im = shot('patch'); px = im[60 * ch + 5:100 * ch - 5, 40 * cw + 5:100 * cw - 5].reshape(-1, 3); px = px[px.max(1) > 0.5]
    hh = np.array([hue(tuple(c)) for c in px[::7]]); dh = np.abs(((hh - src_h) + 180) % 360 - 180)
    ok(len(px) > 200 and np.percentile(dh, 95) < 8, f'patch: final bright pixels hue p95 off by {np.percentile(dh, 95):.1f} deg ({len(px)} px)')
    print('RESULT', 'FAIL ' + str(len(FAILS)) if FAILS else 'ALL PASS')
    return 1 if FAILS else 0

if __name__ == '__main__':
    sys.exit(cmd_fixtures(sys.argv[2]) if sys.argv[1] == 'fixtures' else cmd_check(sys.argv[2]))

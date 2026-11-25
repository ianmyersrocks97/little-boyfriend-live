"""Digital Mosaic glyph atlas.  python -I tools/materials/make_ascii_atlas.py
Renders printable ASCII with JetBrains Mono (OFL 1.1, v2.304; font stays in tools/, only the PNG ships),
measures ink coverage, keeps a monotonic ramp (space first) + 4 edge glyphs (- | / \\).
Writes app/.../shaders/material/textures/atlas_ascii.png and tools/materials/ascii_atlas.json (ramp + coverage, for tests).
Atlas layout (must match ascii_mosaic.glsl; tests/ascii_ref.py check it): CELL_W x CELL_H cells, COLS columns, row 0 = top of PNG,
1 px empty gutter inside every cell (anti-bleed under LINEAR), glyph i at col i%COLS, row i//COLS. Ramp = ids 0..N-1, edges = N..N+3.
"""
import json, os, string, sys
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..'))
FONT = os.path.join(HERE, 'fonts', 'JetBrainsMono-Regular.ttf')
PNG = os.path.join(ROOT, 'app/src/main/assets/shaders/material/textures/atlas_ascii.png')
SIDE = os.path.join(HERE, 'ascii_atlas.json')
SIZE, CELL_W, CELL_H, COLS, GUT = 256, 24, 36, 10, 1
CW, CH = CELL_W - 2 * GUT, CELL_H - 2 * GUT        # content box
RAMP_N = 14
EDGES = ['-', '|', '/', '\\']                        # horizontal, vertical, '/' (up-right), '\' (down-right)
SS = 4                                               # supersample for the coverage / downscale

def render(ch, font, fit=None):
    """Glyph ink as a CWxCH L image (255 = ink) or None when it does not fit the content box."""
    big = Image.new('L', (CW * SS * 2, CH * SS * 2), 0)
    d = ImageDraw.Draw(big)
    # centre the cap-height band vertically, glyph centred horizontally
    cap = font.getbbox('H', anchor='ls')
    d.text((big.width / 2, big.height / 2 - (cap[1] + cap[3]) / 2), ch, font=font, fill=255, anchor='ms')
    bb = big.getbbox()
    if bb is None: return Image.new('L', (CW, CH), 0)
    if fit:   # edge glyphs: stretch the ink box to span the cell so strokes join across neighbours
        ink = big.crop(bb)
        w = CW * SS if 'w' in fit else ink.width
        h = CH * SS if 'h' in fit else ink.height
        ink = ink.resize((w, h), Image.LANCZOS)
        big = Image.new('L', (CW * SS * 2, CH * SS * 2), 0)
        big.paste(ink, ((big.width - w) // 2, (big.height - h) // 2))
        bb = big.getbbox()
    cx0, cy0 = (big.width - CW * SS) // 2, (big.height - CH * SS) // 2
    if bb[0] < cx0 or bb[1] < cy0 or bb[2] > cx0 + CW * SS or bb[3] > cy0 + CH * SS: return None
    return big.crop((cx0, cy0, cx0 + CW * SS, cy0 + CH * SS)).resize((CW, CH), Image.BOX)

def coverage(im): return sum(im.tobytes()) / (255.0 * CW * CH)

def main():
    font = ImageFont.truetype(FONT, 33 * SS)               # advance 0.6 em ~ 20 px of the 22 px content width
    cand = {}
    for ch in ' ' + string.digits + string.ascii_letters + string.punctuation:
        if ch in EDGES: continue
        im = render(ch, font)
        if im is not None: cand[ch] = (im, coverage(im))
    top = max(c for _, c in cand.values())
    ramp, used = [], set()
    for k in range(RAMP_N):                            # even coverage steps 0..top, nearest unused candidate each
        want = top * k / (RAMP_N - 1)
        ch = min((c for c in cand if c not in used), key=lambda c: abs(cand[c][1] - want))
        used.add(ch); ramp.append(ch)
    ramp.sort(key=lambda c: cand[c][1])
    assert ramp[0] == ' ' and all(cand[a][1] < cand[b][1] for a, b in zip(ramp, ramp[1:])), 'ramp not strictly monotonic'
    edge = [render(EDGES[0], font, 'w'), render(EDGES[1], font, 'h'), render(EDGES[2], font, 'wh'), render(EDGES[3], font, 'wh')]
    assert all(e is not None for e in edge)
    glyphs = [cand[c][0] for c in ramp] + edge
    atlas = Image.new('L', (SIZE, SIZE), 0)
    for i, g in enumerate(glyphs):
        atlas.paste(g, ((i % COLS) * CELL_W + GUT, (i // COLS) * CELL_H + GUT))
    os.makedirs(os.path.dirname(PNG), exist_ok=True)
    atlas.convert('RGBA').save(PNG, optimize=True)
    json.dump({'font': 'JetBrains Mono Regular v2.304 (OFL 1.1)', 'size': SIZE, 'cellW': CELL_W, 'cellH': CELL_H, 'cols': COLS, 'gutter': GUT,
               'ramp': ramp, 'rampCoverage': [round(cand[c][1], 4) for c in ramp], 'edges': EDGES,
               'edgeCoverage': [round(coverage(e), 4) for e in edge]}, open(SIDE, 'w'), indent=1)
    print('ramp', repr(''.join(ramp)), [round(cand[c][1], 3) for c in ramp], '->', PNG)

if __name__ == '__main__': sys.exit(main())

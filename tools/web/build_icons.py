"""Draws the PWA icons (Coach housing motif: plum metal, 8 bolts, purple LED rail, tilt-shift window) with Pillow.
There is no launcher art in this repo (the APK icon is not checked in), so this is drawn from the same palette as CoachFrameAdapter.
python tools/web/build_icons.py -> web/icons/icon-192.png icon-512.png maskable-512.png apple-touch-icon-180.png"""
import math, os
from PIL import Image, ImageChops, ImageDraw, ImageFilter

OUT = os.path.join(os.path.dirname(__file__), '..', '..', 'web', 'icons')
PLUM, STRIP = (0x4D, 0x3D, 0x4F), (0xB0, 0x26, 0xFF)
N = 1024

def mixc(c, t, to): return tuple(round(a * (1 - t) + b * t) for a, b in zip(c, to))

def art(inset):
    """Square artwork at N px; `inset` = fraction of padding kept clear around the housing (maskable safe zone)."""
    im = Image.new('RGB', (N, N), mixc(PLUM, .45, (0, 0, 0)))
    px = im.load()
    hi, md, mx, me = mixc(PLUM, .38, (255,) * 3), mixc(PLUM, .25, (0,) * 3), mixc(PLUM, .45, (0,) * 3), mixc(PLUM, .10, (255,) * 3)
    stops = [(0, hi), (.26, PLUM), (.52, md), (.78, mx), (1, me)]
    for y in range(N):
        for x in range(N):
            t = min(1, max(0, (x * .342 + y * .94) / (N * (.342 + .94))))  # 160deg diagonal
            for (a, ca), (b, cb) in zip(stops, stops[1:]):
                if t <= b:
                    px[x, y] = mixc(ca, (t - a) / (b - a), cb); break
    d = ImageDraw.Draw(im)
    m = int(N * inset); rail = int(N * .075)
    win = (m + rail, m + rail, N - m - rail, N - m - rail)
    # window: dusk gradient (tilt-shift picture stand-in) with a soft sharp band
    w = Image.new('RGB', (win[2] - win[0], win[3] - win[1]))
    wd = ImageDraw.Draw(w)
    for y in range(w.height):
        t = y / w.height
        c = mixc((0x38, 0x3a, 0x66), t, (0x7a, 0x4a, 0x50))
        wd.line([(0, y), (w.width, y)], fill=c)
    band = Image.new('L', w.size, 0); ImageDraw.Draw(band).rectangle((0, int(w.height * .38), w.width, int(w.height * .62)), fill=255)
    band = band.filter(ImageFilter.GaussianBlur(w.height * .08))
    sharp = w.copy(); sd = ImageDraw.Draw(sharp)
    for i in range(6):  # tiny houses in the sharp band
        x0 = int(w.width * (.08 + i * .15)); h = int(w.height * (.07 + (i % 3) * .03)); y1 = int(w.height * .58)
        sd.rectangle((x0, y1 - h, x0 + int(w.width * .11), y1), fill=(0xf4, 0xe8, 0xdd) if i % 2 else (0xe6, 0x9a, 0xb0))
        sd.polygon([(x0 - 6, y1 - h), (x0 + int(w.width * .055), y1 - h - int(h * .6)), (x0 + int(w.width * .11) + 6, y1 - h)], fill=(0x5a, 0x3a, 0x44))
    w.paste(sharp, (0, 0), band)
    wmask = Image.new('L', w.size, 0); ImageDraw.Draw(wmask).rounded_rectangle((0, 0, w.width - 1, w.height - 1), radius=int(N * .02), fill=255)
    im.paste(w, (win[0], win[1]), wmask)
    d.rounded_rectangle(win, radius=int(N * .02), outline=(0x0e, 0x0a, 0x12), width=6)
    # LED strip channels (purple), bolts
    cx0, cy0, cx1, cy1 = win[0] - rail // 2, win[1] - rail // 2, win[2] + rail // 2, win[3] + rail // 2
    for box in ((cx0, cy0 - 5, cx1, cy0 + 5), (cx0, cy1 - 5, cx1, cy1 + 5), (cx0 - 5, cy0, cx0 + 5, cy1), (cx1 - 5, cy0, cx1 + 5, cy1)):
        d.rounded_rectangle(box, radius=5, fill=STRIP)
    for fx, fy in ((0, 0), (1, 0), (0, 1), (1, 1), (0, .5), (1, .5)):
        bx, by = cx0 + fx * (cx1 - cx0), cy0 + fy * (cy1 - cy0); r = N * .026
        d.ellipse((bx - r, by - r, bx + r, by + r), fill=(0xe6, 0xd2, 0xda), outline=(0x15, 0x0f, 0x19), width=4)
    glow = Image.new('RGB', im.size, 0)
    ImageDraw.Draw(glow).rectangle((cx0 - 4, cy0 - 4, cx1 + 4, cy1 + 4), outline=STRIP, width=14)
    glow = glow.filter(ImageFilter.GaussianBlur(18))
    return ImageChops.screen(im, glow)

def save(im, size, name):
    im.resize((size, size), Image.LANCZOS).save(os.path.join(OUT, name), optimize=True); print(name, size)

if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    full = art(0.0)         # edge-to-edge housing (purpose any / apple-touch: iOS rounds the corners itself)
    safe = art(0.10)        # maskable: window + rail inside the central 80% safe zone, metal fills the rest
    save(full, 192, 'icon-192.png'); save(full, 512, 'icon-512.png')
    save(safe, 512, 'maskable-512.png'); save(full, 180, 'apple-touch-icon-180.png')

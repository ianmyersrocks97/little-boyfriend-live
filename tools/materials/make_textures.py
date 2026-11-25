# Builds the grayscale POT tiles in shaders/material/textures from the research clones.
# Run: python -I tools/materials/make_textures.py   (needs D:/Research/lbf-materials/{src,ambientcg})
import numpy as np
from PIL import Image, ImageFilter
R = 'D:/Research/lbf-materials/'
OUT = 'app/src/main/assets/shaders/material/textures/'

def gray(path, size=512):
    return Image.open(path).convert('L').resize((size, size), Image.LANCZOS)

def flatten(im, strength=1.0, sigma=40, gain=1.6):
    """Remove tile-visible low frequency (wrap blur), recentre at 0.5, stretch contrast."""
    a = np.asarray(im, np.float32) / 255
    pad = np.pad(a, sigma * 3, mode='wrap')
    low = np.asarray(Image.fromarray((pad * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(sigma)), np.float32) / 255
    low = low[sigma * 3:-sigma * 3, sigma * 3:-sigma * 3]
    d = (a - low) * gain * strength
    return Image.fromarray((np.clip(0.5 + d, 0, 1) * 255).astype(np.uint8))

# --- ambientCG (CC0) ---
flatten(gray(R + 'ambientcg/Fabric034/Fabric034_1K-JPG_Color.jpg'), gain=3.0).save(OUT + 'felt_fiber.png')
flatten(gray(R + 'ambientcg/Clay005/Clay005_1K-JPG_Displacement.jpg'), gain=2.2, sigma=12).save(OUT + 'clay_micro.png')
flatten(gray(R + 'ambientcg/Paper001/Paper001_1K-JPG_Displacement.jpg'), gain=3.0, sigma=24).save(OUT + 'paper_tooth.png')

# --- spite/cross-hatching (MIT): 6 nested tonal tiles packed 3 per RGB texture ---
H = [np.asarray(Image.open(R + f'src/cross-hatching/assets/hatch_{i}.jpg').convert('L')) for i in range(6)]
Image.fromarray(np.dstack(H[0:3])).save(OUT + 'hatch_a.png')
Image.fromarray(np.dstack(H[3:6])).save(OUT + 'hatch_b.png')

# --- generated (our own code): brush streaks + sparse fingerprints, tileable ---
rng = np.random.default_rng(7)
N = 512
def tile_noise(n, k):
    a = rng.random((n // k, n // k)).astype(np.float32)
    return np.asarray(Image.fromarray((a * 255).astype(np.uint8)).resize((n, n), Image.BICUBIC), np.float32) / 255
# horizontal streaks: stretch noise 24:1 horizontally, add fine bristles
st = np.zeros((N, N), np.float32)
for k, w in ((2, .45), (4, .3), (8, .25)):
    a = rng.random((N // k, N // 12)).astype(np.float32)
    st += w * np.asarray(Image.fromarray((a * 255).astype(np.uint8)).resize((N, N), Image.BICUBIC), np.float32) / 255
st = (st - st.mean()) / (st.std() + 1e-6)
Image.fromarray((np.clip(0.5 + st * 0.18, 0, 1) * 255).astype(np.uint8)).save(OUT + 'brush.png')

fp = np.full((N, N), 0.5, np.float32)
yy, xx = np.mgrid[0:N, 0:N].astype(np.float32)
for (cx, cy, r, rot) in ((120, 130, 86, .5), (380, 90, 70, -.3), (300, 380, 92, 1.1), (60, 420, 60, .1)):
    for ox in (-N, 0, N):
        for oy in (-N, 0, N):
            dx, dy = xx - cx - ox, yy - cy - oy
            c, s = np.cos(rot), np.sin(rot)
            u, v = c * dx + s * dy, -s * dx + c * dy
            d = np.sqrt((u / 1.0) ** 2 + (v / 1.35) ** 2)
            # whorl: ridges follow rings bent by an off-centre warp
            ang = np.arctan2(v, u)
            ridge = np.sin((d + 6 * np.sin(ang * 2 + d * .05)) * 0.62)
            mask = np.clip(1 - (d / r) ** 2.5, 0, 1)
            fp += mask * ridge * 0.16
fp += (rng.random((N, N)).astype(np.float32) - .5) * .03
Image.fromarray((np.clip(fp, 0, 1) * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(0.8)).save(OUT + 'fingerprints.png')

# --- round 2 (our own code): wool fibre atlas, many short curved strands, tileable, horizontal bias. 0.5 = neutral,
# light and dark strands of random length 6..24 px; the shader rotates it along a slowly turning field.
from PIL import ImageDraw
SS = 2
lay = [Image.new('L', (N * SS, N * SS), 0), Image.new('L', (N * SS, N * SS), 0)]
rf = np.random.default_rng(23)
for k in range(9000):
    cx, cy = rf.random() * N, rf.random() * N
    ln = 6 + rf.random() ** 1.6 * 18
    a0 = rf.normal(0, 0.45)
    bend = rf.normal(0, 0.25)
    pts = []
    for t in np.linspace(-0.5, 0.5, 7):
        a = a0 + bend * t
        pts.append((cx + np.cos(a) * ln * t, cy + np.sin(a) * ln * t + bend * ln * t * t * 0.5))
    v = int(110 + rf.random() * 110)
    wd = 2 if rf.random() < 0.7 else 3
    for ox in (-N, 0, N):
        for oy in (-N, 0, N):
            ImageDraw.Draw(lay[k % 2]).line([((x + ox) * SS, (y + oy) * SS) for x, y in pts], fill=v, width=wd)
L = [np.asarray(l.resize((N, N), Image.LANCZOS), np.float32) / 255 for l in lay]
wool = 0.5 + (L[0] - L[1]) * 0.6
wool = np.clip(wool, 0, 1)
Image.fromarray((wool * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(0.5)).save(OUT + 'felt_wool.png')

# --- round 2 (our own code): brush.png rebuilt as a truly periodic streak atlas (FFT-filtered noise). The m1 version was built with
# non-periodic resizes, so its tile edge showed as straight seams once it was rotated and magnified (gouache).
def fft_streaks(lx, ly, seed):
    g = np.random.default_rng(seed).standard_normal((N, N))
    fx = np.fft.fftfreq(N)[None, :]; fy = np.fft.fftfreq(N)[:, None]
    filt = np.exp(-((fx * lx) ** 2 + (fy * ly) ** 2) * 2 * np.pi ** 2)   # gaussian correlation lengths lx, ly (texels)
    a = np.fft.ifft2(np.fft.fft2(g) * filt).real
    return (a - a.mean()) / (a.std() + 1e-9)
brush2 = 0.7 * fft_streaks(20, 4, 41) + 0.3 * fft_streaks(8, 1.4, 42)
brush2 = brush2 / brush2.std()
Image.fromarray((np.clip(0.5 + brush2 * 0.16, 0, 1) * 255).astype(np.uint8)).save(OUT + 'brush.png')
print('ok')

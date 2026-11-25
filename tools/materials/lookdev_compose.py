import sys
from PIL import Image, ImageDraw
id_, ao, ai, bo, bi, out = sys.argv[1:7]
ims = [Image.open(p).convert('RGB') for p in (ao, ai, bo, bi)]
lab = 20; W = max(i.width for i in ims)
H = sum(i.height + lab for i in ims)
o = Image.new('RGB', (W, H), (22, 21, 26)); d = ImageDraw.Draw(o); y = 0
for t, im in zip(('original (aperture07 | emulator | p1 | p3 | p4)', id_, 'original (p1 | p3 close)', id_), ims):
    d.text((6, y + 4), t, fill=(255, 255, 255)); o.paste(im, (0, y + lab)); y += im.height + lab
o.save(out, quality=90)

import sys
from PIL import Image, ImageDraw
id_, tmp, out = sys.argv[1:4]
rows = [('original', f'{tmp}/after_original.png'), ('before (m1)', f'{tmp}/before_{id_}.png'), ('after (tuned)', f'{tmp}/r1_{id_}.png'), ('round 2', f'{tmp}/after_{id_}.png')]
ims = [Image.open(p).convert('RGB') for _, p in rows]
lab = 22; W = ims[0].width; H = ims[0].height
o = Image.new('RGB', (W, 4 * (H + lab)), (22, 21, 26)); d = ImageDraw.Draw(o)
for i, ((t, _), im) in enumerate(zip(rows, ims)):
    d.text((6, i * (H + lab) + 5), f'{id_}  {t}  (phone-size tiles: aperture07 | emulator | p1 | p3 | p4)', fill=(255, 255, 255))
    o.paste(im, (0, i * (H + lab) + lab))
o.save(out, quality=88)

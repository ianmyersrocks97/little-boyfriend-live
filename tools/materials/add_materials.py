# Regenerates app/src/main/assets/shaders/material/materials.json (single source of truth for the registry order/status).
import json
base = [{"frag": "base_h.glsl", "scale": 0.5}, {"frag": "base_v.glsl", "scale": 0.5}]
strong = base + [{"frag": "strong_h.glsl", "scale": 0.5}, {"frag": "strong_v.glsl", "scale": 0.5}]
M = [
 ("original", "Original", "ship", [], []),
 ("anime_cel", "Anime", "ship", base + [{"frag": "anime_cel.glsl", "scale": 1.0}], []),
 ("graphite", "Pencil", "ship", [{"frag": "base_h.glsl", "scale": 0.5}, {"frag": "base_v.glsl", "scale": 0.5}, {"frag": "graphite_blur2.glsl", "scale": 0.5}, {"frag": "graphite.glsl", "scale": 1.0}],
  ["textures/hatch_a.png", "textures/hatch_b.png", "textures/paper_tooth.png"]),
 ("soft_pixel", "Soft Pixel", "ship", [{"frag": "soft_pixel.glsl", "scale": 1.0}], []),
 ("clay", "Claymation", "ship", strong + [{"frag": "clay.glsl", "scale": 1.0}], ["textures/clay_micro.png"]),
 ("felt", "Wool Felt", "ship", strong + [{"frag": "felt.glsl", "scale": 1.0}], ["textures/felt_fiber.png", "textures/felt_wool.png"]),
 ("paper_cutout", "Paper Cutout", "ship", base + [{"frag": "paper_cutout.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
 ("printed_comic", "Printed Comic", "ship", base + [{"frag": "printed_comic.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
 ("gouache", "Painted World", "ship", base + [{"frag": "gouache.glsl", "scale": 1.0}], ["textures/brush.png"]),
 ("crosshatch_ink", "Crosshatch Ink", "ship", [{"frag": "base_h.glsl", "scale": 0.5}, {"frag": "base_v.glsl", "scale": 0.5}, {"frag": "graphite_blur2.glsl", "scale": 0.5}, {"frag": "crosshatch_ink.glsl", "scale": 1.0}],
  ["textures/hatch_a.png", "textures/hatch_b.png", "textures/paper_tooth.png"]),
 ("watercolor", "Watercolor", "ship", strong + [{"frag": "watercolor.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
 ("kuwahara_oil", "Kuwahara Oil", "candidate", [{"frag": "kuwahara.glsl", "scale": 0.5}, {"frag": "kuwahara_oil.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
 # ---- round 2 (w/materials-new): new looks. Appended only.
 ("stained_glass", "Stained Glass", "ship", base + [{"frag": "stained_glass.glsl", "scale": 1.0}], []),
 ("mosaic_tiles", "Mosaic", "candidate", [{"frag": "mosaic_tiles.glsl", "scale": 1.0}], []),
 ("cross_stitch", "Cross-Stitch", "ship", [{"frag": "cross_stitch.glsl", "scale": 1.0}], []),
 ("knit", "Knitted", "ship", [{"frag": "knit.glsl", "scale": 1.0}], []),
 ("toy_bricks", "Toy Bricks", "ship", [{"frag": "toy_bricks.glsl", "scale": 1.0}], []),
 ("wax_crayon", "Crayon", "ship", base + [{"frag": "wax_crayon.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
 ("linocut", "Linocut", "candidate", base + [{"frag": "linocut.glsl", "scale": 1.0}], ["textures/paper_tooth.png"]),
]
import sys
reg = {"schema": 1, "version": "m1", "materials": [dict(id=i, name=n, status=s, passes=p, textures=t) for i, n, s, p, t in M]}
open('app/src/main/assets/shaders/material/materials.json', 'w').write(json.dumps(reg, indent=1) + "\n")

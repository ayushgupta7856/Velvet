#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen: one clothed upper-body portrait per character.
The prompt format mirrors ImageEngine.buildPrompt() in the app, and the seed is the
character's image_seed, so in-app photos keep the same look."""
import glob, json, os, sys

out_dir = sys.argv[1]
chars = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/characters"
NEG = ("child, children, kid, teen, teenager, underage, minor, young girl, loli, school uniform, flat chest, "
       "cartoon, anime, 3d render, painting, illustration, drawing, doll, plastic skin, "
       "deformed, bad anatomy, extra fingers, extra limbs, missing fingers, mutated hands, disfigured face, "
       "blurry, lowres, watermark, text, logo, frame, man, male, nude, naked, nipples, nsfw")
OUTFIT = {
    "girlfriend": "wearing a pretty casual top, sitting in a cozy cafe",
    "close_friend": "wearing casual everyday clothes, at home on a sofa",
    "flirty_friend": "wearing a stylish fitted dress, evening city lights bokeh",
    "health": "wearing smart casual clothes, bright airy room",
    "daily_life": "wearing a casual kurti, natural daylight by a window",
    "adult": "wearing an elegant satin dress, warm dim bedroom lighting",
}
for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    scene = f"fully clothed, upper body portrait, looking at camera, soft smile, {OUTFIT.get(c['category'], 'casual clothes')}"
    prompt = (f"RAW photo, amateur smartphone photo, {c['age']} year old adult woman, {c['appearance']}, {scene}, "
              "detailed face, natural skin texture, realistic eyes, sharp focus, soft natural lighting, high quality")
    seed = c["image_seed"] & 0x7FFFFFFF
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{seed}\t{prompt}\t{NEG}")

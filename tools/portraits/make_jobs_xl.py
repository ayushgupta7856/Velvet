#!/usr/bin/env python3
"""SDXL portrait jobs (best quality). Prints one JSON object per line:
{"id", "seed", "prompt", "negative", "face_prompt"} for the requested characters and seeds."""
import glob, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from prompts import P

ids = [x.strip() for x in (sys.argv[1] if len(sys.argv) > 1 else "").split(",") if x.strip()]
seeds = int(sys.argv[2]) if len(sys.argv) > 2 else 1
chars = sys.argv[3] if len(sys.argv) > 3 else "app/src/main/assets/characters"

START = ("candid instagram photo of a stunningly beautiful, very attractive adult woman in her early twenties, "
         "gorgeous pretty face, perfect natural makeup")
END = ("soft natural light, soft warm tones, low contrast, realistic skin texture with subtle pores, soft glowing skin, "
       "detailed eyes with catchlights, long natural eyelashes, natural hair strands, flattering soft background blur, "
       "shot on iPhone 15 Pro, high detail, photorealistic, (fully clothed:1.3)")
NEG = ("(child, children, teen, teenager, underage, minor, young girl, childlike face, schoolgirl, loli:1.5), "
       "(cartoon, anime, 3d render, cgi, painting, illustration, doll:1.3), plastic skin, waxy skin, airbrushed, over-smoothed skin, "
       "(hdr, high contrast, oversaturated, harsh light, hard shadows, overexposed:1.3), "
       "ugly, plain, old, wrinkles, deformed, bad anatomy, extra fingers, fused fingers, bad hands, mutated, cross-eyed, asymmetrical eyes, "
       "blurry, lowres, jpeg artifacts, watermark, text, logo, man, male, (nude, naked, topless, nipples, nsfw:1.5)")
FACE = ("close-up photo of the face of a stunningly beautiful adult woman, {look}, "
        "highly detailed eyes with catchlights, long eyelashes, detailed glossy lips, realistic skin texture, soft natural light, photorealistic")

for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    if ids and c["id"] not in ids:
        continue
    body = P.get(c["id"], c.get("appearance", ""))
    look = ", ".join(body.split(", ")[:6])  # face/hair/makeup part for the face pass
    for s in range(seeds):
        print(json.dumps({
            "id": c["id"], "seed": (c["image_seed"] + 7919 * s) & 0x7FFFFFFF, "n": s + 1,
            "prompt": f"{START}, {body}, {END}", "negative": NEG, "face_prompt": FACE.format(look=look),
        }))

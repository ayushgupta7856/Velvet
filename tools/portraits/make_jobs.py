#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen: one clothed glamour portrait per character.
The prompt format mirrors ImageEngine.buildPrompt() in the app, and the seed is the
character's image_seed, so in-app photos keep the same look."""
import glob, json, os, sys

out_dir = sys.argv[1]
chars = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/characters"

QUALITY = ("natural skin texture, visible skin pores, natural imperfections, realistic eyes, natural hair strands, "
           "shot on iPhone 15, natural lighting, slight film grain, unedited, real photo, candid")
NEG = ("(child, children, kid, teen, teenager, underage, minor, young girl, childlike face, loli:1.5), school uniform, flat chest, "
       "ugly, old, wrinkles, double chin, "
       "airbrushed, overly smooth skin, beauty filter, cgi, 3d render, digital art, cartoon, anime, painting, illustration, "
       "doll, plastic skin, waxy skin, oversaturated, hdr, glamour retouching, perfect symmetrical face, "
       "deformed, bad anatomy, extra fingers, extra limbs, missing fingers, mutated hands, disfigured face, cross-eyed, "
       "blurry, lowres, jpeg artifacts, watermark, text, logo, frame, man, male, "
       "(nude, naked, topless, nipples, bare breasts, nsfw:1.6), cleavage")
OUTFIT = {
    "girlfriend": "wearing a casual t-shirt, selfie in her bedroom, warm smile",
    "close_friend": "wearing a hoodie, sitting in a cafe, laughing",
    "flirty_friend": "wearing a fitted black top, at a bar at night, flirty smile",
    "health": "wearing a casual sweater, in a bright living room, friendly smile",
    "daily_life": "wearing jeans and a simple top, on a balcony in daylight, relaxed smile",
    "adult": "wearing a silk camisole, in a dimly lit bedroom, seductive look",
}

for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    # Pictures always show a clearly adult woman (at least 22 in looks), whatever her stated age.
    img_age = max(int(c["age"]), 22)
    scene = f"(fully clothed:1.5), upper body photo, looking at camera, ({OUTFIT.get(c['category'], 'casual outfit')}:1.2)"
    prompt = f"RAW photo, candid photo of a beautiful {img_age} year old adult woman, {c['appearance']}, {scene}, {QUALITY}"
    seed = c["image_seed"] & 0x7FFFFFFF
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{seed}\t{prompt}\t{NEG}")

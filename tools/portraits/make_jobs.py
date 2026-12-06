#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen: one clothed glamour portrait per character.
The prompt format mirrors ImageEngine.buildPrompt() in the app, and the seed is the
character's image_seed, so in-app photos keep the same look."""
import glob, json, os, sys

out_dir = sys.argv[1]
chars = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/characters"

QUALITY = ("gorgeous face, perfect symmetrical face, flawless glowing skin, detailed beautiful eyes, long eyelashes, "
           "glossy lips, light natural makeup, professional portrait photography, 85mm lens, soft studio lighting, "
           "shallow depth of field, bokeh, magazine cover quality, ultra realistic, high detail")
NEG = ("child, children, kid, teen, teenager, underage, minor, young girl, loli, school uniform, flat chest, "
       "ugly, plain, average looking, old, wrinkles, acne, blemishes, bad skin, oily skin, tired eyes, double chin, "
       "cartoon, anime, 3d render, painting, illustration, drawing, doll, plastic skin, "
       "deformed, bad anatomy, extra fingers, extra limbs, missing fingers, mutated hands, disfigured face, cross-eyed, "
       "blurry, lowres, jpeg artifacts, watermark, text, logo, frame, man, male, "
       "nude, naked, topless, nipples, nsfw, cleavage")
OUTFIT = {
    "girlfriend": "wearing a cute fitted top, sweet loving smile, cozy cafe background",
    "close_friend": "wearing a stylish casual outfit, friendly playful smile, bright modern apartment background",
    "flirty_friend": "wearing an elegant fitted dress, flirty seductive smile, evening city lights background",
    "health": "wearing smart elegant clothes, warm confident smile, bright airy room background",
    "daily_life": "wearing a pretty casual dress, soft natural smile, sunlit window background",
    "adult": "wearing an elegant satin evening dress, alluring seductive gaze, warm dim luxurious room background",
}

for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    scene = f"fully clothed, upper body portrait, looking at camera, {OUTFIT.get(c['category'], 'stylish outfit')}"
    prompt = f"professional photo, beautiful {c['age']} year old woman, {c['appearance']}, {scene}, {QUALITY}"
    seed = c["image_seed"] & 0x7FFFFFFF
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{seed}\t{prompt}\t{NEG}")

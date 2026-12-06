#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen from the approved prompts in docs/PORTRAIT_PROMPTS.md.
Seed = the character's image_seed. Every picture shows a clearly adult woman."""
import glob, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

out_dir = sys.argv[1]
chars = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/characters"

START = "RAW phone photo, instagram story selfie, very beautiful hot adult woman in her early twenties, gorgeous pretty face"
END = ("soft diffused natural light, low contrast, muted warm tones, soft beauty filter, smooth glowing skin, dewy skin, "
       "soft blush, long eyelashes, natural hair strands, shallow depth of field, shot on iPhone front camera, realistic photo, "
       "(fully clothed:1.4)")
NEG = ("(child, children, teen, teenager, underage, minor, young girl, childlike face, schoolgirl, loli:1.6), "
       "(hdr, high contrast, oversaturated, overexposed, harsh light, hard shadows, sharpened:1.4), "
       "ugly, plain, old, wrinkles, acne, "
       "cgi, 3d render, cartoon, anime, painting, illustration, doll, plastic skin, waxy skin, "
       "deformed, bad anatomy, extra fingers, mutated hands, cross-eyed, blurry, lowres, watermark, text, logo, man, male, "
       "(nude, naked, topless, nipples, nsfw:1.6)")

from prompts import P  # noqa: E402

for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    body = P.get(c["id"], c.get("appearance", ""))
    prompt = f"{START}, {body}, {END}"
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{c['image_seed'] & 0x7FFFFFFF}\t{prompt}\t{NEG}")

#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen: one bright, glamorous, clothed photo per character.
Every character gets a different place, activity, distance and camera angle so the
gallery looks varied. Seed = the character's image_seed (same face as in-app photos)."""
import glob, json, os, sys

out_dir = sys.argv[1]
chars = sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/characters"

STYLE = ("beautiful glamorous face, professional makeup, smooth flawless glowing skin, soft beauty retouch, "
         "detailed beautiful eyes, long eyelashes, natural hair strands, bright daylight, well lit, bright exposure, "
         "vibrant natural colors, sharp focus, realistic photo, shot on Canon EOS R5, 50mm lens, instagram influencer photo")
NEG = ("(child, children, kid, teen, teenager, underage, minor, young girl, childlike face, loli:1.5), school uniform, flat chest, "
       "(dark, underexposed, dim lighting, low light, night, gloomy, shadows on face:1.3), "
       "ugly, plain, old, wrinkles, acne, blemishes, double chin, dark skin, "
       "cgi, 3d render, digital art, cartoon, anime, painting, illustration, doll, plastic skin, waxy skin, oversaturated, "
       "deformed, bad anatomy, extra fingers, extra limbs, missing fingers, mutated hands, disfigured face, cross-eyed, "
       "blurry, lowres, jpeg artifacts, watermark, text, logo, frame, man, male, "
       "(nude, naked, topless, nipples, bare breasts, nsfw:1.6), cleavage")

# (framing / camera angle, activity and place) — one per character, all different
SCENES = [
    ("close-up face portrait, looking at camera", "smiling softly in a sunlit cafe by the window"),
    ("full body shot from a distance", "trekking on a mountain trail in the Himalayas, wearing a hiking jacket and backpack, snowy peaks behind"),
    ("medium shot, slightly from the side", "walking on a college campus holding books, green trees, sunny day"),
    ("selfie taken from above", "on a sunny beach in Goa, wearing a summer dress, ocean behind her"),
    ("waist-up shot, looking over her shoulder", "shopping in a bright mall, holding shopping bags"),
    ("full body shot", "sitting on a stone wall in the old city of Udaipur, colourful buildings, sunny"),
    ("close-up, three-quarter angle", "laughing with eyes closed, white background, soft daylight"),
    ("medium shot from a low angle", "standing on a rooftop terrace at golden hour, city skyline, wind in her hair"),
    ("candid shot from a distance", "riding a scooter on a sunny road, wearing sunglasses on her head"),
    ("mirror selfie, full body", "in a bright modern bedroom, stylish casual outfit"),
    ("medium shot", "cooking in a bright kitchen, smiling at camera, apron over a casual top"),
    ("close-up portrait, head tilted", "in a field of flowers, soft sunlight, flower in her hair"),
    ("full body shot from far", "on a boat on a calm lake in the hills, life jacket, mountains around"),
    ("waist-up shot", "in a library, sitting at a wooden table with books, soft window light"),
    ("medium shot from the side", "at a music festival in daylight, colourful outfit, happy expression"),
    ("selfie in a car", "sitting in the passenger seat on a road trip, sunlight on her face"),
    ("full body shot", "doing yoga on a terrace at sunrise, fitted yoga wear"),
    ("close-up portrait", "wearing a soft knit sweater on a snowy day in Manali, snowflakes, rosy cheeks"),
    ("medium shot from a high angle", "lying on a picnic blanket in a park, sunny afternoon"),
    ("full body shot", "walking on a city street with a coffee cup, fashionable outfit, bright day"),
    ("waist-up portrait, looking at camera", "in a bright modern office, smart blazer, confident smile"),
    ("candid shot from a distance", "standing at a viewpoint with arms open, green valley and clouds below"),
    ("close-up, side profile turning to camera", "at a sunny vineyard, sundress, glass of juice"),
    ("medium shot", "playing guitar on a sofa in a bright living room"),
    ("full body shot", "at an airport with a suitcase, travel outfit, bright terminal"),
    ("selfie close-up", "at a cafe with a cold coffee, sunlit table"),
    ("medium shot from a low angle", "on a swing in a garden, laughing, summer dress"),
    ("waist-up shot", "at the gym, sports bra under an open jacket, ponytail, bright gym"),
    ("full body shot from far", "walking on a sandy beach at sunset, flowing dress, golden light"),
    ("close-up portrait", "in traditional saree with jhumka earrings, bright festive decorations"),
    ("medium shot", "at a pool side in a bright resort, wearing a stylish cover-up and sunglasses"),
    ("full body shot", "dancing in a bright studio, flowing dress mid-twirl"),
    ("close-up, looking up at camera", "lying on a bed with white sheets, soft morning light, cozy sweater"),
    ("medium shot", "painting on a canvas in a bright art studio, paint on her hands"),
    ("full body shot", "riding a bicycle along a tree-lined road, sunny morning"),
    ("waist-up portrait, playful wink", "at an amusement park holding cotton candy, bright day"),
]

files = sorted(glob.glob(os.path.join(chars, "*.json")))
for i, f in enumerate(files):
    c = json.load(open(f, encoding="utf-8"))
    framing, activity = SCENES[i % len(SCENES)]
    img_age = max(int(c["age"]), 22)  # pictures always show a clearly adult woman
    prompt = (f"RAW photo of a gorgeous {img_age} year old adult woman, {c['appearance']}, (fully clothed:1.5), "
              f"{framing}, ({activity}:1.2), {STYLE}")
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{c['image_seed'] & 0x7FFFFFFF}\t{prompt}\t{NEG}")

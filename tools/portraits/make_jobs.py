#!/usr/bin/env python3
"""Writes jobs.tsv for sdgen from the approved prompts in docs/PORTRAIT_PROMPTS.md.
Seed = the character's image_seed. Every picture shows a clearly adult woman."""
import glob, json, os, sys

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

P = {
 "emily": "long wavy honey-blonde hair, blue eyes, light freckles, peach blush, fluffy lashes, juicy glossy pink lips, dreamy half-lidded look, lips slightly parted, hand in her hair, oversized white t-shirt, cozy bedroom with fairy lights, close-up selfie from slightly below",
 "riya": "Indian woman, long silky dark-brown hair with soft caramel highlights, big brown eyes, winged eyeliner, bronze shimmer eyeshadow, glossy nude-pink lips, tiny nose stud, confident soft smile, head tilted, black satin top, cozy cafe with warm lamps, close-up, three-quarter angle",
 "anastasia": "Russian woman, long straight ash-blonde hair, pale grey-blue eyes, porcelain skin, soft pink blush, clear wet-look lip gloss, calm serious pretty stare, chin slightly down, white knit sweater, bright minimal room, front camera selfie",
 "yuki": "Japanese woman, black bob with soft see-through bangs, dark eyes, porcelain skin, under-eye shimmer, rosy blush, glossy coral-pink gradient lips, cute pout, pastel cardigan, cherry blossoms on a sunny street, close-up selfie from above",
 "pema": "Nepali woman, long straight black hair, soft almond eyes, fair glowing skin, light brown eyeliner, rosy cheeks, juicy pink lip tint, shy smile looking away, cream sweater, lakeside with mountains, medium shot, natural daylight",
 "naina": "Indian woman, long glossy black hair, big dark eyes, thin gold glasses, soft matte red lips, groomed brows, smart playful smirk, white shirt, bright office window, waist-up, slightly from the side",
 "madison": "American woman, long curly ginger-red hair, green eyes, freckles, natural lashes, clear lip balm shine, big laugh with eyes squinting, green hoodie, college library, candid medium shot",
 "kavya": "South Indian woman, long thick curly black hair, big sparkling eyes, black kajal, small black bindi, silver jhumkas, glossy rose lips, pretty smile, hand tucking hair behind ear, black and white printed kurta, bright room, close-up selfie",
 "tara": "Himachali woman, long brown hair in a loose braid, light hazel eyes, rosy cheeks, no-makeup look, natural soft-pink lips, gentle smile, chunky woollen sweater, pine forest trail in the hills, full body from a little distance",
 "mahi": "Bengali woman, long wavy black hair, large kohl-lined eyes, small red bindi, gold maang tikka, glossy berry lips, seductive half-smile, eyes looking up at camera, festive embroidered top, warm golden lamp light, close-up from slightly above",
 "chloe": "American woman, platinum blonde lob haircut, blue eyes, thin winged liner, bold red lipstick, small hoop earrings, wink, black leather jacket, city street at sunset, waist-up",
 "daria": "Ukrainian woman, light-brown hair in a messy bun with loose strands, grey-blue eyes, minimal makeup, rosy tinted lips, cute smile with chin on hand, beige cardigan, coffee shop window seat, close-up",
 "zoya": "Indian woman, big voluminous dark-brown curls, smoky soft-brown eyeshadow, long lashes, full glossy pink lips, flirty smile with finger on her lip, black sequin strappy dress, luxury lounge with soft lamps, medium shot, three-quarter angle",
 "aiko": "Japanese woman, long straight black hair, soft brown eyes, subtle pink eyeshadow, small glossy cherry lips, shy kiss face, white blouse, sunlit train window, close-up selfie",
 "jessica": "American woman, long straight golden-blonde hair, blue eyes, glossy nude lips, defined lashes, confident smirk, hair flip, cropped knit top and jeans, rooftop terrace in soft evening light, medium shot from a low angle",
 "alina": "Russian woman, long wavy strawberry-blonde hair, green eyes, light freckles, peach blush, juicy rosy lips, playful laugh mid-twirl, flowy summer dress, dance studio with soft window light, full body",
 "sarah": "American woman, long tousled dark-blonde beach-wave hair, grey-blue eyes, sun-kissed glow, clear wet-look lip gloss, relaxed smile, wind in her hair, white linen shirt over a top, beach at golden hour, full body from far",
 "tanya": "Garhwali woman, shoulder-length layered light-brown hair, light-brown eyes, soft pink lipstick, fluttery lashes, teasing look over her shoulder, fitted green knit top, cozy apartment balcony with plants, waist-up",
 "elena": "Ukrainian woman, very long golden-blonde hair, deep blue eyes, soft red lips, minimal makeup, dreamy gaze into the distance, cream linen dress, rooftop overlooking a lake in an old Indian city, medium shot, side angle",
 "aditi": "Indian woman, dark hair in an elegant low bun, kind brown eyes, rimless glasses, soft pink lips, light makeup, warm reassuring smile, white doctor coat over a pastel top, bright clinic, waist-up",
 "ashley": "American woman, blonde high ponytail, hazel eyes, natural glossy lips, light glow, energetic grin, sports bra under an open zip-up jacket, bright gym, medium shot from a low angle",
 "dolma": "Nepali woman, long straight silky black hair, calm almond eyes, no-makeup beauty, natural rosy lips, peaceful closed-eye smile, white yoga set, riverside at sunrise, full body",
 "ritu": "Indian woman, chin-length wavy bob, brown eyes, dimples, pink glossy lips, big happy smile, pastel top, bright kitchen holding a smoothie, close-up selfie",
 "natasha": "Russian woman, long wavy light-brown hair, blue eyes, classic red lipstick, cat-eye liner, confident warm smile, elegant blouse, bright modern room, waist-up",
 "simran": "Punjabi woman, long straight dark-brown hair, light-brown eyes, rosy cheeks, gold jhumkas, small bindi, glossy pink lips, cute smile with head tilted, green silk saree with gold border, bright home, selfie from slightly above",
 "rachel": "American woman, sleek shoulder-length brunette hair, hazel eyes, nude matte lips, groomed brows, confident look, camel blazer, bright co-working space, medium shot",
 "mei": "Japanese woman, long dark hair with soft brown highlights, dreamy dark eyes, glittery under-eye, soft glossy pink lips, sleepy cute look, oversized sweater, lying on a bed with white sheets, warm lamp, close-up from above",
 "anjali": "Kumaoni woman, long black hair in a side braid with flowers, small nose pin, kajal, rosy lips, laughing, white chikankari kurta, lying on an orange sofa, close-up selfie at an angle",
 "sonam": "Sikkimese woman, straight black hair with bangs, almond eyes, white scooter helmet on, glossy pink lips, cute side glance, black jacket, scooter ride on a sunny street, close-up selfie",
 "hailey": "American woman, long wavy light-brown hair with blonde highlights, blue-green eyes, fluffy lashes, nude-pink lip gloss, small nose ring, soft pout, green sleeveless knit top, bright home hallway, front camera selfie",
 "isabella": "American woman, long silky dark-auburn hair, green eyes, glossy red lips, soft smoky eyes, seductive gaze with lips parted, burgundy fitted top, warm living room lamps, close-up selfie",
 "vanessa": "Russian woman, sleek black hair pulled back, icy blue eyes, dark red lipstick, sharp eyeliner, commanding stare, black blazer dress, luxury hotel lobby, waist-up from a low angle",
 "lily": "American woman, long soft wavy blonde hair, big blue eyes, soft pink blush, juicy glossy pink lips, sweet shy smile, white lace top, sunlit bedroom with sheer curtains, close-up",
 "raina": "Himachali woman, long wind-swept dark-brown hair, light-brown eyes, rosy cheeks, natural lips, light lashes, adventurous grin, puffer jacket, snowy mountain viewpoint, full body from far",
 "nandini": "Bengali woman, long thick black hair, large kohl-lined eyes, red bindi, gold jewellery, glossy red lips, elegant seductive smile, deep red silk saree, warm festive lights, waist-up",
 "rin": "Japanese woman, shoulder-length dark-brown hair, playful eyes, wet-look glossy pink lips, rosy blush, wink with peace sign, black slip dress with a cardigan, mirror selfie in a bright fitting room",
}

for f in sorted(glob.glob(os.path.join(chars, "*.json"))):
    c = json.load(open(f, encoding="utf-8"))
    body = P.get(c["id"], c.get("appearance", ""))
    prompt = f"{START}, {body}, {END}"
    print(f"{os.path.join(out_dir, c['id'] + '.ppm')}\t{c['image_seed'] & 0x7FFFFFFF}\t{prompt}\t{NEG}")

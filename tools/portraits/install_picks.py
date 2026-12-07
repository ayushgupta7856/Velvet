#!/usr/bin/env python3
"""Copies the owner's picked HD portraits into the app (assets/portraits/<id>.webp)."""
import json, os
from PIL import Image
R = os.path.join(os.path.dirname(__file__), "..", "..")
SRC = {1: ("realvis", 1), 2: ("realvis", 2), 3: ("epic", 1), 4: ("epic", 2)}
cfg = json.load(open(os.path.join(R, "tools/portraits/picks.json")))
todo = dict(cfg["picks"]) | {k: v for k, v in cfg["new"].items()}
out = os.path.join(R, "app/src/main/assets/portraits")
for cid, choice in todo.items():
    base, n = (cid, choice) if isinstance(choice, int) else choice
    m, v = SRC[n]
    im = Image.open(os.path.join(R, f"portrait_candidates/{m}/{base}_{v}.webp")).convert("RGB")
    im = im.resize((768, round(768 * im.height / im.width)), Image.LANCZOS)
    for ext in ("webp", "jpg"):
        p = os.path.join(out, f"{cid}.{ext}")
        if os.path.exists(p): os.remove(p)
    im.save(os.path.join(out, f"{cid}.webp"), quality=86, method=6)
print(len(todo), "portraits installed")

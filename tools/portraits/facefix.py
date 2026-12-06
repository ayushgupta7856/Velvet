#!/usr/bin/env python3
"""Face-fix helper for the SDXL portrait pipeline.

  facefix.py crop  <base.ppm> <crop.ppm> <box.json>    find the face, save a square crop resized to 1024x1024
  facefix.py paste <base.ppm> <fixed.ppm> <box.json> <out.ppm>   blend the redrawn face back with a soft oval mask

If no face is found, "crop" writes box.json with {"found": false} and the caller skips the face pass.
"""
import json
import sys

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

FACE_SIZE = 1024


YUNET_URL = ("https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/"
             "face_detection_yunet/face_detection_yunet_2023mar.onnx")


def detect(img):
    """Largest face as (x, y, w, h) using OpenCV's YuNet detector, or None."""
    import os
    import urllib.request
    model = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".yunet.onnx")
    if not os.path.exists(model):
        urllib.request.urlretrieve(YUNET_URL, model)
    bgr = cv2.cvtColor(np.array(img), cv2.COLOR_RGB2BGR)
    h, w = bgr.shape[:2]
    det = cv2.FaceDetectorYN.create(model, "", (w, h), score_threshold=0.6)
    _, faces = det.detect(bgr)
    if faces is None or len(faces) == 0:
        return None
    x, y, fw, fh = max(faces, key=lambda f: f[2] * f[3])[:4]
    return int(x), int(y), int(fw), int(fh)


def crop(base, out, box_path):
    img = Image.open(base).convert("RGB")
    W, H = img.size
    face = detect(img)
    if not face:
        json.dump({"found": False}, open(box_path, "w"))
        print("no face found")
        return
    x, y, w, h = face
    cx, cy = x + w / 2, y + h / 2.2
    side = int(max(w, h) * 2.0)
    side = min(side, W, H)
    left = int(min(max(cx - side / 2, 0), W - side))
    top = int(min(max(cy - side / 2, 0), H - side))
    box = {"found": True, "left": left, "top": top, "side": side}
    json.dump(box, open(box_path, "w"))
    img.crop((left, top, left + side, top + side)).resize((FACE_SIZE, FACE_SIZE), Image.LANCZOS).save(out)
    print("face", box)


def paste(base, fixed, box_path, out):
    box = json.load(open(box_path))
    img = Image.open(base).convert("RGB")
    if not box.get("found"):
        img.save(out)
        return
    side = box["side"]
    face = Image.open(fixed).convert("RGB").resize((side, side), Image.LANCZOS)
    mask = Image.new("L", (side, side), 0)
    m = int(side * 0.12)
    ImageDraw.Draw(mask).ellipse((m, m, side - m, side - m), fill=255)
    mask = mask.filter(ImageFilter.GaussianBlur(side * 0.07))
    img.paste(face, (box["left"], box["top"]), mask)
    img.save(out)
    print("pasted face")


if __name__ == "__main__":
    if sys.argv[1] == "crop":
        crop(*sys.argv[2:5])
    elif sys.argv[1] == "paste":
        paste(*sys.argv[2:6])
    else:
        sys.exit("usage: see docstring")

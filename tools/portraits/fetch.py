#!/usr/bin/env python3
"""fetch.py <key> <dest_dir>: download a model from xl_models.json and verify its sha256. Prints the path."""
import hashlib, json, os, sys, urllib.request
m = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "xl_models.json")))[sys.argv[1]]
out = os.path.join(sys.argv[2], m["file"])
if not os.path.exists(out):
    urllib.request.urlretrieve(m["url"], out)
h = hashlib.sha256()
with open(out, "rb") as f:
    for b in iter(lambda: f.read(1 << 22), b""):
        h.update(b)
if h.hexdigest() != m["sha256"]:
    sys.exit(f"checksum mismatch for {sys.argv[1]}")
print(out)

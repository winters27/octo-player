"""Compares two folders of look pictures (app/build/shots/look) pixel by pixel.

Usage: python scripts/look-compare.py <before> <after>
Run OctoLookShotsTest with OCTO_SHOTS=1 and -PoctoLookShots on the commit
before a change and on the one after it, on the same machine. Every picture
of Octo's own themes must come out the same; any that does not is listed
with the box the difference sits in, and the script exits 1.
"""
import sys
from pathlib import Path

from PIL import Image, ImageChops

before, after = (Path(p) for p in sys.argv[1:3])
pictures = sorted(p.relative_to(before) for p in before.glob("octo-*/*.png"))
if not pictures:
    sys.exit(f"no pictures under {before}")
changed = 0
for name in pictures:
    other = after / name
    if not other.exists():
        changed += 1
        print(f"missing  {name}")
        continue
    box = ImageChops.difference(Image.open(before / name).convert("RGB"), Image.open(other).convert("RGB")).getbbox()
    if box:
        changed += 1
        print(f"changed  {name}  {box}")
print(f"{len(pictures) - changed} of {len(pictures)} the same")
sys.exit(1 if changed else 0)

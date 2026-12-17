"""Builds fixtures/brand-marks.json from the Octo server's service marks.

Usage: python tools/brand-marks/svc_to_fixture.py <server>/scripts/admin-icons/brands > fixtures/brand-marks.json

Reads every svc-*.svg there (viewBox 0 0 48 48), flattens transforms, circles and stroked rings
into absolute M/L/C/Z paths (normalize_paths.py), and gives each layer a fill role: the brand hex,
`white` for white drawn over a colour, `ink` for white or currentColor that is the whole mark
(the theme's text colour). `sha256` records each source file, so a changed server mark fails the
apps' BrandMarksTest until this is run again.
"""
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from normalize_paths import normalize

NS = "{http://www.w3.org/2000/svg}"
K = 0.5522847498


def parse_transform(text):
    m = [1, 0, 0, 1, 0, 0]
    for name, args in re.findall(r"(\w+)\(([^)]*)\)", text or ""):
        v = [float(x) for x in re.split(r"[ ,]+", args.strip()) if x]
        if name == "translate":
            t = [1, 0, 0, 1, v[0], v[1] if len(v) > 1 else 0]
        elif name == "scale":
            t = [v[0], 0, 0, v[1] if len(v) > 1 else v[0], 0, 0]
        elif name == "matrix":
            t = v
        else:
            raise ValueError(name)
        m = mul(m, t)
    return m


def mul(a, b):
    return [a[0] * b[0] + a[2] * b[1], a[1] * b[0] + a[3] * b[1], a[0] * b[2] + a[2] * b[3], a[1] * b[2] + a[3] * b[3],
            a[0] * b[4] + a[2] * b[5] + a[4], a[1] * b[4] + a[3] * b[5] + a[5]]


def apply(m, d):
    toks = d.split()
    out, i = [], 0
    while i < len(toks):
        c = toks[i]
        i += 1
        n = {"M": 2, "L": 2, "C": 6, "Z": 0}[c]
        nums = [float(x) for x in toks[i:i + n]]
        i += n
        pts = []
        for j in range(0, n, 2):
            x, y = nums[j], nums[j + 1]
            pts += [m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]]
        out.append(c + ("" if not pts else " " + " ".join(fmt(v) for v in pts)))
    return " ".join(out)


def fmt(v):
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def circle(cx, cy, r, reverse=False):
    k = K * r
    if not reverse:
        return (f"M {cx + r} {cy} C {cx + r} {cy + k} {cx + k} {cy + r} {cx} {cy + r} C {cx - k} {cy + r} {cx - r} {cy + k} {cx - r} {cy} "
                f"C {cx - r} {cy - k} {cx - k} {cy - r} {cx} {cy - r} C {cx + k} {cy - r} {cx + r} {cy - k} {cx + r} {cy} Z")
    return (f"M {cx + r} {cy} C {cx + r} {cy - k} {cx + k} {cy - r} {cx} {cy - r} C {cx - k} {cy - r} {cx - r} {cy - k} {cx - r} {cy} "
            f"C {cx - r} {cy + k} {cx - k} {cy + r} {cx} {cy + r} C {cx + k} {cy + r} {cx + r} {cy + k} {cx + r} {cy} Z")


def walk(el, m, fill, layers):
    m = mul(m, parse_transform(el.get("transform")))
    fill = el.get("fill", fill)
    tag = el.tag.replace(NS, "")
    if tag == "path":
        layers.append([fill, apply(m, normalize(el.get("d")))])
    elif tag == "circle":
        cx, cy, r = (float(el.get(a)) for a in ("cx", "cy", "r"))
        if fill == "none" and el.get("stroke"):
            w = float(el.get("stroke-width", "1")) / 2
            d = circle(cx, cy, r + w) + " " + circle(cx, cy, r - w, reverse=True)
            layers.append([el.get("stroke"), apply(m, normalize(d))])
        else:
            layers.append([fill, apply(m, normalize(circle(cx, cy, r)))])
    for child in el:
        walk(child, m, fill, layers)


def roles(layers):
    out, seen_colour = [], False
    for fill, d in layers:
        f = fill.upper()
        if f == "CURRENTCOLOR":
            role = "ink"
        elif f in ("#FFFFFF", "#FFF", "WHITE"):
            role = "white" if seen_colour else "ink"
        else:
            role = f
            seen_colour = True
        if out and out[-1]["fill"] == role:
            out[-1]["d"] += " " + d
        else:
            out.append({"fill": role, "d": d})
    return out


def main(folder):
    files = sorted(Path(folder).glob("svc-*.svg"))
    result = {"viewBox": 48, "source": "Octo server scripts/admin-icons/brands/svc-*.svg", "sha256": {}, "marks": {}}
    for path in files:
        result["sha256"][path.name] = hashlib.sha256(path.read_bytes()).hexdigest()
        root = ET.parse(path).getroot()
        layers = []
        for child in root:
            walk(child, [1, 0, 0, 1, 0, 0], "#000000", layers)
        result["marks"][path.stem.removeprefix("svc-")] = roles(layers)
    sys.stdout.buffer.write((json.dumps(result, indent=1) + "\n").encode("utf-8"))


if __name__ == "__main__":
    main(sys.argv[1])

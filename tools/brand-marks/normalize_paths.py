"""Turns an SVG path's d attribute into absolute M/L/C/Z commands with three decimals: H/V become
L, S/Q/T become C, arcs become cubic curves, and packed arc flags ("00") are read one by one."""
import json, math, re, sys

TOKEN = re.compile(r"[MmLlHhVvCcSsQqTtAaZz]|[-+]?(?:\d*\.\d+|\d+\.?)(?:[eE][-+]?\d+)?")


def tokens(d):
    return TOKEN.findall(d)


def arc_to_cubics(x1, y1, rx, ry, phi, large, sweep, x2, y2):
    if rx == 0 or ry == 0:
        return [("L", x2, y2)]
    phi = math.radians(phi)
    cp, sp = math.cos(phi), math.sin(phi)
    dx, dy = (x1 - x2) / 2, (y1 - y2) / 2
    x1p = cp * dx + sp * dy
    y1p = -sp * dx + cp * dy
    rx, ry = abs(rx), abs(ry)
    lam = x1p**2 / rx**2 + y1p**2 / ry**2
    if lam > 1:
        s = math.sqrt(lam)
        rx, ry = rx * s, ry * s
    num = rx**2 * ry**2 - rx**2 * y1p**2 - ry**2 * x1p**2
    den = rx**2 * y1p**2 + ry**2 * x1p**2
    coef = math.sqrt(max(0, num / den)) if den else 0
    if large == sweep:
        coef = -coef
    cxp = coef * rx * y1p / ry
    cyp = -coef * ry * x1p / rx
    cx = cp * cxp - sp * cyp + (x1 + x2) / 2
    cy = sp * cxp + cp * cyp + (y1 + y2) / 2

    def ang(ux, uy, vx, vy):
        a = math.atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        return a

    t1 = ang(1, 0, (x1p - cxp) / rx, (y1p - cyp) / ry)
    dt = ang((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
    if not sweep and dt > 0:
        dt -= 2 * math.pi
    elif sweep and dt < 0:
        dt += 2 * math.pi
    n = max(1, math.ceil(abs(dt) / (math.pi / 2) - 1e-9))
    step = dt / n
    out = []
    for i in range(n):
        a1 = t1 + i * step
        a2 = a1 + step
        k = 4 / 3 * math.tan(step / 4)

        def pt(a):
            x = rx * math.cos(a)
            y = ry * math.sin(a)
            return cp * x - sp * y + cx, sp * x + cp * y + cy

        def dv(a):
            x = -rx * math.sin(a)
            y = ry * math.cos(a)
            return cp * x - sp * y, sp * x + cp * y

        p1, p2 = pt(a1), pt(a2)
        d1, d2 = dv(a1), dv(a2)
        out.append(("C", p1[0] + k * d1[0], p1[1] + k * d1[1], p2[0] - k * d2[0], p2[1] - k * d2[1], p2[0], p2[1]))
    return out


def normalize(d):
    t = tokens(d)
    i = 0
    out = []
    cx = cy = sx = sy = 0.0
    last_c2 = None
    last_q = None
    cmd = None

    def num():
        nonlocal i
        v = float(t[i])
        i += 1
        return v

    def flag():
        nonlocal i
        tok = t[i]
        if len(tok) > 1 and tok[0] in "01":
            t[i] = tok[1:]
            return int(tok[0])
        i += 1
        return int(float(tok))

    while i < len(t):
        if re.match(r"[A-Za-z]", t[i]):
            cmd = t[i]
            i += 1
            if cmd in "Zz":
                out.append(("Z",))
                cx, cy = sx, sy
                last_c2 = last_q = None
                continue
        rel = cmd.islower()
        c = cmd.upper()
        ox, oy = (cx, cy) if rel else (0.0, 0.0)
        if c == "M":
            x, y = num() + ox, num() + oy
            out.append(("M", x, y))
            cx, cy, sx, sy = x, y, x, y
            cmd = "l" if rel else "L"
            last_c2 = last_q = None
        elif c == "L":
            x, y = num() + ox, num() + oy
            out.append(("L", x, y))
            cx, cy = x, y
            last_c2 = last_q = None
        elif c == "H":
            x = num() + (cx if rel else 0)
            out.append(("L", x, cy))
            cx = x
            last_c2 = last_q = None
        elif c == "V":
            y = num() + (cy if rel else 0)
            out.append(("L", cx, y))
            cy = y
            last_c2 = last_q = None
        elif c == "C":
            a, b, e, f, x, y = num() + ox, num() + oy, num() + ox, num() + oy, num() + ox, num() + oy
            out.append(("C", a, b, e, f, x, y))
            last_c2 = (e, f)
            last_q = None
            cx, cy = x, y
        elif c == "S":
            e, f, x, y = num() + ox, num() + oy, num() + ox, num() + oy
            a, b = (2 * cx - last_c2[0], 2 * cy - last_c2[1]) if last_c2 else (cx, cy)
            out.append(("C", a, b, e, f, x, y))
            last_c2 = (e, f)
            last_q = None
            cx, cy = x, y
        elif c == "Q":
            qa, qb, x, y = num() + ox, num() + oy, num() + ox, num() + oy
            out.append(("C", cx + 2 / 3 * (qa - cx), cy + 2 / 3 * (qb - cy), x + 2 / 3 * (qa - x), y + 2 / 3 * (qb - y), x, y))
            last_q = (qa, qb)
            last_c2 = None
            cx, cy = x, y
        elif c == "T":
            x, y = num() + ox, num() + oy
            qa, qb = (2 * cx - last_q[0], 2 * cy - last_q[1]) if last_q else (cx, cy)
            out.append(("C", cx + 2 / 3 * (qa - cx), cy + 2 / 3 * (qb - cy), x + 2 / 3 * (qa - x), y + 2 / 3 * (qb - y), x, y))
            last_q = (qa, qb)
            last_c2 = None
            cx, cy = x, y
        elif c == "A":
            rx, ry, phi = num(), num(), num()
            large, sweep = flag(), flag()
            x, y = num() + ox, num() + oy
            out.extend(arc_to_cubics(cx, cy, rx, ry, phi, large, sweep, x, y))
            cx, cy = x, y
            last_c2 = last_q = None
        else:
            raise ValueError(cmd)

    def f(v):
        s = f"{v:.3f}".rstrip("0").rstrip(".")
        return "0" if s in ("-0", "") else s

    return " ".join(o[0] + (" " + " ".join(f(v) for v in o[1:]) if len(o) > 1 else "") for o in out)


if __name__ == "__main__":
    folder = sys.argv[1]
    result = {}
    for slug in sys.argv[2:]:
        svg = open(f"{folder}/{slug}.svg", encoding="utf-8").read()
        d = re.search(r'd="([^"]+)"', svg).group(1)
        result[slug] = {"source": d, "normalized": normalize(d)}
    json.dump(result, sys.stdout, indent=1)

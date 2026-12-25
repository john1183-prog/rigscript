#!/usr/bin/env python3
"""Python twin of engine/draw/PathGeometry.kt (L4.6): parse `d`, flatten, stroke outline, winding fill, reveal, simplify.

  python3 tools/acting_proto/path_proto.py            # checks the triangles against a reference raster, writes out/path.png
  python3 tools/acting_proto/path_proto.py --emit-reference
"""
import math
import os
import re
import sys

TOL = 0.25          # flattening tolerance, pixels
MAX_POINTS = 20000  # points written in one `d`
MAX_STEPS = 128     # line pieces per curve


def parse(d):
    """[(closed, [segment])] where a segment is a list of 1 (L), 2 (Q) or 3 (C) points after the previous one.
    Returns (subpaths, error). Parsing stops at the first thing it cannot read and keeps what came before."""
    tokens = re.findall(r"[A-Za-z]|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?|[^\s,]", d)
    subs, cur, i, cmd, count, error = [], None, 0, None, 0, None
    need = {"M": 1, "L": 1, "Q": 2, "C": 3}
    while i < len(tokens):
        t = tokens[i]
        if t.isalpha():
            if t == "Z":
                if cur:
                    cur["closed"] = True
                    last_start = cur["start"]
                    cur = None
                    cmd = "Z"
                    i += 1
                    continue
                i += 1
                continue
            if t not in need:
                error = "unknown command '%s' (only M L C Q Z, capitals)" % t
                break
            cmd = t
            i += 1
        if cmd is None or cmd == "Z":
            error = "expected a command"
            break
        pts = []
        try:
            for _ in range(need[cmd]):
                x, y = float(tokens[i]), float(tokens[i + 1])
                if not (abs(x) <= 10 and abs(y) <= 10):
                    raise ValueError
                pts.append((x, y))
                i += 2
        except (ValueError, IndexError):
            error = "a number is missing or out of range"
            break
        count += len(pts)
        if count > MAX_POINTS:
            error = "more than %d points" % MAX_POINTS
            break
        if cmd == "M":
            cur = {"start": pts[0], "closed": False, "segs": []}
            subs.append(cur)
            cmd = "L"
        else:
            if cur is None:
                error = "a path must start with M"
                break
            cur["segs"].append(pts)
    return [s for s in subs if s["segs"]], error


def steps(p):
    """Wang's bound: line pieces that keep a Bezier within TOL of its chord polyline."""
    n = len(p) - 1
    if n < 2:
        return 1
    m = max(math.hypot(p[i][0] - 2 * p[i + 1][0] + p[i + 2][0], p[i][1] - 2 * p[i + 1][1] + p[i + 2][1])
            for i in range(n - 1))
    return max(1, min(MAX_STEPS, int(math.ceil(math.sqrt(n * (n - 1) / 8.0 * m / TOL)))))


def bez(p, t):
    q = list(p)
    while len(q) > 1:
        q = [(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t) for a, b in zip(q, q[1:])]
    return q[0]


def flatten(sub, w, h, move=lambda p: p):
    """Pixel polyline of one subpath; `move` maps a written point (canvas fractions) to pixels."""
    start = move(sub["start"])
    out, last = [start], start
    for seg in sub["segs"]:
        ctrl = [last] + [move(p) for p in seg]
        for k in range(1, steps(ctrl) + 1):
            p = bez(ctrl, k / steps(ctrl))
            if math.hypot(p[0] - out[-1][0], p[1] - out[-1][1]) > 1e-3:
                out.append(p)
        last = ctrl[-1]
    if sub["closed"] and math.hypot(out[0][0] - out[-1][0], out[0][1] - out[-1][1]) > 1e-3:
        out.append(out[0])
    return out


def area(poly):
    return sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(poly, poly[1:] + poly[:1])) / 2


def arc(c, r, a0, sweep):
    n = max(1, int(math.ceil(abs(sweep) / max(0.2, 2 * math.acos(max(-1.0, 1 - TOL / max(r, TOL)))))))
    return [(c[0] + r * math.cos(a0 + sweep * k / n), c[1] + r * math.sin(a0 + sweep * k / n)) for k in range(n + 1)]


def stroke(line, r, closed):
    """Convex contours (all the same way round) whose union is the round-capped, round-joined stroke of `line`,
    and the outer edges (a, b, nx, ny) that get an anti-aliasing ramp."""
    polys, edges = [], []

    def fan(c, a0, sweep):
        pts = arc(c, r, a0, sweep)
        poly = [c] + pts
        if area(poly) < 0:
            poly.reverse()
        polys.append(poly)
        for a, b in zip(pts, pts[1:]):
            mx, my = (a[0] + b[0]) / 2 - c[0], (a[1] + b[1]) / 2 - c[1]
            l = math.hypot(mx, my) or 1
            edges.append((a, b, mx / l, my / l))

    dirs = []
    for a, b in zip(line, line[1:]):
        dx, dy = b[0] - a[0], b[1] - a[1]
        l = math.hypot(dx, dy)
        ux, uy = dx / l, dy / l
        nx, ny = -uy, ux
        dirs.append(math.atan2(uy, ux))
        quad = [(a[0] + nx * r, a[1] + ny * r), (b[0] + nx * r, b[1] + ny * r),
                (b[0] - nx * r, b[1] - ny * r), (a[0] - nx * r, a[1] - ny * r)]
        edges.append((quad[0], quad[1], nx, ny))
        edges.append((quad[2], quad[3], -nx, -ny))
        if area(quad) < 0:
            quad.reverse()
        polys.append(quad)
    if not dirs:
        if line:
            fan(line[0], 0, 2 * math.pi)
        return polys, edges

    def join(p, d0, d1):
        turn = (d1 - d0 + math.pi) % (2 * math.pi) - math.pi
        if abs(turn) < 1e-3:
            return
        side = -math.pi / 2 if turn > 0 else math.pi / 2
        fan(p, d0 + side, turn)

    for i in range(1, len(dirs)):
        join(line[i], dirs[i - 1], dirs[i])
    if closed:
        join(line[0], dirs[-1], dirs[0])
    else:
        fan(line[0], dirs[0] + math.pi / 2, math.pi)
        fan(line[-1], dirs[-1] - math.pi / 2, math.pi)
    return polys, edges


def fill(contours):
    """Trapezoids (as triangles) of the non-zero winding region of the closed contours."""
    segs = []  # (y0, y1, x0, dx/dy, direction)
    ends = []
    for c in contours:
        for a, b in zip(c, c[1:] + c[:1]):
            if abs(a[1] - b[1]) < 1e-6:
                continue
            d = 1 if b[1] > a[1] else -1
            lo, hi = (a, b) if d > 0 else (b, a)
            segs.append((lo[1], hi[1], lo[0], (hi[0] - lo[0]) / (hi[1] - lo[1]), d))
            ends.append((lo, hi))
    order = sorted(range(len(segs)), key=lambda i: segs[i][0])
    ys = {v for s in segs for v in (s[0], s[1])}
    for a, i in enumerate(order):
        for j in order[a + 1:]:
            s, t = segs[i], segs[j]
            if t[0] >= s[1]:
                break
            lo, hi = t[0], min(s[1], t[1])
            d0 = (s[2] + s[3] * (lo - s[0])) - (t[2] + t[3] * (lo - t[0]))
            d1 = (s[2] + s[3] * (hi - s[0])) - (t[2] + t[3] * (hi - t[0]))
            if d0 * d1 < 0:
                ys.add(lo + (hi - lo) * d0 / (d0 - d1))
    ys = sorted(ys)
    tris, active, nxt = [], [], 0
    for ya, yb in zip(ys, ys[1:]):
        if yb - ya < 1e-6:
            continue
        ym = (ya + yb) / 2
        while nxt < len(order) and segs[order[nxt]][0] <= ym:
            active.append(order[nxt])
            nxt += 1
        active = [i for i in active if segs[i][1] > ym]
        at = lambda i, y: segs[i][2] + segs[i][3] * (y - segs[i][0])
        row = sorted(active, key=lambda i: at(i, ym))
        wind, left = 0, None
        for i in row:
            before, wind = wind, wind + segs[i][4]
            if before == 0 and wind != 0:
                left = i
            elif before != 0 and wind == 0:
                q = [(at(left, ya), ya), (at(i, ya), ya), (at(i, yb), yb), (at(left, yb), yb)]
                tris += [(q[0], q[1], q[2]), (q[0], q[2], q[3])]
    return tris


def cut(lines, fraction):
    """The first `fraction` of the total length of the polylines, in order (the draw-on reveal)."""
    if fraction >= 1:
        return [(l, c) for l, c in lines]
    total = sum(math.dist(a, b) for l, _ in lines for a, b in zip(l, l[1:]))
    left, out = total * max(0.0, fraction), []
    for line, closed in lines:
        if left <= 0:
            break
        got = [line[0]]
        whole = True
        for a, b in zip(line, line[1:]):
            d = math.dist(a, b)
            if d <= left:
                got.append(b)
                left -= d
            else:
                t = left / d
                got.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t))
                left, whole = 0, False
                break
        out.append((got, closed and whole))
    return out


def simplify(pts, eps):
    """Douglas-Peucker (iterative), for finger strokes."""
    if len(pts) < 3:
        return list(pts)
    keep = [False] * len(pts)
    keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = pts[a]
        dx, dy = pts[b][0] - ax, pts[b][1] - ay
        l2 = dx * dx + dy * dy
        best, idx = -1.0, -1
        for i in range(a + 1, b):
            px, py = pts[i][0] - ax, pts[i][1] - ay
            t = 0 if l2 == 0 else max(0.0, min(1.0, (px * dx + py * dy) / l2))
            d = math.hypot(px - t * dx, py - t * dy)
            if d > best:
                best, idx = d, i
        if best > eps:
            keep[idx] = True
            stack += [(a, idx), (idx, b)]
    return [p for p, k in zip(pts, keep) if k]


STAR = "M0.5 0.08 L0.73 0.8 L0.12 0.35 L0.88 0.35 L0.27 0.8 Z"
RING = "M0.5 0.1 C0.9 0.1 0.9 0.9 0.5 0.9 C0.1 0.9 0.1 0.1 0.5 0.1 Z M0.5 0.3 C0.3 0.3 0.3 0.7 0.5 0.7 C0.7 0.7 0.7 0.3 0.5 0.3 Z"
SCRIBBLE = "M0.1 0.8 C0.3 0.1 0.6 1.0 0.9 0.2 Q0.5 0.1 0.2 0.3 L0.8 0.9"


def check():
    import numpy as np
    from PIL import Image, ImageDraw
    w = h = 240
    ss = 4

    def raster(polys, size=(w, h)):
        out = np.zeros((size[1] * ss, size[0] * ss), bool)
        for p in polys:
            im = Image.new("1", (size[0] * ss, size[1] * ss))
            ImageDraw.Draw(im).polygon([(x * ss, y * ss) for x, y in p], fill=1)
            out |= np.array(im)
        return out

    grid_y, grid_x = (np.mgrid[0:h * ss, 0:w * ss] + 0.5) / ss
    panels, worst = [], {}
    for name, d in (("star", STAR), ("ring", RING), ("scribble", SCRIBBLE)):
        subs, err = parse(d)
        assert err is None, err
        lines = [flatten(s, w, h, lambda p: (p[0] * w, p[1] * h)) for s in subs]
        # winding fill against a point-in-winding reference
        wind = np.zeros(grid_x.shape, int)
        for c in lines:
            for (ax, ay), (bx, by) in zip(c, c[1:] + c[:1]):
                if ay == by:
                    continue
                left = (bx - ax) * (grid_y - ay) - (by - ay) * (grid_x - ax)
                wind += ((ay <= grid_y) & (by > grid_y) & (left > 0)).astype(int)
                wind -= ((by <= grid_y) & (ay > grid_y) & (left < 0)).astype(int)
        ref = wind != 0
        got = raster(fill(lines))
        worst[name + " fill"] = (ref ^ got).sum() / max(1, ref.sum())
        # stroke union against distance to the polyline
        r = 5.0
        dist = np.full(grid_x.shape, 1e9)
        polys = []
        for line, s in zip(lines, subs):
            polys += stroke(line, r, s["closed"])[0]
            for (ax, ay), (bx, by) in zip(line, line[1:]):
                dx, dy = bx - ax, by - ay
                t = np.clip(((grid_x - ax) * dx + (grid_y - ay) * dy) / (dx * dx + dy * dy), 0, 1)
                dist = np.minimum(dist, np.hypot(grid_x - ax - t * dx, grid_y - ay - t * dy))
        sref = dist <= r
        sgot = raster(polys)
        worst[name + " stroke"] = (sref ^ sgot).sum() / sref.sum()
        half = raster([p for l, c in cut([(l, s["closed"]) for l, s in zip(lines, subs)], 0.5)
                       for p in stroke(l, r, c)[0]])
        rgb = np.full((h * ss, w * ss, 3), 24, np.uint8)
        rgb[got] = (60, 110, 190)
        rgb[sgot] = (240, 240, 240)
        rgb2 = np.full_like(rgb, 24)
        rgb2[half] = (250, 180, 60)
        rgb3 = np.full_like(rgb, 24)
        rgb3[(sref ^ sgot) | (ref ^ got)] = (255, 60, 60)
        panels.append(np.concatenate([rgb, rgb2, rgb3], 1))
    os.makedirs(os.path.join(os.path.dirname(__file__), "out"), exist_ok=True)
    path = os.path.join(os.path.dirname(__file__), "out", "path.png")
    Image.fromarray(np.concatenate(panels, 0)).resize((720, 720), Image.LANCZOS).save(path)
    for k, v in worst.items():
        print("%-16s differing area %.3f%%" % (k, 100 * v))
    print(path)


def emit():
    subs, _ = parse(SCRIBBLE)
    lines = [flatten(s, 1000, 1000, lambda p: (p[0] * 1000, p[1] * 1000)) for s in subs]
    print("points", [len(l) for l in lines])
    print("length %.3f" % sum(math.dist(a, b) for l in lines for a, b in zip(l, l[1:])))
    for name, d in (("star", STAR), ("ring", RING)):
        s, _ = parse(d)
        ls = [flatten(x, 1000, 1000, lambda p: (p[0] * 1000, p[1] * 1000)) for x in s]
        t = fill(ls)
        print(name, "fill area %.1f" % sum(abs(area(list(tr))) for tr in t), "points", [len(l) for l in ls])
    zig = [(float(i), (i % 2) * 0.2 + (10.0 if i > 20 else 0.0)) for i in range(40)]
    print("simplify", [p[0] for p in simplify(zig, 1.0)])


if __name__ == "__main__":
    emit() if "--emit-reference" in sys.argv else check()

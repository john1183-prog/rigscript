#!/usr/bin/env python3
"""Prototype of the hand-drawn look (design note docs/HAND_DESIGN.md). Draws the REAL engine's poses four ways.

  sh tools/contact/run.sh tools/acting_proto/hand_demo.json --range 0:7.4:0.0333333 --tile 270x480 --cols 10 \
      --out /tmp/contact/long.png --dump /tmp/contact/hand.txt
  python3 tools/acting_proto/hand_proto.py /tmp/contact/hand.txt        # writes out/hand.mp4 and three sheets

Everything is a pure function of (pose at t, stroke name, boil drawing number): no state between frames. The face is
simplified here (the app keeps FaceGeometry)."""
import math
import os
import subprocess
import sys
import time

import numpy as np
from PIL import Image, ImageDraw

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")
PW, PH, SRC_W, SS, FPS = 360, 640, 270, 2, 30
K = PW / SRC_W * SS
BLUE, NAVY = (0, 0, 255), (26, 26, 46)          # the app's default figure and background
INK, PAPER = (43, 34, 51), (243, 235, 220)      # no pure black or white


# ---------- noise: integer hash, so Kotlin can reproduce it bit for bit ----------
def fnv(text):
    h = 2166136261
    for c in text.encode():
        h = ((h ^ c) * 16777619) & 0xFFFFFFFF
    return h


def lattice(seed, i):
    x = ((seed * 0x9E3779B1) ^ (i * 0x85EBCA77)) & 0xFFFFFFFF
    x ^= x >> 16
    x = (x * 0x7FEB352D) & 0xFFFFFFFF
    x ^= x >> 15
    x = (x * 0x846CA68B) & 0xFFFFFFFF
    x ^= x >> 16
    return x / 2 ** 31 - 1.0


def noise(seed, s):
    i = math.floor(s)
    f = s - i
    f = f * f * (3 - 2 * f)
    return lattice(seed, i) * (1 - f) + lattice(seed, i + 1) * f


# ---------- geometry ----------
def resample(pts, step):
    out = [pts[0]]
    for (ax, ay), (bx, by) in zip(pts, pts[1:]):
        n = max(1, int(math.hypot(bx - ax, by - ay) / step) + 1)
        out += [(ax + (bx - ax) * i / n, ay + (by - ay) * i / n) for i in range(1, n + 1)]
    return out


def quad(a, c, b, n=12):
    return [((1 - u) ** 2 * a[0] + 2 * (1 - u) * u * c[0] + u * u * b[0],
             (1 - u) ** 2 * a[1] + 2 * (1 - u) * u * c[1] + u * u * b[1]) for u in (i / n for i in range(n + 1))]


def limb(a, joint, b, soft=0.35):
    """Two bones as ONE line with a rounded joint, the way a hand draws an arm."""
    p = (joint[0] + (a[0] - joint[0]) * soft, joint[1] + (a[1] - joint[1]) * soft)
    q = (joint[0] + (b[0] - joint[0]) * soft, joint[1] + (b[1] - joint[1]) * soft)
    return [a] + quad(p, joint, q) + [b]


def spine(a, b, bow=0.04):
    dx, dy = b[0] - a[0], b[1] - a[1]
    return quad(a, ((a[0] + b[0]) / 2 - dy * bow, (a[1] + b[1]) / 2 + dx * bow), b, 16)


def loop(cx, cy, r, seed):
    """A head in one stroke: starts at the top, goes a little past where it began, never quite a compass circle."""
    pts = []
    for i in range(73):
        u = i / 72
        a = math.radians(-100 + 385 * u)
        rr = r * (0.975 + 0.05 * u + 0.035 * noise(seed, u * 5))
        pts.append((cx + rr * math.cos(a), cy + rr * math.sin(a)))
    return pts


def stroke(d, pts, width, color, name, drawing, wobble, taper):
    """Stamps discs along the line. The app would tessellate the same outline with PathGeometry."""
    pts = resample(pts, max(1.0, width * 0.18))
    seed = fnv("%s|%d" % (name, drawing))
    total = sum(math.hypot(b[0] - a[0], b[1] - a[1]) for a, b in zip(pts, pts[1:])) or 1.0
    run = 0.0
    for i, (x, y) in enumerate(pts):
        a, b = pts[max(0, i - 1)], pts[min(len(pts) - 1, i + 1)]
        tx, ty = b[0] - a[0], b[1] - a[1]
        n = math.hypot(tx, ty) or 1.0
        if i:
            run += math.hypot(x - pts[i - 1][0], y - pts[i - 1][1])
        u = run / total
        s = run / (width * 4.0)                     # one swell every four line widths
        off = wobble * width * (0.75 * noise(seed, s) + 0.25 * noise(seed ^ 0x5bd1e995, s * 3.1))
        x, y = x - ty / n * off, y + tx / n * off
        press = (1.12 - 0.3 * u) * (0.6 + 0.4 * min(1.0, math.sin(math.pi * u) * 2.2))
        r = width / 2 * (1 - taper + taper * press) * (1 + 0.1 * taper * noise(seed + 7, s * 1.7))
        d.ellipse((x - r, y - r, x + r, y + r), fill=color)


# ---------- the figure ----------
def read(path):
    frames = []
    for line in open(path):
        p = line.split()
        if p[0] == "t":
            frames.append({"t": float(p[1]), "w": float(p[2]), "bones": {}})
        elif p[0] == "bone":
            v = [float(x) * K for x in p[2:]]
            frames[-1]["bones"][p[1]] = ((v[0], v[1]), (v[2], v[3]))
        elif p[0] == "head":
            frames[-1]["head"] = [float(x) * K for x in p[1:]]
        elif p[0] == "mouth":
            v = [float(x) for x in p[1:]]
            frames[-1]["mouth"] = [v[0] * K, v[1] * K, v[2] * K, v[3] * K, v[4]]
    return frames


def face(d, f, color):
    cx, cy, r = f["head"]
    mx, my, hw, hh, deg = f["mouth"]
    a = math.radians(deg)
    for side in (-1, 1):
        ex = cx + side * 0.3 * r * math.cos(a) + 0.12 * r * math.sin(a)
        ey = cy + side * 0.3 * r * math.sin(a) - 0.12 * r * math.cos(a)
        d.ellipse((ex - r * 0.11, ey - r * 0.14, ex + r * 0.11, ey + r * 0.14), fill=color)
    if hh < r * 0.05:
        d.line((mx - hw * math.cos(a), my - hw * math.sin(a), mx + hw * math.cos(a), my + hw * math.sin(a)),
               fill=color, width=max(2, int(r * 0.09)))
    else:
        d.ellipse((mx - hw, my - hh, mx + hw, my + hh), fill=color)


def clean(d, f):
    """Today's look: each bone a straight round-ended bar, the head a filled disc."""
    w = f["w"] * K
    for name in ["torso", "head", "upper_arm_r", "lower_arm_r", "upper_arm_l", "lower_arm_l",
                 "upper_leg_r", "lower_leg_r", "upper_leg_l", "lower_leg_l"]:
        if name == "head":
            cx, cy, r = f["head"]
            d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=BLUE)
            face(d, f, NAVY)
            continue
        a, b = f["bones"][name]
        d.line((a, b), fill=BLUE, width=int(w))
        for x, y in (a, b):
            d.ellipse((x - w / 2, y - w / 2, x + w / 2, y + w / 2), fill=BLUE)


def drawn(d, f, color, ground, drawing, wobble, taper):
    w = f["w"] * K * 0.62
    b = f["bones"]
    stroke(d, spine(*b["torso"]), w, color, "torso", drawing, wobble, taper)
    cx, cy, r = f["head"]
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=ground)
    stroke(d, loop(cx, cy, r, fnv("head|%d" % drawing)), w * 0.62, color, "head", drawing, wobble * 0.7, taper)
    face(d, f, color)
    for side in ("r", "l"):
        for part in ("arm", "leg"):
            a, j = b["upper_%s_%s" % (part, side)]
            _, e = b["lower_%s_%s" % (part, side)]
            stroke(d, limb(a, j, e), w, color, part + side, drawing, wobble, taper)


def paper():
    rng = np.random.default_rng(5)
    h, w = PH * SS, PW * SS
    base = np.ones((h, w, 3), np.float32) * np.array(PAPER, np.float32)
    grain = rng.random((h // 2, w // 2)).astype(np.float32)
    grain = np.repeat(np.repeat(grain, 2, 0), 2, 1)
    base -= (grain ** 3 * 16)[..., None]
    yy, xx = np.mgrid[0:h, 0:w]
    dist = np.hypot((xx - w / 2) / h, (yy - h / 2) / h)
    base *= (1 - 0.22 * np.clip((dist - 0.3) / 0.35, 0, 1))[..., None]
    return Image.fromarray(np.clip(base, 0, 255).astype(np.uint8))


LABELS = ["1. Today", "2. Hand line, your colours", "3. + boil 8/s, paper", "4. + poses held 12/s"]


def panels(frames, i, sheet_paper):
    t = i / FPS                                        # the exact frame time: the dump rounds its own
    held = frames[int(i * 12 // FPS * FPS / 12 + 0.5)]  # the last of 12 drawings a second
    out = []
    for k in range(4):
        img = sheet_paper.copy() if k >= 2 else Image.new("RGB", (PW * SS, PH * SS), NAVY)
        d = ImageDraw.Draw(img)
        if k == 0:
            clean(d, frames[i])
        elif k == 1:
            drawn(d, frames[i], (90, 120, 255), NAVY, 0, 0.22, 0.6)
        else:
            f = held if k == 3 else frames[i]
            # the drawing number comes from time alone, so a seek gives the same picture as playing to it
            drawn(d, f, INK, PAPER, int(math.floor(t * 8 + 1e-6)), 0.22, 0.6)
        out.append(img.resize((PW, PH), Image.LANCZOS))
    return out


def compose(tiles, caption):
    img = Image.new("RGB", (PW * 4 + 6 * 5, PH + 40), (32, 32, 32))
    d = ImageDraw.Draw(img)
    for k, tile in enumerate(tiles):
        x = 6 + k * (PW + 6)
        img.paste(tile, (x, 34))
        d.text((x + 4, 12), LABELS[k] + caption, fill=(255, 255, 255))
    return img


def main():
    frames = read(sys.argv[1])
    os.makedirs(OUT, exist_ok=True)
    sheet_paper = paper()
    began = time.time()
    enc = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s",
                            "%dx%d" % (PW * 4 + 30, PH + 40), "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-crf", "20",
                            "-pix_fmt", "yuv420p", "-movflags", "+faststart", os.path.join(OUT, "hand.mp4")],
                           stdin=subprocess.PIPE)
    for i in range(len(frames)):
        enc.stdin.write(compose(panels(frames, i, sheet_paper), "").tobytes())
    enc.stdin.close()
    assert enc.wait() == 0

    moments = [0.2, 1.4, 4.2, 5.6]
    rows = [compose(panels(frames, int(m * FPS), sheet_paper), "   t=%.1f" % m) for m in moments]
    sheet = Image.new("RGB", (rows[0].width, sum(r.height for r in rows)))
    for i, row in enumerate(rows):
        sheet.paste(row, (0, i * row.height))
    sheet.save(os.path.join(OUT, "hand_sheet.png"))

    # four drawings in a row of one held pose: what "boil" is
    crops = []
    for n in range(4):
        img = sheet_paper.copy()
        drawn(ImageDraw.Draw(img), frames[int(1.6 * FPS)], INK, PAPER, n, 0.22, 0.6)
        cx, cy, r = frames[int(1.6 * FPS)]["head"]
        crops.append(img.crop((int(cx - 3 * r), int(cy - 3 * r), int(cx + 3 * r), int(cy + 3 * r))).resize((360, 360), Image.LANCZOS))
    boil = Image.new("RGB", (360 * 4 + 30, 372), (32, 32, 32))
    for n, c in enumerate(crops):
        boil.paste(c, (6 + n * 366, 6))
    boil.save(os.path.join(OUT, "hand_boil.png"))

    # how strong: the same pose at three strengths of wobble and taper
    levels = [("Light 0.12 / 0.3", 0.12, 0.3), ("Middle 0.22 / 0.6", 0.22, 0.6), ("Strong 0.45 / 0.9", 0.45, 0.9)]
    strength = Image.new("RGB", (PW * 3 + 24, PH + 40), (32, 32, 32))
    for n, (label, wobble, taper) in enumerate(levels):
        img = sheet_paper.copy()
        drawn(ImageDraw.Draw(img), frames[int(5.6 * FPS)], INK, PAPER, 3, wobble, taper)
        strength.paste(img.resize((PW, PH), Image.LANCZOS).crop((60, 160, 300, 520)).resize((PW, 540), Image.LANCZOS), (6 + n * (PW + 6), 34))
        ImageDraw.Draw(strength).text((10 + n * (PW + 6), 12), label, fill=(255, 255, 255))
    strength.crop((0, 0, strength.width, 580)).save(os.path.join(OUT, "hand_strength.png"))
    print("%d frames in %.0f s: out/hand.mp4, out/hand_sheet.png, out/hand_boil.png, out/hand_strength.png" % (len(frames), time.time() - began))


if __name__ == "__main__":
    main()

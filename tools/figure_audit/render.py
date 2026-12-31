#!/usr/bin/env python3
"""Draws the primitives FigureDump prints (1080x1920 pixels) into one contact sheet per group.
    render.py prims.txt outdir [--tile 220x300] [--only NAME]
Colours and caps are the renderer's: round-capped strokes, filled head and face, the app's default colours."""
import sys, os
import cv2
import numpy as np

BG, FIG, INK = (46, 26, 26), (255, 0, 0), (20, 13, 13)   # BGR
S = 16  # sub-pixel bits for cv2


def tone(code):
    if code.startswith("#"):
        return (int(code[5:7], 16), int(code[3:5], 16), int(code[1:3], 16))
    return FIG if code in ("B", "H") else INK


def pt(x, y, k):
    return (int(round(x * k * S)), int(round(y * k * S)))


def main(path, out, tw=220, th=300, only=None):
    sheets, cur = {}, None
    for line in open(path):
        p = line.split()
        if p[0] == "T":
            sheet, r, c, label, fx = p[1], int(p[2]), int(p[3]), p[4], float(p[5])
            cur = {"label": label, "fx": fx, "prims": []}
            sheets.setdefault(sheet, {})[(r, c)] = cur
        else:
            cur["prims"].append(p)
    # crop: the figure's neighbourhood around the default hip (540, 998)
    CW, CH = 640, 870
    k = tw / CW
    for name, cells in sheets.items():
        if only and name != only:
            continue
        rows = 1 + max(r for r, c in cells)
        cols = 1 + max(c for r, c in cells)
        img = np.empty((rows * th, cols * tw, 3), np.uint8)
        img[:] = (30, 18, 18)
        for (r, c), cell in cells.items():
            sub = np.empty((th, tw, 3), np.uint8)
            sub[:] = BG
            ox, oy = cell["fx"] * 1080 - CW / 2, 998 - 500
            def P(x, y):
                return pt(float(x) - ox, float(y) - oy, k)
            gy = int((998 + 0.2773 * 1080 + 0.03 * 1080 - oy) * k)
            cv2.line(sub, (0, gy), (tw, gy), (90, 60, 60), 1)
            for p in cell["prims"]:
                if p[0] == "L":
                    col = tone(p[6])
                    cv2.line(sub, P(p[1], p[2]), P(p[3], p[4]), col, max(1, int(round(float(p[5]) * k))), cv2.LINE_AA, 4)
                elif p[0] == "C":
                    cv2.circle(sub, P(p[1], p[2]), int(round(float(p[3]) * k * S)), tone(p[4]), -1, cv2.LINE_AA, 4)
                elif p[0] == "E":
                    ax = (max(1, int(round(float(p[3]) * k * S))), max(1, int(round(float(p[4]) * k * S))))
                    cv2.ellipse(sub, P(p[1], p[2]), ax, float(p[5]), 0, 360, tone(p[6]), -1, cv2.LINE_AA, 4)
            cv2.putText(sub, cell["label"][:34], (4, 12), cv2.FONT_HERSHEY_SIMPLEX, 0.34, (220, 220, 230), 1, cv2.LINE_AA)
            cv2.rectangle(sub, (0, 0), (tw - 1, th - 1), (70, 45, 45), 1)
            img[r * th:(r + 1) * th, c * tw:(c + 1) * tw] = sub
        cv2.imwrite(os.path.join(out, name + ".png"), img)
        print(name, img.shape[1], "x", img.shape[0])


if __name__ == "__main__":
    a = sys.argv[1:]
    kw = {}
    if "--tile" in a:
        i = a.index("--tile"); w, h = a[i + 1].split("x"); kw.update(tw=int(w), th=int(h)); del a[i:i + 2]
    if "--only" in a:
        i = a.index("--only"); kw.update(only=a[i + 1]); del a[i:i + 2]
    main(a[0], a[1], **kw)

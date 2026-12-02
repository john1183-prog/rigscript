#!/usr/bin/env python3
"""WP3.7 (camera part) prototype: camera zoom and shake that follow the audio inside script-opened windows.

Mirrors engine/CameraReact.kt; change both together. The loudness path (analysis, smoothing, sampling) and the gate are the ones of
`react_proto.py`; this file only adds what is new: the window presence ramp, the two props and their limits.

  python3 camera_react_proto.py                   plot out/35_camera.png (the ramp and a kick train as zoom and shake)
  python3 camera_react_proto.py --emit-reference  the rows CameraReactTest pins the Kotlin port to

offset = amount * r * presence; r = 0 below the gate, (level - gate) / (1 - gate) above it; presence ramps 0 to 1 over RAMP s at the
start of the window and back over the last RAMP s (at most half the window each). zoom: default amount 0.08, limit 0.5; shake: 0.3 and 1.
The engine then clamps zoom to 0.1..5 and shake to 0..1.
"""
import math
import os
import sys

RAMP = 0.25
LIMIT = {"zoom": 0.5, "shake": 1.0}
DEFAULT = {"zoom": 0.08, "shake": 0.3}


def presence(start, end, t):
    if end <= start or t < start or t >= end:
        return 0.0
    ramp = min(RAMP, (end - start) / 2.0)
    return max(0.0, min(1.0, (t - start) / ramp, (end - t) / ramp))


def gated(level, gate):
    g = min(max(gate, 0.0), 0.95)
    e = min(max(level, 0.0), 1.0)
    return 0.0 if e <= g else (e - g) / (1.0 - g)


def offset(prop, amount, gate, level, start, end, t):
    a = DEFAULT[prop] if amount is None else amount
    a = min(max(a, -LIMIT[prop]), LIMIT[prop])
    return a * gated(level, gate) * presence(start, end, t)


def kick_level(t):
    """A synthetic bass kick every 0.5 s: instant rise, 0.25 s decay."""
    ph = t % 0.5
    return math.exp(-ph / 0.09)


def emit_reference():
    print("# prop,amount,gate,level,start,end,t,offset  (amount null = default)")
    rows = [("zoom", None, 0.05, 1.0, 2.0, 8.0, 5.0), ("zoom", None, 0.05, 1.0, 2.0, 8.0, 2.125), ("zoom", 0.25, 0.25, 0.625, 2.0, 8.0, 4.0),
            ("zoom", -0.25, 0.05, 0.5, 2.0, 8.0, 7.9375), ("shake", None, 0.05, 0.75, 2.0, 8.0, 3.0), ("shake", 2.0, 0.05, 1.0, 2.0, 8.0, 5.0),
            ("zoom", 0.1, 0.05, 1.0, 2.0, 2.25, 2.125), ("zoom", 0.1, 0.05, 0.03125, 2.0, 8.0, 5.0), ("zoom", 0.1, 0.05, 1.0, 2.0, 8.0, 8.0)]
    for prop, amount, gate, level, s, e, t in rows:
        print('"%s,%s,%s,%s,%s,%s,%s,%.6f",' % (prop, "null" if amount is None else amount, gate, level, s, e, t, offset(prop, amount, gate, level, s, e, t)))


def plot(path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    fig, ax = plt.subplots(1, 2, figsize=(13, 4))
    ts = [i / 100 for i in range(0, 1100)]
    ax[0].plot(ts, [presence(2.0, 8.0, t) for t in ts], label="presence, window 2..8")
    ax[0].plot(ts, [presence(2.0, 2.3, t) for t in ts], label="presence, window 2..2.3 (ramp halves)")
    ax[0].set_title("window presence"); ax[0].legend(fontsize=8)
    ax[1].plot(ts, [1.0 + offset("zoom", 0.2, 0.05, kick_level(t), 2.0, 8.0, t) for t in ts], label="zoom 1 + 0.2 x kick")
    ax[1].plot(ts, [offset("shake", 0.5, 0.05, kick_level(t), 2.0, 8.0, t) for t in ts], label="shake 0.5 x kick")
    ax[1].set_title("a kick every 0.5 s in a window 2..8"); ax[1].legend(fontsize=8)
    fig.tight_layout(); fig.savefig(path, dpi=70); print("wrote", path)


if __name__ == "__main__":
    if "--emit-reference" in sys.argv:
        emit_reference()
    else:
        out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "35_camera.png")
        os.makedirs(os.path.dirname(out), exist_ok=True)
        plot(out)

#!/usr/bin/env python3
"""WP3.4 prototype: overlay transitions and continuous particle emitters.

Closed-form, seek-independent math (I2). The Kotlin port is `engine/OverlayTransitions.kt` and `engine/OverlayEmitters.kt`;
`app/src/test/.../OverlayTransitionTest.kt` pins the reference rows this script emits.

    python3 tools/acting_proto/transition_proto.py                 # plots to tools/acting_proto/out/34_transitions.png
    python3 tools/acting_proto/transition_proto.py --emit-reference  # rows to paste into the test

TRANSITIONS (p = (t - start) / duration, 0..1). A full-frame rectangle (canvas fractions, size 1 + 2*MARGIN so no seam shows):
  wipes: it slides in over COVER of the time, holds the frame covered for HOLD, slides out over the rest (quadratic ease-out in,
    quadratic ease-in out; the cubic eases crawl at both ends and made the frame look covered for half the time, seen in the plot).
  flash: opacity jumps up over FLASH_ATTACK, then falls as (1 - q)^3.
  fade_color: opacity ramps up with ease_in_out over COVER, holds 1 for HOLD, ramps down over the rest.
EMITTERS: particle k is born at k / rate (local time) and lives `life` seconds; position is the burst formula with age instead of
time. At most CAP_ALIVE alive per emitter (the newest), births stop at the layer's window end.
"""
import math
import sys

MARGIN = 0.01
SIZE = 1.0 + 2.0 * MARGIN
COVER = 0.4
HOLD = 0.2
FLASH_ATTACK = 0.12
CAP_ALIVE = 200
MIN_RATE, MAX_RATE, DEFAULT_RATE = 0.5, 60.0, 10.0
MIN_DUR, MAX_DUR, DEFAULT_DUR = 0.1, 3.0, 0.4
STYLES = ["wipe_left", "wipe_right", "wipe_up", "wipe_down", "flash", "fade_color"]


def ease_in_out(t): return 4 * t * t * t if t < 0.5 else 1.0 - (-2 * t + 2) ** 3 / 2


def wipe_offset(p):
    """Signed travel along the wipe axis: +SIZE entering side, 0 covered, -SIZE leaving side."""
    if p < COVER:
        u = p / COVER
        return SIZE * (1.0 - u) * (1.0 - u)        # quadratic ease-out: the edge decelerates into place
    if p < COVER + HOLD:
        return 0.0
    u = (p - COVER - HOLD) / (1.0 - COVER - HOLD)
    return -SIZE * u * u                           # quadratic ease-in: the edge accelerates away


def transition(style, p):
    """-> (centre x, centre y, opacity factor 0..1) of the full-frame rectangle."""
    p = min(max(p, 0.0), 1.0)
    if style == "wipe_left": return 0.5 + wipe_offset(p), 0.5, 1.0
    if style == "wipe_right": return 0.5 - wipe_offset(p), 0.5, 1.0
    if style == "wipe_up": return 0.5, 0.5 + wipe_offset(p), 1.0
    if style == "wipe_down": return 0.5, 0.5 - wipe_offset(p), 1.0
    if style == "flash":
        if p < FLASH_ATTACK: return 0.5, 0.5, p / FLASH_ATTACK
        q = (p - FLASH_ATTACK) / (1.0 - FLASH_ATTACK)
        return 0.5, 0.5, (1.0 - q) ** 3
    if style == "fade_color":
        if p < COVER: o = ease_in_out(p / COVER)
        elif p < COVER + HOLD: o = 1.0
        else: o = 1.0 - ease_in_out((p - COVER - HOLD) / (1.0 - COVER - HOLD))
        return 0.5, 0.5, o
    return None


def hash01(seed, salt):
    """Same function as OverlayResolver.hash01 (32-bit wraparound)."""
    m = 0xFFFFFFFF
    h = (seed * -0x61c8864f + salt * -0x7a143595) & m
    h ^= h >> 15
    h = (h * 0x2C1B3C6D) & m
    h ^= h >> 12
    h = (h * 0x297A2D39) & m
    h ^= h >> 15
    return (h >> 8) / 16777216.0


def java_hash(s):
    """String.hashCode() as a signed 32-bit int."""
    h = 0
    for ch in s:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h - (1 << 32) if h >= (1 << 31) else h


def alive_range(local_t, rate, life, window):
    """-> (kmin, kmax) inclusive, or None when nothing is alive."""
    if local_t < 0:
        return None
    k_last = math.ceil(window * rate) - 1
    kmax = min(math.floor(local_t * rate), k_last)
    kmin = max(0, math.ceil((local_t - life) * rate), kmax - (CAP_ALIVE - 1))
    return (kmin, kmax) if kmin <= kmax else None


def particle(seed, k, rate, local_t, x, y, speed, gravity, life, smin, smax, opacity):
    age = local_t - k / rate
    if age < 0 or age > life:
        return None
    ang = math.radians(hash01(seed, k * 3) * 360.0)
    sp = speed * (0.3 + hash01(seed, k * 3 + 1) * 0.7)
    size = smin + hash01(seed, k * 3 + 2) * (smax - smin)
    px = x + math.cos(ang) * sp * age
    py = y + math.sin(ang) * sp * age + 0.5 * gravity * age * age
    return k, px, py, (1.0 - age / life) * opacity, size


def emit_reference():
    print("# style,p,cx,cy,opacity")
    for style in STYLES:
        for p in (0.0, 0.0625, 0.25, 0.4375, 0.5, 0.5625, 0.75, 0.9375):
            cx, cy, o = transition(style, p)
            print(f'"{style},{p},{cx:.6f},{cy:.6f},{o:.6f}",')
    print("# id,rate,life,speed,gravity,window,t,count,kmin,kmax,x_first,y_first,op_first,x_last,y_last,op_last,r_last")
    for (pid, rate, life, speed, grav, window, t) in [("spark", 8.0, 1.0, 0.3, 0.0, 4.0, 0.5), ("spark", 8.0, 1.0, 0.3, 0.0, 4.0, 2.25),
                                                      ("ember", 16.0, 0.75, 0.2, -0.4, 2.0, 1.5), ("ember", 16.0, 0.75, 0.2, -0.4, 2.0, 2.5)]:
        seed = java_hash(pid)
        r = alive_range(t, rate, life, window)
        if r is None:
            print(f'"{pid},{rate},{life},{speed},{grav},{window},{t},0,-1,-1,0,0,0,0,0,0,0",')
            continue
        a = particle(seed, r[0], rate, t, 0.5, 0.5, speed, grav, life, 0.006, 0.016, 1.0)
        b = particle(seed, r[1], rate, t, 0.5, 0.5, speed, grav, life, 0.006, 0.016, 1.0)
        n = sum(1 for k in range(r[0], r[1] + 1) if particle(seed, k, rate, t, 0.5, 0.5, speed, grav, life, 0.006, 0.016, 1.0))
        print(f'"{pid},{rate},{life},{speed},{grav},{window},{t},{n},{r[0]},{r[1]},{a[1]:.6f},{a[2]:.6f},{a[3]:.6f},{b[1]:.6f},{b[2]:.6f},{b[3]:.6f},{b[4]:.6f}",')


def plot(path):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    fig, ax = plt.subplots(2, 2, figsize=(13, 8))
    ps = [i / 400 for i in range(401)]
    # 1: wipe centre and left/right edges
    cx = [transition("wipe_left", p)[0] for p in ps]
    ax[0][0].plot(ps, cx, label="centre x (wipe_left)")
    ax[0][0].plot(ps, [c - SIZE / 2 for c in cx], "--", label="left edge")
    ax[0][0].plot(ps, [c + SIZE / 2 for c in cx], "--", label="right edge")
    ax[0][0].axhspan(0, 1, color="#ddf", alpha=0.5)
    ax[0][0].axvspan(COVER, COVER + HOLD, color="#fdd", alpha=0.5)
    ax[0][0].set_title("wipe_left: frame (blue) covered while hold (red) lasts"); ax[0][0].legend(fontsize=8)
    # 2: opacity of flash and fade_color
    ax[0][1].plot(ps, [transition("flash", p)[2] for p in ps], label="flash")
    ax[0][1].plot(ps, [transition("fade_color", p)[2] for p in ps], label="fade_color")
    ax[0][1].set_title("opacity over the transition"); ax[0][1].legend(fontsize=8)
    # 3: alive count over time for three rates (cap shows)
    ts = [i / 40 for i in range(0, 241)]
    for rate, life in ((4, 1.0), (24, 1.0), (60, 5.0)):
        counts = []
        for t in ts:
            r = alive_range(t, rate, life, 4.0)
            counts.append(0 if r is None else r[1] - r[0] + 1)
        ax[1][0].plot(ts, counts, label=f"rate {rate}/s, life {life}s")
    ax[1][0].axvline(4.0, color="k", ls=":"); ax[1][0].axhline(CAP_ALIVE, color="r", ls=":")
    ax[1][0].set_title("alive count (window 4 s, cap 200)"); ax[1][0].legend(fontsize=8)
    # 4: positions at t=1.5 for a rising ember emitter
    seed = java_hash("ember")
    xs, ys, os_ = [], [], []
    for k in range(0, 40):
        q = particle(seed, k, 16.0, 1.5, 0.5, 0.7, 0.2, -0.4, 0.75, 0.006, 0.016, 1.0)
        if q: xs.append(q[1]); ys.append(q[2]); os_.append(q[3])
    ax[1][1].scatter(xs, ys, c=os_, cmap="viridis", s=40)
    ax[1][1].set_xlim(0, 1); ax[1][1].set_ylim(1, 0); ax[1][1].set_aspect("equal")
    ax[1][1].set_title("emitter at (0.5,0.7), speed 0.2, gravity -0.4, t=1.5 (colour = opacity)")
    fig.tight_layout(); fig.savefig(path, dpi=70)
    print("wrote", path)


if __name__ == "__main__":
    if "--emit-reference" in sys.argv:
        emit_reference()
    else:
        import os
        out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out", "34_transitions.png")
        os.makedirs(os.path.dirname(out), exist_ok=True)
        plot(out)

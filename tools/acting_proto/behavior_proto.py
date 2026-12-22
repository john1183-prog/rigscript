"""WP3.2 prototype: overlay behaviors (oscillate, orbit, drift, pulse, follow). Mirrors engine/OverlayBehavior.kt and the
follow part of OverlayResolver.followOffset; change both together.

A behavior is an ADDITIVE, closed-form offset on top of a layer's own position / scale / rotation / opacity, a pure
function of the time since the layer started (so it is scrub-safe: no history, no per-frame state).

python3 behavior_proto.py                    numeric checks + plots out/29_behaviors.png, out/30_follow.png
python3 behavior_proto.py --emit-reference   rows that OverlayBehaviorTest pins the Kotlin port to
"""
import math, sys, os

TAU = 2.0 * math.pi
MIN_PERIOD = 0.05
MAX_LAG = 5.0
MAX_FOLLOW_DEPTH = 8

# default period per type, default amount per (type, prop), clamp per (type, prop)
DEFAULT_PERIOD = {"oscillate": 2.0, "orbit": 4.0, "drift": 2.5, "pulse": 1.0}
OSC_DEFAULT_AMOUNT = {"x": 0.02, "y": 0.02, "scale": 0.1, "rotationDeg": 8.0, "opacity": 0.2}
OSC_LIMIT = {"x": 1.0, "y": 1.0, "scale": 2.0, "rotationDeg": 360.0, "opacity": 1.0}
PULSE_DEFAULT_AMOUNT = {"scale": 0.15, "opacity": 0.3}
PULSE_LIMIT = {"scale": 2.0, "opacity": 1.0}
ORBIT_DEFAULT = 0.05
DRIFT_DEFAULT = 0.02
FOLLOW_GAIN_LIMIT = 10.0


def java_hash(s):
    h = 0
    for ch in _utf16_units(s):
        h = (h * 31 + ch) & 0xFFFFFFFF
    return h - (1 << 32) if h >= (1 << 31) else h


def _utf16_units(s):
    b = s.encode("utf-16-le")
    return [b[i] | (b[i + 1] << 8) for i in range(0, len(b), 2)]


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


def finite(v, fallback=0.0):
    return v if (v == v and abs(v) != float("inf")) else fallback


def num(v, default):
    """A missing or non-finite number reads as the default (as in OverlayBehaviors.finite)."""
    return default if v is None else finite(v, default)


def clamp(v, lo, hi):
    return max(lo, min(hi, v))


def period_of(b, kind):
    return max(MIN_PERIOD, num(b.get("periodSec"), DEFAULT_PERIOD[kind]))


def cycle(t, period, phase):
    """Angle in [0, 2pi) of the repeating motion at t (seconds since the layer started)."""
    u = t / period + finite(phase)
    return TAU * (u - math.floor(u))


DRIFT_WEIGHTS = (0.55, 0.30, 0.15)      # sum 1, so |noise| <= 1 exactly
DRIFT_FREQ = (1.0, 2.13, 3.71)          # relative to the fundamental (1 / periodSec), each jittered +-10 % per layer


def noise(seed, axis, u):
    """Smooth, bounded wander in [-1, 1]: three seeded sines (never stops, unlike lattice value noise whose velocity is
    zero at every node and reads as glide-stop-glide). u = t / periodSec."""
    v = 0.0
    for k in range(3):
        salt = axis * 8 + k * 2
        f = DRIFT_FREQ[k] * (0.9 + 0.2 * hash01(seed, salt))
        ph = TAU * hash01(seed, salt + 1)
        v += DRIFT_WEIGHTS[k] * math.sin(TAU * f * u + ph)
    return v


def pulse_wave(theta):
    w = 0.5 - 0.5 * math.cos(theta)
    return w * w


def offsets(b, layer_id, t):
    """Offsets (dx, dy, dscale, drot, dopacity) of one non-follow behavior at t seconds since the layer started."""
    dx = dy = ds = dr = do = 0.0
    kind = b.get("type")
    t = max(0.0, t)
    if kind == "oscillate":
        prop = b.get("prop") or "y"
        if prop not in OSC_LIMIT:
            return (0.0,) * 5
        amt = clamp(num(b.get("amount"), OSC_DEFAULT_AMOUNT[prop]), -OSC_LIMIT[prop], OSC_LIMIT[prop])
        v = amt * math.sin(cycle(t, period_of(b, kind), b.get("phase", 0.0)))
        if prop == "x": dx = v
        elif prop == "y": dy = v
        elif prop == "scale": ds = v
        elif prop == "rotationDeg": dr = v
        else: do = v
    elif kind == "orbit":
        rx = clamp(num(b.get("amount"), ORBIT_DEFAULT), -1.0, 1.0)
        ry = clamp(num(b.get("amountY"), rx), -1.0, 1.0)
        th = cycle(t, period_of(b, kind), b.get("phase", 0.0))
        dx = rx * math.cos(th)
        dy = ry * math.sin(th) * (1.0 if b.get("clockwise", True) else -1.0)
    elif kind == "drift":
        ax = clamp(num(b.get("amount"), DRIFT_DEFAULT), -1.0, 1.0)
        ay = clamp(num(b.get("amountY"), ax), -1.0, 1.0)
        u = t / period_of(b, kind)
        seed = java_hash(layer_id)
        dx = ax * noise(seed, 0, u)
        dy = ay * noise(seed, 1, u)
    elif kind == "pulse":
        prop = b.get("prop") or "scale"
        if prop not in PULSE_LIMIT:
            return (0.0,) * 5
        amt = clamp(num(b.get("amount"), PULSE_DEFAULT_AMOUNT[prop]), -PULSE_LIMIT[prop], PULSE_LIMIT[prop])
        v = amt * pulse_wave(cycle(t, period_of(b, kind), b.get("phase", 0.0)))
        if prop == "scale": ds = v
        else: do = v
    return (dx, dy, ds, dr, do)


# ── a tiny layer model, enough to pin follow: static position, closed-form projectile, linear x/y keyframes ──────────

def base_pos(L, ts):
    if L.get("physics") == "projectile":
        return (L["x"] + L.get("vx", 0.0) * ts, L["y"] + L.get("vy", 0.0) * ts + 0.5 * L.get("g", 1.2) * ts * ts)
    return (L["x"], L["y"])


def anim_pos(L, ts, base):
    kfs = L.get("anim")
    if not kfs:
        return base
    win = max(0.001, L["end"] - L["start"])
    p = clamp(ts / win, 0.0, 1.0)
    pts = [(0.0, base[0], base[1])] if kfs[0][0] > 0 else []
    pts += list(kfs)
    if pts[-1][0] < 1.0:
        pts.append((1.0, pts[-1][1], pts[-1][2]))
    for k in range(len(pts) - 1):
        if p <= pts[k + 1][0] or k == len(pts) - 2:
            a, c = pts[k], pts[k + 1]
            dt = c[0] - a[0]
            f = 1.0 if dt <= 1e-5 else clamp((p - a[0]) / dt, 0.0, 1.0)
            return (a[1] + (c[1] - a[1]) * f, a[2] + (c[2] - a[2]) * f)
    return base


def position(layers, L, t_abs, depth=0):
    """Local x,y of layer L at absolute time t_abs, without its enter/exit offsets, with its behavior added."""
    ts = max(0.0, t_abs - L["start"])
    x, y = anim_pos(L, ts, base_pos(L, ts))
    b = L.get("behavior")
    if b:
        if b["type"] == "follow":
            fx, fy = follow_offset(layers, L, b, t_abs, depth)
            x += fx; y += fy
        else:
            o = offsets(b, L["id"], ts)
            x += o[0]; y += o[1]
    return (x, y)


def follow_offset(layers, L, b, t_abs, depth):
    if depth >= MAX_FOLLOW_DEPTH:
        return (0.0, 0.0)
    target = next((q for q in layers if q["id"] == b.get("target") and q is not L), None)
    if target is None or not b.get("target"):
        return (0.0, 0.0)
    gain = clamp(num(b.get("amount"), 1.0), -FOLLOW_GAIN_LIMIT, FOLLOW_GAIN_LIMIT)
    lag = clamp(num(b.get("lagSec"), 0.25), 0.0, MAX_LAG)
    tb = clamp(t_abs - lag, target["start"], target["end"])
    px, py = position(layers, target, tb, depth + 1)
    qx, qy = position(layers, target, target["start"], depth + 1)
    return (gain * (px - qx), gain * (py - qy))


# ── checks, plots, reference rows ───────────────────────────────────────────────────────────────────────────────────

CASES = [
    ("oscillate", {"type": "oscillate", "prop": "y", "amount": 0.03, "periodSec": 2.0, "phase": 0.0}),
    ("oscillate", {"type": "oscillate", "prop": "rotationDeg", "amount": 12.0, "periodSec": 1.5, "phase": 0.25}),
    ("oscillate", {"type": "oscillate", "prop": "scale", "periodSec": 0.75}),
    ("oscillate", {"type": "oscillate", "prop": "opacity", "amount": 0.3, "periodSec": 3.0, "phase": 0.5}),
    ("orbit", {"type": "orbit", "amount": 0.08, "periodSec": 4.0}),
    ("orbit", {"type": "orbit", "amount": 0.06, "amountY": 0.03, "periodSec": 2.5, "phase": 0.125, "clockwise": False}),
    ("drift", {"type": "drift", "amount": 0.02, "periodSec": 2.5}),
    ("drift", {"type": "drift", "amount": 0.05, "amountY": 0.01, "periodSec": 1.0}),
    ("pulse", {"type": "pulse", "prop": "scale", "amount": 0.2, "periodSec": 1.0}),
    ("pulse", {"type": "pulse", "prop": "opacity", "periodSec": 0.5, "phase": 0.75}),
]
CASE_IDS = ["a", "b", "k1", "pulse-id", "orb", "orb2", "drift-a", "d2", "heart", "glint"]
TIMES = [0.0, 0.125, 0.25, 0.390625, 0.75, 1.0, 1.609375, 2.5, 4.0, 7.3125]

FOLLOW_SCENE = [
    {"id": "lead", "start": 1.0, "end": 9.0, "x": 0.2, "y": 0.5, "physics": "projectile", "vx": 0.1, "vy": -0.05, "g": 0.3,
     "behavior": {"type": "oscillate", "prop": "y", "amount": 0.04, "periodSec": 1.5}},
    {"id": "tail", "start": 1.5, "end": 9.0, "x": 0.3, "y": 0.6, "behavior": {"type": "follow", "target": "lead", "lagSec": 0.5, "amount": 0.8}},
    {"id": "tail2", "start": 1.0, "end": 9.0, "x": 0.5, "y": 0.5, "behavior": {"type": "follow", "target": "tail", "lagSec": 0.25}},
    {"id": "sweep", "start": 0.0, "end": 6.0, "x": 0.1, "y": 0.4, "anim": [(1.0, 0.9, 0.4)],
     "behavior": {"type": "drift", "amount": 0.01, "periodSec": 1.5}},
    {"id": "chaser", "start": 0.5, "end": 6.0, "x": 0.1, "y": 0.7, "behavior": {"type": "follow", "target": "sweep", "lagSec": 1.0}},
]
FOLLOW_TIMES = [0.5, 1.0, 1.25, 2.0, 3.5, 4.75, 6.0, 8.0]


def chain(n):
    """n layers where L0 follows L1 follows ... L(n-1); L(n-1) moves by oscillating."""
    ls = []
    for i in range(n):
        beh = {"type": "follow", "target": "c%d" % (i + 1), "lagSec": 0.1} if i < n - 1 else {"type": "oscillate", "prop": "x", "amount": 0.1, "periodSec": 2.0}
        ls.append({"id": "c%d" % i, "start": 0.0, "end": 20.0, "x": 0.5, "y": 0.5, "behavior": beh})
    return ls


def checks():
    # starts at rest: oscillate / pulse offsets are 0 at phase 0, t 0
    assert offsets({"type": "oscillate", "prop": "y", "amount": 0.03}, "a", 0.0) == (0.0, 0.0, 0.0, 0.0, 0.0)
    assert offsets({"type": "pulse", "prop": "scale", "amount": 0.2}, "a", 0.0)[2] == 0.0
    # periodic
    for kind, b in CASES:
        if kind == "drift": continue
        p = period_of(b, kind)
        for t in (0.3, 1.1):
            a = offsets(b, "x", t); c = offsets(b, "x", t + 3 * p)
            assert all(abs(u - v) < 1e-9 for u, v in zip(a, c)), (kind, a, c)
    # orbit is an ellipse with the given radii
    b = {"type": "orbit", "amount": 0.08, "amountY": 0.03, "periodSec": 3.0}
    for t in [k * 0.07 for k in range(60)]:
        dx, dy = offsets(b, "o", t)[:2]
        assert abs((dx / 0.08) ** 2 + (dy / 0.03) ** 2 - 1) < 1e-9
    # orbit direction on screen (y down): clockwise moves down first, counter-clockwise moves up first
    assert offsets({"type": "orbit", "amount": 0.05, "periodSec": 4.0}, "o", 0.25)[1] > 0
    assert offsets({"type": "orbit", "amount": 0.05, "periodSec": 4.0, "clockwise": False}, "o", 0.25)[1] < 0
    # drift is bounded, smooth (no jump between neighbouring samples) and different per id
    mx = 0.0; prev = None; worst = 0.0
    for k in range(4000):
        dx, dy = offsets({"type": "drift", "amount": 0.02, "periodSec": 2.5}, "id-1", k * 0.01)[:2]
        mx = max(mx, abs(dx), abs(dy))
        if prev: worst = max(worst, abs(dx - prev[0]), abs(dy - prev[1]))
        prev = (dx, dy)
    assert mx <= 0.02 + 1e-12 and worst < 0.0015, (mx, worst)
    assert offsets({"type": "drift"}, "id-1", 3.3) != offsets({"type": "drift"}, "id-2", 3.3)
    assert offsets({"type": "drift"}, "id-1", 3.3) == offsets({"type": "drift"}, "id-1", 3.3)
    # pulse is one-sided and peaks at half a period
    for t in [k * 0.01 for k in range(100)]:
        assert 0.0 <= offsets({"type": "pulse", "prop": "scale", "amount": 0.2, "periodSec": 1.0}, "p", t)[2] <= 0.2 + 1e-12
    assert abs(offsets({"type": "pulse", "prop": "scale", "amount": 0.2, "periodSec": 1.0}, "p", 0.5)[2] - 0.2) < 1e-12
    # unknown prop / type do nothing; hostile numbers are clamped
    assert offsets({"type": "oscillate", "prop": "nope"}, "a", 1.0) == (0.0,) * 5
    assert offsets({"type": "wobble"}, "a", 1.0) == (0.0,) * 5
    assert abs(offsets({"type": "oscillate", "prop": "x", "amount": 1e9, "periodSec": 4.0}, "a", 1.0)[0]) <= 1.0
    assert abs(offsets({"type": "oscillate", "prop": "x", "amount": float("nan")}, "a", 0.5)[0] - 0.02) < 1e-12   # NaN reads as the default
    assert offsets({"type": "oscillate", "prop": "x", "amount": 0.1, "periodSec": 0.0}, "a", 1.0) == offsets({"type": "oscillate", "prop": "x", "amount": 0.1, "periodSec": MIN_PERIOD}, "a", 1.0)
    # follow: the follower reproduces the target's motion `lag` later, scaled by gain; before the target starts it rests
    L = FOLLOW_SCENE
    lead, tail = L[0], L[1]
    for t in (2.0, 3.5, 6.0):
        want = tuple(0.8 * (u - v) for u, v in zip(position(L, lead, t - 0.5, 1), position(L, lead, lead["start"], 1)))
        got = follow_offset(L, tail, tail["behavior"], t, 0)
        assert all(abs(u - v) < 1e-12 for u, v in zip(want, got))
    # before the target's own start (clamped) the follower rests
    assert follow_offset(L, tail, tail["behavior"], 1.5, 0) == (0.0, 0.0)
    # depth guard: 4 hops are followed (head -> c1 -> c2 -> c3 -> c4), a 5th is not; no unbounded recursion either
    assert abs(position(chain(9), chain(9)[0], 5.0)[0] - 0.5) > 1e-3
    for n in (10, 12, 40):
        assert position(chain(n), chain(n)[0], 5.0) == (0.5, 0.5), n
    # self / unknown / missing target = no offset
    own = {"id": "s", "start": 0.0, "end": 5.0, "x": 0.5, "y": 0.5, "behavior": {"type": "follow", "target": "s"}}
    assert position([own], own, 2.0) == (0.5, 0.5)
    own2 = {"id": "s", "start": 0.0, "end": 5.0, "x": 0.5, "y": 0.5, "behavior": {"type": "follow", "target": "zzz"}}
    assert position([own2], own2, 2.0) == (0.5, 0.5)
    # cycles terminate
    a = {"id": "a", "start": 0.0, "end": 5.0, "x": 0.4, "y": 0.5, "behavior": {"type": "follow", "target": "b"}}
    b2 = {"id": "b", "start": 0.0, "end": 5.0, "x": 0.6, "y": 0.5, "anim": [(1.0, 0.9, 0.5)], "behavior": {"type": "follow", "target": "a"}}
    position([a, b2], a, 3.0)
    print("checks ok")


def plot():
    import matplotlib; matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    os.makedirs("out", exist_ok=True)
    fig, ax = plt.subplots(2, 3, figsize=(13, 7))
    ts = [k * 0.01 for k in range(0, 800)]
    for lab, b, idx, sc in (("oscillate y (x100)", {"type": "oscillate", "prop": "y", "amount": 0.03, "periodSec": 2.0}, 1, 100),
                            ("oscillate rot (deg)", {"type": "oscillate", "prop": "rotationDeg", "amount": 12, "periodSec": 1.5}, 3, 1)):
        ax[0][0].plot(ts, [offsets(b, "a", t)[idx] * sc for t in ts], label=lab)
    ax[0][0].set_title("oscillate"); ax[0][0].legend()
    for amt, per in ((0.03, 1.0), (0.2, 1.0), (0.2, 0.5)):
        b = {"type": "pulse", "prop": "scale", "amount": amt, "periodSec": per}
        ax[0][1].plot(ts[:400], [offsets(b, "a", t)[2] for t in ts[:400]], label="amt %s per %s" % (amt, per))
    ax[0][1].set_title("pulse (scale offset)"); ax[0][1].legend()
    for cw, n in ((True, 130), (False, 90)):
        b = {"type": "orbit", "amount": 0.08, "amountY": 0.05, "periodSec": 4.0, "clockwise": cw}
        pts = [offsets(b, "a", t)[:2] for t in ts[:n]]
        ax[0][2].plot([p[0] for p in pts], [p[1] for p in pts], label=("cw first 1.3 s" if cw else "ccw first 0.9 s"))
    ax[0][2].invert_yaxis(); ax[0][2].set_aspect("equal"); ax[0][2].set_title("orbit (screen y down)"); ax[0][2].legend()
    for i in ("alpha", "beta", "gamma"):
        pts = [offsets({"type": "drift", "amount": 0.02, "periodSec": 2.5}, i, t * 0.02)[:2] for t in range(1000)]
        ax[1][0].plot([p[0] for p in pts], [p[1] for p in pts], lw=0.8, label=i)
    ax[1][0].set_title("drift path, 20 s, three ids"); ax[1][0].invert_yaxis(); ax[1][0].legend()
    for per in (0.6, 2.5, 6.0):
        ax[1][1].plot(ts, [offsets({"type": "drift", "amount": 0.02, "periodSec": per}, "alpha", t)[0] for t in ts], lw=0.9, label="period %s" % per)
    ax[1][1].set_title("drift x(t) vs period"); ax[1][1].legend()
    for ph in (0, 0.25, 0.5):
        b = {"type": "oscillate", "prop": "x", "amount": 0.02, "periodSec": 2.0, "phase": ph}
        ax[1][2].plot(ts[:400], [offsets(b, "a", t)[0] for t in ts[:400]], label="phase %s" % ph)
    ax[1][2].set_title("phase"); ax[1][2].legend()
    fig.tight_layout(); fig.savefig("out/29_behaviors.png", dpi=75)

    fig, ax = plt.subplots(1, 3, figsize=(14, 4.5))
    L = FOLLOW_SCENE
    ts2 = [k * 0.02 for k in range(450)]
    for lay, col in ((L[0], "C0"), (L[1], "C1"), (L[2], "C2")):
        pts = [position(L, lay, t) for t in ts2 if lay["start"] <= t <= lay["end"]]
        ax[0].plot([p[0] for p in pts], [p[1] for p in pts], col, label=lay["id"])
    ax[0].invert_yaxis(); ax[0].legend(); ax[0].set_title("lead -> tail (lag .5, gain .8) -> tail2 (lag .25)")
    for lay, col in ((L[3], "C3"), (L[4], "C4")):
        pts = [(t, position(L, lay, t)[0]) for t in ts2 if lay["start"] <= t <= lay["end"]]
        ax[1].plot([p[0] for p in pts], [p[1] for p in pts], col, label=lay["id"])
    ax[1].legend(); ax[1].set_title("x(t): sweep and chaser (lag 1 s)")
    for n, col in ((3, "C0"), (6, "C1"), (9, "C2")):
        ch = chain(n)
        ax[2].plot(ts2, [position(ch, ch[0], t)[0] for t in ts2], col, label="chain of %d" % n)
    ax[2].legend(); ax[2].set_title("head of a chain: guard stops after 8 hops")
    fig.tight_layout(); fig.savefig("out/30_follow.png", dpi=75)


def emit():
    print("// id,type,prop,amount,amountY,periodSec,phase,clockwise,t,dx,dy,dScale,dRot,dOpacity   (amount etc. 'null' = default)")
    for (kind, b), lid in zip(CASES, CASE_IDS):
        for t in TIMES:
            o = offsets(b, lid, t)
            f = lambda v: "null" if v is None else repr(v)
            print('"%s,%s,%s,%s,%s,%s,%s,%s,%r,%.7f,%.7f,%.7f,%.7f,%.7f",' % (
                lid, kind, b.get("prop") or "null", f(b.get("amount")), f(b.get("amountY")), f(b.get("periodSec")),
                b.get("phase", 0.0), str(b.get("clockwise", True)).lower(), t, *o))
    print("// FOLLOW id,t,x,y  (FOLLOW_SCENE in the test)")
    for L in FOLLOW_SCENE:
        for t in FOLLOW_TIMES:
            if t < L["start"] or t >= L["end"]: continue
            x, y = position(FOLLOW_SCENE, L, t)
            print('"%s,%r,%.7f,%.7f",' % (L["id"], t, x, y))
    print("// CHAIN n,t,x  (chain(n) in the test; head layer c0)")
    for n in (3, 5, 9, 10):
        ch = chain(n)
        for t in (1.0, 2.75, 5.0):
            print('"%d,%r,%.7f",' % (n, t, position(ch, ch[0], t)[0]))


if __name__ == "__main__":
    if "--emit-reference" in sys.argv:
        emit()
    else:
        checks(); plot()

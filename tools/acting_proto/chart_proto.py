#!/usr/bin/env python3
"""WP3.6 prototype: counters (textMode "counter") and bar charts (type "chart").

Closed-form, seek-independent math (I2). Kotlin ports: `engine/OverlayCounters.kt` (number formats and the counter value) and
`engine/OverlayCharts.kt` (chart geometry); `app/src/test/.../OverlayChartTest.kt` pins the reference rows this script emits.

    python3 tools/acting_proto/chart_proto.py                   # plot to tools/acting_proto/out/36_chart.png
    python3 tools/acting_proto/chart_proto.py --emit-reference  # rows to paste into the test

COUNTER: value = from + (to - from) * ease(p). p = t / duration with t quantized DOWN to 1/15 s (so a text layer rasterizes at most
15 new strings per second on GLES, whose overlay text cache holds 200), and exactly 1 once t >= duration (the final string never
changes again). The ease is the layer's enterEase (default ease_out = 1 - (1-p)^3).
FORMATS (integer arithmetic on the rounded value so Kotlin and Python agree on ties; rounding is half up on the magnitude):
  int "1235", comma "1,234,567", dec1 "12.3", dec2 "12.35", percent "42%", compact "1.2K" / "3.4M" / "5.6B" (".0" dropped).
CHART: N <= 12 bars in a W x H box centred at (x, y); slot = W / N, bar width 0.6 slot; bar i has height H * v_i / max(v) * g_i with
g_i = ease(clamp((t - i * stagger) / duration)); bars grow from the baseline y + H/2. Labels sit under the baseline and value labels
ride above the bar tops (fading in with g_i), so a value label is a STATIC string (no per-frame text churn).
"""
import math
import os
import sys

QUANT_HZ = 15.0


def ease_out(p): return 1.0 - (1.0 - p) ** 3
def ease_in_out(p): return 4 * p ** 3 if p < 0.5 else 1.0 - (-2 * p + 2) ** 3 / 2
def linear(p): return p
EASES = {"ease_out": ease_out, "ease_in_out": ease_in_out, "linear": linear}


def rnd(x): return int(math.floor(x + 0.5))


def group(n):
    s = str(n)
    out = []
    while len(s) > 3:
        out.insert(0, s[-3:]); s = s[:-3]
    out.insert(0, s)
    return ",".join(out)


def fmt(kind, v):
    """The number as text; a negative value keeps its minus only when the rounded text is not all zeros (no "-0.0")."""
    body = fmt_abs(kind, abs(v))
    return "-" + body if v < 0 and any(c in "123456789" for c in body) else body


def fmt_abs(kind, a):
    sign = ""
    if kind == "comma": return sign + group(rnd(a))
    if kind == "dec1":
        q = rnd(a * 10); return f"{sign}{q // 10}.{q % 10}"
    if kind == "dec2":
        q = rnd(a * 100); return f"{sign}{q // 100}.{q % 100:02d}"
    if kind == "percent": return f"{sign}{rnd(a)}%"
    if kind == "compact":
        unit, suf = 1.0, ""
        for u, s in ((1e9, "B"), (1e6, "M"), (1e3, "K")):
            if a >= u: unit, suf = u, s; break
        if suf == "": return sign + str(rnd(a))
        q = rnd(a / unit * 10)
        if q >= 10000 and suf != "B":
            unit, suf = unit * 1000, {"K": "M", "M": "B"}[suf]; q = rnd(a / unit * 10)
        return f"{sign}{q // 10}" + (f".{q % 10}" if q % 10 else "") + suf
    return sign + str(rnd(a))  # int and unknown


def counter_value(frm, to, dur, ease, t):
    if t <= 0: return frm
    if t >= dur: return to
    tq = math.floor(t * QUANT_HZ) / QUANT_HZ
    return frm + (to - frm) * EASES[ease](tq / dur)


def growth(t, i, stagger, dur, ease="ease_out"):
    p = (t - i * stagger) / dur
    return EASES[ease](min(1.0, max(0.0, p)))


def plot():
    import matplotlib; matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.patches import Rectangle
    fig, ax = plt.subplots(1, 3, figsize=(15, 4.2))
    ts = [k / 240 for k in range(0, 721)]
    ax[0].plot(ts, [counter_value(0, 1200000, 2.0, "ease_out", t) for t in ts], drawstyle="steps-post", label="quantized 15 Hz")
    ax[0].plot(ts, [1200000 * ease_out(min(1, t / 2.0)) for t in ts], "--", lw=0.8, label="continuous")
    ax[0].set_title("counter 0 to 1.2M, 2 s, ease_out"); ax[0].legend()
    for i in range(5): ax[1].plot(ts, [growth(t, i, 0.15, 0.5) for t in ts], label=f"bar {i}")
    ax[1].set_title("bar growth, stagger 0.15 s, 0.5 s"); ax[1].legend()
    vals, labels = [3, 7, 5, 9, 4], ["A", "B", "C", "D", "E"]
    W, H, cx, cy, t = 0.7, 0.4, 0.5, 0.5, 0.75
    slot = W / len(vals); base = cy + H / 2
    for i, v in enumerate(vals):
        g = growth(t, i, 0.15, 0.5); h = H * v / max(vals) * g
        ax[2].add_patch(Rectangle((cx - W / 2 + slot * (i + 0.5) - slot * 0.3, base - h), slot * 0.6, h, color="tab:blue"))
        ax[2].text(cx - W / 2 + slot * (i + 0.5), base + 0.04, labels[i], ha="center", va="center")
        ax[2].text(cx - W / 2 + slot * (i + 0.5), base - h - 0.04, str(v), ha="center", va="center", alpha=g)
    ax[2].plot([cx - W / 2, cx + W / 2], [base, base], "k", lw=1)
    ax[2].set_xlim(0, 1); ax[2].set_ylim(1, 0); ax[2].set_aspect(0.56); ax[2].set_title("chart layout at t = 0.75 (y down)")
    os.makedirs("tools/acting_proto/out", exist_ok=True)
    fig.tight_layout(); fig.savefig("tools/acting_proto/out/36_chart.png", dpi=80)


def emit_reference():
    for kind, v in [("int", 1234.5), ("int", 0.49), ("comma", 1234567), ("comma", 999.5), ("dec1", 12.25), ("dec1", 0.04), ("dec2", 12.345),
                    ("percent", 41.5), ("compact", 999), ("compact", 1234), ("compact", 999950), ("compact", 3400000), ("compact", 5.6e9),
                    ("compact", -1500), ("dec1", -0.04), ("int", -2.5)]:
        print(f'FMT|{kind}|{v}|{fmt(kind, v)}')
    for t in (0.0, 0.25, 0.5, 1.0, 1.5, 2.0, 3.0):
        print(f"COUNT|0|1200000|2.0|ease_out|{t}|{counter_value(0, 1200000, 2.0, 'ease_out', t)!r}")
    for t, i in ((0.0, 0), (0.25, 0), (0.5, 1), (0.75, 2), (1.0, 3), (2.0, 4)):
        print(f"GROW|{t}|{i}|0.125|0.5|{growth(t, i, 0.125, 0.5)!r}")


if __name__ == "__main__":
    emit_reference() if "--emit-reference" in sys.argv else plot()

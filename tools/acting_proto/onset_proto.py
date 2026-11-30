"""WP3.3 prototype: the onset detector over the stored amplitude envelope. Mirrors engine/OnsetDetector.kt; change both together.

Onsets are SUGGESTIONS for the prompt pack (WP4.2): where the narration has a beat, so the AI can name a marker there. They never
drive visuals (A4: Direction comes only from the script).

Algorithm (all in plain loops so the Kotlin port is line for line):
  1. smooth the envelope with a centred 3-frame mean (edges clamped);
  2. energy flux = half-wave rectified first difference of the smoothed envelope;
  3. smooth the flux with the same 3-frame mean;
  4. threshold = mean + 1.4 * population standard deviation of the flux over the whole envelope;
  5. candidates = local maxima (strictly above the left neighbour, not below the right one) above the threshold and above FLOOR;
  6. keep the strongest first, dropping any candidate closer than ceil(MIN_GAP_SEC * fps - 1e-6) frames to a kept one (ties: the earlier frame wins);
  7. the onset time is (frame - 1) / fps, clamped at 0: the flux peak sits one frame after the rise started.

python3 onset_proto.py                    numeric checks + plot out/31_onsets.png
python3 onset_proto.py --emit-reference   the rows that OnsetDetectorTest pins the Kotlin port to
"""
import math, sys, os

FPS = 30
SMOOTH_RADIUS = 1          # centred 3-frame mean
THRESHOLD_SIGMAS = 1.4
MIN_GAP_SEC = 0.22
FLOOR = 0.004              # absolute floor of the smoothed flux (an envelope step of 0.012 per frame)


def smooth3(x):
    n = len(x)
    out = [0.0] * n
    for i in range(n):
        a = x[max(0, i - SMOOTH_RADIUS)]
        b = x[i]
        c = x[min(n - 1, i + SMOOTH_RADIUS)]
        out[i] = (a + b + c) / 3.0
    return out


def flux_of(env):
    s = smooth3([v if math.isfinite(v) else 0.0 for v in env])
    f = [0.0] * len(s)
    for i in range(1, len(s)):
        d = s[i] - s[i - 1]
        f[i] = d if d > 0.0 else 0.0
    return smooth3(f)


def detect(env, fps=FPS):
    """Returns (onsets [(time, strength)], flux, threshold)."""
    n = len(env)
    if n < 3 or fps <= 0:
        return [], [0.0] * n, 0.0
    g = flux_of(env)
    mean = sum(g) / n
    var = sum((v - mean) ** 2 for v in g) / n
    thr = mean + THRESHOLD_SIGMAS * math.sqrt(var)
    cands = []
    for i in range(1, n - 1):
        if g[i] > g[i - 1] and g[i] >= g[i + 1] and g[i] > thr and g[i] > FLOOR:
            cands.append(i)
    cands.sort(key=lambda i: (-g[i], i))
    gap = max(1, int(math.ceil(MIN_GAP_SEC * fps - 1e-6)))
    kept = []
    for i in cands:
        if all(abs(i - k) >= gap for k in kept):
            kept.append(i)
    kept.sort()
    return [(max(0, i - 1) / fps, g[i]) for i in kept], g, thr


# ── synthetic envelopes (the Kotlin test builds the same ones) ──────────────────────────────────────────────────────────

def bursts(seconds, starts, peak=0.8, rise=0.1, tau=0.35, fps=FPS):
    """Each burst rises linearly to `peak` over `rise` s from its start, then decays exponentially with time constant `tau` s; the sum is clamped to 1."""
    n = int(seconds * fps)
    out = [0.0] * n
    for i in range(n):
        t = i / fps
        v = 0.0
        for s in starts:
            if t < s:
                continue
            u = t - s
            v += peak * (u / rise) if u < rise else peak * math.exp(-(u - rise) / tau)
        out[i] = min(1.0, v)
    return out


def speech_like(seconds, fps=FPS):
    """TestEnvelopes.speechLike: syllables at 4.2 Hz inside 1.9 s words with an exactly silent 0.5 s pause."""
    n = int(seconds * fps)
    out = [0.0] * n
    for i in range(n):
        t = i / fps
        if (t % 2.4) >= 1.9:
            continue
        syl = max(0.0, math.sin(2.0 * math.pi * 4.2 * t)) ** 1.5
        out[i] = min(1.0, max(0.0, 0.15 + 0.7 * syl))
    return out


def words_with_pauses(seconds, fps=FPS):
    """Four words of different loudness with slow syllable ripple, pauses between: the realistic case (word starts are the beats)."""
    spec = [(0.5, 1.3, 0.55), (2.0, 3.2, 0.75), (3.9, 4.6, 0.45), (5.2, 7.0, 0.85)]
    n = int(seconds * fps)
    out = [0.0] * n
    for i in range(n):
        t = i / fps
        for a, b, loud in spec:
            if a <= t < b:
                ripple = 0.75 + 0.25 * math.sin(2.0 * math.pi * 3.0 * (t - a))
                edge = min(1.0, (t - a) / 0.08, (b - t) / 0.12)
                out[i] = max(out[i], loud * ripple * edge)
    return out


BURST_STARTS = [1.0, 2.5, 4.0, 4.1, 6.0, 7.2]
WORD_STARTS = [0.5, 2.0, 3.9, 5.2]


def main():
    checks = []

    def check(label, ok, detail=""):
        checks.append(ok)
        print(("PASS " if ok else "FAIL ") + label + (("  " + detail) if detail else ""))

    # silence and a constant level have no onsets
    check("silence: none", detect([0.0] * 300)[0] == [])
    check("constant level: none", detect([0.5] * 300)[0] == [])
    check("too short: none", detect([0.0, 1.0])[0] == [])

    # clean bursts: one onset per burst start (4.0 and 4.1 are closer than the minimum gap: one of them)
    env = bursts(9.0, BURST_STARTS)
    on, g, thr = detect(env)
    times = [t for t, _ in on]
    print("bursts   onsets:", ["%.2f" % t for t in times], " threshold %.4f" % thr)
    expected = [1.0, 2.5, 4.0, 6.0, 7.2]
    check("bursts: five onsets", len(times) == 5, str(len(times)))
    check("bursts: each within 0.1 s of a burst start", all(min(abs(t - s) for s in BURST_STARTS) <= 0.1 for t in times))
    check("bursts: gaps at least the minimum", all(b - a >= MIN_GAP_SEC - 1e-9 for a, b in zip(times, times[1:])))

    # words with pauses: every word start is found, and the four STRONGEST onsets are the word starts (the 3 Hz ripple inside a word
    # also gives weaker onsets: this is syllable-level onset detection, the prompt pack takes the strongest ones)
    env2 = words_with_pauses(8.0)
    on2, g2, thr2 = detect(env2)
    t2 = [t for t, _ in on2]
    print("words    onsets:", ["%.2f" % t for t in t2], " threshold %.4f" % thr2)
    check("words: every word start has an onset within 0.12 s", all(any(abs(t - s) <= 0.12 for t in t2) for s in WORD_STARTS))
    top4 = [t for t, _ in sorted(on2, key=lambda o: -o[1])[:4]]
    check("words: the four strongest onsets are the word starts", all(min(abs(t - s) for s in WORD_STARTS) <= 0.12 for t in top4) and
          len({round(min(WORD_STARTS, key=lambda s: abs(t - s)), 3) for t in top4}) == 4, str(["%.2f" % t for t in sorted(top4)]))

    # the speech-like test envelope: gaps hold, and it is deterministic
    env3 = speech_like(12.0)
    on3, g3, thr3 = detect(env3)
    t3 = [t for t, _ in on3]
    print("speech   onsets:", ["%.2f" % t for t in t3], " threshold %.4f" % thr3)
    check("speech-like: gaps at least the minimum", all(b - a >= MIN_GAP_SEC - 1e-9 for a, b in zip(t3, t3[1:])))
    check("speech-like: some onsets", len(t3) >= 4, str(len(t3)))
    check("deterministic", detect(env3)[0] == on3)

    # margin: no candidate sits within 1 percent of the threshold, so float32 in Kotlin cannot flip a decision
    for label, gg, th in (("bursts", g, thr), ("words", g2, thr2), ("speech", g3, thr3)):
        near = [i for i in range(1, len(gg) - 1) if gg[i] > gg[i - 1] and gg[i] >= gg[i + 1] and abs(gg[i] - th) < 0.01 * th]
        check("margin %s: no peak within 1%% of the threshold" % label, not near, str(near[:3]))

    if "--emit-reference" in sys.argv:
        print("\n// reference rows for OnsetDetectorTest (frame index of the onset, strength)")
        for label, e in (("bursts", env), ("words", env2)):
            o, _, th = detect(e)
            print(label, "threshold %.6f" % th)
            for t, s in o:
                print("    %.6ff to %.6ff," % (t, s))
        return

    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    fig, axes = plt.subplots(3, 1, figsize=(11, 8.5))
    for ax, (title, e, o, gg, th, truth) in zip(axes, (
            ("bursts at 1.0 2.5 4.0 4.1 6.0 7.2 s (4.0 and 4.1 are closer than the gap: one onset)", env, on, g, thr, BURST_STARTS),
            ("four words with pauses (the strongest onsets are the word starts; the ripple gives weaker ones)", env2, on2, g2, thr2, WORD_STARTS),
            ("TestEnvelopes.speechLike (syllables every 0.238 s)", env3, on3, g3, thr3, []))):
        ts = [i / FPS for i in range(len(e))]
        ax.plot(ts, e, color="#4477aa", label="envelope")
        ax.plot(ts, [v * 4 for v in gg], color="#cc6677", label="flux x4")
        ax.axhline(th * 4, color="#cc6677", ls=":", label="threshold x4")
        for s in truth:
            ax.axvline(s, color="#999999", lw=0.8)
        for t, _ in o:
            ax.axvline(t, color="#117733", lw=1.6)
        ax.set_title(title, fontsize=9); ax.set_xlim(0, ts[-1]); ax.legend(loc="upper right", fontsize=7)
    fig.tight_layout()
    os.makedirs("out", exist_ok=True)
    fig.savefig("out/31_onsets.png", dpi=75)
    print("wrote out/31_onsets.png")
    sys.exit(0 if all(checks) else 1)


if __name__ == "__main__":
    main()

"""WP3.7 prototype: audio-reactive overlays. Mirrors engine/BandAnalyzer.kt, BandTrack.kt and AudioReact.kt; change both together.

DIRECTION (A4): the AI opts in per layer (`audioReact`); the engine only supplies the loudness the AI cannot hear.

Pipeline (plain loops where the Kotlin port needs them):
  1. analysis: mono PCM, Hann window of N = 1024 samples centred on frame i at sample round(i * sr / 60); frame count
     floor(duration * 60) + 1. Per frame: |FFT|, then band amplitude = sqrt(sum |X_k|^2 over the band's bins) * 2 / sum(window)
     for bass 20-250 Hz, mid 250-2000 Hz, treble 2000-8000 Hz (bins k with lo <= k * sr / N < hi), and `all` = Hann-weighted RMS.
  2. normalization: per band, p95 of its raw frames (sorted index floor(0.95 * n)) maps to 1.0, clamped to 0..1. A band is
     SILENT (scale 0, all zeros) when its p95 is below max(1e-4, 0.02 * p95 of `all`), so a bass-only file does not get its
     window leakage in the other bands blown up to full scale.
  3. smoothing: three attack/release one-pole followers per band (tight 40/90 ms, medium 80/200 ms, slow 150/400 ms) over the
     normalized frames, a = 1 - exp(-dt / tau), tau = attack while rising else release, state 0 before the first frame. Found by
     LOOKING at plot 32: a follower never reaches a short kick's peak (medium peaks at about 0.5, slow at 0.4), so `amount` would
     never mean the swing the author wrote. Each smoothed variant is therefore re-scaled so ITS OWN p95 is 1.0 (clamped to 0..1):
     `amount` is the swing at a typical peak, whatever the preset. A variant that is all zeros stays zero.
  4. sampling: linear between frames, 0 beyond the last frame (interpolating towards 0 over one frame), so a query is O(1).
  5. reaction: r = 0 below the gate, else (e - gate) / (1 - gate) (continuous at the gate); offset = amount * r * presence;
     presence = min(enter/exit opacity multiplier, scale multiplier) so a layer never pops in through its reaction.
     A glowRadius reaction on a TEXT layer is quantized: r -> round(r * K) / K, K = 8, so at most 9 glow radii exist per layer
     (the GLES text cache key contains the radius, and one raster per radius is the cost).

python3 react_proto.py                   numeric checks + plots out/32_bands.png, out/33_react.png
python3 react_proto.py --emit-reference  the rows that BandAnalyzerTest / AudioReactTest pin the Kotlin port to
python3 react_proto.py --wav out.wav     the synthetic show signal (kick, voice, hi-hat) as a WAV, for tools/contact/run.sh --wav
"""
import math, sys, os

FPS = 60
N = 1024
HALF = N // 2
BANDS = ["all", "bass", "mid", "treble"]
BAND_HZ = {"bass": (20.0, 250.0), "mid": (250.0, 2000.0), "treble": (2000.0, 8000.0)}
ABS_FLOOR = 1e-4
REL_FLOOR = 0.02
PERCENTILE = 0.95
PRESETS = {"tight": (40.0, 90.0), "medium": (80.0, 200.0), "slow": (150.0, 400.0)}
PRESET_NAMES = ["tight", "medium", "slow"]
GATE_DEFAULT = 0.05
GATE_MAX = 0.95
GLOW_LEVELS = 8

HANN = [0.5 - 0.5 * math.cos(2.0 * math.pi * n / N) for n in range(N)]
W_SUM = sum(HANN)
W2_SUM = sum(w * w for w in HANN)


# ---- FFT -------------------------------------------------------------------------------------------------------------
def fft(re, im):
    """In-place iterative radix-2 FFT, n a power of two (the same loops as BandAnalyzer.fft)."""
    n = len(re)
    j = 0
    for i in range(1, n):
        bit = n >> 1
        while j & bit:
            j ^= bit
            bit >>= 1
        j ^= bit
        if i < j:
            re[i], re[j] = re[j], re[i]
            im[i], im[j] = im[j], im[i]
    length = 2
    while length <= n:
        ang = -2.0 * math.pi / length
        wr, wi = math.cos(ang), math.sin(ang)
        half = length // 2
        for start in range(0, n, length):
            cr, ci = 1.0, 0.0
            for k in range(half):
                a = start + k
                b = a + half
                tr = re[b] * cr - im[b] * ci
                ti = re[b] * ci + im[b] * cr
                re[b] = re[a] - tr
                im[b] = im[a] - ti
                re[a] += tr
                im[a] += ti
                cr, ci = cr * wr - ci * wi, cr * wi + ci * wr
        length <<= 1


def naive_dft(x):
    n = len(x)
    out = []
    for k in range(n):
        sr_ = si = 0.0
        for t in range(n):
            a = -2.0 * math.pi * k * t / n
            sr_ += x[t] * math.cos(a)
            si += x[t] * math.sin(a)
        out.append((sr_, si))
    return out


def band_bins(sr):
    """(first bin, one past the last bin) per band: k with lo <= k * sr / N < hi, k in 1..N/2."""
    out = {}
    for name, (lo, hi) in BAND_HZ.items():
        k0 = max(1, int(math.ceil(lo * N / sr)))
        k1 = min(HALF + 1, int(math.ceil(hi * N / sr)))
        out[name] = (k0, max(k0, k1))
    return out


def frame_count(num_samples, sr):
    if num_samples <= 0 or sr <= 0:
        return 0
    return int(math.floor(num_samples / sr * FPS)) + 1


def frame_center(i, sr):
    return int(math.floor(i * sr / FPS + 0.5))


def frame_raw(x, sr, i, bins):
    """[all, bass, mid, treble] raw amplitudes of frame i (x any indexable of samples, out of range = 0)."""
    start = frame_center(i, sr) - HALF
    re = [0.0] * N
    im = [0.0] * N
    wx2 = 0.0
    for n in range(N):
        p = start + n
        v = x[p] if 0 <= p < len(x) else 0.0
        re[n] = v * HANN[n]
        wx2 += (v * HANN[n]) * (v * HANN[n])
    fft(re, im)
    out = [math.sqrt(wx2 / W2_SUM)]
    for name in ("bass", "mid", "treble"):
        k0, k1 = bins[name]
        e = 0.0
        for k in range(k0, k1):
            e += re[k] * re[k] + im[k] * im[k]
        out.append(math.sqrt(e) * 2.0 / W_SUM)
    return out


def analyze_pure(x, sr, frames=None):
    n = frame_count(len(x), sr) if frames is None else frames
    bins = band_bins(sr)
    raw = [[0.0] * n for _ in BANDS]
    for i in range(n):
        f = frame_raw(x, sr, i, bins)
        for b in range(4):
            raw[b][i] = f[b]
    return raw


def analyze_numpy(x, sr):
    """Same numbers with numpy (for the long plot signal); verified against analyze_pure in the checks."""
    import numpy as np
    x = np.asarray(x, dtype=np.float64)
    n = frame_count(len(x), sr)
    bins = band_bins(sr)
    w = np.array(HANN)
    pad = np.concatenate([np.zeros(HALF + 1), x, np.zeros(N + HALF + 1)])
    raw = np.zeros((4, n))
    for i in range(n):
        s = frame_center(i, sr) - HALF + HALF + 1
        fr = pad[s:s + N] * w
        spec = np.fft.rfft(fr)
        p = spec.real ** 2 + spec.imag ** 2
        raw[0, i] = math.sqrt(float(np.sum(fr * fr)) / W2_SUM)
        for b, name in enumerate(("bass", "mid", "treble"), start=1):
            k0, k1 = bins[name]
            raw[b, i] = math.sqrt(float(np.sum(p[k0:k1]))) * 2.0 / W_SUM
    return raw.tolist()


def percentile95(v):
    if not v:
        return 0.0
    s = sorted(v)
    return s[min(len(s) - 1, int(math.floor(PERCENTILE * len(s))))]


def normalize(raw):
    """Returns (normalized [4][n], scales [4]); a silent band has scale 0."""
    p = [percentile95(r) for r in raw]
    floor_all = max(ABS_FLOOR, REL_FLOOR * p[0])
    scales = []
    for b in range(4):
        floor = ABS_FLOOR if b == 0 else floor_all
        scales.append(1.0 / p[b] if p[b] >= floor else 0.0)
    norm = [[min(1.0, max(0.0, v * scales[b])) for v in raw[b]] for b in range(4)]
    return norm, scales


def smooth(x, attack_ms, release_ms):
    dt = 1.0 / FPS
    aa = 1.0 - math.exp(-dt / (attack_ms / 1000.0))
    ar = 1.0 - math.exp(-dt / (release_ms / 1000.0))
    y = 0.0
    out = [0.0] * len(x)
    for i, v in enumerate(x):
        y = y + (aa if v > y else ar) * (v - y)
        out[i] = y
    return out


def variants(norm):
    """[band][preset] smoothed frames, each re-scaled so its own p95 is 1 (zeros stay zeros)."""
    out = []
    for b in range(4):
        row = []
        for pn in PRESET_NAMES:
            y = smooth(norm[b], *PRESETS[pn])
            p = percentile95(y)
            k = 1.0 / p if p >= 1e-6 else 0.0
            row.append([min(1.0, v * k) for v in y])
        out.append(row)
    return out


def sample(y, t):
    """Linear between frames; beyond the last frame it falls to 0 over one frame; before 0 it reads frame 0."""
    n = len(y)
    if n == 0 or not math.isfinite(t):
        return 0.0
    idx = t * FPS
    if idx <= 0.0:
        return y[0]
    i0 = int(math.floor(idx))
    if i0 >= n:
        return 0.0
    frac = idx - i0
    a = y[i0]
    b = y[i0 + 1] if i0 + 1 < n else 0.0
    return a + (b - a) * frac


def reaction(e, gate, amount, presence=1.0, quantize=0):
    g = gate if (gate is not None and math.isfinite(gate)) else GATE_DEFAULT
    g = min(GATE_MAX, max(0.0, g))
    r = 0.0 if e <= g else (e - g) / (1.0 - g)
    if quantize > 0:
        r = math.floor(r * quantize + 0.5) / quantize
    return amount * r * presence


# ---- synthetic audio -------------------------------------------------------------------------------------------------
def tone_signal(sr, seconds):
    """Three tones with raised-cosine amplitude envelopes: pinned between Python and Kotlin (no random numbers)."""
    n = int(sr * seconds)
    out = [0.0] * n
    for i in range(n):
        t = i / sr
        a1 = 0.5 - 0.5 * math.cos(2.0 * math.pi * 1.0 * t)
        a2 = 0.5 - 0.5 * math.cos(2.0 * math.pi * 1.7 * t)
        a3 = 0.5 - 0.5 * math.cos(2.0 * math.pi * 2.3 * t)
        out[i] = (0.5 * math.sin(2.0 * math.pi * 100.0 * t) * a1 + 0.3 * math.sin(2.0 * math.pi * 1000.0 * t) * a2
                  + 0.2 * math.sin(2.0 * math.pi * 4000.0 * t) * a3)
    return out


def show_signal(sr=22050, seconds=12.0):
    """A kick on every half second (bass), a voice in words (mid) with an 's' at the end of some words (treble), hi-hats
    (treble). Deterministic (a small LCG for the noise)."""
    import numpy as np
    n = int(sr * seconds)
    t = np.arange(n) / sr
    x = np.zeros(n)
    state = 12345

    def noise(count):
        nonlocal state
        out = np.zeros(count)
        for i in range(count):
            state = (state * 1103515245 + 12345) & 0x7FFFFFFF
            out[i] = state / 0x3FFFFFFF - 1.0
        return out

    for k in range(int(seconds / 0.5)):          # kicks
        s = int(k * 0.5 * sr)
        m = min(int(0.18 * sr), n - s)
        tt = np.arange(m) / sr
        f = 50.0 + 70.0 * np.exp(-tt * 25.0)
        x[s:s + m] += 0.6 * np.sin(2 * np.pi * np.cumsum(f) / sr) * np.exp(-tt * 18.0)
    words = [(1.0, 3), (1.7, 2), (2.4, 4), (3.4, 2), (5.2, 3), (6.1, 2), (6.8, 3), (8.2, 4), (9.1, 2), (9.8, 3), (10.6, 2)]
    for w0, syl in words:                        # voiced syllables with a formant-ish spectrum
        for sy in range(syl):
            s0 = w0 + sy * 0.19
            s = int(s0 * sr)
            m = min(int(0.17 * sr), n - s)
            if m <= 0:
                continue
            tt = np.arange(m) / sr
            env = np.sin(np.pi * tt / 0.17) ** 2
            f0 = 125.0 + 12.0 * sy
            v = np.zeros(m)
            for h in range(1, 18):
                g = math.exp(-((h * f0 - 850.0) / 700.0) ** 2) + 0.15 * math.exp(-((h * f0 - 2500.0) / 900.0) ** 2)
                v += g * np.sin(2 * np.pi * h * f0 * tt)
            x[s:s + m] += 0.09 * env * v
        if syl >= 3:                             # a sibilant at the end of the longer words
            s = int((w0 + syl * 0.19) * sr)
            m = min(int(0.09 * sr), n - s)
            if m > 0:
                nz = noise(m)
                hp = nz - np.concatenate([[0.0], nz[:-1]])
                x[s:s + m] += 0.12 * hp * np.sin(np.pi * np.arange(m) / m) ** 2
    for k in range(int(seconds / 0.25)):         # hi-hats between the kicks
        if k % 2 == 1:
            s = int(k * 0.25 * sr)
            m = min(int(0.035 * sr), n - s)
            nz = noise(m)
            hp = nz - np.concatenate([[0.0], nz[:-1]])
            x[s:s + m] += 0.10 * hp * np.exp(-np.arange(m) / sr * 80.0)
    return x


# ---- checks ----------------------------------------------------------------------------------------------------------
def check(label, ok, detail=""):
    print(("PASS  " if ok else "FAIL  ") + label + (("  " + detail) if detail else ""))
    return ok


def run_checks():
    ok = True
    # 1. FFT = naive DFT = numpy
    import numpy as np
    xs = [math.sin(0.37 * n) + 0.5 * math.cos(1.9 * n) + (n % 7) / 7.0 for n in range(64)]
    re, im = xs[:], [0.0] * 64
    fft(re, im)
    ref = naive_dft(xs)
    d = max(max(abs(re[k] - ref[k][0]), abs(im[k] - ref[k][1])) for k in range(64))
    ok &= check("fft equals the naive DFT (64 points)", d < 1e-9, "max diff %.2e" % d)
    xs = [math.sin(0.011 * n * n % 6.28) for n in range(N)]
    re, im = xs[:], [0.0] * N
    fft(re, im)
    npf = np.fft.fft(xs)
    d = max(max(abs(re[k] - npf[k].real), abs(im[k] - npf[k].imag)) for k in range(N))
    ok &= check("fft equals numpy (1024 points)", d < 1e-9, "max diff %.2e" % d)

    # 2. tones land in their bands, at three sample rates
    for sr in (16000, 44100, 48000):
        for hz, want in ((100.0, 1), (1000.0, 2), (4000.0, 3)):
            if hz >= sr / 2:
                continue
            x = [0.5 * math.sin(2 * math.pi * hz * n / sr) for n in range(sr // 2)]
            raw = analyze_pure(x, sr, frames=8)
            mid = 4
            lv = [raw[b][mid] for b in (1, 2, 3)]
            top = lv.index(max(lv)) + 1
            ok &= check("%d Hz tone at %d Hz lands in %s" % (hz, sr, BANDS[want]), top == want and max(lv) > 20 * sorted(lv)[1],
                        "levels bass %.4f mid %.4f treble %.4f" % tuple(lv))

    # 3. pure python frames equal numpy frames
    sr = 44100
    x = tone_signal(sr, 2.0)
    pure = analyze_pure(x, sr)
    fast = analyze_numpy(x, sr)
    d = max(abs(pure[b][i] - fast[b][i]) for b in range(4) for i in range(len(pure[0])))
    ok &= check("pure python analysis equals the numpy analysis", d < 1e-9, "frames %d, max diff %.2e" % (len(pure[0]), d))

    # 4. normalization bounds, p95 -> 1, silent bands
    norm, scales = normalize(pure)
    ok &= check("normalized values are in 0..1", all(0.0 <= v <= 1.0 for r in norm for v in r))
    ok &= check("p95 maps to 1", all(abs(percentile95(norm[b]) - 1.0) < 1e-9 for b in range(4)), "scales %s" % ["%.3f" % s for s in scales])
    bass_only = [0.5 * math.sin(2 * math.pi * 100.0 * n / sr) for n in range(sr)]
    nb, sc = normalize(analyze_pure(bass_only, sr, frames=30))
    ok &= check("a pure bass tone leaves mid and treble silent (scale 0), not blown up", sc[2] == 0.0 and sc[3] == 0.0 and max(nb[2]) == 0.0,
                "scales %s" % ["%.3g" % s for s in sc])
    sil, sc0 = normalize([[0.0] * 10 for _ in range(4)])
    ok &= check("silence stays 0 everywhere", all(v == 0.0 for r in sil for v in r) and sc0 == [0.0] * 4)

    # 5. smoothing presets are ordered
    step = [0.0] * 20 + [1.0] * 60 + [0.0] * 60
    t63_up = {}
    t37_down = {}
    for name in PRESET_NAMES:
        y = smooth(step, *PRESETS[name])
        t63_up[name] = next(i for i in range(20, 80) if y[i] >= 0.632) - 20
        t37_down[name] = next(i for i in range(80, 140) if y[i] <= 0.368) - 80
    ok &= check("rise time: tight < medium < slow", t63_up["tight"] < t63_up["medium"] < t63_up["slow"], str(t63_up) + " frames to 63 %")
    ok &= check("fall time: tight < medium < slow", t37_down["tight"] < t37_down["medium"] < t37_down["slow"], str(t37_down) + " frames to 37 %")
    ok &= check("every preset attacks faster than it releases", all(PRESETS[n][0] < PRESETS[n][1] for n in PRESET_NAMES))

    # 6. sampling is continuous and falls to zero after the end
    var = variants(norm)
    ok &= check("every smoothed variant has its own p95 at 1.0 and stays in 0..1",
                all(abs(percentile95(var[b][p]) - 1.0) < 1e-9 and all(0.0 <= v <= 1.0 for v in var[b][p]) for b in range(4) for p in range(3)))
    zv = variants([[0.0] * 30 for _ in range(4)])
    ok &= check("a silent band stays zero through the variants", all(v == 0.0 for b in zv for p in b for v in p))
    y = var[1][1]
    jump = max(abs(sample(y, k / 6000.0) - sample(y, (k + 1) / 6000.0)) for k in range(0, 6000 + 60))
    ok &= check("sampling is continuous (max step over 1/6000 s)", jump < 0.02, "max step %.4f" % jump)
    ok &= check("sampling beyond the end is 0, exact at a frame", sample(y, 5.0) == 0.0 and sample(y, 7 / 60.0) == y[7])

    # 7. gate and amount: continuous, zero below the gate, full at 1
    pts = [reaction(e / 1000.0, 0.2, 1.0) for e in range(1001)]
    ok &= check("reaction is 0 up to the gate, 1 at full level, monotone", pts[200] == 0.0 and abs(pts[1000] - 1.0) < 1e-12 and all(pts[i] <= pts[i + 1] + 1e-12 for i in range(1000)))
    ok &= check("reaction is continuous at the gate", abs(reaction(0.2001, 0.2, 1.0) - reaction(0.2, 0.2, 1.0)) < 2e-3)
    ok &= check("a NaN gate reads as the default and a gate of 5 as 0.95", reaction(0.5, float("nan"), 1.0) == reaction(0.5, GATE_DEFAULT, 1.0) and reaction(0.99, 5.0, 1.0) > 0.0)

    # 8. quantization: at most K+1 distinct values, error at most half a step
    vals = {reaction(e / 2000.0, 0.05, 0.03, 1.0, GLOW_LEVELS) for e in range(2001)}
    ok &= check("glowRadius quantization gives at most %d radii" % (GLOW_LEVELS + 1), len(vals) <= GLOW_LEVELS + 1, "%d distinct" % len(vals))
    err = max(abs(reaction(e / 2000.0, 0.05, 0.03, 1.0, GLOW_LEVELS) - reaction(e / 2000.0, 0.05, 0.03, 1.0)) for e in range(2001))
    ok &= check("quantization error at most half a step", err <= 0.03 / GLOW_LEVELS / 2 + 1e-12, "max error %.5f of 0.03" % err)
    return ok


# ---- plots -----------------------------------------------------------------------------------------------------------
def plots():
    import numpy as np
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    os.makedirs(os.path.join(os.path.dirname(os.path.abspath(__file__)), "out"), exist_ok=True)
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out")
    sr = 22050
    x = show_signal(sr, 12.0)
    raw = analyze_numpy(x, sr)
    norm, scales = normalize(raw)
    n = len(norm[0])
    t = np.arange(n) / FPS

    fig, ax = plt.subplots(6, 1, figsize=(12, 13), sharex=True)
    ax[0].plot(np.arange(len(x)) / sr, x, lw=0.4, color="#444")
    ax[0].set_title("synthetic audio: kick every 0.5 s (bass), voice in words (mid), 's' and hi-hats (treble)")
    colors = ["#222", "#c0392b", "#27ae60", "#2980b9"]
    for b in range(4):
        ax[1].plot(t, norm[b], color=colors[b], lw=1.0, label="%s (scale %.2f)" % (BANDS[b], scales[b]))
    ax[1].legend(loc="upper right", ncol=4, fontsize=8)
    ax[1].set_title("normalized bands (p95 = 1)")
    var = variants(norm)
    for b, name in ((1, "bass"), (2, "mid"), (3, "treble")):
        a = ax[1 + b]
        a.plot(t, norm[b], color="#bbb", lw=0.8, label="normalized")
        for pi, (pn, c) in enumerate((("tight", "#e67e22"), ("medium", "#8e44ad"), ("slow", "#16a085"))):
            a.plot(t, var[b][pi], color=c, lw=1.3, label=pn)
        a.set_title("%s: the three smoothing presets (each re-scaled to its own p95)" % name)
        a.legend(loc="upper right", ncol=4, fontsize=8)
    ax[5].plot(t, var[1][1], color="#c0392b", lw=1.2, label="bass, medium")
    ax[5].plot(t, var[2][1], color="#27ae60", lw=1.2, label="mid, medium")
    ax[5].legend(loc="upper right", fontsize=8)
    ax[5].set_title("what two layers would read at the same time (bass pulse vs voice swell)")
    ax[5].set_xlabel("seconds")
    fig.tight_layout()
    fig.savefig(os.path.join(out, "32_bands.png"), dpi=70)
    plt.close(fig)

    # reaction curves and the glow quantization
    fig, ax = plt.subplots(3, 1, figsize=(12, 11))
    e = np.linspace(0, 1, 401)
    for g in (0.0, 0.05, 0.2, 0.5):
        ax[0].plot(e, [reaction(v, g, 1.0) for v in e], label="gate %.2f" % g)
    ax[0].set_title("level (x) to reaction (y) for amount 1: zero below the gate, continuous, 1 at full level")
    ax[0].legend()
    voice = var[2][1]
    tt = np.arange(0, 12, 1 / 240.0)
    lv = [sample(voice, v) for v in tt]
    cont = [0.02 + reaction(v, 0.05, 0.04) for v in lv]
    ax[1].plot(tt, cont, color="#999", lw=1.0, label="continuous glowRadius")
    for k, c in ((4, "#e67e22"), (8, "#c0392b"), (16, "#2980b9")):
        ax[1].plot(tt, [0.02 + reaction(v, 0.05, 0.04, 1.0, k) for v in lv], color=c, lw=1.1, label="K = %d (%d radii at most)" % (k, k + 1), drawstyle="steps-post")
    ax[1].set_xlim(0.8, 4.2)
    ax[1].set_title("glowRadius (fraction of min dimension) over a voice: continuous vs quantized, medium smoothing")
    ax[1].legend(fontsize=8)
    steps = [abs(reaction(i / 1000.0, 0.05, 0.04, 1.0, 8) - reaction((i + 1) / 1000.0, 0.05, 0.04, 1.0, 8)) for i in range(1000)]
    px = 0.04 / 8 * 1080
    ax[2].plot(np.arange(len(lv)) / 240.0, [reaction(v, 0.05, 0.04, 1.0, 8) * 1080 for v in lv], color="#c0392b", lw=1.0)
    ax[2].set_xlim(0.8, 4.2)
    ax[2].set_title("the same, K = 8, in pixels on a 1080 px short side: one step is %.1f px (swing 0 to %.0f px)" % (px, 0.04 * 1080))
    ax[2].set_xlabel("seconds")
    fig.tight_layout()
    fig.savefig(os.path.join(out, "33_react.png"), dpi=70)
    plt.close(fig)
    return len([v for v in {round(reaction(v, 0.05, 0.04, 1.0, 8), 9) for v in lv}])


def emit_reference():
    sr = 44100
    x = tone_signal(sr, 2.0)
    raw = analyze_pure(x, sr)
    norm, scales = normalize(raw)
    n = len(raw[0])
    print("// sr %d, 2.0 s of tone_signal, frames %d" % (sr, n))
    print("SCALES|" + ",".join("%.9g" % s for s in scales))
    for i in (0, 5, 17, 30, 59, 60, 91, 119):
        print("RAW|%d|" % i + ",".join("%.9g" % raw[b][i] for b in range(4)))
    var = variants(norm)
    for pi, pn in enumerate(PRESET_NAMES):
        for b in range(4):
            y = var[b][pi]
            for i in (3, 10, 40, 70, 100):
                print("SMOOTH|%s|%d|%d|%.9g" % (pn, b, i, y[i]))
    y = var[1][1]
    for t in (0.0, 0.0083, 0.5, 1.2345, 1.9, 1.99, 2.0, 2.1):
        print("SAMPLE|medium|1|%.4f|%.9g" % (t, sample(y, t)))
    for e in (0.0, 0.04, 0.05, 0.2, 0.5, 0.77, 1.0):
        for gate in (0.05, 0.3):
            print("REACT|%.2f|%.2f|0.2|%.9g|%.9g" % (e, gate, reaction(e, gate, 0.2), reaction(e, gate, 0.03, 0.5, GLOW_LEVELS)))


def write_wav(path, seconds=12.0, sr=22050):
    """The deterministic show signal as a 16-bit mono WAV, for `tools/contact/run.sh --wav` (not committed: 0.5 MB per 12 s)."""
    import wave
    import numpy as np
    x = show_signal(sr, seconds)
    pcm = (np.clip(x, -1.0, 1.0) * 32767.0).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sr)
        w.writeframes(pcm.tobytes())


if __name__ == "__main__":
    if "--wav" in sys.argv:
        write_wav(sys.argv[sys.argv.index("--wav") + 1])
        print("wrote", sys.argv[sys.argv.index("--wav") + 1])
    elif "--emit-reference" in sys.argv:
        emit_reference()
    else:
        good = run_checks()
        distinct = plots()
        print("plots written (out/32_bands.png, out/33_react.png); distinct glow radii over the show signal: %d" % distinct)
        print("ALL CHECKS PASS" if good else "SOME CHECKS FAILED")
        sys.exit(0 if good else 1)

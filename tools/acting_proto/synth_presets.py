"""Fits the 14 preset recipes to the built-in WAV files they replace (L4.3). Voices (pitch and timing) are chosen
from a pitch track of each original; their gains are solved by non-negative least squares on STFT magnitudes, so a
pair of linear decays stands in for an exponential one. Renders with the twin in synth_proto.py. Writes the Kotlin
table and out/synth_presets.png. The originals are read from git (the commit before they were removed).
  python3 tools/acting_proto/synth_presets.py [--write]"""
import io, os, subprocess, sys, wave
import numpy as np
from scipy.optimize import nnls
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from synth_proto import voice

SR = 44100
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
ORIGINALS = "c817cce"   # last commit with app/src/main/assets/sfx


def original(name):
    raw = subprocess.check_output(["git", "-C", ROOT, "show", "%s:app/src/main/assets/sfx/%s.wav" % (ORIGINALS, name)])
    w = wave.open(io.BytesIO(raw))
    x = np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(float) / 32768
    return x.reshape(-1, w.getnchannels()).mean(1)


def V(note, dur, adsr=None, at=0.0, to=None, wave_="sine", filt=None, hz=2000.0, q=0.707):
    return dict(wave=wave_, note=note, at=at, dur=dur, adsr=adsr or (0.0002, dur, 0.0, 0.0001), to=to, filt=filt, hz=hz, q=q)


def decays(freq, durs, at=0.0, to=None, **kw):
    """One percussive voice per decay length; a slide keeps the same rate in every one of them."""
    longest = max(durs)
    return [V(freq, d, at=at, to=None if to is None else round(freq + (to - freq) * d / longest), **kw) for d in durs]


def flat(freq, at, dur, to=None, **kw):
    return V(freq, dur, (0.0008, 0.001, 1.0, 0.0008), at=at, to=to, **kw)


def fall(freq, at, dur, to=None, **kw):
    """From full to nothing across the note."""
    return V(freq, dur, (0.0008, dur, 0.0, 0.0001), at=at, to=to, **kw)


def rise(freq, at, dur, to=None, **kw):
    return V(freq, dur, (dur, 0.0001, 1.0, 0.0008), at=at, to=to, **kw)


def notes(spec):
    """(freq, start, end) steps: each gets a steady, a falling and a rising voice for the fit to mix."""
    out = []
    for f, a, b in spec:
        d = round(b - a, 4)
        out += [V(f, d, (0.0012, 0.001, 1.0, 0.0012), at=a), V(f, d, (0.0012, d, 0.0, 0.0001), at=a), V(f, d, (d, 0.0001, 1.0, 0.0012), at=a)]
    return out


def noise(dur, filt, hz, q=0.707, at=0.0):
    return V(440, dur, at=at, wave_="noise", filt=filt, hz=hz, q=q)


P = {}
P["bong"] = sum([decays(f, (0.012, 0.03, 0.065, 0.12), **{}) for f in (232,)], []) + decays(152, (0.02, 0.05)) + decays(312, (0.02, 0.05))
P["click"] = sum([decays(f, (0.004, 0.012)) for f in (152, 251, 487, 881, 1080, 1391, 2096, 4042)], []) \
    + [noise(d, "high", h) for d in (0.006, 0.014, 0.035) for h in (2500, 8000)] + [noise(0.008, "low", 1500)]
P["tick"] = sum([decays(f, (0.003, 0.009)) for f in (803, 1600, 2400, 3200, 4000, 4800, 5600, 7200, 9600)], []) \
    + [noise(d, "high", 9000) for d in (0.006, 0.014)]
P["select"] = sum([decays(f, (0.008, 0.02, 0.045)) for f in (469, 563, 1971, 2320, 2874, 3422, 4386, 5303)], []) \
    + [noise(0.012, "high", 6000), noise(0.04, "band", 2500, 1.0)]
P["pluck"] = sum([decays(f, (0.012, 0.03, 0.072)) for f in (440, 880, 1320, 1760, 2640, 3520, 6160)], []) \
    + [noise(d, "high", 5000) for d in (0.01, 0.038)]
P["glitch"] = [noise(d, f, h) for d in (0.006, 0.01) for f, h in (("low", 900), ("band", 2800), ("high", 6000))] \
    + [V(f, d, (0.0002, d, 0.0, 0.0001), wave_=w) for f, d, w in ((100, 0.0245, "sine"), (40, 0.022, "square"), (40, 0.022, "sine"))]
P["drop"] = decays(1095, (0.012, 0.035, 0.066), to=10100) + [noise(0.01, "band", 2000)]
P["error"] = []
for at, to in ((0.0, None), (0.059, 1.24)):
    for f in (1251, 1876, 2503, 3756, 5629, 7505):
        ds = (0.014, 0.038, 0.07) if to is None else (0.016, 0.04, 0.095)
        P["error"] += decays(f, ds, at=at, to=None if to is None or f > 5000 else round(f * to))
    P["error"] += [noise(0.012, "high", 9000, at=at)]
P["toggle"] = sum([[fall(f, 0.0, d) for d in (0.035, 0.065, 0.1)] + [flat(f, 0.0, 0.02)] for f in (1406, 2812, 4218, 5624, 7030, 8436)], [])
P["switch"] = sum([decays(f, (0.006, 0.018)) for f in (3620, 4579, 4847, 10054)], []) \
    + sum([decays(f, (0.008, 0.026), at=0.104) for f in (3660, 4065, 4332, 4598, 8677)], []) \
    + [noise(0.006, "high", 5000), noise(0.007, "high", 5000, at=0.104)]
P["confirm"] = notes([(392, 0.0, 0.022), (392, 0.022, 0.066), (587.33, 0.066, 0.132), (783.99, 0.132, 0.198),
                      (1174.66, 0.198, 0.264), (1567.98, 0.264, 0.295)])
P["question"] = notes([(1567.98, 0.0, 0.1), (1479.98, 0.1, 0.17), (1479.98, 0.17, 0.2), (1318.51, 0.2, 0.215),
                       (1318.51, 0.215, 0.3), (783.99, 0.3, 0.375), (739.99, 0.375, 0.45), (659.26, 0.45, 0.5)])
# open and close: a fit undershoots on fast sweeps (the STFT bins move), so their levels come from the measured
# envelope instead: (time, level) with three partials over a little noise.
def swept(points):
    out = []
    for (a, f, x), (b, g, y) in zip(points, points[1:]):
        d = round(b - a, 4)
        for p, w in ((1, 0.41), (2, 0.22), (3, 0.15)):
            if max(f, g) * p >= 19000:
                continue
            steady, moving = min(x, y) * w, abs(x - y) * w
            if steady > 0.004:
                out.append(dict(flat(f * p, a, d, to=g * p), gain=round(steady, 3)))
            if moving > 0.004:
                edge = fall if x > y else rise
                out.append(dict(edge(f * p, a, d, to=g * p), gain=round(moving, 3)))
        out.append(dict(noise(d, "high", 3000, at=a), adsr=(0.001, 0.001, 1.0, 0.001), gain=round(0.037 * (x + y), 3)))
    return out


FIXED = {"close": swept([(0.0, 14700, 1.0), (0.07, 8000, 0.62), (0.147, 4400, 0.0)]),
         "open": swept([(0.0, 4400, 0.0), (0.077, 8000, 0.62), (0.147, 14700, 1.0)])}


def render(v, index, gain=1.0):
    return voice(v["wave"], v["note"], v["dur"], v["adsr"], gain, f1=v["to"], filt=v["filt"], hz=v["hz"], q=v["q"], seed=1, index=index)


def mags(x):
    out = []
    for n, hop, weight in ((128, 64, 1.0), (512, 128, 0.6), (2048, 512, 0.35)):
        p = np.pad(x, (n // 2, n))
        win = np.hanning(n)
        f = np.stack([np.abs(np.fft.rfft(p[s:s + n] * win)) for s in range(0, len(x) + n // 2, hop)])
        out.append(f.ravel() * weight / np.sqrt(n))
    return np.concatenate(out)


def place(y, at, total):
    z = np.zeros(total)
    s = int(at * SR)
    z[s:s + len(y)] = y[:max(0, total - s)]
    return z


def fit(name):
    x = original(name)
    if name in FIXED:
        x, voices = x, FIXED[name]
        y = sum(place(render(v, i, v["gain"]), v["at"], len(x) + 64) for i, v in enumerate(voices))[:len(x)]
        A0, A1 = mags(x), mags(y)
        return x, y, voices, np.linalg.norm(A0 - A1) / np.linalg.norm(A0)
    nz = np.nonzero(np.abs(x) > 0.004)[0]
    total = max(int(nz[-1]) + 1, max(int(v["at"] * SR) + int(v["dur"] * SR) for v in P[name]))
    x = np.pad(x, (0, max(0, total - len(x))))[:total]
    cand = P[name]
    A = np.stack([mags(place(render(v, i), v["at"], total)) for i, v in enumerate(cand)], 1)
    g, _ = nnls(A, mags(x), maxiter=20000)
    keep = [(v, gi) for v, gi in zip(cand, g) if gi >= 0.008]
    # the noise of a voice depends on its index, so the final list is rendered as the app renders it
    y = sum(place(render(v, i, round(float(gi), 3)), v["at"], total) for i, (v, gi) in enumerate(keep))
    scale = np.abs(x).max() / max(np.abs(y).max(), 1e-9)
    scale = min(scale, 1.25) if scale > 1 else max(scale, 0.8)
    voices = [dict(v, gain=round(float(gi) * scale, 3)) for v, gi in keep]
    y = y * scale
    A0, A1 = mags(x), mags(y)
    err = np.linalg.norm(A0 - A1) / np.linalg.norm(A0)
    return x, y, voices, err


def num(v):
    s = ("%.6f" % v).rstrip("0")
    return s + "0" if s.endswith(".") else s


def kotlin(presets):
    lines = ["package com.example.engine.audio", "",
             "/**", " * The sounds every project can name without defining them (L4.3): they replace the 14 bundled WAV files. A project's",
             " * imported clip or own recipe of the same id wins. GENERATED by tools/acting_proto/synth_presets.py: change it there.", " */",
             "object SynthPresets {"]
    for name, (voices, total) in presets.items():
        lines.append("    private fun %s() = SynthRecipe(\"%s\", voices = listOf(" % (name + "Preset", name))
        rows = []
        for v in voices:
            args = ["\"%s\"" % v["wave"], "\"%s\"" % num(v["note"]).removesuffix(".0"), num(v["at"]), num(v["dur"]),
                    "listOf(%s)" % ", ".join(num(a) for a in v["adsr"]), num(v["gain"])]
            extra = ""
            if v["to"] is not None:
                extra += ", slideTo = \"%s\"" % num(v["to"]).removesuffix(".0")
            if v["filt"]:
                extra += ", filter = SynthFilter(\"%s\", %s, %s)" % (v["filt"], num(v["hz"]), num(v["q"]))
            rows.append("        v(%s%s)" % (", ".join(args), extra))
        lines.append(",\n".join(rows))
        lines.append("    ))")
    lines += ["",
              "    private fun v(", "        wave: String, note: String, at: Double, dur: Double, adsr: List<Double>, gain: Double,",
              "        slideTo: String? = null, filter: SynthFilter? = null",
              "    ) = SynthVoice(wave, note, at, dur, adsr, gain, slideTo = slideTo, filter = filter)", "",
              "    val ALL: List<SynthRecipe> by lazy {",
              "        listOf(%s)" % ", ".join(n + "Preset()" for n in presets), "    }", "",
              "    val IDS: List<String> = listOf(%s)" % ", ".join("\"%s\"" % n for n in presets), "}", ""]
    return "\n".join(lines)


def main():
    order = ["click", "confirm", "error", "glitch", "drop", "tick", "toggle", "bong", "switch", "pluck", "question", "select", "open", "close"]
    presets = {}
    fig, ax = plt.subplots(len(order), 4, figsize=(15, 1.7 * len(order)))
    for r, name in enumerate(order):
        x, y, voices, err = fit(name)
        presets[name] = (voices, len(x))
        cen = lambda s: (lambda S, f: (f * S).sum() / S.sum())(np.abs(np.fft.rfft(s, 1 << 16)) ** 2, np.fft.rfftfreq(1 << 16, 1 / SR))
        rms = lambda s: np.sqrt((s ** 2).mean())
        print("%-9s voices %2d  spectral error %.2f  peak %.2f/%.2f  rms %.3f/%.3f  centroid %5d/%5d" %
              (name, len(voices), err, np.abs(x).max(), np.abs(y).max(), rms(x), rms(y), cen(x), cen(y)))
        for k, s in enumerate((x, y)):
            t = np.arange(len(s)) / SR
            ax[r][2 * k].plot(t, s, lw=0.4); ax[r][2 * k].set_ylim(-1, 1); ax[r][2 * k].set_title(name + (" preset" if k else " original"), fontsize=8)
            ax[r][2 * k + 1].specgram(s + 1e-6, NFFT=256, Fs=SR, noverlap=224, vmin=-110, vmax=-20); ax[r][2 * k + 1].set_ylim(0, 16000)
    plt.tight_layout()
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out"); os.makedirs(out, exist_ok=True)
    plt.savefig(os.path.join(out, "synth_presets.png"), dpi=75)
    if "--write" in sys.argv:
        with open(os.path.join(ROOT, "app/src/main/java/com/example/engine/audio/SynthPresets.kt"), "w") as f:
            f.write(kotlin(presets))


main()

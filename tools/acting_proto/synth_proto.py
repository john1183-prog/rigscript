"""L4.0 experiment: one small synth primitive (oscillator, ADSR, one-pole filters, note pattern, seeded noise) rendering
three cue recipes. Prints render speed and writes waveform and spectrogram plots to tools/acting_proto/out/.
This is a prototype, not product code; numpy and matplotlib only."""
import os, time
import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

SR = 44100

def osc(kind, freq, rng):
    phase = np.cumsum(freq) / SR
    if kind == "sine": return np.sin(2 * np.pi * phase)
    if kind == "triangle": return 4 * np.abs(phase - np.floor(phase + 0.5)) - 1
    if kind == "saw": return 2 * (phase - np.floor(phase + 0.5))
    if kind == "square":  # PolyBLEP: rounds the two edges over one sample each, which keeps the folded harmonics down
        t = phase % 1; dt = freq / SR
        def blep(u):
            out = np.zeros_like(u); a = u < dt; b = u > 1 - dt
            x = u[a] / dt[a]; out[a] = x + x - x * x - 1
            x = (u[b] - 1) / dt[b]; out[b] = x * x + x + x + 1
            return out
        return np.where(t < 0.5, 1.0, -1.0) + blep(t) - blep((t + 0.5) % 1)
    return rng.uniform(-1, 1, len(freq))

def adsr(n, a, d, s, r):
    t = np.arange(n) / SR
    env = np.interp(t, [0, a, a + d], [0, 1, s])
    end = n / SR
    return env * np.clip((end - t) / max(r, 1e-4), 0, 1)

def lowpass(x, cutoff, q=0.707):
    """Trapezoidal state-variable low-pass, 12 dB per octave (the one-pole tried first barely shaped noise)."""
    g = np.tan(np.pi * min(cutoff, 0.45 * SR) / SR); k = 1 / q
    a1 = 1 / (1 + g * (g + k)); a2 = g * a1; a3 = g * a2
    y = np.empty_like(x); c1 = c2 = 0.0
    for i in range(len(x)):
        v3 = x[i] - c2; v1 = a1 * c1 + a2 * v3; v2 = c2 + a2 * c1 + a3 * v3
        c1 = 2 * v1 - c1; c2 = 2 * v2 - c2; y[i] = v2
    return y

def voice(v, rng):
    n = int(v["dur"] * SR)
    f = np.linspace(v["f0"], v.get("f1", v["f0"]), n)
    x = osc(v["wave"], f, rng) * adsr(n, *v["adsr"]) * v["gain"]
    return lowpass(x, v["lp"]) if "lp" in v else x

def render(recipe, seed=1):
    rng = np.random.default_rng(seed)
    out = np.zeros(int(recipe["len"] * SR))
    for v in recipe["voices"]:
        x = voice(v, rng); at = int(v.get("at", 0) * SR)
        x = x[: len(out) - at]; out[at:at + len(x)] += x
    return np.clip(out, -1, 1)

RECIPES = {
    "click": {"len": 0.08, "voices": [{"wave": "square", "f0": 1800, "f1": 900, "dur": 0.05, "adsr": (0.001, 0.02, 0.2, 0.02), "gain": 0.5, "lp": 5000}]},
    "whoosh": {"len": 0.6, "voices": [{"wave": "noise", "f0": 1, "dur": 0.55, "adsr": (0.25, 0.2, 0.4, 0.2), "gain": 0.6, "lp": 1800}]},
    "chime": {"len": 1.2, "voices": [{"wave": "sine", "f0": f, "dur": 0.9, "at": i * 0.12, "adsr": (0.005, 0.3, 0.25, 0.4), "gain": 0.3}
                                     for i, f in enumerate([523.25, 659.25, 783.99])]},
}

if __name__ == "__main__":
    os.makedirs(os.path.join(os.path.dirname(__file__), "out"), exist_ok=True)
    fig, ax = plt.subplots(len(RECIPES), 2, figsize=(10, 7))
    for row, (name, r) in enumerate(RECIPES.items()):
        t0 = time.perf_counter(); x = render(r); dt = time.perf_counter() - t0
        assert np.array_equal(x, render(r)), "not deterministic"
        print(f"{name}: {r['len']} s in {dt*1000:.1f} ms, peak {np.abs(x).max():.2f}, last sample {x[-1]:.4f}")
        ax[row][0].plot(np.arange(len(x)) / SR, x, lw=0.5); ax[row][0].set_title(name); ax[row][0].set_ylim(-1, 1)
        ax[row][1].specgram(x, NFFT=512, Fs=SR, noverlap=384); ax[row][1].set_ylim(0, 8000)
    plt.tight_layout(); plt.savefig(os.path.join(os.path.dirname(__file__), "out", "synth_proto.png"), dpi=90)

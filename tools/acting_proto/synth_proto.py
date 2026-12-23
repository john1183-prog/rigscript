"""Python twin of app/src/main/java/com/example/engine/audio/SynthRender.kt (one voice, no LFO or delay): the same
integer phase, table sine, PolyBLEP, xorshift noise, ADSR and state-variable filter. Run it to print the reference
samples pinned in SynthTest and to draw out/synth_proto.png. Prototype only: numpy and matplotlib."""
import math, os
import numpy as np
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

SR, TBITS, TURN = 44100, 14, 4294967296.0
SINE = [math.sin(2.0 * math.pi * i / (1 << TBITS)) for i in range((1 << TBITS) + 1)]

def sine(p):
    i = p >> (32 - TBITS); frac = (p & ((1 << (32 - TBITS)) - 1)) / (1 << (32 - TBITS))
    return SINE[i] + (SINE[i + 1] - SINE[i]) * frac

def blep(t, dt):
    if t < dt: x = t / dt; return x + x - x * x - 1.0
    if t > 1.0 - dt: x = (t - 1.0) / dt; return x * x + x + x + 1.0
    return 0.0

def s32(x): x &= 0xFFFFFFFF; return x - (1 << 32) if x >> 31 else x

def noise_seed(seed, index):
    x = (seed * -1640531535 + (index + 1) * -2048144789) & 0xFFFFFFFF
    x ^= x >> 16; x = (x * -2048144789) & 0xFFFFFFFF; x ^= x >> 13
    return x or 1

def voice(wave, f0, dur, adsr, gain, f1=None, filt=None, hz=2000.0, q=0.707, seed=1, index=0):
    f1 = f0 if f1 is None else f1
    a, d, s, r = adsr
    n = int(dur * SR); phase = 0; noise = noise_seed(seed, index); c1 = c2 = 0.0; k = 1.0 / q
    g = math.tan(math.pi * min(max(hz, 10.0), 0.45 * SR) / SR)
    a1 = 1.0 / (1.0 + g * (g + k)); a2 = g * a1; a3 = g * a2
    out = np.empty(n); end = n / SR
    for i in range(n):
        glide = i / (n - 1) if n > 1 else 0.0
        dt = min(max(f0 + (f1 - f0) * glide, 0.0), 0.45 * SR) / SR
        phase = (phase + int(dt * TURN)) & 0xFFFFFFFF
        if wave == "sine": x = sine(phase)
        elif wave == "noise":
            noise ^= (noise << 13) & 0xFFFFFFFF; noise ^= noise >> 17; noise ^= (noise << 5) & 0xFFFFFFFF
            x = s32(noise) / 2147483648.0
        else:
            t = phase / TURN
            if wave == "triangle": u = t + 0.5; x = 4.0 * abs(u - math.floor(u) - 0.5) - 1.0
            elif wave == "saw": u = (t + 0.5) % 1.0; x = 2.0 * u - 1.0 - blep(u, dt)
            else: x = (1.0 if t < 0.5 else -1.0) + blep(t, dt) - blep((t + 0.5) % 1.0, dt)
        time = i / SR
        body = time / a if time < a else (1.0 + (s - 1.0) * (time - a) / d if time < a + d else s)
        x *= body * min(max((end - time) / r, 0.0), 1.0)
        if filt:
            v3 = x - c2; v1 = a1 * c1 + a2 * v3; v2 = c2 + a2 * c1 + a3 * v3
            c1 = 2.0 * v1 - c1; c2 = 2.0 * v2 - c2
            x = v2 if filt == "low" else v1 if filt == "band" else x - k * v1 - v2
        out[i] = x * gain
    return out

# name: the arguments of voice(); SynthTest builds the same voices.
CASES = {
    "square": dict(wave="square", f0=1800.0, f1=900.0, dur=0.05, adsr=(0.001, 0.02, 0.2, 0.02), gain=0.5, filt="low", hz=5000.0),
    "noise": dict(wave="noise", f0=440.0, dur=0.55, adsr=(0.25, 0.2, 0.4, 0.2), gain=0.6, filt="band", hz=1800.0, seed=7),
    "saw": dict(wave="saw", f0=220.0, dur=0.3, adsr=(0.005, 0.1, 0.6, 0.05), gain=0.4, filt="high", hz=600.0),
    "triangle": dict(wave="triangle", f0=330.0, dur=0.3, adsr=(0.01, 0.1, 0.5, 0.1), gain=0.5),
    "sine": dict(wave="sine", f0=523.25, dur=0.4, adsr=(0.005, 0.1, 0.5, 0.2), gain=0.3),
}
AT = [1, 100, 500, 1000, 1500, 2000]

if __name__ == "__main__":
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "out"); os.makedirs(here, exist_ok=True)
    fig, ax = plt.subplots(len(CASES), 2, figsize=(10, 11))
    for row, (name, c) in enumerate(CASES.items()):
        x = voice(**c)
        pcm = np.trunc(x * 32767.0).astype(int)
        print(name, len(x), [int(pcm[i]) for i in AT])
        ax[row][0].plot(np.arange(len(x)) / SR, x, lw=0.4); ax[row][0].set_title(name)
        ax[row][1].specgram(x, NFFT=512, Fs=SR, noverlap=384); ax[row][1].set_ylim(0, 10000)
    plt.tight_layout(); plt.savefig(os.path.join(here, "synth_proto.png"), dpi=80)

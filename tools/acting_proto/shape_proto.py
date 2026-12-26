#!/usr/bin/env python3
"""Python twin of engine/media/SoundShaping.kt and ColorAdjust (L4.7): speed, reverse, low/high pass on imported sound,
brightness/contrast/saturation on pictures. Writes tools/acting_proto/out/shape_proto.png."""
import math, os
import numpy as np

def biquad(x, rate, hz, high):
    w = 2 * math.pi * min(hz, 0.45 * rate) / rate
    c, a = math.cos(w), math.sin(w) / (2 * math.sqrt(0.5))
    b = np.array([(1 + c) / 2, -(1 + c), (1 + c) / 2] if high else [(1 - c) / 2, 1 - c, (1 - c) / 2]) / (1 + a)
    a1, a2 = -2 * c / (1 + a), (1 - a) / (1 + a)
    y = np.zeros(len(x)); x1 = x2 = y1 = y2 = 0.0
    for n, v in enumerate(x):
        o = b[0] * v + b[1] * x1 + b[2] * x2 - a1 * y1 - a2 * y2
        x2, x1, y2, y1 = x1, v, y1, o
        y[n] = o
    return y

def shape(src, rate, trim, speed, reverse, seconds, low=0, high=0):
    """The stretch of the file from `trim` that `seconds` of timeline cover at `speed`, backwards if `reverse`."""
    first = int(trim * rate)
    last = min(len(src), first + int(round(seconds * speed * rate)))
    part = src[first:last].astype(float)
    if speed > 1:                                                              # keeps the fast copy from aliasing
        for _ in range(2): part = biquad(part, rate, 0.4 * rate / speed, False)
    count = int(len(part) / speed)
    out = np.interp(np.arange(count) * speed, np.arange(len(part)), part)
    if reverse: out = out[::-1]                       # turned after resampling, so no second buffer is needed
    if high > 0: out = biquad(out, rate, high, True)
    if low > 0: out = biquad(out, rate, low, False)
    return out

def colour(rgb, b, c, s):
    lr, lg, lb = 0.2126, 0.7152, 0.0722
    sat = np.array([[lr * (1 - s) + (s if i == 0 else 0), lg * (1 - s) + (s if i == 1 else 0), lb * (1 - s) + (s if i == 2 else 0)] for i in range(3)])
    return np.clip(c * sat @ np.array(rgb) + 0.5 * (1 - c) + b, 0, 1)

def main():
    import matplotlib; matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    rate = 44100
    t = np.arange(rate * 2) / rate
    src = 8000 * np.sin(2 * math.pi * 440 * t)
    noise = np.random.RandomState(1).uniform(-8000, 8000, rate)
    peak = lambda x: np.fft.rfftfreq(len(x), 1 / rate)[np.argmax(np.abs(np.fft.rfft(x)))]
    print("peak at speed 2: %.1f Hz, at 0.5: %.1f Hz, length %d and %d" % (
        peak(shape(src, rate, 0, 2, False, 1)), peak(shape(src, rate, 0, 0.5, False, 1)),
        len(shape(src, rate, 0, 2, False, 1)), len(shape(src, rate, 0, 0.5, False, 1))))
    ramp = np.arange(1000.0)
    print("reverse ramp:", shape(ramp, 1000, 0.2, 1, True, 0.3)[[0, -1]])
    def band(x, lo, hi):
        f = np.fft.rfftfreq(len(x), 1 / rate); p = np.abs(np.fft.rfft(x)) ** 2
        return 10 * math.log10(p[(f >= lo) & (f < hi)].mean())
    lp, hp = biquad(noise, rate, 1000, False), biquad(noise, rate, 1000, True)
    print("low pass 1 kHz: 4-6 kHz %.1f dB, 50-200 Hz %.1f dB" % (band(lp, 4000, 6000) - band(noise, 4000, 6000), band(lp, 50, 200) - band(noise, 50, 200)))
    print("high pass 1 kHz: 4-6 kHz %.1f dB, 50-200 Hz %.1f dB" % (band(hp, 4000, 6000) - band(noise, 4000, 6000), band(hp, 50, 200) - band(noise, 50, 200)))
    # a 9 kHz tone played 3x as fast would fold to 17.1 kHz without the filter
    hi = 8000 * np.sin(2 * math.pi * 9000 * t)
    fast = shape(hi, rate, 0, 3, False, 0.5)
    print("9 kHz at 3x: rms %.0f of %.0f" % (np.sqrt((fast ** 2).mean()), 8000 / math.sqrt(2)))
    for args in ((0, 1, 1), (0.2, 1, 1), (0, 1.5, 1), (0, 1, 0)):
        print("colour", args, np.round(colour((0.8, 0.4, 0.2), *args), 4))
    fig, ax = plt.subplots(2, 1, figsize=(8, 6))
    for x, n in ((noise, "noise"), (lp, "low pass 1 kHz"), (hp, "high pass 1 kHz")):
        ax[0].psd(x, NFFT=2048, Fs=rate, label=n)
    ax[0].set_xscale("log"); ax[0].set_xlim(30, 20000); ax[0].legend()
    for x, n in ((src[:400], "source 440 Hz"), (shape(src, rate, 0, 2, False, 0.05)[:400], "speed 2")):
        ax[1].plot(x, label=n)
    ax[1].legend()
    out = os.path.join(os.path.dirname(__file__), "out"); os.makedirs(out, exist_ok=True)
    fig.tight_layout(); fig.savefig(os.path.join(out, "shape_proto.png"), dpi=80)

if __name__ == "__main__":
    main()

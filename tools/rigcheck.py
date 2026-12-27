#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""rigcheck.py - RigScript device-pass checks and next-phase acceptance gates. Python 3, no packages.

Termux, once:   pkg install python ffmpeg ; termux-setup-storage      (exports are in ~/storage/movies/RigScript)
Check the tool: python3 rigcheck.py selftest          (about 20 s, makes its own test videos)

  pack                        THE SIMPLE ROUTE: after you exported, checks the newest exports, shrinks them to upload size, writes report.txt
  steps                       the 64 checklist steps: AUTO (a number decides), SHEET (frames to look at), MANUAL
  diag REPORT.json            steps 6-10: the self-test table, verdict and parity numbers
  exports FILE|DIR ...        steps 12-18, 61: is each export valid, the right size, audible, moving, full length
  pair A.mp4 B.mp4            steps 13, 14, 26, 61: Canvas against GLES, frame by frame
  sheet FILE --step N         frames at a checklist step (steps 19-39, 45-55, 60, 63); --vs OTHER stacks Off over Normal
  srt FILE.srt                step 62: is the exported SRT well formed (and does it match the script)
  stress --layers N           writes a valid big script (step 64, and the limit hunt); --patch-ops N writes a big patch
  gap [--repo DIR]            next phase: which settings the AI cannot reach through JSON, which have no control, hard limits
  perf REPORT.json            V3 step 73: the Self-test's performance group (perf_report.json) as a table
  budget REPORT.json          the same numbers against tools/budgets.json, or --baseline BASE.json (a 20 percent gain, or comfortable)

Exit code 0 = nothing failed, 1 = something failed, 2 = bad usage or a missing tool.
"""
import argparse, contextlib, io, json, math, os, random, re, shutil, statistics, subprocess, sys, tempfile, time, types
from pathlib import Path

PASS, WARN, FAIL, INFO = "PASS", "WARN", "FAIL", "INFO"
TAG = {PASS: "ok  ", WARN: "warn", FAIL: "FAIL", INFO: "info"}


# ----------------------------------------------------------------------------- small helpers
class Rep:
    """One file or one check: a verdict and the lines that explain it."""
    def __init__(self, name):
        self.name, self.lines, self.level = name, [], PASS

    def add(self, level, text):
        self.lines.append((level, text))
        if level == FAIL or (level == WARN and self.level != FAIL):
            self.level = level

    def show(self):
        print("[%s] %s" % (self.level, self.name))
        for lv, t in self.lines:
            print("  %s %s" % (TAG[lv], t))

    def as_dict(self):
        return {"name": self.name, "verdict": self.level, "lines": [{"level": l, "text": t} for l, t in self.lines]}


def sh(cmd, timeout=None):
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    return p.returncode, p.stdout.decode("utf-8", "replace"), p.stderr.decode("utf-8", "replace")


def need_ffmpeg():
    miss = [t for t in ("ffmpeg", "ffprobe") if not shutil.which(t)]
    if miss:
        print("missing: %s   (Termux: pkg install ffmpeg)" % ", ".join(miss))
        sys.exit(2)


def flt(x, default=None):
    try:
        return float(x)
    except (TypeError, ValueError):
        return default


def rate(txt):
    try:
        a, b = str(txt).split("/")
        return float(a) / float(b) if float(b) else 0.0
    except Exception:
        return flt(txt, 0.0)


def probe(path):
    rc, out, err = sh(["ffprobe", "-v", "error", "-print_format", "json", "-show_format", "-show_streams", str(path)])
    if rc != 0:
        return None, (err.strip().splitlines() or ["ffprobe failed"])[-1]
    try:
        return json.loads(out), ""
    except ValueError:
        return None, "ffprobe returned no JSON"


def stream(info, kind):
    for s in info.get("streams", []):
        if s.get("codec_type") == kind:
            return s
    return None


def display_size(v):
    w, h = int(v.get("width", 0)), int(v.get("height", 0))
    rot = None
    for sd in v.get("side_data_list") or []:
        if "rotation" in sd:
            rot = sd["rotation"]
    if rot is None:
        rot = (v.get("tags") or {}).get("rotate")
    try:
        rot = int(float(rot))
    except (TypeError, ValueError):
        rot = 0
    return (h, w) if abs(rot) % 180 == 90 else (w, h)


def app_dims(aspect, res):
    """ExportSettings.dimensions in the app: short side from the name, long side from the ratio, both rounded up to 16."""
    short = {"360p": 360, "720p": 720}.get(res, 1080)
    w, h = {"9:16": (short, short * 16 // 9), "16:9": (short * 16 // 9, short),
            "1:1": (short, short), "4:5": (short, short * 5 // 4)}.get(aspect, (short, short * 16 // 9))
    up = lambda v: ((v + 15) // 16) * 16
    return up(w), up(h)


def aspect_label(w, h):
    r = w / h if h else 0
    for name, v in (("9:16", 9 / 16), ("16:9", 16 / 9), ("1:1", 1.0), ("4:5", 0.8)):
        if abs(r - v) < 0.03:
            return name
    return "%.2f" % r


def parse_size(txt):
    m = re.fullmatch(r"(\d+)x(\d+)", txt or "")
    return (int(m.group(1)), int(m.group(2))) if m else None


def frame_series(stdout, fps_fallback):
    """Parse ffmpeg's metadata=print output into one dict per frame."""
    frames, cur = [], None
    for line in stdout.splitlines():
        if line.startswith("frame:"):
            m = re.search(r"pts_time:([-\d.]+)", line)
            cur = {"t": float(m.group(1)) if m else len(frames) / fps_fallback}
            frames.append(cur)
        elif cur is not None and line.startswith("lavfi."):
            k, _, v = line.partition("=")
            val = flt(v)
            if val is not None:
                cur[k.split(".")[-1]] = val
    return frames


def pct(vals, p):
    if not vals:
        return 0.0
    s = sorted(vals)
    return s[min(len(s) - 1, int(math.ceil(p / 100.0 * len(s))) - 1)]


# ----------------------------------------------------------------------------- one export
def video_stats(path, sample_fps=2.0, width=160):
    vf = "fps=%s,scale=%d:-2,signalstats,metadata=print:file=-" % (sample_fps, width)
    rc, out, err = sh(["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-i", str(path), "-map", "0:v:0", "-an",
                       "-vf", vf, "-f", "null", "-"])
    errs = [l for l in err.splitlines() if l.strip()]
    return frame_series(out, sample_fps), errs


def audio_stats(path):
    rc, out, err = sh(["ffmpeg", "-hide_banner", "-nostdin", "-v", "info", "-i", str(path), "-vn", "-map", "0:a:0",
                       "-af", "volumedetect,silencedetect=n=-45dB:d=0.4", "-f", "null", "-"])
    num = lambda m: -120.0 if (m and m.group(1) == "-inf") else (flt(m.group(1)) if m else None)
    mean = num(re.search(r"mean_volume:\s*(-?[\d.]+|-inf)\s*dB", err))
    peak = num(re.search(r"max_volume:\s*(-?[\d.]+|-inf)\s*dB", err))
    t = re.findall(r"time=(\d+):(\d+):([\d.]+)", err)
    decoded = int(t[-1][0]) * 3600 + int(t[-1][1]) * 60 + float(t[-1][2]) if t else None
    starts = [float(x) for x in re.findall(r"silence_start:\s*(-?[\d.]+)", err)]
    durs = [float(x) for x in re.findall(r"silence_duration:\s*([\d.]+)", err)]
    silent = sum(durs)
    if len(starts) > len(durs) and decoded:
        silent += max(0.0, decoded - starts[-1])
    return {"mean_db": mean, "max_db": peak, "silent_s": silent, "decoded_s": decoded}


def check_export(path, exp):
    r, data = Rep(path.name), {}
    size = path.stat().st_size
    info, err = probe(path)
    if size == 0 or info is None:
        r.add(FAIL, "cannot be read: %s (%d bytes). A cancelled export must leave no file." % (err or "empty file", size))
        return r, data
    v, a, fmt = stream(info, "video"), stream(info, "audio"), info.get("format", {})
    if not v:
        r.add(FAIL, "no video stream")
        return r, data
    dur = flt(fmt.get("duration"), 0.0)
    w, h = display_size(v)
    fps = rate(v.get("avg_frame_rate", "0")) or rate(v.get("r_frame_rate", "0"))
    mbps = flt(fmt.get("bit_rate"), 0.0) / 1e6
    lab = aspect_label(w, h)
    data.update(width=w, height=h, aspect=lab, fps=round(fps, 2), duration=round(dur, 2), mbps=round(mbps, 2), mb=round(size / 1e6, 2))
    r.add(INFO, "%dx%d (%s) %s %.2f fps %.1f s %.1f Mbit/s %.1f MB" % (w, h, lab, v.get("codec_name"), fps, dur, mbps, size / 1e6))
    if v.get("codec_name") != "h264":
        r.add(WARN, "video codec is %s; the app writes H.264" % v.get("codec_name"))
    want = parse_size(exp.size) if exp.size else (app_dims(exp.aspect, exp.res) if exp.aspect and exp.res else None)
    if want:
        r.add(PASS if (w, h) == want else FAIL, "size %dx%d%s" % (w, h, " as expected" if (w, h) == want else ", expected %dx%d" % want))
    elif exp.aspect:
        r.add(PASS if lab == exp.aspect else FAIL, "aspect %s%s" % (lab, "" if lab == exp.aspect else ", expected " + exp.aspect))
    if w % 16 or h % 16:
        r.add(WARN, "width or height is not a multiple of 16 (the app rounds both up)")
    if exp.fps:
        r.add(PASS if abs(fps - exp.fps) <= 1.0 else FAIL, "frame rate %.2f%s" % (fps, "" if abs(fps - exp.fps) <= 1.0 else ", expected %g" % exp.fps))
    if exp.seconds:
        ok = abs(dur - exp.seconds) <= exp.tol
        r.add(PASS if ok else FAIL, "length %.1f s%s" % (dur, "" if ok else ", expected %.1f +- %.1f s" % (exp.seconds, exp.tol)))
    if exp.bitrate and mbps:
        ok = 0.25 * exp.bitrate <= mbps <= 2.0 * exp.bitrate
        r.add(PASS if ok else WARN, "bitrate %.1f Mbit/s against the setting of %g" % (mbps, exp.bitrate))
    # audio
    if a is None:
        if exp.audio == "yes":
            r.add(FAIL, "no audio stream, but the export should have sound")
        else:
            r.add(PASS if exp.audio == "no" else INFO, "no audio stream")
    else:
        if exp.audio == "no":
            r.add(FAIL, "has an audio stream, but none was expected")
        st = audio_stats(path)
        data["audio"] = st
        adur, vdur = flt(a.get("duration")), flt(v.get("duration"))
        if adur and vdur:
            d = abs(adur - vdur)
            r.add(FAIL if d > 2.0 else WARN if d > 0.5 else PASS, "audio %.1f s against video %.1f s" % (adur, vdur))
        pk = st["max_db"]
        line = "audio %s %s Hz %s ch, mean %s dB, peak %s dB, quiet for %.0f%% of the time" % (
            a.get("codec_name"), a.get("sample_rate"), a.get("channels"),
            "?" if st["mean_db"] is None else "%.0f" % st["mean_db"], "?" if pk is None else "%.0f" % pk,
            100.0 * st["silent_s"] / dur if dur else 0)
        if pk is None:
            r.add(WARN, "could not measure the audio level")
        elif pk <= -60:
            r.add(FAIL, "audio is silent (peak %.0f dB)" % pk)
        elif pk <= -30:
            r.add(WARN, line + " (very quiet)")
        else:
            r.add(PASS, line)
    # picture
    frames, errs = video_stats(path)
    if errs:
        r.add(FAIL, "%d decode message(s), first: %s" % (len(errs), errs[0][:110]))
    if len(frames) < 2:
        r.add(FAIL, "fewer than 2 frames could be decoded")
        return r, data
    black = [f.get("YMAX", 255) <= 24 for f in frames]
    run = best = 0
    for b in black:
        run = run + 1 if b else 0
        best = max(best, run)
    bp = 100.0 * sum(black) / len(black)
    data.update(black_pct=round(bp, 1), longest_black_s=best * 0.5)
    if bp > 60:
        r.add(FAIL, "the picture is black for %.0f%% of the file" % bp)
    elif bp > 5 or best * 0.5 > 3:
        r.add(WARN, "black for %.0f%% of the file (longest stretch %.1f s); fine only if the script dips to black" % (bp, best * 0.5))
    else:
        r.add(PASS, "picture is not black (%.0f%% black samples)" % bp)
    if black[0] and not all(black):
        r.add(WARN, "the first sample is black")
    if black[-1] and not all(black):
        r.add(INFO, "the last sample is black")
    if dur and dur - frames[-1]["t"] > 1.5:
        r.add(WARN, "decoding gave frames only up to %.1f s of %.1f s" % (frames[-1]["t"], dur))
    difs = [f["YDIF"] for f in frames if "YDIF" in f]
    if difs:
        still = 100.0 * sum(1 for d in difs if d < 0.02) / len(difs)
        med = statistics.median(difs)
        thr = max(3.0, 6 * med)
        jumps = sorted(((f["YDIF"], f["t"]) for f in frames if f.get("YDIF", 0) > thr), reverse=True)[:3]
        data.update(still_pct=round(still, 1), motion_mean=round(statistics.mean(difs), 3))
        r.add(WARN if still > 95 else PASS, "motion: %.0f%% of the samples are identical to the one before (mean change %.2f)" % (still, statistics.mean(difs)))
        if jumps:
            r.add(INFO, "biggest jumps between samples (0.5 s apart): " + ", ".join("%.1f s (%.1f)" % (t, d) for d, t in jumps))
    return r, data


def collect(paths, newest):
    files = []
    for p in paths:
        p = Path(os.path.expanduser(p))
        if p.is_dir():
            files += sorted(p.glob("*.mp4"))
        elif p.exists():
            files.append(p)
    files = sorted(set(files), key=lambda f: f.stat().st_mtime)
    return files[-newest:] if newest else files


def cmd_exports(a):
    need_ffmpeg()
    paths = a.paths
    if not paths:
        for c in ("~/storage/movies/RigScript", "/sdcard/Movies/RigScript", "~/storage/downloads", "/sdcard/Download"):
            if os.path.isdir(os.path.expanduser(c)):
                paths.append(c)
        print("no path given; looking in: %s" % (", ".join(paths) or "nothing found: run termux-setup-storage once, the app saves to Movies/RigScript"))
    files = collect(paths, a.newest)
    if not files:
        print("no .mp4 files found")
        return 2
    reps = []
    for f in files:
        r, d = check_export(f, a)
        r.show()
        reps.append((r, d))
    n = {k: sum(1 for r, _ in reps if r.level == k) for k in (PASS, WARN, FAIL)}
    if a.expect_count is not None:
        ok = len(files) == a.expect_count
        print("%s files: %d found, %d expected" % ("ok  " if ok else "FAIL", len(files), a.expect_count))
        if not ok:
            n[FAIL] += 1
    print("SUMMARY: %d files, %d PASS, %d WARN, %d FAIL" % (len(files), n[PASS], n[WARN], n[FAIL]))
    if a.json:
        Path(a.json).write_text(json.dumps([dict(r.as_dict(), **d) for r, d in reps], indent=1), encoding="utf-8")
        print("wrote " + a.json)
    return 1 if n[FAIL] else 0


# ----------------------------------------------------------------------------- Canvas against GLES
def cmd_pair(a):
    need_ffmpeg()
    ia, ea = probe(a.a)
    ib, eb = probe(a.b)
    r = Rep("%s  vs  %s" % (Path(a.a).name, Path(a.b).name))
    if not ia or not ib:
        r.add(FAIL, "cannot read %s" % (a.a if not ia else a.b))
        r.show()
        return 1
    va, vb = stream(ia, "video"), stream(ib, "video")
    (wa, ha), (wb, hb) = display_size(va), display_size(vb)
    if aspect_label(wa, ha) != aspect_label(wb, hb):
        r.add(FAIL, "different shapes: %dx%d and %dx%d" % (wa, ha, wb, hb))
        r.show()
        return 1
    da, db = flt(ia["format"].get("duration"), 0), flt(ib["format"].get("duration"), 0)
    r.add(PASS if abs(da - db) <= 0.1 else WARN if abs(da - db) <= 1.0 else FAIL, "length %.2f s and %.2f s (the app's own limit for the self-test clips is 0.1 s)" % (da, db))
    f = 1.0 / a.every
    # Both inputs are scaled to ONE explicit size taken from the first file. "360:-2" gave 1088x1920 and
    # 720x1280 different heights (636 and 640), and the blend filter then refused to run.
    tw, th = 360, max(2, int(round(ha * 360.0 / wa / 2.0)) * 2)
    fc = ("[0:v:0]fps={f},scale={tw}:{th}:out_range=full,format=gray[a];[1:v:0]fps={f},scale={tw}:{th}:out_range=full,format=gray[b];"
          "[a][b]blend=all_mode=difference:shortest=1,signalstats,metadata=print:file=-").format(f=f, tw=tw, th=th)
    rc, out, err = sh(["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-i", a.a, "-i", a.b, "-filter_complex", fc, "-f", "null", "-"])
    fr = [x for x in frame_series(out, f) if "YAVG" in x]
    if not fr:
        r.add(FAIL, "no frames could be compared: " + (err.strip().splitlines() or ["?"])[-1][:120])
        r.show()
        return 1
    d = [x["YAVG"] for x in fr]
    mean, p95, mx = statistics.mean(d), pct(d, 95), max(d)
    lim = 6.0
    lvl = FAIL if mean > lim else WARN if (mean > lim / 2 or mx > 20) else PASS
    r.add(lvl, "mean difference %.2f of 255 over %d frames (%g s apart), 95th percentile %.2f, worst %.2f; the app accepts up to %.1f on its parity frames" % (mean, len(d), a.every, p95, mx, lim))
    worst = sorted(fr, key=lambda x: -x["YAVG"])[:3]
    r.add(INFO, "worst moments: " + ", ".join("%.1f s (%.1f)" % (x["t"], x["YAVG"]) for x in worst))
    if a.out:
        outd = Path(a.out)
        outd.mkdir(parents=True, exist_ok=True)
        pw = max(2, int(round(wa * 420.0 / ha / 2.0)) * 2)
        for x in worst:
            p = outd / ("pair_%s_t%.1f.png" % (Path(a.a).stem[:20], x["t"]))
            cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-y", "-ss", "%.3f" % x["t"], "-i", a.a, "-ss", "%.3f" % x["t"], "-i", a.b,
                   "-filter_complex", "[0:v]scale={pw}:420,split=2[a][a2];[1:v]scale={pw}:420,split=2[b][b2];"
                   "[a2][b2]blend=all_mode=difference,lutyuv=y='clip((val-16)*6,0,255)':u=128:v=128[d];[a][b][d]hstack=inputs=3".format(pw=pw),
                   "-frames:v", "1", str(p)]
            rc, _, e = sh(cmd)
            if rc == 0:
                r.add(INFO, "wrote %s  (Canvas | GLES | difference x6)" % p)
    r.show()
    return 1 if r.level == FAIL else 0



# ----------------------------------------------------------------------------- pack: the simple route for the device pass
def phone_info():
    out = []
    for prop in ("ro.product.manufacturer", "ro.product.model", "ro.build.version.release"):
        try:
            rc, o, _ = sh(["getprop", prop], timeout=5)
            if rc == 0 and o.strip():
                out.append(o.strip())
        except Exception:
            pass
    return " ".join(out) or "unknown phone"


def shrink(src, dst, max_mb, x264, factor=1.0):
    """Re-encode so the file is about max_mb or smaller: capped constant quality, same picture size, 64k audio."""
    info, _ = probe(src)
    dur = flt((info or {}).get("format", {}).get("duration"), 0.0) or 1.0
    cap = max(120, int(factor * (max_mb * 8000.0 / dur - 72)))  # kbit/s left for the picture after 64k audio and some slack
    v = (["-c:v", "libx264", "-preset", "veryfast", "-crf", "28", "-maxrate", "%dk" % cap, "-bufsize", "%dk" % (cap * 2), "-pix_fmt", "yuv420p"]
         if x264 else ["-c:v", "mpeg4", "-b:v", "%dk" % cap])
    rc, _, err = sh(["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-y", "-i", str(src), "-map", "0:v:0", "-map", "0:a:0?"] + v +
                    ["-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", str(dst)])
    return rc == 0 and Path(dst).exists(), (err.strip().splitlines() or ["ffmpeg failed"])[-1]


def cmd_pack(a):
    need_ffmpeg()
    dirs = a.paths or [d for d in ("~/storage/movies/RigScript", "/sdcard/Movies/RigScript") if os.path.isdir(os.path.expanduser(d))]
    files = collect(dirs, a.newest)
    if not files:
        print("No exports found in: %s" % (", ".join(dirs) or "~/storage/movies/RigScript"))
        print("Run  termux-setup-storage  once (tap Allow), export again, then re-run. Exports somewhere else?  pack FOLDER")
        return 2
    dl = os.path.expanduser("~/storage/downloads")
    outd = Path(os.path.expanduser(a.out)) if a.out else Path(dl if os.path.isdir(dl) else ".") / "rigscript_devicepass"
    outd.mkdir(parents=True, exist_ok=True)
    x264 = " libx264 " in sh(["ffmpeg", "-hide_banner", "-encoders"])[1]
    exp = types.SimpleNamespace(size=None, aspect=None, res=None, fps=None, seconds=None, tol=1.5, bitrate=None, audio="auto")
    rep = io.StringIO()

    def say(text=""):
        print(text, flush=True)
        rep.write(text + "\n")

    def captured(fn, *args):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            rc = fn(*args)
        say(buf.getvalue().rstrip())
        return rc

    say("RigScript device pass, %s, %s" % (time.strftime("%Y-%m-%d %H:%M"), phone_info()))
    say("Exports, oldest first. Tell the chat which is which (1 = the first one you made):")
    for i, f in enumerate(files, 1):
        say("  %d  %s  (%.1f MB)" % (i, f.name, f.stat().st_size / 1e6))
    fails = 0
    for i, f in enumerate(files, 1):
        say("\n--- export %d of %d: checking (this can take a minute) ---" % (i, len(files)))
        try:
            r, _ = check_export(f, exp)
            captured(r.show)
            fails += r.level == FAIL
        except Exception as e:  # keep going: one odd file must not stop the pack
            say("could not check %s: %s" % (f.name, e))
            fails += 1
    for pr in [x for x in (a.pairs or "").split(",") if x.strip()]:
        try:
            i, j = [int(t) for t in pr.split("-")]
        except ValueError:
            continue
        if 1 <= i <= len(files) and 1 <= j <= len(files) and i != j:
            say("\n--- export %d against export %d (Canvas against GLES when you exported in the order asked) ---" % (i, j))
            try:
                captured(cmd_pair, types.SimpleNamespace(a=str(files[i - 1]), b=str(files[j - 1]), every=2.0, out=None))
            except Exception as e:
                say("could not compare: %s" % e)
    made = []
    for i, f in enumerate(files, 1):
        stem = re.sub(r"[^A-Za-z0-9_-]", "", f.stem)[:24]
        if f.stat().st_size <= a.max_mb * 1e6:
            dst = outd / ("export%d_%s.mp4" % (i, stem))
            shutil.copy(f, dst)
            made.append(dst)
            say("\nexport %d is %.1f MB, small enough: copied as it is (full quality)" % (i, f.stat().st_size / 1e6))
            continue
        dst = outd / ("export%d_%s_small.mp4" % (i, stem))
        say("\n--- export %d of %d: shrinking to about %g MB ---" % (i, len(files), a.max_mb))
        ok, err = shrink(f, dst, a.max_mb, x264)
        if ok and dst.stat().st_size > a.max_mb * 1.15e6:
            ok, err = shrink(f, dst, a.max_mb, x264, 0.65)
        if ok:
            made.append(dst)
            say("wrote %s (%.1f MB)" % (dst.name, dst.stat().st_size / 1e6))
        else:
            say("could not shrink %s: %s" % (f.name, err[:120]))
    for d in a.diag or []:
        p = Path(os.path.expanduser(d))
        if p.is_file():
            shutil.copy(p, outd / p.name)
            made.append(outd / p.name)
    say("\nSUMMARY: %d exports checked, %d with a FAIL" % (len(files), fails))
    (outd / "report.txt").write_text(rep.getvalue(), encoding="utf-8")
    made.append(outd / "report.txt")
    print("\nUPLOAD THESE FILES to the new chat (folder: %s):" % outd)
    for m in made:
        print("  %s  (%.1f MB)" % (m.name, m.stat().st_size / 1e6))
    return 0


# ----------------------------------------------------------------------------- contact sheets for the visual steps
# Step -> (from s, to s, label) in docs/samples/v2_showcase.json. Steps 34, 35, 37, 38 share the section windows the checklist gives
# for steps 33 and 36 (the checklist does not time them one by one). Steps 60 and 63 are your own setup: give --from and --to.
WINDOWS = {
    19: (0, 19, "settle"), 20: (19, 48, "expressions"), 21: (19, 48, "eyes"), 22: (25, 47, "mood-breathing"), 23: (48, 63, "walk"),
    24: (64, 101, "verbs"), 25: (103, 123, "emotes"), 26: (5, 25, "mouth"),
    27: (124, 128, "block-text"), 28: (128.5, 133, "word-fade"), 29: (133.5, 138, "word-pop"), 30: (138.5, 143, "slide-up"),
    31: (143.5, 147.5, "letters"), 32: (124, 148, "text-all"),
    33: (149, 159.5, "swing"), 34: (149, 159.5, "spin"), 35: (149, 159.5, "pulse"), 36: (160.5, 171.5, "orbit"),
    37: (160.5, 171.5, "drift"), 38: (160.5, 171.5, "follower-wave"), 39: (149, 171.5, "behaviors"),
    46: (172.5, 184.5, "audio-shapes"), 47: (172.5, 184.5, "title-glow"), 48: (172.5, 184.5, "music-circle"), 49: (172.5, 184.5, "audio-react"),
    50: (185.5, 199, "transitions"), 51: (186, 199.5, "emitters"), 52: (201, 206, "zoom-bass"), 53: (206.5, 211.5, "shake"),
    54: (199, 205, "counter"), 55: (206.5, 211.5, "bar-chart"),
}


def grab(path, t, out, tw, th, label):
    """One frame at time t, scaled to tw x th, with a time label when this ffmpeg can draw text (otherwise without)."""
    base = ["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-y", "-ss", "%.3f" % t, "-i", str(path), "-frames:v", "1"]
    vf = "scale=%d:%d" % (tw, th)
    if label and not grab.no_text:
        txt = "drawtext=text='%s':x=4:y=4:fontsize=%d:fontcolor=white:box=1:boxcolor=black@0.6" % (label.replace(":", " ").replace("'", ""), max(12, th // 20))
        rc, _, _ = sh(base + ["-vf", vf + "," + txt, str(out)])
        if rc == 0 and Path(out).exists():
            return True
        grab.no_text = True
    rc, _, _ = sh(base + ["-vf", vf, str(out)])
    return rc == 0 and Path(out).exists()


grab.no_text = False


def cmd_sheet(a):
    need_ffmpeg()
    t0, t1, label = (0.0, 10.0, "clip")
    if a.step in WINDOWS:
        t0, t1, label = WINDOWS[a.step]
    elif a.step is not None and (a.t0 is None or a.t1 is None):
        print("step %s has no fixed window in the showcase; give --from and --to (seconds)" % a.step)
        return 2
    t0 = t0 if a.t0 is None else a.t0
    t1 = t1 if a.t1 is None else a.t1
    info, err = probe(a.file)
    if not info or not stream(info, "video"):
        print("cannot read %s: %s" % (a.file, err))
        return 1
    dur = flt(info["format"].get("duration"), 0.0)
    if t0 >= dur:
        print("the file is %.1f s long; the window starts at %.1f s" % (dur, t0))
        return 1
    if t1 > dur - 0.05:
        print("note: the file ends at %.1f s, so the window %.1f to %.1f s is cut short" % (dur, t0, t1))
        t1 = dur - 0.05
    n = a.n or (6 if a.vs else 8)
    n = max(2, n)
    times = [t0 + (t1 - t0) * i / (n - 1) for i in range(n)]
    srcs = [a.file] + ([a.vs] if a.vs else [])
    w, h = display_size(stream(info, "video"))
    cols = n if a.vs else min(4, n)
    rows = (len(srcs) * n + cols - 1) // cols
    s = min((1500 // cols) / float(w), 420.0 / h)
    tw, th = max(2, int(w * s) // 2 * 2), max(2, int(h * s) // 2 * 2)
    outd = Path(a.out)
    outd.mkdir(parents=True, exist_ok=True)
    ext = "jpg" if a.jpg else "png"
    name = "sheet_s%s_%s.%s" % (a.step if a.step is not None else "x", label, ext)
    with tempfile.TemporaryDirectory() as td:
        k = 0
        for si, src in enumerate(srcs):
            for t in times:
                k += 1
                tag = "%s %.1fs" % ("AB"[si] if a.vs else "", t)
                if not grab(src, t, Path(td) / ("%03d.png" % k), tw, th, tag.strip()):
                    print("could not read a frame at %.1f s from %s" % (t, src))
                    return 1
        cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-y", "-framerate", "1", "-i", str(Path(td) / "%03d.png"),
               "-vf", "tile=%dx%d:padding=4:margin=4:color=black" % (cols, rows), "-frames:v", "1"]
        if a.jpg:
            cmd += ["-q:v", "3"]
        rc, _, err = sh(cmd + [str(outd / name)])
    if rc != 0:
        print("could not build the sheet: " + (err.strip().splitlines() or ["?"])[-1])
        return 1
    print("wrote %s  (%.0f KB)" % (outd / name, (outd / name).stat().st_size / 1024))
    print("step %s %s, %.1f to %.1f s; frames at: %s" % (a.step, label, t0, t1, ", ".join("%.1f" % t for t in times)))
    if a.vs:
        print("top row A = %s, bottom row B = %s" % (Path(a.file).name, Path(a.vs).name))
    return 0


# ----------------------------------------------------------------------------- SRT (step 62)
def resolve_time(v, markers):
    if isinstance(v, (int, float)):
        return float(v)
    m = re.fullmatch(r"@(\w+)\s*([+-]\s*[\d.]+)?", str(v).strip())
    if m and m.group(1) in markers:
        return float(markers[m.group(1)]) + (float(m.group(2).replace(" ", "")) if m.group(2) else 0.0)
    return None


def cmd_srt(a):
    r = Rep(Path(a.file).name)
    raw = Path(a.file).read_bytes()
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError:
        r.add(FAIL, "not valid UTF-8")
        r.show()
        return 1
    if text.startswith("\ufeff"):
        r.add(WARN, "starts with a byte order mark")
    if "\r" in text:
        r.add(WARN, "has CR characters (the app writes LF only)")
    if text and not text.endswith("\n"):
        r.add(WARN, "does not end with a newline")
    blocks = [b for b in re.split(r"\n\s*\n", text.replace("\r\n", "\n").strip("\n")) if b.strip()]
    if not blocks:
        r.add(FAIL, "no cues (an empty file is what the app writes for a script with no captions)")
        r.show()
        return 1
    ts = re.compile(r"(\d\d):(\d\d):(\d\d),(\d{3}) --> (\d\d):(\d\d):(\d\d),(\d{3})$")
    cues, bad = [], []
    for i, b in enumerate(blocks, 1):
        ln = b.split("\n")
        m = ts.match(ln[1].strip()) if len(ln) > 1 else None
        if ln[0].strip() != str(i):
            bad.append("cue %d is numbered %r" % (i, ln[0].strip()[:10]))
        if not m:
            bad.append("cue %d has no valid time line" % i)
            continue
        g = [int(x) for x in m.groups()]
        st, en = g[0] * 3600 + g[1] * 60 + g[2] + g[3] / 1000.0, g[4] * 3600 + g[5] * 60 + g[6] + g[7] / 1000.0
        body = ln[2:]
        if en <= st:
            bad.append("cue %d ends before it starts" % i)
        elif en - st < 0.05 - 1e-9:
            bad.append("cue %d is only %.3f s long (the app drops cues under 0.05 s)" % (i, en - st))
        if not any(x.strip() for x in body):
            bad.append("cue %d has no text" % i)
        if cues and st < cues[-1][1] - 0.0005:
            bad.append("cue %d starts at %.3f before the previous one ends at %.3f (the app trims these)" % (i, st, cues[-1][1]))
        if cues and st < cues[-1][0]:
            bad.append("cue %d is out of order" % i)
        long_lines = [x for x in body if len(x) > 42 and " " in x]
        if long_lines:
            bad.append("cue %d has a line over 42 characters (the app wraps at 42)" % i)
        cues.append((st, en, "\n".join(body)))
    r.add(FAIL if bad else PASS, "%d cues, %.1f to %.1f s%s" % (len(cues), cues[0][0] if cues else 0, cues[-1][1] if cues else 0, "" if not bad else "; %d problem(s)" % len(bad)))
    for x in bad[:12]:
        r.add(FAIL, x)
    if a.script:
        sc = json.loads(Path(a.script).read_text(encoding="utf-8"))
        mk = sc.get("markers", {}) or {}
        caps = [(resolve_time(e.get("timeSec"), mk), e["caption"]) for e in sc.get("events", []) if e.get("caption")]
        starts = [round(c[0], 3) for c in cues]
        unmatched = [c for c in starts if not any(t is not None and abs(t - c) <= 0.002 for t, _ in caps)]
        missing = [t for t, _ in caps if t is not None and not any(abs(t - c) <= 0.002 for c in starts)]
        r.add(PASS if len(caps) == len(cues) else WARN, "script has %d captions, the file %d cues (empty or very short ones are dropped)" % (len(caps), len(cues)))
        if unmatched:
            r.add(WARN, "%d cue(s) start at a time no caption has: %s" % (len(unmatched), ", ".join("%.3f" % c for c in unmatched[:5])))
        if missing:
            r.add(INFO, "captions with no cue at %s s" % ", ".join("%.2f" % t for t in missing[:6]))
    r.show()
    return 1 if r.level == FAIL else 0


# ----------------------------------------------------------------------------- self-test report (steps 6-10)
CELLS = ["narration", "music", "sfx", "narration+music", "narration+sfx", "music+sfx", "narration+music+sfx"]
DEFAULT_TH = {"maxOffsetPx": 0.75, "maxMeanAbsDiff": 6.0, "minLaplacianRatio": 0.90, "minEdgeAaRatio": 0.85, "maxDurationDeltaSec": 0.1}
nice = lambda b: {"CANVAS": "Canvas", "GLES": "GLES"}.get(str(b).upper(), str(b))


def cmd_diag(a):
    d = json.loads(Path(a.report).read_text(encoding="utf-8"))
    v = d.get("verdict", {})
    print("device: %s   app: %s" % (d.get("device"), d.get("app")))
    print("started %s, took %.0f s, report %s" % (d.get("startedAt"), flt(d.get("totalSec"), 0), "complete" if d.get("complete") else "INCOMPLETE"))
    print("stored verdict before this run: %s" % d.get("storedVerdictBefore"))
    print("VERDICT: %s" % v.get("result"))
    for f in v.get("failures") or []:
        print("   - " + f)
    if v.get("inconclusive"):
        print("   inconclusive: %s" % v["inconclusive"])
    grid = {}
    for c in d.get("audioMatrix", []):
        src = [s for s in ("narration", "music", "sfx") if s in (c.get("sources") or [])]
        grid[(str(c.get("backend", "")).upper(), "+".join(src))] = c
    backends = sorted({k[0] for k in grid}, key=lambda b: (b != "CANVAS", b))
    print("\nstep 7 table (paste this back)")
    print("%-22s %s" % ("cell", " ".join("%-7s" % nice(b) for b in backends)))
    bad = []
    for cell in CELLS:
        row = []
        for b in backends:
            c = grid.get((b, cell))
            row.append("%-7s" % ("-" if c is None else ("PASS" if c.get("pass") else "FAIL")))
            if c is not None and not c.get("pass"):
                bad.append((nice(b), cell, c))
        print("%-22s %s" % (cell, " ".join(row)))
    for b, cell, c in bad:
        why = c.get("error") or (c.get("failures") or ["?"])[0]
        print("  FAIL %s %s: %s" % (b, cell, str(why)[:160]))
    p = d.get("parity")
    th = dict(DEFAULT_TH, **(d.get("thresholds") or {}))
    if p:
        print("\nparity frames (Canvas against GLES)")
        for k in ("canvasError", "glesError"):
            if p.get(k):
                print("  %s: %s" % (k, p[k]))
        print("  durations %.2f s and %.2f s (limit %.2f s apart)" % (flt(p.get("canvasDurationSec"), 0), flt(p.get("glesDurationSec"), 0), flt(th.get("maxDurationDeltaSec"), 0.1)))
        for f in p.get("frames", []):
            flags = []
            if flt(f.get("offsetPx"), 0) > flt(th.get("maxOffsetPx"), 0.75):
                flags.append("offset")
            if flt(f.get("meanAbsDiff"), 0) > flt(th.get("maxMeanAbsDiff"), 6.0):
                flags.append("diff")
            if flt(f.get("laplacianRatio"), 1) < flt(th.get("minLaplacianRatio"), 0.9):
                flags.append("soft")
            if flt(f.get("edgeAaRatio"), 1) < flt(th.get("minEdgeAaRatio"), 0.85):
                flags.append("jagged")
            print("  %5.1fs %-4s offset %.2f px  diff %.2f  sharp %.2f  edges %.2f  mouth %.2f %s" % (
                flt(f.get("timeSec"), 0), "PASS" if f.get("pass") else "FAIL", flt(f.get("offsetPx"), 0), flt(f.get("meanAbsDiff"), 0),
                flt(f.get("laplacianRatio"), 0), flt(f.get("edgeAaRatio"), 0), flt(f.get("mouthInkRatio"), 0), " ".join(flags)))
        print("  limits: offset <= %s px, diff <= %s, sharpness >= %s, edges >= %s" % (th.get("maxOffsetPx"), th.get("maxMeanAbsDiff"), th.get("minLaplacianRatio"), th.get("minEdgeAaRatio")))
    for n in d.get("notes") or []:
        print("note: " + str(n)[:200])
    return 0 if v.get("result") == "PASS" and not bad else 1


# ----------------------------------------------------------------------------- performance group (L0.2, V3 step 73)
def load_perf(path):
    d = json.loads(Path(path).read_text(encoding="utf-8"))
    if d.get("kind") != "perf" or not isinstance(d.get("metrics"), dict):
        raise ValueError("%s is not a perf_report.json (no \"kind\": \"perf\" and metrics)" % path)
    return d


def cmd_perf(a):
    try:
        d = load_perf(a.report)
    except (OSError, ValueError) as e:
        print("FAIL " + str(e))
        return 1
    m, units = d["metrics"], d.get("units") or {}
    print("device: %s   app: %s" % (d.get("device"), d.get("app")))
    print("started %s, fixture %s" % (d.get("startedAt"), d.get("fixture")))
    got = 0
    for k, v in m.items():
        if v is None:
            print("  %-28s not measured" % k)
        else:
            got += 1
            print("  %-28s %10.2f %s" % (k, v, units.get(k, "")))
    lo, hi = flt(m.get("pssAfterLoadMb")), flt(m.get("pssAfterPreviewMb"))
    if lo is not None and hi is not None:
        print("  %-28s %+10.1f MB" % ("memory growth in preview", hi - lo))
    det = d.get("details") or {}
    if det.get("previewFramesDrawn") is not None:
        print("preview: %s frames drawn (%.0f s of video) in %s s at %s" % (det.get("previewFramesDrawn"), flt(det.get("previewSecondsSimulated"), 0), det.get("previewWallSec"), det.get("previewSize")))
    for n in d.get("notes") or []:
        print("note: " + str(n)[:220])
    print("%d of %d numbers measured" % (got, len(m)))
    return 0


def _comfortable(spec, v):
    c = flt(spec.get("comfortable"))
    return c is not None and (v <= c if spec.get("lowerIsBetter", True) else v >= c)


def cmd_budget(a):
    try:
        cur = load_perf(a.report)["metrics"]
        base = load_perf(a.baseline)["metrics"] if a.baseline else None
        bpath = Path(a.budgets) if a.budgets else Path(__file__).with_name("budgets.json")
        budgets = json.loads(bpath.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        print("FAIL " + str(e))
        return 1
    specs = budgets.get("metrics") or {}
    if a.init:
        for k, spec in specs.items():
            v = flt(cur.get(k))
            if v is None:
                print("skip  %-26s not measured, left as it was" % k)
                continue
            lower = spec.get("lowerIsBetter", True)
            spec["baseline"] = v
            spec["target"] = spec.get("comfortable") if _comfortable(spec, v) else round(v * 0.8 if lower else v * 1.2, 2)
            print("init  %-26s baseline %.2f  target %s %s" % (k, v, spec["target"], spec.get("unit", "")))
        bpath.write_text(json.dumps(budgets, indent=2) + "\n", encoding="utf-8")
        print("wrote " + str(bpath))
        return 0
    fails = checked = 0
    for k, spec in specs.items():
        v, lower, unit = flt(cur.get(k)), spec.get("lowerIsBetter", True), spec.get("unit", "")
        if v is None:
            print("skip  %-26s not measured" % k)
            continue
        comfy = _comfortable(spec, v)
        if base is not None:
            b = flt(base.get(k))
            if b is None or b == 0:
                print("skip  %-26s no baseline number" % k)
                continue
            gain = ((b - v) if lower else (v - b)) / abs(b) * 100.0
            ok = comfy or gain >= a.min_gain
            what = "%.2f %s (baseline %.2f, %+.1f%% %s)" % (v, unit, b, gain, "better" if gain >= 0 else "worse") + ("  comfortable" if comfy else "")
        else:
            t = flt(spec.get("target"))
            if t is None and not comfy:
                print("note  %-26s %.2f %s, no target yet (run --init on the first report)" % (k, v, unit))
                continue
            ok = comfy or (v <= t if lower else v >= t)
            what = "%.2f %s (target %s)" % (v, unit, spec.get("target")) + ("  comfortable" if comfy else "")
        checked += 1
        fails += 0 if ok else 1
        print("%s  %-26s %s" % ("PASS" if ok else "FAIL", k, what))
    print("SUMMARY: %d numbers checked, %d failed%s" % (checked, fails, "" if checked else " (nothing to compare yet: run --init on a first report)"))
    return 1 if fails else 0


# ----------------------------------------------------------------------------- stress scripts (step 64 and the limit hunt)
POSES = ["stand_straight", "explain", "point_right", "think", "wave", "walk_a", "walk_b"]
_argb = lambda r, g, b: (0xFF << 24) | (r << 16) | (g << 8) | b
PALETTE = [_argb(231, 76, 60), _argb(52, 152, 219), _argb(46, 204, 113), _argb(241, 196, 15), _argb(155, 89, 182), _argb(255, 127, 80), _argb(26, 188, 156), _argb(255, 255, 255)]
# Cells around the edge of the picture, so shapes stay clear of the figure (the validator warns when a shape is within 0.33 of the
# centre on BOTH axes, so every row below is 0.35 or more away from 0.5).
EDGE_CELLS = [(x, y) for y in (0.06, 0.15, 0.85, 0.94) for x in (0.1, 0.3, 0.5, 0.7, 0.9)] + [(x, y) for x in (0.08, 0.92) for y in (0.3, 0.5, 0.7)]


def make_script(layers, events, seed, captions, noisy=False):
    rng = random.Random(seed)
    step, life = 0.2, 1.4  # a new layer every 0.2 s, each visible 1.4 s: at most 7 at once (the validator warns at 9)
    out = []
    for i in range(layers):
        t = round(i * step, 2)
        if i % 10 == 9:  # a text layer every 2 s; the two slots alternate, so the same slot is used every 4 s and never overlaps
            out.append({"id": "t%04d" % i, "type": "text", "text": "Layer %d" % (i + 1), "slot": "upper" if (i // 10) % 2 == 0 else "center",
                        "fontSize": 0.045, "startSec": t, "endSec": round(t + 1.2, 2), "enterStyle": "fade", "enterDuration": 0.3})
            continue
        x, y = (0.5, 0.5) if noisy else EDGE_CELLS[i % len(EDGE_CELLS)]
        lay = {"id": "s%04d" % i, "type": "shape", "shape": "rect" if i % 3 == 0 else "circle", "x": x, "y": y}
        lay.update({"width": 0.06, "height": 0.04} if i % 3 == 0 else {"radius": 0.03})
        lay.update({"startSec": t, "endSec": round(t + life, 2), "color": rng.choice(PALETTE)})
        out.append(lay)
    total = layers * step + life
    gap = max(0.5, total / max(1, events))
    evs = []
    for i in range(events):
        e = {"timeSec": round(i * gap, 2), "pose": POSES[i % len(POSES)], "duration": 0.4}
        if captions and i % 4 == 0:
            e.update({"caption": "Event %d" % i, "captionDurationSec": 1.5})
        evs.append(e)
    return {"version": "1.0", "events": evs, "blinkEvents": [], "overlayLayers": out, "markers": {}}, max(total, events * gap)


def cmd_stress(a):
    if a.patch_ops:
        doc = [{"op": "replace", "path": "/events/%d/pose" % i, "value": POSES[(i + 1) % len(POSES)]} for i in range(a.patch_ops)]
        note = "patch with %d ops (the app's limit today is set by ScriptPatch.MAX_OPS); it needs a script with at least %d events: stress --events %d" % (a.patch_ops, a.patch_ops, a.patch_ops)
    else:
        doc, secs = make_script(a.layers, a.events, a.seed, a.captions, a.noisy)
        note = "script with %d layers and %d events, about %.0f s long" % (len(doc["overlayLayers"]), len(doc["events"]), secs)
    text = json.dumps(doc, indent=1 if a.pretty else None, separators=None if a.pretty else (",", ":"))
    if a.out:
        Path(a.out).write_text(text, encoding="utf-8")
        print("wrote %s: %s, %.0f KB" % (a.out, note, len(text.encode("utf-8")) / 1024))
    else:
        sys.stdout.write(text + "\n")
        sys.stderr.write("%s, %.0f KB\n" % (note, len(text.encode("utf-8")) / 1024))
    return 0


# ----------------------------------------------------------------------------- gap report (the AI-control and limits gate)
SRC = "app/src/main/java/com/example"
SET_CLASSES = ["AppearanceSettings", "ExportSettings", "AmplitudeSettings", "BackgroundMusicSettings", "ReferenceOverlay", "ThemeSettings"]


def find_repo(arg):
    starts = [Path(arg)] if arg else [Path.cwd(), Path(__file__).resolve().parent]
    for s in starts:
        for p in [s.resolve()] + list(s.resolve().parents):
            if (p / SRC).is_dir():
                return p
    return None


def strip_kt(s):
    """Source without comments (nested ones too), leaving string and character literals alone ("audio/*" must not open a comment)."""
    out, i, n = [], 0, len(s)
    while i < n:
        c = s[i]
        if s.startswith('"""', i):
            j = s.find('"""', i + 3)
            j = n if j < 0 else j + 3
            out.append(s[i:j])
            i = j
        elif c in "\"'":
            j = i + 1
            while j < n and s[j] != c and s[j] != "\n":
                j += 2 if s[j] == "\\" else 1
            j = min(n, j + 1)
            out.append(s[i:j])
            i = j
        elif s.startswith("//", i):
            j = s.find("\n", i)
            i = n if j < 0 else j
        elif s.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if s.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif s.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            out.append(" ")
            i = j
        else:
            out.append(c)
            i += 1
    return "".join(out)


def class_params(text, cls):
    """[(name, type, default)] of a Kotlin primary constructor, or None."""
    m = re.search(r"\bclass\s+%s\s*\(" % re.escape(cls), text)
    if not m:
        return None
    i, depth, in_str, buf, pieces = m.end(), 1, False, [], []
    while i < len(text) and depth > 0:
        c = text[i]
        if in_str:
            buf.append(c)
            if c == "\\" and i + 1 < len(text):
                buf.append(text[i + 1])
                i += 1
            elif c == '"':
                in_str = False
        elif c == '"':
            in_str = True
            buf.append(c)
        elif c in "([{<":
            depth += 1
            buf.append(c)
        elif c in ")]}>":
            depth -= 1
            if depth == 0:
                break
            buf.append(c)
        elif c == "," and depth == 1:
            pieces.append("".join(buf))
            buf = []
        else:
            buf.append(c)
        i += 1
    pieces.append("".join(buf))
    pat = re.compile(r"^\s*(?:@\w+(?:\([^)]*\))?\s+)*(?:private\s+)?(?:val|var)\s+(\w+)\s*:\s*([^=]+?)\s*(?:=\s*(.*))?$", re.S)
    out = []
    for p in pieces:
        m2 = pat.match(p)
        if m2:
            out.append((m2.group(1), m2.group(2).strip(), (m2.group(3) or "").strip()))
    return out


def reach_from(index, root):
    seen, stack = set(), [root]
    while stack:
        c = stack.pop()
        if c in seen or c not in index:
            continue
        seen.add(c)
        for _, t, _ in index[c]:
            stack += [tok for tok in re.findall(r"[A-Z]\w*", t) if tok in index]
    return seen


def cmd_gap(a):
    repo = find_repo(a.repo)
    if not repo:
        print("cannot find %s; run inside the repo or give --repo" % SRC)
        return 2
    files = {p: strip_kt(p.read_text(encoding="utf-8", errors="replace")) for p in (repo / SRC).rglob("*.kt")}
    index = {}
    for p, txt in files.items():
        for name in re.findall(r"\bdata class (\w+)", txt):
            ps = class_params(txt, name)
            if ps is not None:
                index[name] = ps
    # since V3 the AI writes the whole document (DocState: the project plus the app-wide amplitude and app settings), not only the script
    script = reach_from(index, "DocState") if "DocState" in index else reach_from(index, "AnimScript")
    project = reach_from(index, "ProjectDef")
    event_fields = {n for n, _, _ in index.get("ScriptEvent", [])}
    ui = "\n".join(t for p, t in files.items() if "/ui/" in str(p).replace("\\", "/"))
    total = reach = 0
    nocontrol, overlaps = [], []
    print("GAP REPORT  (%s)" % repo)
    print("settings the app has:")
    for c in SET_CLASSES:
        fs = index.get(c)
        if fs is None:
            print("  %-24s not found in the source" % c)
            continue
        where = "per project" if c in project else "app-wide, not in the project"
        total += len(fs)
        got = c in script
        reach += len(fs) if got else 0
        ov = [n for n, _, _ in fs if n in event_fields]
        overlaps += ["%s.%s" % (c, n) for n in ov]
        nc = [n for n, _, _ in fs if not re.search(r"\b%s\s*=" % re.escape(n), ui)]
        nocontrol += ["%s.%s" % (c, n) for n in nc]
        print("  %-24s %3d fields, %s; reachable from the AI's JSON: %s" % (c, len(fs), where, "yes" if got else "NO"))
        if a.all:
            print("      " + ", ".join(n for n, _, _ in fs))
    print("AI can set today as settings: %d of %d fields" % (reach, total))
    print("  the document JSON reaches: %s" % ", ".join(sorted(script)))
    pm = re.search(r"ROOTS[^=\n]*=\s*listOf\(([^)]*)\)", files.get(repo / SRC / "engine/ScriptPatch.kt", ""))
    if pm:
        print("  the old script-relative patch paths start with: %s (a document patch starts with a section)" % ", ".join(re.findall(r'"(\w+)"', pm.group(1))))
    if overlaps:
        print("  %d more have a same-named field in ScriptEvent (a per-event override: changes the look over time, not the base setting): %s" % (len(overlaps), ", ".join(overlaps)))
    print("settings with no control found in ui/ (name match, may miss indirect ones): %d of %d" % (len(nocontrol), total))
    if nocontrol:
        print("  " + ", ".join(nocontrol if a.all else nocontrol[:12]) + ("" if a.all or len(nocontrol) <= 12 else " ... (--all for every name)"))
    lim = re.compile(r"\b(?:const\s+)?val\s+(\w*(?:MAX|LIMIT|CAP)\w*)\s*(?::\s*[\w<>?]+)?\s*=\s*([^\n]+)")
    found = []
    for p, txt in sorted(files.items()):
        for n, v in lim.findall(txt):
            found.append((p.name, n, v.strip()[:30]))
    shown = found if a.all else [f for f in found if re.search(r"PATCH|EDITOR|IMPORT|CHARS|OPS|LAYER|EVENT|LINES|FILE|DEPTH|DURATION|MINUTES|BYTES|SIZE|COUNT", f[1])]
    print("hard limits in code: %d constants (%d shown%s)" % (len(found), len(shown), "" if a.all else ", --all for every one"))
    for f, n, v in shown:
        print("  %-26s %s = %s" % (f, n, v))
    gap = total - reach
    print("RESULT: %s" % ("PASS: the AI can set every settings field" if gap == 0 and total else "FAIL: %d settings fields cannot be set from JSON" % gap))
    return 0 if gap == 0 and total else 1


# ----------------------------------------------------------------------------- the checklist map
KIND = {}
for lo, hi, k in ((1, 5, "MANUAL"), (6, 8, "AUTO"), (9, 11, "MANUAL"), (12, 16, "AUTO"), (17, 17, "MANUAL"), (18, 18, "AUTO"), (19, 39, "SHEET"),
                  (40, 45, "MANUAL"), (46, 55, "SHEET"), (56, 59, "MANUAL"), (60, 60, "SHEET"), (61, 62, "AUTO"), (63, 63, "SHEET"), (64, 64, "AUTO")):
    for s in range(lo, hi + 1):
        KIND[s] = k
STEPS = [
    ("1-5", "MANUAL", "install, old project plays, background check, Export panel sentence, smoke test", "screenshots and copied text"),
    ("6-8", "AUTO", "self-test: 14 audio cells, verdict, 4 parity frames", "diag diagnostics_report.json"),
    ("9-11", "MANUAL", "report files, re-run the quick check, kill the app mid-check", "text on screen"),
    ("12-15", "AUTO", "exports: Canvas and GLES, portrait, landscape, dual", "exports DIR --aspect A --res R --seconds S; pair CANVAS GLES"),
    ("16", "AUTO", "3+ minute export (file valid and full length; heat, time and Cancel stay MANUAL)", "exports FILE --seconds S"),
    ("17", "MANUAL", "Auto picks what step 10 said", "the sentence under Renderer"),
    ("18", "AUTO", "older figure and stress clips are valid", "exports DIR"),
    ("19-26", "SHEET", "acting A/B: settle, expressions, eyes, mood, walk, verbs, emotes, mouth", "sheet NORMAL.mp4 --step N --vs OFF.mp4"),
    ("27-32", "SHEET", "kinetic text", "sheet CANVAS.mp4 --step N; pair CANVAS GLES"),
    ("33-39", "SHEET", "behaviors (the scrub test 39a is yours)", "sheet FILE --step N"),
    ("40-45", "MANUAL", "markers, repair prompt, validator rules, first play of audio reactions", "dialogs and timing"),
    ("46-55", "SHEET", "audio reactions, transitions, emitters, camera, counter, chart", "sheet FILE --step N; pair CANVAS GLES"),
    ("56-59", "MANUAL", "transcript, prompt pack, review sheet, patch", "dialogs and the share sheet"),
    ("60", "SHEET", "rect burst", "sheet FILE --step 60 --from T --to T"),
    ("61", "AUTO", "1:1 and 4:5 exports (1088x1088 and 1088x1360)", "exports DIR --aspect 1:1 --res 1080p"),
    ("62", "AUTO", "SRT file", "srt FILE.srt --script SCRIPT.json"),
    ("63", "SHEET", "hands and feet", "sheet FILE --step 63 --from T --to T"),
    ("64", "AUTO", "big script (the file is made for you; crash or no crash is yours)", "stress --layers 447 --out big.json"),
    ("65", "MANUAL", "GLES check lines: the size probe and the 720p text frames", "the self-test text; diag diagnostics_report.json"),
    ("66", "MANUAL", "evidence: the self-test shares the export log", "the shared files"),
    ("67", "SHEET", "caption line breaks match, Canvas and GLES", "pair CANVAS.mp4 GLES.mp4"),
    ("68", "MANUAL", "repair prompt hints", "the copied text"),
    ("69", "AUTO", "GLES at 1080p 9:16", "exports FILE --aspect 9:16 --res 1080p"),
    ("70", "AUTO", "overlay text sharpness on GLES", "diag diagnostics_report.json"),
    ("71", "SHEET", "open mouth stays below the eyes", "sheet FILE --from 33 --to 35"),
    ("72", "MANUAL", "grouped repair prompt", "the copied text"),
    # V3 (the counts below stay the V2 map of 1-64): steps 73 on are in TEST_CHECKLIST.md section 9.
    ("73", "AUTO", "perf group of the self-test: the numbers, then against the budgets", "perf perf_report.json; budget perf_report.json --baseline BASE.json"),
    ("74", "MANUAL", "staging build installs, opens, and the self-test passes on it", "the self-test text; diag diagnostics_report.json; perf perf_report.json"),
    ("75", "MANUAL", "document group of the self-test passes (settings, text, patch, history); undo and the kept history in the editor", "the self-test text: the DOCUMENT GROUP line"),
    ("76", "MANUAL", "whole-document JSON editor: a change elsewhere keeps the cursor; the large script stays usable", "your eyes"),
    ("77", "MANUAL", "Settings screen made from the registry: 21 controls, kept, seen by playback and the document, one undo per drag", "your eyes"),
    ("78", "MANUAL", "Editor tabs made from the registry: values and chips right, one undo per drag, text boxes keep the cursor, the document and controls agree", "your eyes"),
    ("79", "MANUAL", "Live console: patches apply while playing, clipboard apply, undo, redo, tap a history line, the keyboard leaves preview and box visible", "your eyes"),
    ("80", "MANUAL", "Incremental preview: live edits while playing do not restart anything; scrubbing while playing or paused keeps sound and picture together", "your eyes"),
    ("81", "MANUAL", "App control prompt: the AI's script and settings objects paste where the prompt says; the Script view refuses a settings object", "your eyes"),
    ("82", "MANUAL", "A 10,000-layer project imports, reopens after a restart, is edited part by part and plays", "your eyes"),
    ("83", "MANUAL", "synthesized cues play in the preview and both exports; the self-test renders the reference samples", "listen to the preview and both exports"),
    ("84", "MANUAL", "The Sounds tab makes, edits, auditions and places sounds; the Pack prompt gets an AI to write its own", "listen and look"),
    ("85", "MANUAL", "the 14 built-in sounds play from their recipes", "your ears"),
    ("86", "MANUAL", "imported pictures and sounds on the timeline", "your eyes and ears; exports FILE --audio yes"),
    ("87", "MANUAL", "finger drawing, and drawings in the export", "your eyes"),
    ("88", "MANUAL", "video clips: preview, export speed and heat", "exports FILE; sheet FILE --from T0 --to T1"),
    ("89", "MANUAL", "speed, reverse, filters and colour adjust", "your eyes and ears"),
    ("90", "MANUAL", "an imported voice moves the figure", "your eyes and ears; exports FILE --audio yes"),
    ("91", "MANUAL", "step grid for music patterns", "your eyes and ears"),
    ("92", "MANUAL", "app look: accent colour, light or dark, spacing", "your eyes"),
]


def cmd_steps(a):
    n = {}
    for k in KIND.values():
        n[k] = n.get(k, 0) + 1
    print("AUTO = a number decides. SHEET = frames for the eye (yours or mine). MANUAL = only the phone in your hand can tell.")
    for rng, kind, what, how in STEPS:
        print("%-6s %-6s %s\n              -> %s" % (rng, kind, what, how))
    print("\n%d steps: AUTO %d, SHEET %d, MANUAL %d" % (len(KIND), n.get("AUTO", 0), n.get("SHEET", 0), n.get("MANUAL", 0)))
    print("Simplest route: do the exports in the app, then run  python3 rigcheck.py pack  and upload what it lists.")
    return 0


# ----------------------------------------------------------------------------- self-test (checks this tool on this machine)
def cmd_selftest(a):
    need_ffmpeg()
    enc = sh(["ffmpeg", "-hide_banner", "-encoders"])[1]
    vcodec = ["-c:v", "libx264", "-pix_fmt", "yuv420p"] if " libx264 " in enc else ["-c:v", "mpeg4"]
    results = []

    def check(name, ok, detail=""):
        ok = bool(ok)
        results.append(ok)
        print("%s %s%s" % ("ok  " if ok else "FAIL", name, "" if ok else "  <- " + detail))

    def run(*argv):
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            try:
                rc = main(list(argv))
            except SystemExit as e:
                rc = e.code if isinstance(e.code, int) else 2
        return rc, buf.getvalue()

    with tempfile.TemporaryDirectory() as td:
        td = Path(td)

        def mk(name, v, au, dur=6):
            cmd = ["ffmpeg", "-hide_banner", "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "%s:duration=%d" % (v, dur)]
            cmd += (["-f", "lavfi", "-i", "%s:duration=%d" % (au, dur)] + ["-c:a", "aac", "-shortest"]) if au else ["-an"]
            rc, _, err = sh(cmd + vcodec + [str(td / name)])
            if rc != 0:
                print("FAIL could not make %s: %s" % (name, err.strip()[-160:]))
            return td / name

        src = "testsrc2=size=288x512:rate=30"
        ok = mk("ok.mp4", src, "sine=frequency=440")
        silent = mk("silent.mp4", src, "anullsrc=r=44100:cl=stereo")
        black = mk("black.mp4", "color=c=black:size=288x512:rate=30", "sine=frequency=440")
        noaud = mk("noaudio.mp4", src, None)
        short = mk("short.mp4", src, "sine=frequency=440", 2)
        g1 = mk("g1.mp4", "color=c=0x808080:size=288x512:rate=30", "anullsrc=r=44100:cl=stereo")
        g2 = mk("g2.mp4", "color=c=0x949494:size=288x512:rate=30", "anullsrc=r=44100:cl=stereo")
        raw = ok.read_bytes()
        (td / "cut.mp4").write_bytes(raw[: len(raw) * 4 // 10])
        base = ["--size", "288x512", "--fps", "30", "--seconds", "6"]
        rc, out = run("exports", str(ok), *base, "--audio", "yes")
        check("exports: a good file passes", rc == 0 and "[PASS]" in out, out[-300:])
        rc, out = run("exports", str(silent), *base, "--audio", "yes")
        check("exports: silent audio fails", rc == 1 and "silent" in out, out[-300:])
        rc, out = run("exports", str(black), *base)
        check("exports: a black picture fails", rc == 1 and "black" in out, out[-300:])
        rc, out = run("exports", str(noaud), *base, "--audio", "yes")
        check("exports: missing audio fails", rc == 1 and "no audio stream" in out, out[-300:])
        rc, out = run("exports", str(short), *base)
        check("exports: wrong length fails", rc == 1 and "expected 6.0" in out, out[-300:])
        rc, out = run("exports", str(ok), "--size", "1088x1920")
        check("exports: wrong size fails", rc == 1 and "expected 1088x1920" in out, out[-300:])
        rc, out = run("exports", str(td / "cut.mp4"), *base)
        check("exports: a cut-off file fails", rc == 1, out[-300:])
        check("app sizes match the checklist (1088x1088, 1088x1360, 1088x1920, 720x1280)",
              app_dims("1:1", "1080p") == (1088, 1088) and app_dims("4:5", "1080p") == (1088, 1360) and app_dims("9:16", "1080p") == (1088, 1920) and app_dims("9:16", "720p") == (720, 1280))
        rc, out = run("pair", str(ok), str(ok))
        check("pair: identical files differ by 0", rc == 0 and "mean difference 0.00" in out, out[-300:])
        rc, out = run("pair", str(g1), str(g2), "--out", str(td / "pairs"))
        check("pair: a known difference of 20 reads as 20", "mean difference 20.00" in out and list((td / "pairs").glob("*.png")), out[-300:])
        rc, out = run("sheet", str(ok), "--from", "1", "--to", "5", "--out", str(td / "s"))
        check("sheet: a contact sheet is written", rc == 0 and list((td / "s").glob("sheet_*.png")), out[-300:])
        rc, out = run("sheet", str(ok), "--step", "19", "--vs", str(silent), "--out", str(td / "s"), "--jpg")
        check("sheet: step window, A over B, clipped to the file", rc == 0 and list((td / "s").glob("sheet_s19_settle.jpg")), out[-300:])
        good = "1\n00:00:00,000 --> 00:00:01,500\nHello there\n\n2\n00:00:02,000 --> 00:00:03,000\nSecond cue\n\n3\n00:00:04,500 --> 00:00:05,000\nThird\n"
        (td / "good.srt").write_text(good, encoding="utf-8")
        (td / "bad.srt").write_text(good.replace("00:00:03,000", "00:00:01,000").replace("\n2\n", "\n7\n"), encoding="utf-8")
        script = {"markers": {"m": 4.5}, "events": [{"timeSec": 0, "caption": "Hello there"}, {"timeSec": 2.0, "caption": "Second cue"}, {"timeSec": "@m", "caption": "Third"}]}
        (td / "s.json").write_text(json.dumps(script), encoding="utf-8")
        rc, out = run("srt", str(td / "good.srt"), "--script", str(td / "s.json"))
        check("srt: a good file matches its script (marker times included)", rc == 0 and "3 captions, the file 3 cues" in out and "[PASS]" in out, out[-300:])
        rc, out = run("srt", str(td / "bad.srt"))
        check("srt: a broken file fails", rc == 1, out[-300:])
        rc, out = run("stress", "--layers", "447", "--events", "40", "--captions", "--out", str(td / "big.json"))
        doc = json.loads((td / "big.json").read_text(encoding="utf-8"))
        ls = doc["overlayLayers"]
        peak = max(sum(1 for m in ls if m["startSec"] <= l["startSec"] < m["endSec"]) for l in ls)
        check("stress: 447 layers, 40 events, at most 8 visible at once", len(ls) == 447 and len(doc["events"]) == 40 and peak <= 8, "layers %d events %d peak %d" % (len(ls), len(doc["events"]), peak))
        rc, out = run("stress", "--patch-ops", "250", "--out", str(td / "p.json"))
        check("stress: a patch of 250 ops", len(json.loads((td / "p.json").read_text(encoding="utf-8"))) == 250, out[-200:])
        rc, out = run("stress", "--layers", "30", "--events", "5", "--noisy", "--out", str(td / "n.json"))
        nz = json.loads((td / "n.json").read_text(encoding="utf-8"))["overlayLayers"]
        check("stress: --noisy puts every shape on the figure", all((l["x"], l["y"]) == (0.5, 0.5) for l in nz if l["type"] == "shape"), out[-200:])
        cells = [{"label": "%s %s" % (b, c), "backend": b, "sources": c.split("+"), "pass": True, "error": None, "failures": []} for b in ("CANVAS", "GLES") for c in CELLS]
        rep = {"device": "test", "app": "x", "startedAt": "now", "totalSec": 90, "complete": True, "storedVerdictBefore": "none", "verdict": {"result": "PASS", "failures": []},
               "thresholds": {}, "audioMatrix": cells, "parity": {"canvasDurationSec": 3.0, "glesDurationSec": 3.0, "frames": [{"timeSec": 0.5, "pass": True, "offsetPx": 0.2, "meanAbsDiff": 1.0, "laplacianRatio": 1.0, "edgeAaRatio": 1.0, "mouthInkRatio": 1.0}]}, "notes": []}
        (td / "d.json").write_text(json.dumps(rep), encoding="utf-8")
        rc, out = run("diag", str(td / "d.json"))
        check("diag: a clean report prints 7 rows and passes", rc == 0 and out.count("PASS") >= 15, out[-300:])
        cells[9]["pass"], cells[9]["failures"] = False, ["music was silent"]
        rep["verdict"] = {"result": "FAIL", "failures": ["GLES music"]}
        (td / "d2.json").write_text(json.dumps(rep), encoding="utf-8")
        rc, out = run("diag", str(td / "d2.json"))
        check("diag: a failing cell is named and fails the run", rc == 1 and "FAIL GLES" in out and "music was silent" in out, out[-300:])
        bud = json.loads(Path(__file__).with_name("budgets.json").read_text(encoding="utf-8"))["metrics"]
        keys = list(bud)
        slow = dict(zip(keys, (3000, 20, 40, 400, 500, 0.3, 0.5, 17)))
        good = {k: (v * 0.7 if bud[k]["lowerIsBetter"] else v * 1.5) for k, v in slow.items()}
        worse = {k: (v * 1.1 if bud[k]["lowerIsBetter"] else v * 0.9) for k, v in slow.items()}
        calm = dict(zip(keys, (1000, 5, 10, 200, 250, 2.0, 2.0, 8)))

        def perf_file(name, vals):
            doc = {"schema": 1, "kind": "perf", "fixture": "perf_v1", "startedAt": "now", "app": "x", "device": "test", "metrics": vals,
                   "units": {k: bud[k]["unit"] for k in keys}, "details": {"previewFramesDrawn": 4320, "previewSecondsSimulated": 180, "previewWallSec": 40, "previewSize": "540x960"}, "notes": ["a note"]}
            (td / name).write_text(json.dumps(doc), encoding="utf-8")
            return str(td / name)
        rc, out = run("perf", perf_file("p_slow.json", dict(slow, exportGlesXRealtime=None)))
        check("perf: every metric is printed and an unmeasured one is named", rc == 0 and all(k in out for k in keys) and "not measured" in out and "7 of 8 numbers measured" in out and "memory growth" in out, out[-300:])
        (td / "bad.json").write_text("{}", encoding="utf-8")
        rc, out = run("perf", str(td / "bad.json"))
        check("perf: a file that is not a perf report fails", rc == 1 and "not a perf_report.json" in out, out[-200:])
        shutil.copy(Path(__file__).with_name("budgets.json"), td / "b.json")
        rc, out = run("budget", perf_file("p_slow2.json", slow), "--budgets", str(td / "b.json"), "--init")
        nb = json.loads((td / "b.json").read_text(encoding="utf-8"))["metrics"]
        check("budget --init: baseline is the report, target 20 percent better (a comfortable number: the comfort edge)",
              rc == 0 and nb["pssAfterLoadMb"]["baseline"] == 400 and nb["pssAfterLoadMb"]["target"] == 320.0 and nb["exportCanvasXRealtime"]["target"] == 0.36, out[-300:])
        rc, out = run("budget", perf_file("p_good.json", good), "--baseline", perf_file("p_base.json", slow))
        check("budget: a 30 percent gain on every number passes against the baseline", rc == 0 and "0 failed" in out and "FAIL" not in out, out[-400:])
        rc, out = run("budget", perf_file("p_worse.json", worse), "--baseline", perf_file("p_base2.json", slow))
        check("budget: a regression fails and is named", rc == 1 and "FAIL  pssAfterLoadMb" in out and "worse" in out, out[-400:])
        rc, out = run("budget", perf_file("p_calm.json", calm), "--baseline", perf_file("p_base3.json", calm))
        check("budget: numbers inside the comfort zone pass without a gain", rc == 0 and "0 failed" in out, out[-300:])
        rc, out = run("budget", perf_file("p_slow3.json", slow), "--budgets", str(td / "b.json"))
        check("budget: against the targets of an initialised file the baseline itself misses them", rc == 1 and "FAIL" in out, out[-300:])
        src = td / "packsrc"
        src.mkdir()
        for k, nm in enumerate((ok, g1, g2)):
            shutil.copy(nm, src / ("e%d.mp4" % k))
            os.utime(src / ("e%d.mp4" % k), (1700000000 + k * 100, 1700000000 + k * 100))
        (src / "big.mp4").write_bytes((src / "e0.mp4").read_bytes())  # stays the largest after e0 is shrunk below
        os.utime(src / "big.mp4", (1700000500, 1700000500))
        rc, out = run("pack", str(src), "--newest", "4", "--max-mb", "0.06", "--pairs", "1-2", "--out", str(td / "pk"))
        smalls = sorted((td / "pk").glob("export*.mp4"))
        rt = (td / "pk" / "report.txt").read_text(encoding="utf-8") if (td / "pk" / "report.txt").exists() else ""
        check("pack: 4 upload files that play (shrunk or copied), plus report.txt with the checks and the comparison",
              rc == 0 and len(smalls) == 4 and all(probe(x)[0] for x in smalls) and "SUMMARY: 4 exports checked" in rt and "mean difference" in rt, out[-500:])
        rc, out = run("steps")
        check("steps: all 64 steps are mapped", rc == 0 and "64 steps: AUTO 12, SHEET 33, MANUAL 19" in out, out[-200:])
        repo = find_repo(None)
        if repo:
            rc, out = run("gap", "--repo", str(repo))
            check("gap: reads the repo's settings classes", rc in (0, 1) and "settings the app has" in out and "AppearanceSettings" in out, out[-300:])
        else:
            print("skip gap (run inside the repo to include it)")
    print("SELFTEST: %d of %d passed%s" % (sum(results), len(results), "" if not grab.no_text else "  (this ffmpeg cannot draw text; sheets have no time labels, the times are printed instead)"))
    return 0 if all(results) else 1


# ----------------------------------------------------------------------------- command line
def add_expect(p):
    p.add_argument("--aspect", choices=["9:16", "16:9", "1:1", "4:5"])
    p.add_argument("--res", choices=["360p", "720p", "1080p"])
    p.add_argument("--size", help="exact WxH, instead of --aspect and --res")
    p.add_argument("--fps", type=float)
    p.add_argument("--seconds", type=float, help="expected length")
    p.add_argument("--tol", type=float, default=1.5, help="length tolerance in seconds (default 1.5)")
    p.add_argument("--bitrate", type=float, help="the Mbit/s you set")
    p.add_argument("--audio", choices=["yes", "no", "auto"], default="auto")


def main(argv=None):
    ap = argparse.ArgumentParser(prog="rigcheck.py", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("steps").set_defaults(fn=cmd_steps)
    sub.add_parser("selftest").set_defaults(fn=cmd_selftest)
    p = sub.add_parser("diag")
    p.add_argument("report")
    p.set_defaults(fn=cmd_diag)
    p = sub.add_parser("perf")
    p.add_argument("report")
    p.set_defaults(fn=cmd_perf)
    p = sub.add_parser("budget")
    p.add_argument("report")
    p.add_argument("--baseline", help="an earlier perf_report.json: every number must be at least --min-gain percent better, or comfortable")
    p.add_argument("--budgets", help="default: budgets.json beside this tool")
    p.add_argument("--min-gain", type=float, default=20.0)
    p.add_argument("--init", action="store_true", help="write baseline and target into the budgets file from this report")
    p.set_defaults(fn=cmd_budget)
    p = sub.add_parser("exports")
    p.add_argument("paths", nargs="*")
    add_expect(p)
    p.add_argument("--newest", type=int, help="only the newest N files")
    p.add_argument("--expect-count", type=int, help="how many files there should be (2 for a dual export)")
    p.add_argument("--json", help="also write the results here")
    p.set_defaults(fn=cmd_exports)
    p = sub.add_parser("pack", help="check, shrink and report the newest exports in one go")
    p.add_argument("paths", nargs="*", help="folder or files; default ~/storage/movies/RigScript")
    p.add_argument("--newest", type=int, default=8, help="how many of the newest exports (default 8)")
    p.add_argument("--pairs", default="1-2,3-4", help="which exports to compare, 1 is the oldest (default 1-2,3-4)")
    p.add_argument("--max-mb", type=float, default=24.0, help="exports above this size are shrunk to it (default 24)")
    p.add_argument("--out", help="where to put the upload files (default ~/storage/downloads/rigscript_devicepass)")
    p.add_argument("--diag", nargs="*", default=[], help="diagnostics_summary.txt and diagnostics_report.json to include")
    p.set_defaults(fn=cmd_pack)
    p = sub.add_parser("pair")
    p.add_argument("a", help="Canvas export")
    p.add_argument("b", help="GLES export")
    p.add_argument("--every", type=float, default=2.0, help="seconds between compared frames")
    p.add_argument("--out", help="folder for pictures of the worst moments")
    p.set_defaults(fn=cmd_pair)
    p = sub.add_parser("sheet")
    p.add_argument("file")
    p.add_argument("--step", type=int)
    p.add_argument("--from", dest="t0", type=float)
    p.add_argument("--to", dest="t1", type=float)
    p.add_argument("--vs", help="second file, shown under the first (Off under Normal)")
    p.add_argument("--n", type=int, help="frames (default 8, or 6 with --vs)")
    p.add_argument("--out", default="rigcheck_out")
    p.add_argument("--jpg", action="store_true", help="smaller file")
    p.set_defaults(fn=cmd_sheet)
    p = sub.add_parser("srt")
    p.add_argument("file")
    p.add_argument("--script")
    p.set_defaults(fn=cmd_srt)
    p = sub.add_parser("stress")
    p.add_argument("--layers", type=int, default=447)
    p.add_argument("--events", type=int, default=40)
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--captions", action="store_true")
    p.add_argument("--noisy", action="store_true", help="put every shape on the figure: one validator warning per shape (tests a long warning list)")
    p.add_argument("--patch-ops", type=int, help="write a patch of N replace ops instead of a script")
    p.add_argument("--pretty", action="store_true")
    p.add_argument("--out")
    p.set_defaults(fn=cmd_stress)
    p = sub.add_parser("gap")
    p.add_argument("--repo")
    p.add_argument("--all", action="store_true")
    p.set_defaults(fn=cmd_gap)
    args = ap.parse_args(argv)
    return args.fn(args)


if __name__ == "__main__":
    sys.exit(main())

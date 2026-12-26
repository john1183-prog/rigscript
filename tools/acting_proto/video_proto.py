#!/usr/bin/env python3
"""Python twin of engine/media/VideoMath.kt (L4.5): which frame of a video shows at a time, when to seek, and
YUV 4:2:0 to ARGB with rotation and integer downsampling. Checked against ffmpeg as the reference decoder.
  python3 tools/acting_proto/video_proto.py      (needs ffmpeg; writes tools/acting_proto/out/video_proto.png)"""
import bisect, json, os, subprocess, tempfile

TOL_US = 1000

# ---------------------------------------------------------------------------------------------- frames
def index_at(pts, source_sec):
    """pts: sorted microseconds. The last frame that has started by source_sec (first/last outside the file)."""
    t = pts[0] + int(source_sec * 1e6) + TOL_US
    return max(0, min(len(pts) - 1, bisect.bisect_right(pts, t) - 1))

def seek_from(sync, current, wanted):
    """-1: decode forward from current. Else the sync frame to seek to."""
    k = bisect.bisect_right(sync, wanted) - 1
    s = sync[k] if k >= 0 else 0
    if current >= 0 and wanted > current and s <= current + 1:
        return -1
    return s

# ---------------------------------------------------------------------------------------------- colour
K = {"601": (0.299, 0.114), "709": (0.2126, 0.0722), "2020": (0.2627, 0.0593)}

def coeffs(std, full):
    kr, kb = K[std]; kg = 1 - kr - kb
    ys = 1.0 if full else 255 / 219
    cs = 1.0 if full else 255 / 224
    q = lambda v: int(round(v * 65536))
    return (q(ys), 0 if full else 16,
            q(2 * (1 - kr) * cs),                 # rv
            q(2 * kr * (1 - kr) / kg * cs),       # gv
            q(2 * kb * (1 - kb) / kg * cs),       # gu
            q(2 * (1 - kb) * cs))                 # bu

def pixel(c, y, u, v):
    ys, yo, rv, gv, gu, bu = c
    l = (y - yo) * ys + 32768; u -= 128; v -= 128
    cl = lambda x: 0 if x < 0 else 255 if x > 255 else x
    return (cl((l + rv * v) >> 16), cl((l - gv * v - gu * u) >> 16), cl((l + bu * u) >> 16))

def out_index(i, j, w, h, rot):
    """Where pixel (i, j) of the unrotated w x h picture lands after a clockwise turn of rot degrees."""
    if rot == 90: return i * h + (h - 1 - j)
    if rot == 180: return (h - 1 - j) * w + (w - 1 - i)
    if rot == 270: return (w - 1 - i) * h + j
    return j * w + i

# ---------------------------------------------------------------------------------------------- checks
def main():
    from PIL import Image
    d = tempfile.mkdtemp()
    def ff(*a): subprocess.run(["ffmpeg", "-v", "error", "-y", *a], check=True)
    out = os.path.join(os.path.dirname(__file__), "out"); os.makedirs(out, exist_ok=True)
    sheet = []
    for std in ("601", "709"):
        for full in (False, True):
            c = coeffs(std, full)
            worst = 0
            for y in range(0, 256, 3):
                for u in range(0, 256, 5):
                    for v in range(0, 256, 5):
                        kr, kb = K[std]; kg = 1 - kr - kb
                        yf = y if full else (y - 16) * 255 / 219
                        s = 1 if full else 255 / 224
                        pb, pr = (u - 128) * s, (v - 128) * s
                        r = yf + 2 * (1 - kr) * pr; b = yf + 2 * (1 - kb) * pb
                        g = yf - 2 * kb * (1 - kb) / kg * pb - 2 * kr * (1 - kr) / kg * pr
                        ref = [min(255, max(0, x)) for x in (r, g, b)]
                        worst = max(worst, max(abs(a - b_) for a, b_ in zip(pixel(c, y, u, v), ref)))
            print("fixed point", std, "full" if full else "limited", "coeffs", c, "worst error %.2f" % worst)
        # against ffmpeg's own matrix on a real picture
        yuv = os.path.join(d, std + ".yuv"); rgb = os.path.join(d, std + ".png")
        m = "bt601" if std == "601" else "bt709"
        ff("-f", "lavfi", "-i", "smptehdbars=size=320x180", "-frames:v", "1", "-vf",
           "scale=out_color_matrix=%s:out_range=tv,format=yuv420p" % m, "-f", "rawvideo", yuv)
        ff("-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", "320x180", "-i", yuv, "-vf",
           "scale=in_color_matrix=%s:in_range=tv:flags=neighbor+full_chroma_int+accurate_rnd,format=rgb24" % m, rgb)
        raw = open(yuv, "rb").read(); W, H = 320, 180
        ref = Image.open(rgb).convert("RGB")
        mine = Image.new("RGB", (W, H)); c = coeffs(std, False)
        px = mine.load()
        for j in range(H):
            for i in range(W):
                k = (j // 2) * (W // 2) + i // 2
                px[i, j] = pixel(c, raw[j * W + i], raw[W * H + k], raw[W * H + W * H // 4 + k])
        diff = [abs(a - b) for p, q in zip(mine.getdata(), ref.getdata()) for a, b in zip(p, q)]
        print("vs ffmpeg", std, "mean abs diff %.3f, 99.9th pct %d" % (sum(diff) / len(diff), sorted(diff)[int(len(diff) * .999)]))
        sheet += [ref, mine]
    im = Image.new("RGB", (640, 360))
    for n, s in enumerate(sheet): im.paste(s, ((n % 2) * 320, (n // 2) * 180))
    im.save(os.path.join(out, "video_proto.png"))
    # frame choice on a real file with B frames
    mp4 = os.path.join(d, "b.mp4")
    ff("-f", "lavfi", "-i", "testsrc2=size=160x120:rate=30000/1001", "-t", "3", "-c:v", "libx264", "-bf", "3", "-g", "20", mp4)
    pk = json.loads(subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "packet=pts_time,flags",
                                    "-of", "json", mp4], capture_output=True, text=True, check=True).stdout)["packets"]
    pts = sorted(int(round(float(p["pts_time"]) * 1e6)) for p in pk)
    sync = sorted(pts.index(int(round(float(p["pts_time"]) * 1e6))) for p in pk if "K" in p["flags"])
    print("frames", len(pts), "decode order differs:", [float(p["pts_time"]) for p in pk] != sorted(float(p["pts_time"]) for p in pk), "sync", sync)
    # an export at 30 fps of a 29.97 fps file: every step is 0 or 1 frame, never backwards, never a skip
    idx = [index_at(pts, n / 30) for n in range(90)]
    print("steps", sorted(set(b - a for a, b in zip(idx, idx[1:]))), "last", idx[-1])

if __name__ == "__main__":
    main()

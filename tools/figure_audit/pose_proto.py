#!/usr/bin/env python3
"""The natural built-in poses, designed as absolute screen angles (0 right, 90 down) and turned into the rig's offsets.
    pose_proto.py --sheet out.png     draws them (head over the upper arms, feet grounded)
    pose_proto.py --kotlin            prints the offset table for engine/NaturalPoses.kt"""
import sys, math
import numpy as np, cv2

# bone: torso head ua_r la_r ua_l la_l ul_r ll_r ul_l ll_l
DEF = [-90, 0, 160, 10, -160, -10, 80, 5, 100, -5]
PAR = [-1, 0, 0, 2, 0, 4, -1, 6, -1, 8]
LEN = [0.22, 0.08, 0.12, 0.10, 0.12, 0.10, 0.14, 0.14, 0.14, 0.14]
NAMES = ["torso", "head", "upper_arm_r", "lower_arm_r", "upper_arm_l", "lower_arm_l",
         "upper_leg_r", "lower_leg_r", "upper_leg_l", "lower_leg_l"]
STAND = dict(t=-90, h=0, ar=(62, 78), al=(118, 102), lr=(80, 85), ll=(100, 95), lift=0.0)


def p(**kw):
    d = dict(STAND); d.update(kw); return d


def mir(a):
    return (180 - a[0], 180 - a[1])


POSES = {
    "stand_straight": p(),
    "wave": p(t=-92, h=7, ar=(6, -76), al=(114, 100)),
    "think": p(t=-88, h=8, ar=(40, -100), al=(100, 6)),
    "explain": p(h=-4, ar=(52, -14), al=mir((56, -8))),
    "walk_a": p(ar=(56, 38), al=(116, 108), lr=(79, 87), ll=(121, 68)),
    "walk_b": p(ar=(64, 72), al=(124, 142), lr=(59, 112), ll=(101, 93)),
    "jog_a": p(h=3, ar=(48, -48), al=(122, 62), lr=(78, 88), ll=(132, 56), lift=0.018),
    "jog_b": p(h=-3, ar=(58, 118), al=mir((48, -48)), lr=(48, 124), ll=(102, 92), lift=0.018),
    "jump": p(ar=(-38, -66), al=mir((-38, -66)), lr=(60, 110), ll=(120, 70), lift=0.085),
    "tired": p(t=-79, h=17, ar=(80, 94), al=(102, 90), lr=(72, 95), ll=(108, 86)),
    "lazy": p(t=-84, h=-10, ar=(40, 131), al=(104, 95), lr=(83, 87), ll=(113, 90)),
    "sleepy": p(t=-83, h=27, ar=(84, 94), al=(104, 92), lr=(78, 87), ll=(102, 93)),
    "confused": p(t=-92, h=-11, ar=(2, -118), al=(112, 100)),
    "excited": p(ar=(-8, -76), al=mir((-12, -72)), lr=(72, 82), ll=(108, 98), lift=0.025),
    "point_up": p(h=-6, ar=(-38, -80), al=(114, 102)),
    "celebrate": p(ar=(-28, -55), al=mir((-28, -55)), lr=(70, 80), ll=(110, 100), lift=0.02),
    "sit": p(ar=(58, 74), al=mir((58, 74)), lr=(20, 94), ll=(160, 86)),
    "present": p(h=7, ar=(24, -22), al=(112, 92)),
    "point_self": p(h=6, ar=(60, -147), al=(114, 101)),
}


def offsets(s):
    want_abs = [s["t"], None, s["ar"][0], s["ar"][1], s["al"][0], s["al"][1], s["lr"][0], s["lr"][1], s["ll"][0], s["ll"][1]]
    out, ab = [], []
    for i in range(10):
        base = ab[PAR[i]] if PAR[i] >= 0 else 0
        if i == 1:
            off = s["h"]
        else:
            off = want_abs[i] - base - DEF[i]
            off = (off + 180) % 360 - 180
        out.append(off)
        ab.append(base + DEF[i] + off)
    return out, ab


def joints(s):
    _, ab = offsets(s)
    st, en = [None] * 10, [None] * 10
    for i in range(10):
        st[i] = en[PAR[i]] if PAR[i] >= 0 else (0.0, 0.0)
        a = math.radians(ab[i])
        en[i] = (st[i][0] + LEN[i] * math.cos(a), st[i][1] + LEN[i] * math.sin(a))
    return st, en


STAND_DEPTH = 0.14 * (math.sin(math.radians(80)) + math.sin(math.radians(85)))


def ground_offset(s):
    st, en = joints(s)
    return STAND_DEPTH - max(en[7][1], en[9][1]) - s["lift"]


def sheet(path, cols=5, tw=240, th=300):
    names = list(POSES)
    rows = (len(names) + cols - 1) // cols
    img = np.full((rows * th, cols * tw, 3), (46, 26, 26), np.uint8)
    k = 400.0
    for n, name in enumerate(names):
        s = POSES[name]
        st, en = joints(s)
        ox, oy = n % cols * tw + tw / 2, n // cols * th + 170 + ground_offset(s) * k
        P = lambda q: (int(round((ox + q[0] * k) * 16)), int(round((oy + q[1] * k) * 16)))
        w = max(1, int(round(0.06 * k)))
        gy = int(n // cols * th + 170 + (STAND_DEPTH + 0.03) * k)
        cv2.line(img, (n % cols * tw, gy), (n % cols * tw + tw, gy), (90, 60, 60), 1)
        def limb(i):
            cv2.line(img, P(st[i]), P(en[i]), (255, 0, 0), w, cv2.LINE_AA, 4)
        for i in (0, 6, 7, 8, 9, 2, 4):
            limb(i)
        hc = en[1]
        cv2.circle(img, P(hc), int(0.072 * k * 16), (255, 0, 0), -1, cv2.LINE_AA, 4)
        for ex in (-0.025, 0.025):
            cv2.circle(img, P((hc[0] + ex, hc[1] - 0.004)), int(0.011 * k * 16), (20, 13, 13), -1, cv2.LINE_AA, 4)
        cv2.line(img, P((hc[0] - 0.025, hc[1] + 0.035)), P((hc[0] + 0.025, hc[1] + 0.035)), (20, 13, 13), 3, cv2.LINE_AA, 4)
        for i in (3, 5):
            limb(i)
        cv2.putText(img, name, (n % cols * tw + 4, n // cols * th + 14), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (230, 230, 240), 1, cv2.LINE_AA)
    cv2.imwrite(path, img)


if __name__ == "__main__":
    if sys.argv[1] == "--sheet":
        sheet(sys.argv[2])
    else:
        for name, s in POSES.items():
            off, _ = offsets(s)
            pairs = ", ".join('"%s" to %sf' % (NAMES[i], round(off[i])) for i in range(10) if round(off[i]) != 0)
            print('        "%s" to mapOf(%s),' % (name, pairs))

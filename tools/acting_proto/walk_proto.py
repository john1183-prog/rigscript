#!/usr/bin/env python3
"""T0 prototype: planted-foot walking, turning, joints with depth, the face moving round the head.

    python3 tools/acting_proto/walk_proto.py                 # checks, then out/walk_turn_prototype.mp4
    python3 tools/acting_proto/walk_proto.py --check         # the measurements only
    python3 tools/acting_proto/walk_proto.py --sheet 4.2,5,6 # PNG sheet of those video times

Every pose is a pure function of time (no state carried between frames), so seeking and playing give the same picture, and
the math ports to Kotlin as written. Units are figure units: 1.0 = the figure scale dimension (canvas width in 9:16).
World axes: x screen right, y up (ground 0), z toward the viewer. Yaw 0 faces the viewer, +90 faces screen right.
Proportions, colours and face sizes are the app's defaults, so turn 0 looks like the app's figure.
"""
import argparse, math, os, subprocess, sys

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

# ── the figure (StickFigureRig lengths x AppearanceSettings defaults) ────────────────────────────
TORSO, NECK, HEAD_R = 0.22, 0.05 * 1.6, 0.048 * 1.5
UARM, FARM, THIGH, SHIN = 0.12, 0.10, 0.14, 0.14
FOOT, STROKE = 0.07, 0.06
LEG = THIGH + SHIN
H_REST = THIGH * math.sin(math.radians(80)) + SHIN * math.sin(math.radians(85))   # stand_straight hip height
STANCE_W = THIGH * math.cos(math.radians(80)) + SHIN * math.cos(math.radians(85))  # half stance, front view
WALK_W = 0.022                                                                    # half track width while walking
FIG, BG, INK = (0, 0, 255), (26, 26, 46), (13, 13, 20)

# ── walk styles: every number is editable (the app's custom styles are this dict saved by name) ─
BASE = dict(cadence=1.85, stride=0.66, duty=0.62, crouch=0.010, bob=0.011, peak=0.62, lean=4.0, arm=26.0, arm_fwd=0.0,
            abd=9.0, elbow=14.0, elbow_sw=20.0, lift=0.038, lift_peak=0.42, kick=0.0, snap=0.0, creep=0.0, tiptoe=0.0,
            head=0.0, nod=2.0, tilt=0.0, look=0.0, sway=0.006, rise=40.0, strike=18.0,
            eye=0.15, open=1.0, mouth_w=0.42, mouth_h=0.14, mouth_open=0.25)
STYLES = {
    "normal": {},
    "brisk":  dict(cadence=2.25, stride=0.80, duty=0.58, bob=0.013, lean=9, arm=34, elbow=52, lift=0.045),
    "stroll": dict(cadence=1.35, stride=0.54, duty=0.66, bob=0.009, lean=-3, arm=15, elbow=10, elbow_sw=12, lift=0.026,
                   look=22, head=-4, mouth_h=0.10),
    "tired":  dict(cadence=1.10, stride=0.40, duty=0.72, crouch=0.018, bob=0.011, peak=0.72, lean=17, arm=7, abd=5,
                   elbow=4, elbow_sw=6, lift=0.009, head=24, nod=5, rise=16, strike=3, open=0.45, mouth_w=0.34, sway=0.012),
    "happy":  dict(cadence=2.15, stride=0.64, duty=0.56, crouch=0.012, bob=0.030, lean=-5, arm=50, abd=20, elbow=24,
                   elbow_sw=34, lift=0.072, head=-9, tilt=8, nod=4, eye=0.20, mouth_w=0.47, mouth_h=0.22, mouth_open=0.9),
    "sneak":  dict(cadence=0.95, stride=0.70, duty=0.66, crouch=0.050, bob=0.030, lean=21, arm=10, arm_fwd=48, abd=16,
                   elbow=88, elbow_sw=8, lift=0.105, lift_peak=0.36, creep=0.55, tiptoe=30, head=2, look=14, rise=45,
                   strike=-14, eye=0.21, mouth_w=0.30, mouth_h=0.09),
    "march":  dict(cadence=1.90, stride=0.58, duty=0.55, crouch=0.004, bob=0.006, lean=-1, arm=56, abd=6, elbow=5,
                   elbow_sw=0, lift=0.135, lift_peak=0.55, snap=1.0, rise=22, strike=8, nod=0),
    "run":    dict(cadence=2.75, stride=1.12, duty=0.38, crouch=0.016, bob=0.026, peak=0.88, lean=17, arm=46, abd=8,
                   elbow=88, elbow_sw=16, lift=0.075, lift_peak=0.36, kick=1.0, rise=46, strike=6, head=-4,
                   mouth_h=0.20, mouth_open=1.0),
}


def style(name_or_dict):
    d = dict(BASE)
    d.update(STYLES[name_or_dict] if isinstance(name_or_dict, str) else name_or_dict)
    return d


# ── small math ───────────────────────────────────────────────────────────────────────────────
def clamp(v, a=0.0, b=1.0):
    return a if v < a else b if v > b else v


def smooth(u):
    u = clamp(u)
    return u * u * (3 - 2 * u)


def ramp_int(u):
    """Integral of smooth(): the walker's distance while its speed eases in. Closed form, so a seek is exact."""
    if u <= 0:
        return 0.0
    return u ** 3 - u ** 4 / 2 if u <= 1 else u - 0.5


def bump(t, a, b):
    return math.sin(math.pi * (t - a) / (b - a)) ** 2 if a < t < b else 0.0


def add(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def mul(a, k):
    return (a[0] * k, a[1] * k, a[2] * k)


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def norm(a):
    n = math.sqrt(dot(a, a))
    return mul(a, 1 / n) if n > 1e-12 else (0.0, 0.0, 1.0)


def mix(a, b, k):
    return (a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k, a[2] + (b[2] - a[2]) * k)


def rot(v, yaw_deg):
    c, s = math.cos(math.radians(yaw_deg)), math.sin(math.radians(yaw_deg))
    return (v[0] * c + v[2] * s, v[1], -v[0] * s + v[2] * c)


def angle_lerp(a, b, k):
    return a + ((b - a + 180) % 360 - 180) * k


def near(a, b):
    """b as the same direction, written within half a turn of a."""
    return a + (b - a + 180) % 360 - 180


def soft_cap(h, cap, k=0.006):
    """h, eased so that it never passes cap (C1 smooth): keeps the hips low enough for the legs to reach."""
    return h if h <= cap - k else cap - k * math.exp(-(h - cap + k) / k)


def two_bone(root, target, a, b, pole):
    """Knee (or elbow) position for two bones from root to target, bending toward pole. Returns (mid, end)."""
    d = sub(target, root)
    length = math.sqrt(dot(d, d))
    n = norm(d)
    length = clamp(length, abs(a - b) + 1e-6, a + b - 1e-7)
    along = (a * a - b * b + length * length) / (2 * length)
    side = math.sqrt(max(a * a - along * along, 0.0))
    perp = norm(sub(pole, mul(n, dot(pole, n))))
    return add(add(root, mul(n, along)), mul(perp, side)), add(root, mul(n, length))


def sag(side, abd, swing):
    """Unit direction of a limb bone: abd degrees out from hanging (in the body's front plane), swing degrees forward."""
    a, s = math.radians(abd), math.radians(swing)
    return (side * math.sin(a), -math.cos(a) * math.cos(s), math.cos(a) * math.sin(s))


# ── footsteps ────────────────────────────────────────────────────────────────────────────────
class Plant:
    def __init__(self, x, z, toe, t_land, t_swing=None, st=None):
        self.pos, self.toe, self.t_land, self.t_swing, self.st = (x, 0.0, z), toe, t_land, t_swing, st or style("normal")


class Line:
    def __init__(self, a, b):
        self.a, self.b = a, b
        self.length = math.hypot(b[0] - a[0], b[1] - a[1])
        self.yaw0 = math.degrees(math.atan2(b[0] - a[0], b[1] - a[1]))

    def at(self, d):
        k = d / self.length
        return (self.a[0] + (self.b[0] - self.a[0]) * k, self.a[1] + (self.b[1] - self.a[1]) * k)

    def yaw(self, d, view):
        return clamp(self.yaw0, -view, view) if abs(self.yaw0) <= 135 else self.yaw0


class Circle:
    """A closed walk seen from above, starting and ending at the near point, going round to screen right first."""

    def __init__(self, cx, cz, r):
        self.cx, self.cz, self.r, self.length = cx, cz, r, 2 * math.pi * r

    def at(self, d):
        a = d / self.r
        return (self.cx + self.r * math.sin(a), self.cz + self.r * math.cos(a))

    def yaw(self, d, view):
        a = d / self.r
        return math.degrees(math.atan2(math.cos(a), -math.sin(a)))


class Walk:
    def __init__(self, t, path, st, lead_side, lead_time, view):
        T = 1.0 / st["cadence"]
        self.path, self.st, self.lead, self.view = path, st, lead_side, view
        self.T, self.Sw = T, (1 - st["duty"]) * 2 * T
        self.n = max(1, int(round(path.length / (st["stride"] * LEG))))
        self.s = path.length / self.n
        self.t_in, self.t0 = t, t + lead_time
        self.t_a = self.t0 + self.Sw / 2
        self.t_b = self.t0 + self.n * T + self.Sw / 2
        self.t_last = self.t0 + self.n * T + self.swing_time(self.n)
        self.t_end = self.t_last + 0.35

    def swing_time(self, k):
        """Swing k (0..n). The first and the last two never overlap the next one, so a run starts and stops on the ground."""
        return min(self.Sw, 0.92 * self.T) if k == 0 or k >= self.n - 1 else self.Sw

    def u(self, t, which):
        return (t - (self.t_a if which == 0 else self.t_b)) / self.T + 0.5

    def distance(self, t):
        v = self.s / self.T
        d = v * self.T * (ramp_int(self.u(t, 0)) - ramp_int(self.u(t, 1)))
        c = self.st["creep"]
        if c:
            d -= c * self.s / (2 * math.pi) * math.sin(2 * math.pi * self.phase(t)) * self.amount(t)
        return d

    def amount(self, t):
        """0 standing, 1 walking: the speed envelope."""
        return smooth(self.u(t, 0)) - smooth(self.u(t, 1))

    def phase(self, t):
        """Steps since the first landing: a whole number is a contact."""
        return (t - (self.t0 + self.Sw)) / self.T


class Walker:
    def __init__(self, x=0.0, z=0.0, feet=True):
        self.t, self.x, self.z, self.heading, self.feet = 0.0, x, z, 0.0, feet
        self.plants = {side: [Plant(x + side * STANCE_W, z, (float(side), 0.0, 0.0), -1e9)] for side in (1, -1)}
        self.walks, self.yaws, self.places, self.gestures = [], [], [(-1e9, x, z)], []

    # ── script ──
    def stand(self, dur):
        self.t += dur
        return self

    def turn_to(self, t0, t1, yaw):
        self.yaws.append((t0, t1, self.heading, yaw))
        self.heading = yaw

    def walk(self, to=None, st="normal", path=None, end_yaw=0.0, lead_time=0.34, view=74.0):
        st = style(st)
        path = path or Line((self.x, self.z), (to, self.z))
        yaw_in = path.yaw(0.0, view)
        lead = 1 if math.sin(math.radians(yaw_in)) >= 0 else -1
        w = Walk(self.t, path, st, lead, lead_time, view)
        ex, ez = path.at(path.length)
        for k in range(w.n + 1):
            side = lead if k % 2 == 0 else -lead
            t_swing = w.t0 + k * w.T
            t_land = t_swing + w.swing_time(k)
            if k < w.n - 1:
                d = (k + 1) * w.s
                yaw = path.yaw(d, view)
                px, pz = path.at(d)
                off = rot((side * WALK_W, 0, 0), yaw)
                self.plants[side].append(Plant(px + off[0], pz + off[2], rot((0, 0, 1), yaw), t_land, t_swing, st))
            else:                                   # the last two steps end in the standing stance, facing end_yaw
                off = rot((side * STANCE_W, 0, 0), end_yaw)
                self.plants[side].append(Plant(ex + off[0], ez + off[2], rot((side, 0, 0), end_yaw), t_land, t_swing, st))
        # the turn: the head leads (see pose), the body follows through the first step, and turns back as the last foot lands
        yaw_in = near(self.heading, yaw_in)
        yaw_out = near(yaw_in, path.yaw(path.length, view))
        end_yaw = near(yaw_out, end_yaw)
        self.yaws.append((w.t_in + 0.06, w.t0 + 0.22, self.heading, yaw_in))
        self.yaws.append((w.t_last - 0.16, w.t_last + 0.30, yaw_out, end_yaw))
        self.heading = end_yaw
        self.walks.append(w)
        self.x, self.z = ex, ez
        self.places.append((w.t_end, ex, ez))
        self.t = w.t_end
        return self

    def turn(self, degrees, dur, lift=0.022):
        """Turn in place: small steps, so no planted foot ever twists or slides."""
        k_steps = max(2, int(math.ceil(abs(degrees) / 55.0)))
        step = dur / (k_steps + 1)
        start = self.heading
        lead = -1 if degrees > 0 else 1
        st = style(dict(lift=lift, rise=8.0, strike=0.0))
        for i in range(k_steps + 1):
            side = lead if i % 2 == 0 else -lead
            yaw = start + degrees * min(1.0, (i + 1) / k_steps)
            off = rot((side * STANCE_W, 0, 0), yaw)
            self.plants[side].append(Plant(self.x + off[0], self.z + off[2], rot((side, 0, 0), yaw),
                                           self.t + i * step + 0.86 * step, self.t + i * step, st))
        self.turn_to(self.t, self.t + dur * 0.92, start + degrees)
        self.t += dur
        return self

    def wave(self, dur=1.6):
        self.gestures.append((self.t, self.t + dur))
        self.t += dur
        return self

    # ── evaluation ──
    def active(self, t):
        for w in self.walks:
            if w.t_in <= t < w.t_end:
                return w
        return None

    def place(self, t):
        w = self.active(t)
        if w is not None:
            return w.path.at(clamp(w.distance(t), 0.0, w.path.length))
        best = self.places[0]
        for p in self.places:
            if p[0] <= t:
                best = p
        return best[1], best[2]

    def yaw(self, t):
        value = 0.0
        for (t0, t1, a, b) in self.yaws:
            if t >= t1:
                value = b
            elif t > t0:
                value = a + (b - a) * smooth((t - t0) / (t1 - t0))
        w = self.active(t)
        if w is not None and isinstance(w.path, Circle):      # on a curve the heading follows the path
            k = smooth((t - w.t_in) / 0.5) * (1 - smooth((t - (w.t_last - 0.2)) / 0.45))
            value = angle_lerp(value, w.path.yaw(clamp(w.distance(t), 0, w.path.length), w.view), k)
        return value

    def stance_foot(self, plant, rise_deg, strike_deg):
        """(ankle, toe, contact) of a foot on the ground. contact says which point is on the ground ("heel" or "toe", None
        for a footless leg whose end has started to lift): that point must not move for as long as it is named."""
        st = plant.st
        alpha = max(rise_deg, st["tiptoe"])
        d = plant.toe
        heel = plant.pos
        if alpha > 0:
            tip = add(heel, mul(d, FOOT))
            a = math.radians(alpha)
            if not self.feet:                                  # no foot drawn: the leg's end only lifts straight up
                return add(heel, (0, 0.5 * FOOT * math.sin(a), 0)), tip, None
            return add(sub(tip, mul(d, FOOT * math.cos(a))), (0, FOOT * math.sin(a), 0)), tip, "toe"
        b = math.radians(max(strike_deg, 0.0))
        return heel, add(heel, add(mul(d, FOOT * math.cos(b)), (0, FOOT * math.sin(b), 0))), "heel"

    def foot(self, side, t):
        """(ankle, toe, contact or None) at time t; contact is (kind, footstep index)."""
        chain = self.plants[side]
        i = 0
        while i + 1 < len(chain) and t >= chain[i + 1].t_land:
            i += 1
        cur = chain[i]
        nxt = chain[i + 1] if i + 1 < len(chain) else None
        if nxt is None or t < nxt.t_swing:                     # planted
            rise = 0.0
            if nxt is not None:
                lead = 0.42 / cur.st["cadence"]
                rise = nxt.st["rise"] * smooth((t - (nxt.t_swing - lead)) / lead)
            strike = cur.st["strike"] * (1 - smooth((t - cur.t_land) / (0.16 / cur.st["cadence"]))) if cur.t_swing is not None else 0.0
            ankle, toe, contact = self.stance_foot(cur, rise, strike)
            return ankle, toe, (contact, i) if contact else None
        st = nxt.st
        u = (t - nxt.t_swing) / (nxt.t_land - nxt.t_swing)
        a0, toe0, _ = self.stance_foot(cur, st["rise"] if cur.t_swing is not None or st["tiptoe"] else 0.0, 0.0)
        a1, toe1, _ = self.stance_foot(nxt, 0.0, st["strike"])
        eased = 0.5 - 0.5 * math.cos(math.pi * u)
        if st["kick"]:
            eased = 0.5 - 0.5 * math.cos(math.pi * u ** 1.35)
        if st["snap"]:
            eased += (smooth(u * 1.3) - eased) * st["snap"]   # reach forward early, so the knee comes up, then stamp
        ankle = mix(a0, a1, eased)
        gamma = math.log(0.5) / math.log(st["lift_peak"])
        high = math.sin(math.pi * u ** gamma) ** (0.65 if st["snap"] else 1.0)
        y = a0[1] + (a1[1] - a0[1]) * u + st["lift"] * high
        if st["kick"]:                                         # a run: the heel kicks up behind before the leg comes through
            back = math.sin(math.pi * u) * (1 - u)
            ankle = sub(ankle, mul(nxt.toe, 0.11 * back * st["kick"]))
            y += 0.07 * back * st["kick"]
        ankle = (ankle[0], y, ankle[2])
        p0 = math.degrees(math.atan2(toe0[1] - a0[1], math.hypot(toe0[0] - a0[0], toe0[2] - a0[2])))
        p1 = math.degrees(math.atan2(toe1[1] - a1[1], math.hypot(toe1[0] - a1[0], toe1[2] - a1[2])))
        pitch = math.radians(p0 + (p1 - p0) * smooth(u))
        heading = norm(mix(cur.toe, nxt.toe, smooth(u)))
        return ankle, add(ankle, add(mul(heading, FOOT * math.cos(pitch)), (0, FOOT * math.sin(pitch), 0))), None

    def pose(self, t):
        w = self.active(t)
        st = w.st if w else style("normal")
        k = w.amount(t) if w else 0.0
        phi = w.phase(t) if w else 0.0
        lead = w.lead if w else 1
        yaw = self.yaw(t)
        head_yaw = self.yaw(t + 0.11)                                    # the head leads a turn
        gaze = clamp((self.yaw(t + 0.24) - head_yaw) * 0.25, -12, 12)    # and the eyes lead the head
        fwd, out = rot((0, 0, 1), yaw), rot((1, 0, 0), yaw)
        px, pz = self.place(t)
        sway = st["sway"] * k * math.cos(math.pi * (phi - 0.45)) * lead   # weight over the standing foot
        anticipate = bump(t, w.t_in, w.t0 + 0.08) if w else 0.0
        settle = 0.0
        for q in self.walks:                                              # follow-through after a stop
            a = t - (q.t_last - 0.05)
            if 0 <= a < 1.2:
                settle += math.exp(-a / 0.20) * math.sin(2 * math.pi * a / 0.55) * (1.0 if q.st["cadence"] < 2.5 else 1.6)
        sway += -0.020 * anticipate * lead
        pelvis = [px + out[0] * sway, 0.0, pz + out[2] * sway]
        ankles = {side: self.foot(side, t) for side in (1, -1)}
        h = H_REST - st["crouch"] * k + st["bob"] * k * math.cos(2 * math.pi * (phi - st["peak"])) - 0.016 * anticipate
        h -= 0.006 * abs(settle)
        free = h
        for side in (1, -1):
            a = ankles[side][0]
            reach2 = (LEG * 0.999) ** 2 - (a[0] - pelvis[0]) ** 2 - (a[2] - pelvis[2]) ** 2
            h = soft_cap(h, a[1] + math.sqrt(max(reach2, 0.01)))
        pelvis[1] = free + (h - free) * (clamp(k * 5) if w else 0.0)   # standing keeps today's exact pose, with no pop at a walk's ends
        pelvis = tuple(pelvis)

        legs = {}
        for side in (1, -1):
            ankle, toe, contact = ankles[side]
            pole = norm(add(fwd, mul(out, side * 0.22)))
            knee, end = two_bone(pelvis, ankle, THIGH, SHIN, pole)
            legs[side] = (knee, end, add(toe, sub(end, ankle)), contact, ankle)

        lean = st["lean"] * k + 1.6 * k * math.cos(2 * math.pi * (phi - 0.12)) - 5.0 * anticipate + 6.0 * settle
        tilt = st["tilt"] * k * math.sin(math.pi * (phi - 0.2)) * 0.5
        torso_dir = rot((math.sin(math.radians(tilt)), math.cos(math.radians(lean)), math.sin(math.radians(lean))), yaw)
        neck = add(pelvis, mul(norm(torso_dir), TORSO))
        nod = st["nod"] * k * math.cos(2 * math.pi * (phi - 0.28))
        pitch = lean * 0.45 + st["head"] * k + nod
        head_tilt = st["tilt"] * k * math.sin(math.pi * (phi - 0.35))
        head_dir = rot((math.sin(math.radians(head_tilt)), math.cos(math.radians(pitch)), math.sin(math.radians(pitch))), yaw)
        head = add(neck, mul(norm(head_dir), NECK))

        arms = {}
        waving = 0.0
        for (g0, g1) in self.gestures:
            waving = max(waving, smooth((t - g0) / 0.32) * (1 - smooth((t - (g1 - 0.34)) / 0.34)))
        for side in (1, -1):
            mine = 1.0 if side == lead else -1.0
            swing = -math.cos(math.pi * (phi - 0.10)) * mine                  # arms lag the legs a little
            late = -math.cos(math.pi * (phi - 0.30)) * mine                   # forearms lag the upper arms
            u_abd = 20 + (st["abd"] - 20) * k
            f_abd = 10 + (st["abd"] * 0.6 - 10) * k
            u_sw = (st["arm_fwd"] + st["arm"] * swing) * k + 7.0 * settle * -mine
            bend = (st["elbow"] + st["elbow_sw"] * (0.5 + 0.5 * late)) * k + 5.0 * abs(settle)
            upper, fore = sag(side, u_abd, u_sw), sag(side, f_abd, u_sw + bend)
            if side == 1 and waving > 0:
                shake = 16 * math.sin(2 * math.pi * 2.3 * t)
                upper = norm(mix(upper, sag(1, 148, 6), waving))
                fore = norm(mix(fore, sag(1, 162 + shake, 6), waving))
            elbow = add(neck, mul(rot(upper, yaw), UARM))
            arms[side] = (elbow, add(elbow, mul(rot(fore, yaw), FARM)))

        eye_open = st["open"] if k > 0.5 else 1.0
        if (t * 1.0 + 0.7) % 3.3 < 0.11:
            eye_open = 0.08
        look = st["look"] * k * math.sin(2 * math.pi * t / 3.4)
        face = dict(yaw=head_yaw + look, gaze=gaze, pitch=pitch - 0.45 * lean, open=eye_open,
                    eye=st["eye"] if k > 0.5 or waving == 0 else 0.20,
                    mouth_w=st["mouth_w"], mouth_h=st["mouth_h"], mouth_open=max(st["mouth_open"] * k, 0.25 + 0.6 * waving))
        return dict(pelvis=pelvis, neck=neck, head=head, arms=arms, legs=legs, face=face, yaw=yaw, phi=phi, amount=k,
                    feet=self.feet)


# ── drawing ──────────────────────────────────────────────────────────────────────────────────
SS = 2


class Camera:
    def __init__(self, ox, oy, unit, cam_x=0.0, cam_z=0.0, elevation=0.0):
        self.ox, self.oy, self.u, self.cx, self.cz = ox, oy, unit, cam_x, cam_z
        self.ce, self.se = math.cos(math.radians(elevation)), math.sin(math.radians(elevation))

    def __call__(self, p):
        x = self.ox + (p[0] - self.cx) * self.u
        y = self.oy - (p[1] * self.ce - (p[2] - self.cz) * self.se) * self.u
        return (x * SS, y * SS)


def shade(colour, k):
    return tuple(int(round(c + (b - c) * k)) for c, b in zip(colour, BG))


def pt(p):
    return (int(round(p[0] * 16)), int(round(p[1] * 16)))


def line(img, a, b, colour, width):
    cv2.line(img, pt(a), pt(b), colour, max(1, int(round(width))), cv2.LINE_AA, 4)


def disc(img, c, r, colour, ry=None):
    cv2.ellipse(img, pt(c), (int(round(r * 16)), int(round((r if ry is None else ry) * 16))), 0, 0, 360, colour, -1,
                cv2.LINE_AA, 4)


def draw_face(img, cam, pose, centre, r):
    f = pose["face"]
    neck = cam(pose["neck"])
    roll = math.atan2(centre[0] - neck[0], neck[1] - centre[1])
    cr, sr = math.cos(roll), math.sin(roll)
    yaw = (f["yaw"] + 180) % 360 - 180
    yaw = yaw - 13 * math.sin(math.radians(yaw))        # the cartoon cheat: keep a profile face readable
    drop = math.radians(f["pitch"] * 0.8)

    def on_head(az, el):
        a, e = math.radians(az), el - drop
        x, y = math.sin(a) * math.cos(e) * r, -math.sin(e) * r
        return (centre[0] + x * cr - y * sr, centre[1] + x * sr + y * cr)

    for side in (-1, 1):
        az = side * 20 + yaw + f["gaze"]
        front = math.cos(math.radians(az))
        if front > 0.28:
            rx = f["eye"] * r * max(front, 0.3)
            ry = f["eye"] * r * 1.2 * (0.12 + 0.88 * f["open"])
            c = on_head(az, math.radians(3))
            cv2.ellipse(img, pt(c), (int(rx * 16), int(ry * 16)), math.degrees(roll), 0, 360, INK, -1, cv2.LINE_AA, 4)
    half_az = math.degrees(math.asin(min(0.9, f["mouth_w"] / 0.93)))
    half_el = f["mouth_h"] * (0.5 + 0.5 * f["mouth_open"])
    if math.cos(math.radians(abs(yaw) - half_az if abs(yaw) > half_az else 0)) > 0.02:
        points = []
        for i in range(32):
            a = 2 * math.pi * i / 32
            az = clamp(half_az * math.cos(a) + yaw, -90, 90)
            points.append(pt(on_head(az, -0.41 + half_el * math.sin(a))))
        cv2.fillPoly(img, [np.array(points, np.int32)], INK, cv2.LINE_AA, 4)


def draw_figure(img, cam, pose, unit, dots=False, depth=True):
    width = STROKE * unit * SS
    pelvis, neck = pose["pelvis"], pose["neck"]
    items = [("torso", 0, pelvis, neck), ("head", 1, pose["head"], pose["head"])]
    order, limb_z = 2, {}
    for side in (1, -1):
        elbow, hand = pose["arms"][side]
        items += [(("arm", side), order, neck, elbow), (("arm", side), order + 1, elbow, hand)]
        limb_z[("arm", side)] = (elbow[2] * 2 + hand[2]) / 3 - pelvis[2]
        order += 2
    for side in (1, -1):
        knee, ankle, toe, _, _ = pose["legs"][side]
        items += [(("leg", side), order, pelvis, knee), (("leg", side), order + 1, knee, ankle)]
        if pose["feet"]:
            items.append((("leg", side), order + 2, ankle, toe))
        limb_z[("leg", side)] = (knee[2] * 2 + ankle[2]) / 3 - pelvis[2]
        order += 3

    def z_of(it):
        return (it[2][2] + it[3][2]) / 2 - pelvis[2]

    items.sort(key=lambda it: (round(z_of(it) / 0.006), it[1]))
    for kind, _, a, b in items:
        far = clamp(-limb_z.get(kind, 0.0) / 0.030) * 0.50 if depth else 0.0   # one tone per limb
        colour = shade(FIG, far)
        if kind == "head":
            centre, r = cam(a), HEAD_R * unit * SS
            disc(img, centre, r, FIG)
            draw_face(img, cam, pose, centre, r)
        else:
            line(img, cam(a), cam(b), colour, width)
    if dots:
        marks = [pelvis, neck] + [p for side in (1, -1) for p in pose["arms"][side]] + \
                [p for side in (1, -1) for p in pose["legs"][side][:2]]
        for p in marks:
            disc(img, cam(p), 4.5 * SS, (235, 235, 245))


def draw_floor(img, cam, walker, t, x0, x1, ticks=0.25, z=0.0):
    line(img, cam((x0, 0, z)), cam((x1, 0, z)), (70, 70, 104), 2 * SS)
    i = math.floor(x0 / ticks)
    while i * ticks <= x1:
        line(img, cam((i * ticks, 0, z)), cam((i * ticks - 0.03, -0.035, z)), (52, 52, 82), 2 * SS)
        i += 1


def draw_prints(img, cam, walker, t, x0=-1e9, x1=1e9):
    """A mark at every place a foot has landed: a planted foot must sit exactly on its mark."""
    for side in (1, -1):
        for p in walker.plants[side]:
            if p.t_swing is None or p.t_land > t or not x0 <= p.pos[0] <= x1:
                continue
            a, b = cam(p.pos), cam(add(p.pos, mul(p.toe, FOOT * 0.45)))
            colour = (250, 204, 21) if side == 1 else (240, 240, 250)
            line(img, (a[0], a[1] + 15 * SS), (b[0], b[1] + 15 * SS), shade(colour, 0.3), 3 * SS)
            disc(img, (a[0], a[1] + 15 * SS), 4.2 * SS, colour)


# ── the video ────────────────────────────────────────────────────────────────────────────────
W, H, FPS = 720, 1280, 30


def font(size, bold=False):
    name = "Inter-SemiBold.otf" if bold else "Inter-Regular.otf"
    for path in ("/usr/share/fonts/opentype/inter/" + name, "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def scene_one_walker():
    w = Walker(-0.42)
    w.stand(0.7).walk(0.42, "normal").stand(0.15).wave(1.5).walk(-0.42, "normal").turn(360, 2.6).stand(0.5)
    return w


def scene_styles():
    out = []
    for name in ("normal", "brisk", "stroll", "tired", "happy", "sneak", "march", "run"):
        w = Walker(0.0, feet=True)
        w.stand(0.6).walk(12.0 if name == "run" else 7.0 if name in ("brisk", "happy") else 4.2, name)
        out.append((name, w))
    return out


def scene_circle():
    w = Walker(0.0, 0.34)
    w.stand(0.5).walk(path=Circle(0.0, 0.0, 0.34), st="normal", view=90).stand(0.4)
    return w


def scene_slow():
    w = Walker(0.0, feet=True)
    w.stand(0.2).walk(3.0, "normal")
    return w


class Film:
    def __init__(self):
        self.a, self.b, self.c, self.d = scene_one_walker(), scene_styles(), scene_circle(), scene_slow()
        self.len = [self.a.t, 9.0, self.c.t, 7.0]
        self.total = sum(self.len)

    def frame(self, t):
        img = np.empty((H * SS, W * SS, 3), np.uint8)
        img[:] = BG
        labels = []
        scene = 0
        while scene < 3 and t >= self.len[scene]:
            t -= self.len[scene]
            scene += 1
        if scene == 0:
            cam = Camera(W / 2, 850, 560)
            draw_floor(img, cam, self.a, t, -0.7, 0.7)
            draw_prints(img, cam, self.a, t)
            draw_figure(img, cam, self.a.pose(t), 560)
            labels += [(36, 54, "Walk, stop, wave, walk back, turn round", 30, True),
                       (36, 100, "Each dot is where a foot landed. A planted foot never leaves its dot.", 21, False),
                       (36, 1190, "Feet are the app's existing “show feet” option.", 21, False)]
        elif scene == 1:
            labels.append((36, 40, "Eight styles, one camera following each", 30, True))
            for i, (name, w) in enumerate(self.b):
                cx, top = 180 + 360 * (i % 2), 92 + 292 * (i // 2)
                sub_img = img[top * SS:(top + 290) * SS, (cx - 178) * SS:(cx + 178) * SS]
                pose = w.pose(t)
                cam = Camera(178, 252, 330, cam_x=pose["pelvis"][0])
                draw_floor(sub_img, cam, w, t, cam.cx - 0.6, cam.cx + 0.6)
                draw_prints(sub_img, cam, w, t, cam.cx - 0.6, cam.cx + 0.6)
                draw_figure(sub_img, cam, pose, 330)
                labels.append((cx - 160, top + 8, name, 24, True))
        elif scene == 2:
            cam = Camera(W / 2, 760, 700, elevation=24)
            for i in range(72):
                a0, a1 = 2 * math.pi * i / 72, 2 * math.pi * (i + 0.55) / 72
                line(img, cam((0.34 * math.sin(a0), 0, 0.34 * math.cos(a0))), cam((0.34 * math.sin(a1), 0, 0.34 * math.cos(a1))),
                     (60, 60, 92), 2 * SS)
            draw_prints(img, cam, self.c, t)
            draw_figure(img, cam, self.c.pose(t), 700)
            labels += [(36, 54, "Turning while walking", 30, True),
                       (36, 100, "Far limbs sit behind, darker. The face goes round the head.", 21, False)]
        else:
            slow = 0.25
            tt = 1.55 + t * slow
            pose = self.d.pose(tt)
            cam = Camera(W / 2, 880, 900, cam_x=pose["pelvis"][0])
            draw_floor(img, cam, self.d, tt, cam.cx - 0.5, cam.cx + 0.5, ticks=0.125)
            draw_prints(img, cam, self.d, tt, cam.cx - 0.5, cam.cx + 0.5)
            draw_figure(img, cam, pose, 900, dots=True)
            f = pose["phi"] % 1.0
            name = "contact" if f < 0.05 or f > 0.95 else "down" if f < 0.3 else "passing" if f < 0.52 else \
                "up" if f < 0.75 else "reach"
            labels += [(36, 54, "Quarter speed, with the joints", 30, True),
                       (36, 100, "Hips are lowest just after a foot lands and highest after the legs pass.", 21, False),
                       (36, 1150, name, 44, True)]
        small = cv2.resize(img, (W, H), interpolation=cv2.INTER_AREA)
        pil = Image.fromarray(small)
        d = ImageDraw.Draw(pil)
        for (x, y, text, size, bold) in labels:
            d.text((x, y), text, font=font(size, bold), fill=(238, 238, 246) if bold else (168, 168, 196))
        return np.asarray(pil)


# ── measurements ─────────────────────────────────────────────────────────────────────────────
def measure(name, w, unit=1080.0, dt=1 / 240):
    """Over a whole take: how far a planted point moves while its footstep lasts, whether the legs reach their feet, and
    which way the knees bend. The planted point is the one drawn (after the leg solve), grouped by footstep."""
    slide, short, back, flight, frames, first = 0.0, 0.0, 0.0, 0, 0, {}
    t = 0.0
    while t < w.t:
        p = w.pose(t)
        down = 0
        for side in (1, -1):
            knee, end, toe, contact, wanted = p["legs"][side]
            if contact is not None:
                down += 1
                short = max(short, math.dist(end, wanted) * unit)
                got = end if contact[0] == "heel" else toe
                anchor = first.setdefault((side, *contact), got)
                slide = max(slide, math.dist(got, anchor) * unit)
            hip = p["pelvis"]
            line_dir = norm(sub(end, hip))
            off = sub(sub(knee, hip), mul(line_dir, dot(sub(knee, hip), line_dir)))
            back = max(back, -dot(off, rot((0, 0, 1), p["yaw"])) * unit)
        flight += down == 0
        frames += 1
        t += dt
    print(f"{name:8s} {len(first):3d} footholds | planted point moved {slide:6.3f} px | leg short of its foot "
          f"{short:6.3f} px | knee bent backwards {back:6.3f} px | both feet up {100 * flight / frames:4.1f}% of the time")
    return slide, short, back


def check(film):
    print("measured at 1080 px wide, 240 samples a second")
    worst = [0.0, 0.0, 0.0]
    bare = Walker(0.0, feet=False).stand(0.3).walk(1.5, "brisk").walk(0.0, "normal")
    for name, w in [("take", film.a), *film.b, ("circle", film.c), ("no feet", bare)]:
        worst = [max(a, b) for a, b in zip(worst, measure(name, w))]
    seek = film.frame(3.21)
    for t in (0.4, 7.9, 1.0):
        film.frame(t)
    assert np.array_equal(seek, film.frame(3.21)), "a seek differs from playing"
    print("a seek gives the same pixels: yes")
    return worst


def main():
    ap = argparse.ArgumentParser()
    here = os.path.dirname(os.path.abspath(__file__))
    ap.add_argument("--out", default=os.path.join(here, "out", "walk_turn_prototype.mp4"))
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--sheet", help="video times in seconds, comma separated")
    ap.add_argument("--sheet-out", default=os.path.join(here, "out", "walk_sheet.png"))
    args = ap.parse_args()
    film = Film()
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    if args.sheet:
        times = [float(x) for x in args.sheet.split(",")]
        cols = min(4, len(times))
        tiles = [Image.fromarray(film.frame(t)).resize((360, 640), Image.LANCZOS) for t in times]
        sheet = Image.new("RGB", (cols * 362, ((len(tiles) + cols - 1) // cols) * 642), (90, 90, 90))
        for i, tile in enumerate(tiles):
            sheet.paste(tile, ((i % cols) * 362, (i // cols) * 642))
        os.makedirs(os.path.dirname(os.path.abspath(args.sheet_out)), exist_ok=True)
        sheet.save(args.sheet_out)
        print(args.sheet_out, "total", round(film.total, 2), "scenes", [round(x, 2) for x in film.len])
        return
    check(film)
    if args.check:
        return
    cmd = ["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS),
           "-i", "-", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "19", "-preset", "medium",
           "-movflags", "+faststart", args.out]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    for i in range(int(film.total * FPS)):
        proc.stdin.write(film.frame(i / FPS).tobytes())
    proc.stdin.close()
    proc.wait()
    print(args.out, round(film.total, 1), "s", os.path.getsize(args.out) // 1024, "KB")


if __name__ == "__main__":
    main()

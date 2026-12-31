#!/usr/bin/env python3
"""Reference rows of walk_proto.py for WalkerTest: every style walked once, a turn, and the joints at fixed times.
    python3 tools/acting_proto/walk_rows.py > app/src/test/resources/walk/rows.txt
Columns: scene time, then pelvis neck head elbows hands knees ankles toes (x y z each), yaw headYaw pitch amount."""
import math, sys, os
sys.path.insert(0, os.path.dirname(__file__))
from walk_proto import Walker, STYLES


def rows(name, w, times):
    for t in times:
        p = w.pose(t)
        v = list(p["pelvis"]) + list(p["neck"]) + list(p["head"])
        for part, i in (("arms", 0), ("arms", 1), ("legs", 0), ("legs", 1), ("legs", 2)):
            for side in (1, -1):
                v += list(p[part][side][i])
        v += [p["yaw"], p["face"]["yaw"], p["face"]["pitch"], p["amount"]]
        print(name, "%.9f" % t, " ".join("%.6f" % x for x in v))


for style in STYLES:
    for feet in (True, False) if style == "normal" else (True,):
        w = Walker(-0.30, feet=feet)
        w.stand(0.4)
        w.walk(0.34, style)
        end = w.walks[0].t_end
        rows(style if feet else "footless", w, [0.1, 0.55, 0.8] + [0.9 + (end - 0.93) * k / 9.0 for k in range(10)] + [end + 0.4])
w = Walker(0.0)
w.stand(0.3)
w.turn(360.0, 2.4)
rows("turn", w, [0.2 + 0.3 * k for k in range(11)])
w = Walker(0.3)
w.walk(-0.3, "brisk", end_yaw=90.0)
w.walk(0.0, "normal")
rows("twice", w, [w.walks[0].t_end * 0.99, w.walks[1].t_in + 0.3, w.walks[1].t_end - 0.2, w.walks[1].t_end + 1.0])

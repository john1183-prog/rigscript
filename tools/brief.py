#!/usr/bin/env python3
"""Print only the parts of docs/CAMPAIGN_BRIEF.md a session needs (the whole file is 78 KB).
  python3 tools/brief.py core          A2 constraints, A3 invariants, A4 craft vs direction, A5 honesty, A9 handoff, A11 done
  python3 tools/brief.py A7 A8         any sections of Part A
  python3 tools/brief.py WP3.3         one work package
  python3 tools/brief.py phase3        a whole phase (its intro and every WP)
  python3 tools/brief.py list          every heading with its size in bytes"""
import re
import sys

LINES = open("docs/CAMPAIGN_BRIEF.md", encoding="utf-8").read().split("\n")
HEAD = [(i, len(m.group(1)), l) for i, l in enumerate(LINES) if (m := re.match(r"^(#{1,3}) ", l))]


def section(start_idx):
    level = next(h[1] for h in HEAD if h[0] == start_idx)
    end = next((h[0] for h in HEAD if h[0] > start_idx and h[1] <= level), len(LINES))
    return "\n".join(LINES[start_idx:end]).rstrip()


def find(key):
    k = key.lower()
    for i, _lvl, l in HEAD:
        t = l.lower()
        if re.fullmatch(r"a\d+", k) and re.match(r"^## " + k + r"\.", t):
            return i
        if re.fullmatch(r"wp\d+\.\d+b?", k) and re.match(r"^### " + re.escape(k) + r"( |$)", t):
            return i
        if re.fullmatch(r"phase\d", k) and t.startswith("## phase " + k[-1]):
            return i
    return None


keys = sys.argv[1:] or ["list"]
if keys == ["list"]:
    for n, (i, lvl, l) in enumerate(HEAD):
        end = HEAD[n + 1][0] if n + 1 < len(HEAD) else len(LINES)
        print("%6d B  %s" % (len("\n".join(LINES[i:end])), l[:90]))
    sys.exit(0)
if keys == ["core"]:
    keys = ["A2", "A3", "A4", "A5", "A9", "A11"]
for k in keys:
    i = find(k)
    print(section(i) if i is not None else "(no section matches %r; try: list)" % k)
    print()

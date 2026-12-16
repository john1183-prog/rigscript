#!/usr/bin/env python3
"""Print only the parts of docs/V3_BRIEF.md a session needs (the whole file is about 32 KB).
  python3 tools/brief.py core          sections 2, 2a and 7 (constraints, the V2 rules that still bind, process)
  python3 tools/brief.py 4 6 2a        any numbered sections (2a is a section too)
  python3 tools/brief.py L1            one phase of the work packages (L0 to L5)
  python3 tools/brief.py L1.4 C4 G9    single items: work packages L<n>.<n>, decisions C<n>, gates G<n>, John's questions J<n>, objectives O<n>
  python3 tools/brief.py list          every heading with its size in bytes"""
import os
import re
import sys

PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "docs", "V3_BRIEF.md")
LINES = open(PATH, encoding="utf-8").read().split("\n")


def headings():
    out, fenced = [], False
    for i, l in enumerate(LINES):
        if l.startswith("```"):
            fenced = not fenced
        m = None if fenced else re.match(r"^(#{1,3}) ", l)
        if m:
            out.append((i, len(m.group(1)), l))
    return out


HEAD = headings()


def section(start_idx):
    level = next(h[1] for h in HEAD if h[0] == start_idx)
    end = next((h[0] for h in HEAD if h[0] > start_idx and h[1] <= level), len(LINES))
    return "\n".join(LINES[start_idx:end]).rstrip()


def find(key):
    k = key.lower()
    for i, _lvl, l in HEAD:
        t = l.lower()
        if re.fullmatch(r"\d+a?", k) and re.match(r"^## " + k + r"\.", t):
            return i
        if re.fullmatch(r"l\d", k) and t.startswith("### phase " + k + ":"):
            return i
    return None


def item(key):
    """One bullet or paragraph that starts with the bold key, up to the next top-level item or heading."""
    pat = re.compile(r"^(- )?\*\*" + re.escape(key) + r"[ .:(]", re.I)
    for i, l in enumerate(LINES):
        if pat.match(l):
            j = i + 1
            while j < len(LINES) and not re.match(r"^(#|- \*\*|\*\*[A-Z]\d)", LINES[j]):
                j += 1
            return "\n".join(LINES[i:j]).rstrip()
    return None


keys = sys.argv[1:] or ["list"]
if keys == ["list"]:
    for n, (i, lvl, l) in enumerate(HEAD):
        end = HEAD[n + 1][0] if n + 1 < len(HEAD) else len(LINES)
        print("%6d B  %s" % (len("\n".join(LINES[i:end])), l[:90]))
    sys.exit(0)
if keys == ["core"]:
    keys = ["2", "2a", "7"]
for k in keys:
    i = find(k)
    if i is not None:
        print(section(i))
    elif re.fullmatch(r"[lcgjo]\d+(\.\d+)?", k.lower()) and item(k) is not None:
        print(item(k))
    else:
        print("(no section or item matches %r; try: list)" % k)
    print()

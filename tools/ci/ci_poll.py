#!/usr/bin/env python3
"""Read CI for a commit. The token comes ONLY from the environment (TOKEN=...), never from a file.
  TOKEN=... python3 tools/ci/ci_poll.py <full sha> [seconds=240] [--text] [--check "Device smoke"]
Default: waits for the "Build APK" run on main and prints its one-line "CI report" (add --text for counts, failures,
compiler errors). With --check NAME it waits for that check run instead (the emulator job posts "Device smoke", about
10 to 20 minutes after the push) and prints its title and text. A run takes about 2.5 to 3.5 minutes."""
import json
import os
import sys
import time
import urllib.request

REPO = "john1183-prog/rigscript"


def get(path):
    req = urllib.request.Request("https://api.github.com" + path, headers={
        "Authorization": "Bearer " + os.environ["TOKEN"], "Accept": "application/vnd.github+json"})
    return json.load(urllib.request.urlopen(req, timeout=30))


def main():
    args = sys.argv[1:]
    show = "--text" in args
    check = "CI report"
    if "--check" in args:
        check = args[args.index("--check") + 1]
    nums = [a for a in args if a.isdigit()]
    sha = [a for a in args if len(a) >= 7 and not a.startswith("--") and not a.isdigit() and a != check][0]
    secs = int(nums[0]) if nums else 240
    end = time.time() + secs
    last = "no run yet"
    while True:
        if check == "CI report":
            runs = [r for r in get("/repos/%s/actions/runs?head_sha=%s" % (REPO, sha))["workflow_runs"]
                    if r["head_branch"] == "main" and r["name"] == "Build APK"]
            if runs:
                r = runs[0]
                last = "run %s %s" % (r["id"], r["status"])
                if r["status"] == "completed":
                    print("run", r["id"], r["status"], r["conclusion"])
                    break
        else:
            last = "no %s check yet" % check
        crs = [c for c in get("/repos/%s/commits/%s/check-runs" % (REPO, sha))["check_runs"] if c["name"] == check]
        if crs and (check != "CI report" or last.endswith("completed")):
            for c in crs:
                print(c["output"]["title"])
                if show or check != "CI report":
                    print(c["output"].get("text") or "")
            return
        if time.time() > end:
            print("timeout;", last)
            return
        time.sleep(10)
    for c in get("/repos/%s/commits/%s/check-runs" % (REPO, sha))["check_runs"]:
        if c["name"] == "CI report":
            print(c["output"]["title"])
            if show:
                print(c["output"].get("text") or "")


main()

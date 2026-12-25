"""Posts the emulator smoke result as the check run "Device smoke" (read it like "CI report":
GET /repos/<owner>/<repo>/commits/<sha>/check-runs -> name "Device smoke", output.title and output.text).
Usage: smoke_report.py smoke.log smoke-gradle.log   (never fails the job)."""
import json
import os
import sys
import urllib.request


def read(path):
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            return f.read().splitlines()
    except OSError:
        return []


def build(smoke, gradle):
    rows = [l for l in smoke if l.startswith("SMOKE|")]
    cells = [l.split("|") for l in rows if len(l.split("|")) >= 6 and l.split("|")[2] in ("PASS", "FAIL")]
    canvas = [c for c in cells if c[1].startswith("CANVAS")]
    gles = [c for c in cells if c[1].startswith("GLES")]
    ok = sum(1 for c in canvas if c[2] == "PASS")
    outcome = "unknown"
    for l in gradle:
        if "BUILD SUCCESSFUL" in l:
            outcome = "gradle BUILD SUCCESSFUL"
        elif "BUILD FAILED" in l:
            outcome = "gradle BUILD FAILED"
    if not canvas:
        title = "Device smoke: NO RESULT (the emulator or the test did not run) | " + outcome
    else:
        g = "GLES %d/%d pass" % (sum(1 for c in gles if c[2] == "PASS"), len(gles)) if gles else "no GLES cell"
        title = "Device smoke: canvas %d/%d pass | %s (information only) | %s" % (ok, len(canvas), g, outcome)
    text = ["Result lines (SMOKE|cell|PASS or FAIL|time|error|failures|warnings):", ""] + rows
    if not canvas:
        errors = [l for l in gradle if l.startswith("e: ") or "error:" in l][:40]
        if errors:
            text += ["", "Compiler errors:"] + errors
        text += ["", "Gradle log tail:"] + gradle[-80:]
    return title, "\n".join(text)[:60000]


def post(title, text):
    token, repo, sha = (os.environ.get(k) for k in ("GITHUB_TOKEN", "GITHUB_REPOSITORY", "GITHUB_SHA"))
    if not (token and repo and sha):
        print(title)
        return
    payload = {"name": "Device smoke", "head_sha": sha, "status": "completed", "conclusion": "neutral",
               "output": {"title": title[:250], "summary": title, "text": text}}
    req = urllib.request.Request(
        "https://api.github.com/repos/%s/check-runs" % repo, data=json.dumps(payload).encode(), method="POST",
        headers={"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json",
                 "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        print("posted", r.status)


if __name__ == "__main__":
    t, x = build(read(sys.argv[1]), read(sys.argv[2]))
    print(t)
    try:
        post(t, x)
    except Exception as e:  # never fail the job
        print("post failed", repr(e))

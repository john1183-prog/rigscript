#!/usr/bin/env bash
# Leak gate, fast-forward check, push to main, then wait for CI and print the one-line result.
#   TOKEN=... tools/ci/push_and_wait.sh [seconds=240] [--text]
# The token is used only for this one push (http.extraheader: nothing is stored in .git/config) and for the API calls.
set -u
cd "$(git rev-parse --show-toplevel)"
[ -n "${TOKEN:-}" ] || { echo "TOKEN is not set"; exit 2; }
if grep -rEl 'github_pat_[A-Za-z0-9_]{20,}' --exclude-dir=.git . | grep -q .; then echo "LEAK GATE FAILED: token-like text in the tree"; exit 3; fi
git fetch -q origin
git merge-base --is-ancestor origin/main HEAD || { echo "NOT A FAST-FORWARD: origin/main has commits you do not have"; exit 4; }
git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic $(printf 'x-access-token:%s' "$TOKEN" | base64 -w0)" push -q origin HEAD:main 2>&1 | sed "s/${TOKEN}/***/g"
sha=$(git rev-parse HEAD)
git fetch -q origin
[ "$(git rev-parse origin/main)" = "$sha" ] || { echo "PUSH DID NOT LAND (origin/main is $(git rev-parse --short origin/main))"; exit 5; }
echo "pushed $sha"
secs=240; extra=""
for a in "$@"; do case "$a" in --text) extra="--text" ;; *[!0-9]*) ;; *) secs="$a" ;; esac; done
TOKEN="$TOKEN" python3 tools/ci/ci_poll.py "$sha" "$secs" $extra

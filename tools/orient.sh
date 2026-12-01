#!/bin/sh
# One call instead of about ten at the start of a session: the rules, the log, the brief's core, the brief sections you name, and the
# handoff check (git log, tags, working tree, and the CI result of HEAD when TOKEN is in the environment).
#   sh tools/orient.sh [WP3.4 WP3.7 ...]
# It prints about 40 KB; do not read the rest of the brief or the archive (CLAUDE.md says why).
cd "$(dirname "$0")/.." || exit 1
echo "=== CLAUDE.md"; cat CLAUDE.md
echo; echo "=== GEMINI.md (still binds: the files that must stay unstaged)"; cat GEMINI.md
echo; echo "=== IMPLEMENTATION_LOG.md"; cat IMPLEMENTATION_LOG.md
echo; echo "=== brief: core"; python3 tools/brief.py core
for wp in "$@"; do echo; echo "=== brief: $wp"; python3 tools/brief.py "$wp"; done
echo; echo "=== handoff"
git log --oneline -5
echo "tags: $(git tag --sort=creatordate | tail -5 | tr '\n' ' ')"
echo "working tree:"; git status --short | head -8; echo "(end of working tree)"
if [ -n "$TOKEN" ]; then python3 tools/ci/ci_poll.py "$(git rev-parse HEAD)" 30; else echo "(set TOKEN in the environment to see the CI result of HEAD)"; fi

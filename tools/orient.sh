#!/bin/sh
# One call at the start of a session: the rules, the log, the plan, any V3 brief sections you name, and the handoff check
# (git log, tags, tools, working tree, and the CI result of HEAD when TOKEN is in the environment).
#   sh tools/orient.sh [section ...]
cd "$(dirname "$0")/.." || exit 1
echo "=== CLAUDE.md"; cat CLAUDE.md
echo; echo "=== IMPLEMENTATION_LOG.md"; cat IMPLEMENTATION_LOG.md
echo; echo "=== docs/NEXT_PLAN.md"; cat docs/NEXT_PLAN.md
for s in "$@"; do echo; echo "=== brief: $s"; python3 tools/brief.py "$s"; done
echo; echo "=== handoff"
git log --oneline -5
echo "tags: $(git tag --sort=creatordate | tail -n 5 | tr '\n' ' ')"
echo "tools: $(ls tools | tr '\n' ' ')"
echo "working tree:"; git status --short | head -n 8; echo "(end of working tree)"
if [ -n "$TOKEN" ]; then python3 tools/ci/ci_poll.py "$(git rev-parse HEAD)" 30; else echo "(set TOKEN in the environment to see the CI result of HEAD)"; fi

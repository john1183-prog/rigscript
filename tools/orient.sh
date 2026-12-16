#!/bin/sh
# One call instead of about ten at the start of a session: the rules, the log, the brief's core, the brief sections you name,
# and the handoff check (git log, tags, tools, working tree, and the CI result of HEAD when TOKEN is in the environment).
#   sh tools/orient.sh [L1 4 6 ...]
# It prints about 30 KB; read the rest of the brief only by section (python3 tools/brief.py list). V2 history is in git only.
cd "$(dirname "$0")/.." || exit 1
echo "=== CLAUDE.md"; cat CLAUDE.md
echo; echo "=== GEMINI.md (still binds: the files that must stay unstaged)"; cat GEMINI.md
echo; echo "=== IMPLEMENTATION_LOG.md"; cat IMPLEMENTATION_LOG.md
echo; echo "=== brief: core"; python3 tools/brief.py core
for s in "$@"; do echo; echo "=== brief: $s"; python3 tools/brief.py "$s"; done
echo; echo "=== handoff"
git log --oneline -5
echo "tags: $(git tag --sort=creatordate | tail -n 5 | tr '\n' ' ')"
echo "tools: $(ls tools | tr '\n' ' ')"
echo "working tree:"; git status --short | head -n 8; echo "(end of working tree)"
if [ -n "$TOKEN" ]; then python3 tools/ci/ci_poll.py "$(git rev-parse HEAD)" 30; else echo "(set TOKEN in the environment to see the CI result of HEAD)"; fi

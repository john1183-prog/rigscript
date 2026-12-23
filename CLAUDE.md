# CLAUDE.md — start here (Claude sessions on RigScript)

RigScript is an offline Android app (Kotlin, Jetpack Compose) for John (github.com/john1183-prog). The "V3 Live Document campaign" is in progress; its plan is `docs/V3_BRIEF.md`.

Read in this order (about 20k tokens; do not read old history):
1. `GEMINI.md` — project rules that still bind you.
2. `IMPLEMENTATION_LOG.md` — "RESUME HERE": how to start, STATE, NEXT, OPEN QUESTIONS, FIELD NOTES, the next-session message. Verify it against `git log`, `git tag` and CI before trusting it.
3. `python3 tools/brief.py core` (constraints, the V2 rules that still bind, process) and `python3 tools/brief.py L<phase>` for the phase you are doing (`list` shows every section).
Shortcut: `sh tools/orient.sh` prints items 1 to 3 and the handoff check in one call; put `TOKEN` in the environment to include the CI result of HEAD.
L4 design (awaiting sign-off): `docs/L4_DESIGN.md`. Decisions: `V3_DECISIONS.md` (dated entries; holds the LOOK CHANGES protocol and the P0 summary). Device-only checks: `TEST_CHECKLIST.md`, section 9 (V3 steps from 73). Phone checks of exports: `python3 tools/rigcheck.py` (`selftest` first).
Shipping: `TOKEN=... tools/ci/push_and_wait.sh` (leak gate, fast-forward push, waits for CI). CI scripts live in `tools/ci/`; the release-like build is checked by `ci_poll.py <sha> 300 --check "Staging build"`.

Old history: the V2 documents left the working tree in L0.0 and live only in git. A comment or document that cites `V2_DECISIONS.md`, `docs/CAMPAIGN_BRIEF.md`, `docs/archive/`, `HANDOFF_NEW_SESSION.md` or `RELEASE_NOTES_V2.md` means `git show v2-final:<path>` (grep it, never read it whole). The P0 entries written after that tag: `git show pre-v3-diet:V2_DECISIONS.md`.

Hard rules (details in the brief, sections 2 and 2a):
- Commit and push as `john1183-prog <john1183-prog@users.noreply.github.com>`. No Claude or bot identity, no `Co-authored-by`.
- Pushes to `main` are fast-forward only. Never force-push, never rewrite history, never delete tags.
- Never touch `app/debug.keystore` or its signing config. Never `git add -A`: stage explicit paths.
- Old scripts and stored projects must still load without a crash (I1'); a look change needs a work package or a LOOK CHANGES entry (protocol in `V3_DECISIONS.md`). New fields are optional with defaults. Preview and export must match.
- Never describe unmerged features as fields in the AI prompt. `app/src/main/assets/prompt/system_prompt.txt` and the prompt block in `PROMPT_CONSIDERATIONS.md` stay byte-identical (`cmp`).
- No local LLM, no cloud call from the app, offline only.
- Be honest: nothing is "device-verified" until John says so. Every commit message ends with `Verification: CI <run id|pending>; tests <names|none>; device: NOT TESTED`.
- CI is the compiler (the sandbox has no Android SDK). Push, wait for the run, read the result through the GitHub API, never leave `main` red.
- The token comes only from the environment; never print it or write it to a file.

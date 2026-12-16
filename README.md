# RigScript

An offline Android app (Kotlin, Jetpack Compose, minSdk 26) that turns an AI-written JSON script plus a narration recording into a stick-figure video, on the phone. The AI stays outside the app: you paste its JSON in. No cloud call, no local model.

## What it does

- Renders a rigged stick figure with poses, expressions, gestures, mouth sync, camera, scene, captions and motion-graphics overlays (text, shapes, particles, figures, transitions, counters, charts).
- Exports H.264 MP4 (and WebM) at 9:16, 16:9, 1:1 or 4:5, with a Canvas or an OpenGL ES backend (`AUTO` picks by an on-device check), with the narration, music and sound effects mixed in.
- Helps the AI write better scripts: a prompt pack (base prompt, dialect, sound effects, suggested beats, transcript), a validator with repair prompts, a review sheet (frames and motion strips) to send back, and a JSON patch apply with one step of undo.

## Where things are

| What | Where |
|---|---|
| Rules and how a work session starts | `CLAUDE.md`, `GEMINI.md`, `IMPLEMENTATION_LOG.md` |
| V2 history (decisions, release notes) | in git only: `git show v2-final:V2_DECISIONS.md`, `git show v2-final:RELEASE_NOTES_V2.md`; entries written after that tag: `git show pre-v3-diet:V2_DECISIONS.md` |
| What to test on a phone | `TEST_CHECKLIST.md` |
| The AI prompt and its notes | `app/src/main/assets/prompt/`, `PROMPT_CONSIDERATIONS.md` (the prompt block must equal `system_prompt.txt` byte for byte) |
| A script that uses every V2 field | `docs/samples/v2_showcase.json` |
| The V3 plan and rules | `docs/V3_BRIEF.md` (read a section with `python3 tools/brief.py list`) |

## Building and checking

There is no Android SDK in the working sandbox: GitHub Actions is the compiler. Push, then read the CI result (`tools/ci/push_and_wait.sh`, `tools/ci/ci_poll.py`). The `app-debug` artifact of a run on `main` is the installable APK.

- `sh tools/localjvm/run.sh` runs the pure engine tests on a plain JVM (about a minute).
- `sh tools/contact/run.sh --times 12.5,40` draws what the real engine produces into one PNG (options in `tools/contact/README.md`).
- `.github/workflows/device-smoke.yml` runs the export audio matrix on an emulator.

## Rules that never bend

Old scripts and stored projects still load without a crash (a look change needs a stated reason). New fields are optional with defaults. Preview and export match. Nothing is called device-verified until the owner says so.

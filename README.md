# RigScript

An offline Android app (Kotlin, Jetpack Compose, minSdk 26) that turns an AI-written JSON script, a narration recording and your own pictures, sounds and clips into a stick-figure video, on the phone. The AI stays outside the app: you paste its JSON in. No cloud call, no local model.

## What it does

- Renders a rigged stick figure with poses, expressions, gestures, mouth sync, camera, scene, captions and motion graphics (text, shapes, particles, figures, transitions, counters, charts, drawings).
- Keeps a project as one JSON document that the AI and the in-app controls both edit: a script editor, a Live tab that applies patches while the preview plays, and undo and redo.
- Synthesizes its own sound effects and music patterns. It bundles no audio files.
- Puts imported pictures, sounds and video clips on the timeline for a chosen time.
- Exports H.264 MP4 at 9:16, 16:9, 1:1 or 4:5 (360p to 1080p), with a Canvas or an OpenGL ES renderer.
- Helps the AI write well: a prompt pack with a Settings Sheet, a validator with repair prompts, a review sheet to send back, and SRT subtitles.

## Where things are

| What | Where |
|---|---|
| Rules and how a work session starts | `CLAUDE.md`, `GEMINI.md`, `IMPLEMENTATION_LOG.md` |
| What V3 added, what is verified, what is missing | `RELEASE_NOTES_V3.md` |
| Decisions | `V3_DECISIONS.md` |
| What to test on a phone | `TEST_CHECKLIST.md` |
| The AI prompt and its notes | `app/src/main/assets/prompt/`, `PROMPT_CONSIDERATIONS.md` (the prompt block must equal `system_prompt.txt` byte for byte) |
| A script that uses every V2 field | `docs/samples/v2_showcase.json` |
| The V3 plan | `docs/V3_BRIEF.md` (read a section with `python3 tools/brief.py list`) |
| V2 history | in git only: `git show v2-final:V2_DECISIONS.md`, `git show v2-final:RELEASE_NOTES_V2.md` |

## Building and checking

There is no Android SDK in the working sandbox: GitHub Actions is the compiler. Push, then read the CI result (`tools/ci/push_and_wait.sh`, `tools/ci/ci_poll.py`). The `app-debug` artifact of a run on `main` is the installable APK.

- `sh tools/localjvm/run.sh` runs the pure engine tests on a plain JVM.
- `sh tools/contact/run.sh --times 12.5,40` draws what the real engine produces into one PNG (options in `tools/contact/README.md`).
- `.github/workflows/device-smoke.yml` runs the real exporters on an emulator.

## Rules that never bend

Old scripts and stored projects still load without a crash (a look change needs a stated reason). New fields are optional with defaults. Preview and export match. Nothing is called device-verified until the owner says so.

# IMPLEMENTATION LOG — RigScript

Older sessions (22 to 43), the V3 work-package records and the long known-issue list: `git show 522a43b:IMPLEMENTATION_LOG.md` (grep it, do not read it whole).

## RESUME HERE

### 0. How to start
1. `sh tools/orient.sh` (CLAUDE.md, this file, `docs/NEXT_PLAN.md`, handoff check; `TOKEN` in the environment adds the CI result of HEAD). Then only the design note of your work package.
2. Verify against `git log`, `git tag` and CI: the repo is authoritative, this file is not.
3. Ship: stage explicit paths, commit footer `Verification: CI <run id|pending>; tests <names|none>; device: NOT TESTED`, `TOKEN=... tools/ci/push_and_wait.sh 90`, then `ci_poll.py <sha> 200 --text`.
4. Per work package: a `V3_DECISIONS.md` entry of at most 12 lines, STATE and NEXT here, checklist steps only for what a device alone can show.
5. Stop at a clean boundary; end with the Session Report (done, verified, what John does next) with section 7 as its last item. If a chat gets long, do housekeeping and hand over early.

### 1. STANDING DIRECTION (John's)
- GOAL: an app that never limits creativity, creates and edits audio and visuals, stays lightweight, and is operated live by JSON and by hand. Follow animation principles.
- WALKING matters most: feet planted with no sliding, a few natural styles, and custom styles he or the AI can make and save.
- HAND-DRAWN, signed off: off by default, switchable per project and per figure; head ring or filled (default filled); light strength, editable; poses held 12 a second as its own setting; head over arms, can be turned off.
- Suggest more whenever you see something the app cannot make.
- He tests on the device only when the whole roadmap is done. One list in `TEST_CHECKLIST.md` (next step is 99). Keep the Self-test current (document group: 122 checks). Read the "Device smoke" check after every push that triggers it.
- Work autonomously; ask only when absolutely necessary, batched, each with a recommended default.

### 2. STATE (31 Dec 2026)
- Done: T0, P1, P2, P3, then (31 Dec) figure composure, motion feels, walking and turning (F1/W), feet switches, walk control on the Live tab. Last code: 57725ea (CI 940 tests, 0 failed; staging ok; Device smoke on 0cff23b canvas 23/23, GLES 6/6, but its projects do not walk). NOT SEEN ON A SCREEN: walking, the new poses, the Live tab control, P2, P3. P4 only read.
- Phone facts (TECNO KL5, Android 14): Canvas 1080p 9:16, a 3:42 project, 15 min (4x real time), phone warm. GLES 720p took a few minutes, matched Canvas within 0.9/255; GLES 1080p was refused (probe fixed since, untested). John prefers Acting Normal.

- 1 Jan 2027: SECOND CHARACTERS are full actors (`engine/Cast.kt`): a figure layer with `events` or `talk` walks, turns, poses, emotes and lip-syncs; `talk` windows close the main mouth. Each actor is its own PlaybackEngine, drawn through `FigureDraw`. Not yet: tap-to-walk and talk editing by hand in the app (JSON only), looking at each other automatically, custom poses for actors, a check of actor layers over video or GLES on a device.

### 3. NEXT (in order) AND WHERE THINGS ARE
1. **Faces** (John, 1 Jan 2027): give expressions and mouths the treatment walking got (audit with `tools/figure_audit`, prototype, then port). Then **walking follow-ups**: walking has no depth or curved paths (the prototype has a circle path); walking `figureScale` changes mid-walk re-plan the steps; nod and shake do not turn the face while walking.
   - Code: `engine/walk/` (`Walker` = port of `walk_proto.py`, `WalkPlan`, `FigureDraw` = the one draw list for both renderers), `engine/NaturalPoses.kt`, `engine/MotionFeel.kt`, `ui/editor/StageMove.kt`.
   - LOOK before you change the figure: `OUT=/tmp/x sh tools/figure_audit/run.sh [acting] [NATURAL|CLASSIC] [NATURAL|CARTOON|SNAPPY]` renders every pose, transition, verb, face and walk from the real engine. Pose numbers come from `tools/figure_audit/pose_proto.py`.
2. **P4, export formats** (GIF, APNG or animated WebP by measurement, PNG sequence, still, sound only).
   - `engine/ExportRouter.kt` `export()`; output files `engine/VideoExporter.kt` `OutputTarget` near 700 (Movies/RigScript, `video/mp4`); `engine/ReviewSheetExporter.kt` `painter()` draws any moment as export does (the frame source); `ui/editor/EditorScreen.kt` near 285 (open and share hard-code `video/mp4`).
   - Setting: `engine/doc/SettingsRegistry.kt` `export/outputFormat` (offers WEBM, not implemented), hidden by `doc/ControlModel.kt` `NOT_YET`. Android's muxer stores no transparency, so do not offer transparent WebM.
3. **H1 to H4**, the hand-drawn look (`docs/HAND_DESIGN.md`).
4. Features 2 to 7, then 8 to 10 (`docs/NEXT_PLAN.md`). Left from P3: speed and colour keyframes, pitch-keeping speed.

### 4. OPEN QUESTIONS (none blocks)
- May a merge object pasted in the Live tab replace the whole script, so a new video and its settings arrive in one paste? Today no. Recommended yes, for merge objects only.
- Defaults standing unless John says otherwise: history in `files/doc_history`; undo takes back the last change of any kind; "Allow new warnings" off; the AI patch does not re-sort and keeps the item rule; registry ranges advisory; L5 (live channel from Termux) NOT built, John said no.

### 5. KNOWN ISSUES
- G9 (one appearance change on 10,000 layers, budget 1 ms) failed once on a slow runner at 1.03 ms; A/B showed no regression. If it repeats, look at the path, do not raise the budget quietly.
- P1: the GPU colour path is slower on the emulator; which the phone picks is in the export log. P3: widely spaced keyframes make backwards playback slow.
- Drawings are canvas fractions, so 9:16 work stretches at 16:9. GLES rebuilds a drawing's triangles every frame (never timed on a phone).
- A silent script's length follows its latest layer. Video frames are converted on one thread; HDR or 10-bit video may show "missing video". Imported sounds are decoded whole (about 10 MB a minute), synthesized music is rendered into memory.
- `app.theme` changes nothing visible; `export.outputFormat` is read by nothing (P4). A partial document pasted into Whole document resets the sections it leaves out (undo restores).
- The view model and UI are Android-only: no JVM test runs them.

### 6. FIELD NOTES
- `bash_tool` is dash (no `time`, no arrays). Each call is a new shell; no background process survives. No Android SDK: CI is the compiler (3 to 4 minutes). CI logs cannot be downloaded: read the check runs "CI report" (`ci_poll.py <sha> 30 --text`) and "Device smoke" (its own check run, title and text). Re-run a flaky job with POST `/actions/runs/<id>/rerun-failed-jobs`.
- The repo tracks `app/debug.keystore`: never touch it. Stage explicit paths. Patch scripts assert `count == 1`.
- A full local run needs two calls: `COMPILE_ONLY=1 sh tools/localjvm/run.sh`, then `RUN_ONLY=1 ...` (900 tests).
- Local tests `tools/localjvm/run.sh [Class ...]` compile about 2 to 3 minutes on one CPU: run only the classes you need; `OUT=/tmp/x` keeps two builds for A/B. New pure sources go in `main_files.txt`, tests in `test_files.txt` and the default list in `run.sh`. The JUnit stub lacks `assertSame` and message overloads; `AppJson` tests are CI-only. Regenerate goldens only for an intended change, after a FULL run.
- Not on the JVM (compiled by CI, never run except on the emulator): renderers, exporters, `VideoFrames`, `ExportAudio`, Room, Compose. A function that must be tested goes in its own pure file.
- Logic lives in the shared engine, renderers only draw; preview and export must match. Draw from `engine.renderAngles`; anything that replaces `timeline` goes through `loadTimeline`.
- The prompt: the first fenced block of `PROMPT_CONSIDERATIONS.md` must equal `system_prompt.txt` byte for byte. `UPDATE_SHEET=1` with `SettingsRegistryTest` regenerates `settings_sheet.txt`.
- Kotlin comments nest (no slash-star in KDoc). A line starting `!(` after `is Type` parses wrongly. Android media glue keeps its old failure behaviour when moved, and is named NOT DEVICE-TESTED.
- Reference rows between Python and Kotlin: times k/64, count the rows, change both sides together.

### 7. NEXT-SESSION MESSAGE (paste into a new chat; put the token in place of the placeholder)
```
Resume RigScript. Token (environment only, never print or store it): <PASTE TOKEN>
Repo: https://github.com/john1183-prog/rigscript.git, branch main.
Read IMPLEMENTATION_LOG.md "RESUME HERE" and carry on. Work autonomously, push to
main fast-forward only (never force), commit as john1183-prog.
```

## 31 Dec 2026: composure, motion feels, walking

- Asked for: toes switchable while walking, every action visually natural, an animated feel on demand. Audit of the real engine found: every move landed in its first tenth (spring on every move), raised arms crossed the face, several poses did not read, nod and shake tilted sideways. All fixed; see V3_DECISIONS.
- Old look is one switch away: Figure style CLASSIC plus Motion feel SNAPPY (the pre-change goldens pass unchanged in SNAPPY).
- Honest limits: looked at with our own drawing of the engine's primitives, not on a screen; think and point_self read weakly (hand is the same colour as the body); a figure standing in profile is nearly one line; 16:9 walking tested for arrival, not looked at.

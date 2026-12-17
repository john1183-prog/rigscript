# IMPLEMENTATION LOG — RigScript V3 (Live Document campaign), compact handoff

The plan is `docs/V3_BRIEF.md`. The V2 history (decisions per work package, the old logs, the V2 brief, the release notes) left the working tree in L0.0 (session 24) and lives only in git: `git show v2-final:<path>`; the P0 entries written after that tag are in `git show pre-v3-diet:V2_DECISIONS.md`. Grep them, never read them whole.

## RESUME HERE

### 0. How to start
1. `sh tools/orient.sh` (one call: CLAUDE.md, GEMINI.md, this file, `brief.py core`, the handoff check; `TOKEN` in the environment adds the CI result of HEAD), then `python3 tools/brief.py L<phase>` for the phase you are about to do (`list` shows every section).
2. Verify the handoff: `git log --oneline -5`, `git tag`, and CI of HEAD: `TOKEN=... python3 tools/ci/ci_poll.py $(git rev-parse HEAD) 60 --text`. The repo is authoritative, this file is not.
3. Work. To ship: stage explicit paths (never `git add -A`), commit with the footer `Verification: CI <run id|pending>; tests <names|none>; device: NOT TESTED`, then `TOKEN=... tools/ci/push_and_wait.sh 90` (leak gate, fast-forward check, push, one-line CI result) and, if the run was still going, `TOKEN=... python3 tools/ci/ci_poll.py <sha> 120 --text`. The token comes only from the environment; never write it to a file.
4. Docs per work package: one docs commit (a `V3_DECISIONS.md` entry of at most 12 lines once L0.1 has created it, STATE and NEXT here, checklist steps only for what the device alone can show). No separate "record the CI result" commit: put the run id in the next commit.
5. Stop at a clean boundary with the Session Report: what was done, what changed, what is verified and how, what John does next, and the NEXT-SESSION MESSAGE as its last item.

### 1. STATE
- SESSION 24 (16 Dec 2026, a chat; token in the environment only). John tests on the device only when the whole roadmap is done (V3, then a hand-drawn look phase, then a lighter, faster, more intuitive pass): every commit says "device: NOT TESTED", one growing list lives in `TEST_CHECKLIST.md` (65 to 72 are the P0 checks, 73 and 74 are V3 so far: the next new step is 75), and the in-app Self-test stays current as the only device gate.
- Tags: `pre-v2-baseline`, `v2-p0` to `v2-p4`, `v2-final`, `pre-v3-diet` (e58435c, the last commit that still has the V2 documents), `v3-baseline` (79eb219, L0.3: the perf-budget reference). Only branch: `main`.
- Last verified CI: 4c5141e (L0.3 docs), main run 49992828943 success, 629 tests, 0 failed; staging run green, app-staging.apk 2.1 MB (debug 17.6 MB). Local suite `tools/localjvm/run.sh`: 586. Session 24 began at e58435c (run 49775593016, 621 tests) and stopped at the end of Phase L0, a clean boundary after a long session.
- P0 (V2 tree, sessions 22 and 23, finished): P0.1 084f11a, P0.1d 9dabac5 (the GLES size probe is a real encoder trial), P0.2 a849712 (export log and evidence), P0.3 ba210de (one set of caption line breaks), P0.4 9b11500 (the mouth keeps a set gap below the eyes), P0.5 bdb7138 (repair prompt hints), P0.6 f367407 (rigcheck pair fix), P0.7 7f7dadf (GLES overlay text at its exact scale), P0.8 727e985 (the repair prompt lists a repeated rule once), docs e58435c. John's device checks of P0.2 to P0.5 passed; P0.1d, P0.7, P0.4 and P0.8 are NOT device-tested (checklist steps 69 to 72, with 65 to 68 unchanged).
- DEVICE FACTS (TECNO KL5, Android 14; they seed the L0.2 budgets and go into `V3_DECISIONS.md` once L0.1 creates it): Canvas, 1080p 9:16, a 3:42 project: 15 min to export (about 4x real time), phone warm. GLES at 1080p 9:16 is refused ("the video encoder does not support 1088x1920"). GLES at 720p took a few minutes and matched Canvas within 0.9/255 mean difference. GLES self-test: audio 14/14; parity frames pass offset (0.09 px vs 0.75), mean diff (0.77 vs 6.0), anti-aliasing (1.08 to 1.18 vs 0.85); only sharpness failed (0.61 vs 0.90, tilted text at 360p). A rect particle burst drawing round dots is by design; John prefers Acting Normal: leave both.
- `.github/workflows/staging.yml` builds the release-like APK in parallel with `build.yml` (check run "Staging build": `ci_poll.py <sha> 300 --check "Staging build"`; artifact `app-staging`, 2.1 MB at 79eb219). The main run never waits for it and is never red because of it.
- The emulator job `.github/workflows/device-smoke.yml` (`ExportSmokeTest`) posts a check run "Device smoke" 10 to 20 minutes after a push that touches export code (`ci_poll.py <sha> 900 --check "Device smoke"`); it is informational (`continue-on-error`).

### 2. DONE in V3
- L0.0 repo diet (session 24, dcbe1ff, CI run 49848136859 green, 621 tests): removed `V2_DECISIONS.md`, `HANDOFF_NEW_SESSION.md`, `RELEASE_NOTES_V2.md`, `docs/archive/`, `docs/CAMPAIGN_BRIEF.md` and `tools/acting_proto/out/` with `git rm` (the plots regenerate from `tools/acting_proto/*_proto.py`; `out/` is now git-ignored and `chart_proto.py` creates it like the other scripts); this log rewritten; `tools/brief.py` and `tools/orient.sh` read the V3 brief (L0.1 adds work-package lookups); README and CLAUDE.md pointers; no code changed; local suite 578 before and after. Code comments that cite the removed files mean `git show v2-final:<path>`.
- L0.1 bootstrap (session 24, 0f84ce6, CI run 49910643923 green; the informational selftest step passed in 20 s): `V3_DECISIONS.md` (LOOK CHANGES protocol, P0 summary, device facts), `tools/brief.py` item lookup (`L1.4`, `C4`, `G9`, `J2`, `O1`), V3 pointers in `CLAUDE.md` (24 lines), `rigcheck.py selftest` as an informational last CI step, the brief's G11 note corrected (V3 steps start at 73), `TEST_CHECKLIST.md` section 9.
- L0.2 baseline (session 24, faf6083, CI run 49991571406 green, 629 tests, local suite 586, rigcheck selftest 29 of 29; device: NOT TESTED): `PerfReport` (pure, `PerfReportTest` 8) + `PerfRunner` (glue) + `StartupClock`; the Self-test ends with the performance group (`perf_report.json`, `perf_summary.txt`, attached by Share summary); `rigcheck.py perf` and `budget` (`--baseline`, `--init`); `tools/budgets.json` (comfort zones are my proposals; baselines and targets null until a real report); checklist step 73. CI already prints the APK size.
- L0.3 staging build (session 24, 79eb219 = tag `v3-baseline`, main CI run 49992206956 green 629 tests, staging run 49992207054 green, 2.1 MB; device: NOT TESTED): `buildTypes.staging` (R8, resource shrinking, not debuggable, debug signing config by reference, `.staging` id and `-staging` version suffix, label placeholder), `app/proguard-rules.pro` (serialization, Room, no obfuscation), `staging.yml` + `staging_report.py`; checklist step 74.

### 3. NEXT (in order)
1. Phase L1 (document core, pure Kotlin): L1.1 model, L1.2 patch engine, L1.3 DocStore, L1.4 registry, L1.5 wire the view model. Gates are in brief section 6; read `brief.py L1 C1 C2 C3 C4 C5 I13 J3` first. Groundwork read in session 24 (nothing built yet):
   - `ProjectDef` (56 lines, `data/ProjectDef.kt`) holds: id, projectName, audioFilePath, audioDurationSec, the deprecated inline envelopes, amplitudeEnvelopePath, mouthShapeEnvelopePath, script, appearance, exportSettings, referenceOverlay, backgroundMusic, soundEffects, transcript, lastModifiedMs. C1's sections map as exportSettings to `export`, backgroundMusic to `music`, referenceOverlay to `reference`, soundEffects to `sfx`; `amplitude` (prefs key `amplitude_settings_json`) and `app` come from outside `ProjectDef`. `readOnly` starts with id, audioFilePath, audioDurationSec, both envelope paths, lastModifiedMs and every file path inside sfx, music and reference (check each class).
   - `AppJson` has three Json instances (`storage`, `pretty`, `lean`); `ScriptText.decode(json, text)` is the existing reader for a script given as text. `engine/ScriptPatch.kt` (373 lines, its own pure parser `J`, MAX_OPS 200, MAX_PATCH_CHARS 60,000) and `ScriptPatchTest` (165 lines) are what L1.2 extends: move the tests, do not delete them.
   - The JVM harness stubs kotlinx.serialization, so typed encode and decode tests are CI-only (`...JsonTest`, not in `test_files.txt`); keep path, patch and store logic on `J` trees so it runs locally. A new pure source goes into `main_files.txt` and `run.sh`'s class list. The registry parity test follows `PromptSchemaTest` (reflection; it already runs on the JVM).
2. LOOK AHEAD, build nothing: after V3 comes a hand-drawn look phase, then a lighter, faster, more intuitive pass including the UI. Keep the registry (C4) the only source of controls, and let strokes reach both renderers as resolved geometry through shared pure functions (I3), so a hand-drawn stroker is later a style layer.

### 4. OPEN QUESTIONS (none blocks; defaults stand until John answers)
- Make the amplitude-smoothing step frame-rate independent? Default: leave; reconsider only if L3.2 needs it, as a logged LOOK CHANGE (I1').
- Answered by John (Dec 2026): the hand-drawn look is a planned phase after V3, not part of V3.
- J1 to J9 of the brief (section 8) stand at their defaults.

### 5. KNOWN ISSUES (logged, not scheduled)
- Dragging the timeline while playing may freeze the picture while the audio goes on (read from the code, NOT reproduced). Cause as read: `AnimationSurfaceView.seekTo` runs `engine.seekTo(t); isPlaying = false` on the render thread, while `EditorScreen.seekPlayback` seeks the audio only `if (isAudioPlaying)` and never resumes the surface, so the button and the sound say "playing" while the render loop no longer ticks. Suggested fix: `seekTo(timeSec, resume: Boolean = false)` that sets `isPlaying = resume` inside the posted lambda, called with `resume = isAudioPlaying` from `seekPlayback`; check that the engine clock (dt-driven) and the audio position agree afterwards.
- Importing a 447-layer script crashed the app (display fix in session 21: `AppJson.lean`, `EditorLimits`, `MainViewModel.editorText`, capped warning list; NOT device-tested, checklist step 64). Phase L2.1 and L3.3 supersede it.

### 6. FIELD NOTES
Sandbox and tools
- `bash_tool` is dash: no `time`, no arrays; `head -n 3` not `head -3`; never `cut -c` on text with non-ASCII (slice in Python). Shell state does not persist between calls; `/tmp` may or may not. No background process survives a call: poll synchronously (at most about 280 s per call). CI job logs cannot be downloaded (the blob host is blocked): read the "CI report" check run (`ci_poll.py <sha> 30 --text`); the "compiler error lines" count can include a harmless KSP daemon line.
- Unauthenticated `api.github.com` answers 403: always send the token (env only). The repo is public, so `git clone` works without it. dl.google.com and Maven are unreachable: no Gradle, no Android SDK; CI is the compiler (3 to 4 minutes a run). Stack: AGP 8.7.2, Kotlin 2.0.21, KSP 2.0.21-1.0.27, Room 2.6.1, serialization 1.7.3, namespace `com.example`.
- `ci_poll.py` can say "no run yet" although the run exists: poll `/actions/runs/<id>` yourself. `push_and_wait.sh` with a long wait can exceed the tool limit: use 90, then `ci_poll.py <sha> 120 --text`.
- The repo tracks `app/debug.keystore` (never touch it or its signing config). Stage explicit paths. After a Python edit script run `git diff --stat`; use a `rep(old, new)` helper that asserts `count == 1`.
Local tests (`tools/localjvm/run.sh [Class ...]`, about 100 s on this sandbox's single CPU; the first run fetches kotlinc 2.0.21 from GitHub into `/tmp/kotlinc`)
- New pure sources go into `main_files.txt` (with the `engine/` prefix), new test files into `test_files.txt`, and the default class list in `run.sh`. Running only some classes deletes `golden-actual`: run the FULL suite before copying goldens. Regenerate goldens only for an INTENDED change: full run, diff `/tmp/localjvm-out/run/build/golden-actual/*.txt` against `app/src/test/resources/golden/`, confirm the diff is exactly the intended change, copy, justify in the decisions file.
- The JUnit stub has fewer overloads than real JUnit: no `assertNull(message, x)` / `assertNotNull(message, x)` (use `assertTrue(label, x == null)`), no `assertEquals(message, float, float, float)` or `assertEquals(double, double, delta)` without a helper (`near(...)`), no `assertArrayEquals(IntArray, IntArray)`. kotlinx.serialization is stubbed: a test that needs `AppJson` is CI-only (`...JsonTest`, not in `test_files.txt`); `Fixtures.scriptFromText` decodes in both. Test stdout reaches the report only through `CAPTURE|` lines.
- JVM-safe: data classes, `StickFigureRig`, `ScriptValidator`, `PlaybackEngine`, `TimelineCompiler`, `OverlayResolver`, the acting math, `ExportBackendPlan`, `ExportAudioPlan` and other pure objects. NOT on the JVM (CI compiles them, nothing runs them): renderers (`RigRenderer`, `Gles*`), `VideoExporter`, `GlesExporter`, `ExportRouter`, `ExportAudio`, `AmplitudeAnalyzer`, Room, Compose. A pure function that must be tested goes in its own file outside the renderers; a renderer edit is VERIFIED-BY-READING plus the CI compile.
- Fixtures: `ProjectDef.id` and `lastModifiedMs` default to a random UUID and the clock: always set both. Colours in JSON are decimal Longs. Reference rows pinned between Python and Kotlin: dyadic times (k/64), emit with `--emit-reference`, COUNT the rows after generating (an empty table passes vacuously), change the Python and Kotlin constants together, make result types `data class`.
Engine and app facts
- Logic lives in the shared engine, renderers only draw (I3). Draw from `engine.renderAngles`. `PlaybackEngine.applyActing` runs at the end of `tick`, `seekTo`, `reset`, `loadTimeline`; anything that replaces `timeline` goes through `loadTimeline`. `ActingFault.guard` is `inline` and may call only public members.
- Validator: an unknown pose skips the event; an unknown ease is linear; no check throws; `legacyMessages` returns at once for a script with no events and no overlay layers. Older messages are classified into rule ids by one table (`everyOlderRuleIsClassified`).
- `MainViewModel` has many helpers (`notify(text)` and more): grep a name before adding one. A coroutine started from the view model wraps everything that can throw in `runCatching` (an uncaught exception in `viewModelScope` kills the app at launch, I12).
- The prompt: the block between the first two ``` fences of `PROMPT_CONSIDERATIONS.md` must equal `app/src/main/assets/prompt/system_prompt.txt` byte for byte (`grep -n '^```$'`, then `sed -n 'a,bp' PROMPT_CONSIDERATIONS.md | cmp - app/src/main/assets/prompt/system_prompt.txt`). Edit the asset, rebuild the block from it with a script.
- ANDROID GLUE RULE: code that touches MediaCodec, MediaMuxer, EGL or other Android media APIs is compiled by CI but never run, and the goldens protect only pure output. When moving or rewriting it keep the OLD failure behaviour (copy the old guard) and name it NOT DEVICE-TESTED. A GLES verdict must say why (`findEncoderForFormat` returning null is not "no encoder").
- Kotlin comments NEST: a slash-star inside a KDoc (a glob such as `dir/*.txt`) opens a nested comment and the file fails with "Unclosed comment": write globs in words. Classes nested in a companion object are not visible as `Outer.Nested` from other files.

### 7. NEXT-SESSION MESSAGE (paste into a new chat; put the token in place of the placeholder)
```
Resume the RigScript V3 campaign (session 25). Token (use only as the repo's
tools/ci scripts and docs/V3_BRIEF.md say; environment only, never print or
store it): <PASTE TOKEN>
Clone https://github.com/john1183-prog/rigscript.git (branch main). Read
docs/V3_BRIEF.md in full, then IMPLEMENTATION_LOG.md ("RESUME HERE", "OPEN
QUESTIONS"). Verify the handoff against git log and CI, then continue.
Authorization: push to main fast-forward only, never force-push, tags allowed;
commit as john1183-prog. Work autonomously; ask only when absolutely necessary,
batched, each with a recommended default. Keep RESUME HERE current after every
work package, stop early at a clean boundary, and end with the Session Report
whose last item is this message.
HANDOFF (the repo at HEAD is authoritative): L0.0 to L0.3 are done (repo diet,
bootstrap, baseline, staging build; tag v3-baseline = 79eb219; read CI of HEAD
first). NEXT: Phase L1 of the brief. John tests on the device only when the
whole roadmap is done (V3, then the hand-drawn look phase, then the lighter,
faster, more intuitive pass): mark every commit "device: NOT TESTED", keep one
growing list in TEST_CHECKLIST.md (steps 65 to 74 exist; the next new step is
75), keep the self-test current as the only device gate. Device facts (TECNO
KL5, Android 14) are in RESUME HERE and V3_DECISIONS.md.
LOOK AHEAD, build nothing: a hand-drawn look phase, then a lighter, faster,
more intuitive pass; keep the registry (C4) and resolved-geometry (I3) seams.
```

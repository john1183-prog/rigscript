# RigScript V3: the Live Document Campaign

*Master brief, prepared by Claude for John on 9 December 2026 and updated on 10 December. Repo `john1183-prog/rigscript` at `96d7bc2`. This brief is self-contained: the V2 brief and the old decision logs leave the working tree in L0.0 and stay in git at tag `v2-final`. Save this file as `docs/V3_BRIEF.md`.*

## 0. How to start

1. **Precondition.** Do not start L0 until John says the V2 device pass is done. That pass runs in a separate chat, from the kit in `START_HERE.txt`; whatever it finds is fixed first, as its own work.
2. Read, in order: `CLAUDE.md`, `IMPLEMENTATION_LOG.md` (“RESUME HERE”), then this file. It is self-contained: section 2a carries the V2 rules that still bind.
3. Work packages are named `L<phase>.<n>` so they never collide with V2’s `WP` names. In L0.0, point `tools/brief.py` at this file.
4. `tools/rigcheck.py` is the campaign’s instrument. John adds it to the repo (if it is missing, commit it unchanged in L0.1). `gap` measures progress, `stress` makes big scripts, `pack`, `exports`, `pair`, `sheet`, `diag` and `srt` check device evidence, and `selftest` checks the tool itself.

## 1. Mission

John: an app that is not a limitation to creativity, can create and edit audio and visuals without app limitations, is lightweight, and can be operated live, dynamically, both with JSON and manually. Six outcomes, each with a gate in section 6:

- **O1 Full AI control.** Every setting and appearance field is settable from JSON by the external AI. Today 0 of 90 are.
- **O2 Two views, one truth.** Editing the JSON or the in-app controls updates the other in real time.
- **O3 No artificial caps.** Limits come from safety or physics, not from arbitrary constants.
- **O4 Lightweight.** Measured budgets for start-up, frame time, memory, export speed and APK size.
- **O5 Create audio and visuals in the app.** Sounds and music cues are synthesized in the app (the 14 built-in sound files go away), and backgrounds can be synthesized too, drawn by hand or generated from JSON. Designed first, built last (Phase L4).
- **O6 Media on the timeline.** Pictures, audio clips and video clips can be placed for a chosen period of time, by hand or from JSON. Planned carefully in L4.0 because decoding, memory and heat cost the most.

**Working principles (John, 10 Dec).** Build from first principles: meet each need with the smallest set of primitives that compose, and never build the same thing twice (one patch path, one registry, one synth core, one vector-path primitive, one media-clip primitive). Work empirically: measure, render, listen and look before deciding, and keep the evidence (numbers, contact sheets, spectra, frames) in `V3_DECISIONS.md`.

## 2. Constraints and amendments

Still binding (V2 A2 and A3, condensed in 2a): no local LLM and no in-app cloud call (the AI stays outside and JSON is pasted in); offline and on-device; commits as `john1183-prog <john1183-prog@users.noreply.github.com>`; nothing is “device-verified” until John says so; preview equals export; finish before expand; invariants I2 to I12.

Amendments John made on 9 and 10 Dec 2026:

- **I1 becomes I1′: old scripts still load.** John: don’t worry about past scripts if aggressive optimization needs it. Every project or script JSON a shipped build stored must still decode without a crash (I4, I12). It may look different only if a work package says so, or an optimization needs it and you log it under LOOK CHANGES in `V3_DECISIONS.md` with before and after sheets (`rigcheck.py sheet`). Regenerate goldens in the same commit as the look change, with the reason in the message; never silently.
- **I5 stays.** The base prompt stays at or under 49,152 bytes and byte-identical to its mirror. New settings reach the AI through a generated Settings Sheet that the Prompt Pack appends on request.
- **I13 Single writer (new).** After L1.5 every change to project state goes through `DocStore.apply`; a test fails if another path mutates a project.
- **I14 Echo safety (new).** A view never re-applies a change it just caused (revision and origin tag).
- **I15 Last good state (new).** Invalid JSON in the editor never changes state, never loses the user’s text, and shows line and column.
- **I16 No bundled media (new).** After L4.3 the APK contains no audio files; every sound is synthesized or imported by the user.
- **I7 gets numbers.** Budgets come from the L0.2 baseline and are enforced from then on.

## 2a. V2 rules that still bind (condensed; the V2 brief leaves the repo in L0.0)

- **Working style.** Work autonomously; ask only when absolutely necessary, batched, each with a recommended default; never block work that does not depend on the answer. Stop early at a clean boundary rather than leave a half-done change.
- **Direction and craft.** The script or document decides what happens and when (which sound, which drawing, which clip); the engine decides how it looks and sounds and never invents content. Everything an AI can write is a closed vocabulary that degrades gracefully.
- **I2 Determinism.** Engine output at time t is a pure function of the document, the audio envelope, the settings and t; randomness is seeded from stable ids and time buckets; sequential playback equals a seek to t.
- **I3 One source of truth.** New behaviour is computed in the shared engine layer and handed to the renderers as resolved state; `RigRenderer` (Canvas) and `Gles*` only draw; share pure functions for layout and geometry.
- **I4 Closed vocabulary.** Unknown values degrade with a validator warning; never crash, never invent values.
- **I5 Schema discipline.** Never describe unmerged features in the prompt; `system_prompt.txt` and its block in `PROMPT_CONSIDERATIONS.md` stay byte-identical (`cmp`); the prompt may lag shipped code.
- **I6 Preview equals export. I7 Performance:** no per-frame heap churn in hot paths, long exports (8+ minutes) must not regress, keep the streaming audio mix and the thermal safety net.
- **I8 Data safety.** Never `fallbackToDestructiveMigration`; avoid Room changes; new settings go into the existing JSON classes (`ignoreUnknownKeys`, `encodeDefaults`).
- **I9 Hands off** `app/debug.keystore` and its signing config, and the untracked files `GEMINI.md` lists; no history rewrites. **I10:** an ARGB hex literal above `0x7FFFFFFF` used as a Paint colour needs an `L` suffix plus `.toInt()`.
- **I11 Fail-soft.** Every new engine layer is wrapped: on an exception fall back to the base state, log once, never crash playback or export. **I12 Launch safety:** John cannot hot-fix a crash on launch; new settings have defaults; legacy stored JSON must decode (write tests with JSON captured before adding fields).
- **Honesty.** Claim only what you verified; flag judgment calls separately from verified findings; say plainly when CI is red or a step was skipped; nothing is device-verified until John says so.
- **Git and CI.** Push only as authorized in the kickoff: fast-forward only, never force, tags allowed; commit as `john1183-prog`; stage explicit paths; use `tools/ci/push_and_wait.sh`; the token is used once per push, embedded in the URL, never printed or written to a file. CI is the compiler: wait, then read the run through the GitHub API; never leave `main` red; after three failed fixes, revert and report.
- **Engineering.** Read before you write; prefer new files over growing big ones; pure Kotlin first, tested with `tools/localjvm`; prototype non-trivial math in Python (`tools/acting_proto/`, keep the Python equivalent) and look at the plots before porting; never write a slash-star inside a Kotlin comment; classes nested in a companion object are not visible as `Outer.Nested` from other files; minSdk 26; keep UI minimal; look at contact sheets, frames, spectra and plots, not only at tests.
- **Handoff.** At every stop rewrite “RESUME HERE” in `IMPLEMENTATION_LOG.md`: STATE (HEAD, tags, CI run, test count), DONE, NEXT in order, OPEN QUESTIONS, KNOWN ISSUES, and the NEXT-SESSION MESSAGE, a paste-ready prompt for the next chat.

## 3. Verified facts (9 Dec 2026, HEAD `96d7bc2`)

From the code, `rigcheck.py gap` and the local JVM harness. Re-verify before relying on them.

- **The AI writes `AnimScript` only:** `events`, `blinkEvents`, `overlayLayers`, `markers`, `cameraReact`. Eleven `AppearanceSettings` fields also exist as per-event overrides in `ScriptEvent`.
- **90 settings fields are out of its reach:** `AppearanceSettings` 42, `ExportSettings` 8, `BackgroundMusicSettings` 4, `ReferenceOverlay` 15 (all inside `ProjectDef`), and `AmplitudeSettings` 21 (app-wide, in SharedPreferences key `amplitude_settings_json`). The app theme is a fixed dark scheme with no settings. About 21 of the 90 have no UI control (name match).
- **Storage:** `ProjectEntity.projectJson` already holds the whole `ProjectDef`; `AppJson.storage` uses `ignoreUnknownKeys` and `encodeDefaults`. No Room change is needed (I8).
- **Two copies of the script:** `MainViewModel._scriptText` and `_activeProject.script`, reconciled by a 400 ms debounce in `onScriptTextChanged`. Settings go through `updateAppearance`, `updateExportSettings`, `updateBackgroundMusic` and `updateReferenceOverlay`, then `scheduleSave`; amplitude goes to prefs after 400 ms.
- **Patching:** `engine/ScriptPatch.kt` has its own JSON parser, only `add`, `replace` and `remove`, five roots, `MAX_OPS = 200`, `MAX_PATCH_CHARS = 60_000`, and `PatchUndo` keeps one level per project. Other caps: follow depth 4, glow sizes 4, transcript 200,000 characters, counter 10 s, transition 3 s (`gap --all` lists 61 limit constants).
- **Build and prompt:** `isMinifyEnabled = false`; 19 dependencies including `material-icons-extended`; assets 368 KB; CI builds and John installs the debug APK, so his speed and size numbers are pessimistic. `system_prompt.txt` is 35,856 of 49,152 bytes; `PromptSchemaTest` checks fields against the prompt by reflection.
- **Scale (JVM on a PC):** `rigcheck.py stress` scripts with 447 and 2,000 layers decode and validate with zero warnings in 0.4 to 1.0 s; `stress --noisy` (447 layers) gives 2,536 warnings, the long-warning-list case behind known issue 3b.
- **Built-in audio:** 14 WAV files in `assets/sfx/` (about 335 KB, Kenney CC0), listed in `BuiltInSoundEffects`. The editor’s “browse built-in sounds” copies one into the project as an ordinary `SoundEffectClip`, so existing projects keep working after the assets go.
- **No media layers exist:** the overlay types (as the showcase uses them) are chart, particles, shape, text and transition; project audio is narration, background music and sound-effect clips. There is no image or video placement and no drawing.
- **Repo weight:** `V2_DECISIONS.md` 325 KB, `docs/CAMPAIGN_BRIEF.md` 78 KB, `docs/archive/` 112 KB, `HANDOFF_NEW_SESSION.md` 13 KB, `IMPLEMENTATION_LOG.md` 31 KB, and 3 MB of regenerable plots in `tools/acting_proto/out/`. Deleting the first four, `RELEASE_NOTES_V2.md` and the plots in a scratch clone left all 541 local tests passing; only `PromptSchemaTest` reads a document (`PROMPT_CONSIDERATIONS.md`, which stays).

## 4. Architecture decisions

Recommendations. Deviate only with a logged reason in `V3_DECISIONS.md`.

**C1. The document.** The JSON John and the AI edit becomes the whole project, with sections `script`, `appearance`, `export`, `music`, `reference`, `sfx`, `amplitude`, `app` and `transcript`. A legacy script (top-level `events`, `overlayLayers` and so on) is accepted wherever a document is, and treated as the `script` section. Fields the AI must not write (ids, file paths, timestamps, envelope paths) are `readOnly`: shown in the JSON, refused in a patch with a clear message. The editor shows the lean form (non-default fields, as `AppJson.lean` does).

**C2. Typed state, section-wise patching.** Canonical state is the typed `ProjectDef` plus the app section. A patch is grouped by section; each touched section is serialized to a cached JSON tree, patched, decoded and swapped in, so cost follows the touched section (appearance, export and music are tiny; a single script element such as `/script/overlayLayers/37/x` decodes only that element). Rejected: text as canonical (today’s script path, an O(n) parse per keystroke), one global tree decoded on every change, and CRDT or OT (one device, one user).

**C3. DocStore.** Pure Kotlin under `engine/doc/`, no `android.*`, so `tools/localjvm` can run it (check what the harness stubs; prefer the existing `ScriptPatch.J` tree). It exposes a state flow with a revision, per-path selection (a control recomposes only when its path changes), and `apply(change, origin)` with origins `JSON_EDITOR`, `CONTROL`, `AI_PATCH`, `UNDO` and `LOAD`. `apply` is atomic and fail-soft (I11). A change is RFC 6902 (`add`, `replace`, `remove`, `move`, `copy`, `test`) or an RFC 7386 merge. Undo and redo are stacks of inverse patches with coalescing (a slider drag is one step), at least 200 deep.

**C4. Settings registry.** One list of `SettingDef(path, type, min, max, step, default, label, unit, group, aiWritable)`, metadata only. It generates the controls, the Settings Sheet and the parity tests. A reflection test in the style of `PromptSchemaTest` fails the build if a settings field has no entry, an entry does not resolve, or a default differs from the data class. This keeps “the AI controls everything” true after today.

**C5. The two views.** The JSON editor keeps a local draft. A valid edit becomes a structural diff, then a patch with origin `JSON_EDITOR`; an invalid draft changes nothing (I15). A change from another origin updates the editor text in place, only the changed span, through a path-to-offset index of the text, with a full re-render when the index is stale. If the draft is dirty and invalid when a control changes, show “changed elsewhere, tap to reload” and keep the draft. Controls are pure functions of their selected path and write with origin `CONTROL`.

**C6. Hot-path rules.** A control change never re-serializes or revalidates the script. Validation runs off the UI thread, latest wins. Appearance changes never recompile the script timeline. Playback continues through changes and seek-independence (I2) holds.

**C7. Live in the app, no network.** L2 ships a Live console: type or paste patches that apply while the preview plays, a history with undo and redo, “apply from clipboard”. No `INTERNET` permission in V3; an external channel is L5 and John’s call (J2).

**C8. First principles for L4.** Each area is built from one primitive and nothing else. Audio: a synth core (oscillators, envelope, filters, a note pattern) that renders deterministic PCM offline, cached by recipe hash and used by preview and export alike. Drawing: one vector-path primitive (polyline and Bezier, fill, stroke, gradient, groups with transforms, a seed for procedural repeats) that the hand-drawing tool and JSON both produce, tessellated once and drawn by Canvas and GLES alike. Media: one clip primitive (id, kind, source, trim, placement in time and space) for images, audio and video. All three appear in the registry (C4), so controls and JSON stay two views, and all three go through the one patch path (C3). Before building anything, state which existing mechanism already covers it.

## 5. Work packages

Order is fixed: L0, L1, L2, L3, then L4’s design note. Tier A must, B should, C could.

### Phase L0: Foundations and measurement (Tier A)

- **L0.0 Repo diet (the first commit, before anything else).** Remove with `git rm`: `V2_DECISIONS.md`, `HANDOFF_NEW_SESSION.md`, `RELEASE_NOTES_V2.md`, `docs/archive/`, `docs/CAMPAIGN_BRIEF.md` and `tools/acting_proto/out/` (the plots regenerate from the scripts; keep the scripts). Rewrite `IMPLEMENTATION_LOG.md` as a short “RESUME HERE” for V3, and point `tools/brief.py` and `tools/orient.sh` at this brief. Keep `PROMPT_CONSIDERATIONS.md` (a test reads it), `GEMINI.md`, `TEST_CHECKLIST.md` (shrink it to a regression list after the device pass), `docs/samples/` and the tools. Comments in the code that cite the removed files mean `git show v2-final:<path>`; say so in `CLAUDE.md`. Run the local suite before and CI after; nothing else changes in this commit.
- **L0.1 Bootstrap.** Create `V3_DECISIONS.md`; add `docs/V3_BRIEF.md` and `tools/rigcheck.py`; teach `tools/brief.py` the `L` sections; add V3 pointers to `CLAUDE.md` (30 lines or fewer); write the LOOK CHANGES protocol; run `rigcheck.py selftest` as an informational CI step.
- **L0.2 Baseline.** Extend the in-app Self-test with a perf group that writes `perf_report.json` beside `diagnostics_report.json`: cold start to first frame, preview frame time p50 and p95 on a fixed project, PSS after load and after a 3-minute preview, export speed as a multiple of real time (Canvas and GLES). CI prints APK sizes. Add `perf` and `budget` subcommands to `rigcheck.py`, and `tools/budgets.json` from the first numbers (target at least 20 percent better unless already comfortable).
- **L0.3 Staging build.** A release-like build type (R8 and resource shrinking on, not debuggable) that reuses the existing debug signing config without editing it (I9; if impossible, stop and ask). Keep rules for serialization and Room. CI uploads it beside the debug APK; the self-test must pass on it.

### Phase L1: The document core (Tier A, pure Kotlin)

- **L1.1 Model.** `ProjectDoc` projection of `ProjectDef` plus `app`, legacy-script acceptance, the `readOnly` set, lean and pretty output.
- **L1.2 Patch engine.** RFC 6902 and 7386, atomic, structural diff, and sanity caps replacing today’s (20,000 ops, 4 MB patch, 32 MB document; each refusal names the cap). `ScriptPatch` becomes a thin adapter; move its tests, do not delete them.
- **L1.3 DocStore.** State, revision, origins, undo and redo, coalescing, echo guard, serialized writes.
- **L1.4 Registry.** All 90 fields plus `app.theme` (J3), parity tests, the Settings Sheet generator and a check that the sheet is current.
- **L1.5 Wire the view model.** Every `update*` function and the patch path call `DocStore.apply`; `_scriptText` stops being a second source of truth (I13). Persistence keeps its debounce into `projectJson`; amplitude and `app` persist to the existing prefs JSON.

### Phase L2: Two live views (Tier A)

- **L2.1 JSON editor view** (C5), including big-document mode: lean text, capped warning list, no jank at 10,000 layers.
- **L2.2 Registry-driven controls.** Migrate the Appearance, Export, Music, Reference and Settings screens group by group; controls missing today appear automatically; delete the hand-written duplicates as each group moves. `EditorScreen.kt` is about 2,000 lines: small, green commits.
- **L2.3 Live console and history.**
- **L2.4 Incremental preview** (C6).
- **L2.5 Prompt.** A short “document and patch” paragraph in the base prompt (I5, `cmp`, add the section names to `PromptSchemaTest`’s known keys) and an “App control” option in the Prompt Pack that appends the Settings Sheet.

### Phase L3: Lift limits, then optimize (Tier A, B)

- **L3.1 Cap review.** Classify every limit constant as safety clamp (keep), creative cap (lift or raise) or performance guard (keep, measure); one line each in `V3_DECISIONS.md`.
- **L3.2 Optimization pass,** driven only by the L0.2 numbers: shrinking and dependencies (replace `material-icons-extended` with the icons actually used), per-frame allocations, text and bitmap caches, layout caching, GLES hot paths, start-up work off the main thread. Each change cites before and after numbers; each look change follows I1′.
- **L3.3 Big documents.** 10,000-layer import, edit and export without an ANR; `stress --noisy` stays responsive.

### Phase L4: Creative engine (audio and images Tier A, video and drawing Tier B; design first)

- **L4.0 Design note only, then stop for John.** Run small experiments first and record their numbers (an image decode and texture upload, a video seek, a synth render, a path tessellation, on a phone like John’s), then write one note that settles, for each of the four areas below, the JSON, where it sits in the engine (I3), the preview and export parity plan, the budgets, the tests and the UI (registry-driven, two views). For each area say which existing mechanism already covers part of it. No product code before John signs off.
  - **Synthesized audio and music cues.** Sounds and cues become recipes. Candidate primitives: oscillators (sine, triangle, saw, square, noise), an ADSR envelope, filters (low, high, band), an LFO, a short delay, and a note pattern with a tempo for music cues, with a seed for variation. One deterministic offline renderer to PCM, cached by recipe hash and shared by preview and export. Decide sample rate, mono or stereo, polyphony, loudness, and how a cue is placed by time or by marker and tied to the existing audio-reaction features.
  - **Drawing and synthesized backgrounds.** One vector-path primitive (polyline and Bezier, fill, stroke, gradient, groups with transforms, opacity, keyframes) that the hand-drawing tool and JSON both produce, plus procedural operators (repeat, radial, jitter) driven by a seed, so a background is data. Today’s background styles become recipes. V2’s non-goals (masks, blend modes, painterly look) reopen only with evidence they are needed.
  - **Media on the timeline.** Images, audio clips and video clips placed for a period of time, by hand or from JSON, through a `media` section (id, kind, `readOnly` source, measured size and length) and placements (media id, start, end, trim, fit, position, size, opacity, gain, fades, keyframes). Decide the decode strategy (images downsampled on load and cached; video random access with a small frame cache so I2 holds; the GLES upload path), memory and heat budgets, supported formats, what a missing source does, and whether files are copied into the project (recommended) or linked.
  - **Removing the built-in audio.** Inventory (`assets/sfx`, `BuiltInSoundEffects`, the editor’s browse list, `importBuiltInSoundEffect`, tests and fixtures); preset recipes for the 14 sounds; existing projects keep their imported copies.
- **L4.1 Synth core** (Tier A, pure Kotlin): oscillators, envelopes, filters, mixer and offline render. Tests: determinism, envelope and spectrum checks, a null test against the export path, a render-speed budget. Look at waveforms and spectrograms before accepting.
- **L4.2 Synth in the app** (Tier A): an `audio` section in the document, preview and export through the shared mixer, registry-driven synth controls, an audition button, cue placement by time or marker, Settings Sheet entries.
- **L4.3 Replace the built-ins** (Tier A): preset recipes, delete the assets and the browse UI, migrate tests and fixtures, gate G12.
- **L4.4 Images and audio clips on the timeline** (Tier A): media library, placements, preview and export, memory budget, seek-independence.
- **L4.5 Video clips on the timeline** (Tier B): only after L4.4 is green and its numbers are in.
- **L4.6 Drawing and synthesized backgrounds** (Tier B): as the design note says; the hand-drawing tool and the JSON stay two views.

### Phase L5: External live channel (Tier C, only if John says so)

Recommended: an `am broadcast` receiver for Termux, off by default, per-session token, no network.

## 6. Acceptance gates

Written first, red until built.

- **G1 (CI step):** `rigcheck.py gap` exits 0: every settings field is settable from JSON.
- **G2 (JVM):** registry parity: every field of the six settings classes has a `SettingDef`, every `SettingDef` resolves, defaults equal the data classes.
- **G3 (JVM):** 200 seeded random documents survive document to JSON to document; legacy scripts and every stored `projectJson` fixture captured before this campaign decode.
- **G4 (JVM):** apply then inverse is identity; a failing op changes nothing; the sanity caps accept the maximum and refuse one over with a named message.
- **G5 (JVM):** one user action causes exactly one apply; a control change reaches the JSON text; a JSON edit reaches the control; invalid JSON changes nothing and keeps the draft.
- **G6 (JVM):** 200 undo and redo steps; a slider drag is one step.
- **G7 (JVM, CI):** the Settings Sheet lists exactly the registry paths; base prompt at most 49,152 bytes; `cmp` of the two prompt copies passes.
- **G8 (JVM):** launch safety (I12): no Room change, every new field has a default, no crash on legacy data.
- **G9 (CI, device):** budgets in `tools/budgets.json` (cold start, p95 frame time, PSS, export multiple, APK size). Placeholders until L0.2 measures: one appearance change applies in at most 1 ms and one script field on 10,000 layers in at most 20 ms in the JVM.
- **G10 (JVM, device):** `rigcheck.py stress` at 447, 2,000 and 10,000 layers decodes in tests and imports on John’s device without a crash.
- **G11 (John):** a V3 section in `TEST_CHECKLIST.md`, numbered from 73 (steps 65 to 72 are the P0 checks; corrected in L0.1), each step with its `rigcheck.py` command and expected result.
- **G12 (CI):** after L4.3 the APK contains no audio files (an assets scan fails the build), every former built-in sound has a preset recipe, and clips already imported into projects still play.
- **G13 (JVM):** synth determinism (the same recipe renders the same samples, bit-exact), a null test between preview and export renders, and a render-speed budget (placeholder: 20 times real time for a typical cue, until L4.1 measures it).
- **G14 (JVM, device):** media: a placement at time t looks the same however playback arrived there (I2), a missing source degrades to a placeholder plus a warning, and memory stays inside the budget with 50 images placed (placeholder until measured).
- **G15 (JVM, device):** drawing and backgrounds: JSON to geometry to drawing to JSON round-trips, and Canvas and GLES agree within the existing parity thresholds.

The V2 gates stay: local JVM suite, CI green, `cmp`, `PromptSchemaTest`, goldens (regenerated only under I1′).

## 7. Process

- Start each session with `CLAUDE.md`, the log’s “RESUME HERE” and this file, and run the Step 0 checks (`git log`, CI state, which tools exist) before trusting anything written down. Done means the work package’s gates pass (section 6), CI is green and the documents below are updated.
- Documents: `V3_DECISIONS.md` (dated entries: decision, reason, rejected alternatives, evidence), “RESUME HERE” rewritten after every work package, a V3 section in `TEST_CHECKLIST.md`, `RELEASE_NOTES_V3.md` at the end, and README and `CLAUDE.md` pointers. No other new documents. Old history is read with `git show v2-final:<path>`.
- Every commit message ends with `Verification: CI <run id|pending>; tests <names|none>; device: NOT TESTED`. Fast-forward pushes only, via `tools/ci/push_and_wait.sh`; never leave `main` red.
- Stop at clean boundaries and end with the Session Report: what was done, what changed, what is verified and how, what John does next, and the paste-ready prompt for the next chat.

## 8. Decisions for John (defaults chosen; do not block on them)

- **J1 Authority.** The AI may change every settings field, including export and app-wide amplitude, except `readOnly` paths. Default: yes.
- **J2 External live channel.** None in L0 to L4. For L5: broadcast intent, off by default, token. Alternative: loopback socket, which needs `INTERNET`.
- **J3 App look.** Add `app.theme` (accent colour, density, light or dark) defaulting to today’s look, so “appearance controls” includes the app itself. Default: yes.
- **J4 Old scripts.** They load; they need not render identically (I1′).
- **J5 Undo.** 200 steps in memory, the last 50 persisted as patches.
- **J6 Built-in audio.** Removed after the synthesized replacements exist (L4.3), never before. Default: yes. Clips already imported into projects stay.
- **J7 Order inside L4.** Audio synthesis first, then images and audio clips, then video clips, then drawing. Change it if you disagree.
- **J8 Media paths.** The AI references media by id only; John imports files in the app, and file paths are `readOnly`. Default: yes.
- **J9 Device pass first.** V3 starts only after John says the V2 device pass is done and its findings are fixed.

## 9. Look-outs

- `PromptSchemaTest` flags quoted keys that are not fields: add the section names in the same commit that touches the prompt.
- Never expose the whole document to a composable; select paths, or recomposition storms follow.
- `AppJson.lean` drops default fields: a patch that sets a field back to its default must still apply and show.
- The JSON editor (cursor, IME, large text) is the riskiest UI piece: test it with a 10,000-layer document before calling L2.1 done.
- The local harness stubs `kotlinx.serialization` and JUnit: keep the core independent of both and map typed to tree at the edge.
- When you add a settings class, add it to `SET_CLASSES` in `rigcheck.py` so `gap` sees it.
- Removing the built-in audio touches the editor’s browse list (about 17 references in `EditorScreen.kt`), `MainViewModel.importBuiltInSoundEffect`, `ExportAudioPlanTest`, `LegacyJsonTest` and the `project_def.json` fixture; migrate them in the same commit.
- Video decode is the heaviest item here: random access with a small frame cache, never decode every frame, and measure heat on a 3-minute export before promising it.
- Imported media becomes part of exported videos: keep files inside the project folder and never rewrite the user’s originals.

## 10. Messages

**Kickoff** (John pastes this in the first chat with this file attached):

```
You are the implementer for the RigScript V3 Live Document campaign. The
attached docs/V3_BRIEF.md is your complete brief (it carries the V2 rules
that still bind). Read it fully, check section 3 against git log and CI,
then start with L0.0. Do not start until John has said the V2 device pass
is done and its findings are fixed.

Authorization: push to main of github.com/john1183-prog/rigscript,
fast-forward only, never force-push; tags allowed. Commit as john1183-prog.
GitHub token (use only as the brief says, never print or store it): <PASTE TOKEN>

Work autonomously; ask only when absolutely necessary, batched, each with a
recommended default. Keep RESUME HERE current after every work package, stop
early at a clean boundary, and end with the Session Report whose last item
is the NEXT-SESSION MESSAGE.
```

**Resume:** open a new chat and paste the NEXT-SESSION MESSAGE that the previous session left at the end of `IMPLEMENTATION_LOG.md`, with `docs/V3_BRIEF.md` attached.

## 11. Ideas to evaluate in L4.0 (not scheduled)

- **Named macros:** reusable parameterized snippets (a name plus arguments) so the AI writes one line instead of forty; this generalizes today’s emotes and named beats.
- **Palette and style tokens** (`$accent`, `$bg`) in the document, so one change restyles everything.
- **Seeds and reroll:** a seed on synth recipes, backgrounds and particles; John taps reroll, the AI sets the seed.
- **Beat and onset markers as names** (`@beat1`, `@beat2`), detected from the music or narration, so cues sync without numbers.
- **Dry-run patches:** show the diff and the validator warnings before a patch applies, with an A/B toggle to compare.
- **Two-way selection:** tapping a layer in the preview highlights its JSON; the cursor in the JSON highlights the layer.
- **Snapshots:** named, patch-based and cheap, so the AI can try variants and compare them.
- **Copy for AI:** one tap puts the lean document, the Settings Sheet and the latest warnings on the clipboard.
- **Image motion presets** (slow push-in, drift) as parameters instead of keyframes.
- **Audition:** tap a cue or a recipe to hear it alone, plus a spectrum view for the empirical checks.

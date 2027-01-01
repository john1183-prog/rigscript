# V3 DECISIONS

Dated entries: decision, reason, rejected alternatives, evidence. At most 12 lines an entry, newest last. V2 decisions are in git only: `git show v2-final:V2_DECISIONS.md`; the P0 entries written after that tag: `git show pre-v3-diet:V2_DECISIONS.md`. The plan is `docs/V3_BRIEF.md` (its section 3 holds the verified facts the plan stands on).

## 24 Dec 2026: L4.3, the built-in sounds become recipes

- Presets are Kotlin objects made by `synth_presets.py` (voice gains solved by least squares against each WAV; open and close set from the measured envelope), not the JSON text the design note named: typed, no parsing, the same on the local harness.
- Name order: imported clip, project recipe, preset. A project cannot lose a sound of its own to a preset.
- The music guard now counts notes (one rendered clip each), not voices: an 18-voice preset could otherwise play one note at a time.
- Evidence: 12 sounds spectral error 0.21 to 0.64; open and close match in pitch path and level, not in the originals' aliasing. Plot: `python3 tools/acting_proto/synth_presets.py` (originals read from git c817cce). John's ear is the judge (step 85).

## LOOK CHANGES protocol (I1')

A look change is any change to what a stored project or script draws or sounds like (frames, timing, audio), apart from a feature the script itself switches on. It is allowed only when a work package says so, or an optimization needs it. Never silently, never as a side effect.
1. Before touching code, render the affected frames of the unchanged build and keep them as the BEFORE sheet: engine frames with `sh tools/contact/run.sh <script> --times a,b,c`, device exports with `python3 tools/rigcheck.py sheet FILE --step N`. Name the sheet (path or CI artifact) in the entry.
2. After the change render the same sheet again.
3. Same commit: regenerate the goldens (full local suite, diff `golden-actual` against `app/src/test/resources/golden/`, copy only the intended difference). The commit message names the reason.
4. Add an entry under LOOK CHANGES below: what moved, why, the numbers (mean absolute difference, or golden lines changed), both sheets, what stays the same.
5. Old stored JSON must still decode without a crash (I4, I12): `LegacyJsonTest` and `FixtureParseTest` stay green.

## LOOK CHANGES (log)

None yet.

## Decisions

### P0 summary (V2 tree, sessions 22 and 23; details: `git show pre-v3-diet:V2_DECISIONS.md`)
- Finished: P0.1 084f11a, P0.1d 9dabac5 (the GLES size probe is a real encoder trial), P0.2 a849712 (export log and evidence), P0.3 ba210de (one set of caption line breaks for Canvas and GLES), P0.4 9b11500 (the mouth keeps a set gap below the eyes), P0.5 bdb7138 (repair prompt hints), P0.6 f367407 (rigcheck pair filter), P0.7 7f7dadf (GLES overlay text at its exact raster scale), P0.8 727e985 (the repair prompt lists a repeated rule once), docs e58435c.
- Device-tested and passed (John): P0.2 to P0.5. NOT device-tested: P0.1d, P0.7, P0.4, P0.8 (checklist steps 69 to 72, with 65 to 68 unchanged). CI at e58435c: run 49775593016, 621 tests green.

### Device facts of 11 Dec 2026 (TECNO KL5, Android 14): where the L0.2 budgets start
- Canvas export, 1080p 9:16, project "First" (3:42): about 15 minutes, roughly 4x real time, phone warm.
- GLES at 1080p 9:16 is refused by the encoder ("does not support 1088x1920"). GLES at 720p took a few minutes and matched Canvas within 0.9/255 mean difference.
- GLES self-test: audio 14/14; parity frames pass offset (0.09 px vs 0.75 allowed), mean difference (0.77 vs 6.0) and anti-aliasing (1.08 to 1.18 vs 0.85); only sharpness fails (0.61 vs 0.90, tilted text at 360p).
- By design, leave: a rect particle burst drawing round dots. John prefers Acting Normal over Off.

### 16 Dec 2026, L0.0: repo diet
- Removed with `git rm`: `V2_DECISIONS.md`, `HANDOFF_NEW_SESSION.md`, `RELEASE_NOTES_V2.md`, `docs/archive/`, `docs/CAMPAIGN_BRIEF.md`, `tools/acting_proto/out/` (41 paths, 5188 lines). Reason: every session re-read history it never needs; it stays in git.
- Added tag `pre-v3-diet` (e58435c) because the P0 entries were written after `v2-final`; copying them into this file instead was rejected as duplication. Code comments and docs that cite the removed files mean `git show v2-final:<path>`.
- `tools/acting_proto/out/` is git-ignored now and `chart_proto.py` creates its folder like the other scripts; checked by running `chart_proto.py` and `mood_proto.py`. The plots are regenerable, so keeping them tracked only added 3 MB.
- Evidence: CI run 49848136859 green (621 tests); local suite 578 before and after. No code changed.

### 16 Dec 2026, L0.1: bootstrap
- `tools/brief.py` looks up single items (`L1.4`, `C4`, `G9`, `J2`, `O1`) as well as sections and phases; I-rules stay in section 2a (`brief.py core`).
- `rigcheck.py selftest` runs as the last CI step, `continue-on-error`, installing ffmpeg first if the runner lacks it: informational, it can never turn a run red. Rejected: running it before the build (delays every result).
- The brief's G11 note said V3 checklist steps start at 65; they start at 73 (65 to 72 are the P0 checks). Section 9 of `TEST_CHECKLIST.md` is the one growing V3 list; the device pass happens once, after the whole roadmap.

### 16 Dec 2026, L0.2: baseline (faf6083; CI run 49991571406 green, 629 tests; device: NOT TESTED)
- The Self-test ends with a performance group (`PerfRunner`, pure logic in `PerfReport`) writing `perf_report.json` and `perf_summary.txt` beside `diagnostics_report.json`; Share summary attaches both. Numbers: cold start to first frame, preview frame time p50 and p95, memory (PSS) after load and after a 3-minute preview, export speed (times real time) on Canvas and GLES, installed APK size. It never changes the verdict and never throws.
- One fixed 12 s script (`perf_v1`) is both the preview loop and the exported clip. Change it and old reports stop being comparable: bump the name here.
- Preview figure is a proxy: the real engine and renderer drawn flat out into a 540x960 bitmap, 24 fps steps, first 24 frames warm-up, next 480 timed, all 4320 frames drawn (wall cap 120 s). Rejected: timing the live SurfaceView (display pacing hides the cost).
- Cold start counts from process creation (`Process.getStartElapsedRealtime`) to the first drawn frame (`StartupClock`, CPU side of the draw). Rejected: Macrobenchmark (needs instrumentation; the workflow is phone only).
- Export speed at 720p because GLES refuses 1080p 9:16 on the KL5. PSS is read after two forced GCs (retained set, not churn).
- `tools/budgets.json`: the `comfortable` thresholds are MY proposals (cold 1500 ms, p50 8 ms, p95 16 ms, PSS 250 and 300 MB, export 1.0x, APK 10 MB); change them there. Baseline and target stay null until a real report: `rigcheck.py budget REPORT --init` fills them (target 20 percent better, or the comfort edge when already comfortable); `budget REPORT --baseline BASE.json` is the like-for-like check.
- Baseline build = the L0.3 commit (tag `v3-baseline` once L0.3 is green): the first build with both the performance group and the staging build type, before any V3 feature. Run its Self-test once (debug and staging APKs both exist there), keep the reports as BASE files, run the final build and compare. John's 11 Dec numbers used another fixture: history only.

### 16 Dec 2026, L0.3: staging build (79eb219, tagged `v3-baseline`; main CI run 49992206956 green, staging run 49992207054 green; device: NOT TESTED)
- `buildTypes.staging`: R8 and resource shrinking on, not debuggable, `signingConfig = signingConfigs.getByName("debug")` by reference (the signing block is untouched, I9; it shares the debug signature). `applicationIdSuffix = ".staging"` and `versionNameSuffix = "-staging"`: it installs beside the debug app, and reports read `1.0-staging`. The launcher label is a manifest placeholder (`appLabel`, "RigScript staging"); debug and release keep "RigScript".
- `app/proguard-rules.pro` (new; the file `release` pointed at never existed): the documented kotlinx.serialization rules for `com.example.**`, `-keep class * extends androidx.room.RoomDatabase`, and `-dontobfuscate` so a crash dialog is readable without a mapping file. Audit by grep: reflection in the app is only `e::class.java.simpleName` (message text) and Room's `AppDatabase::class.java`; no resource is looked up by name (res holds values and one xml; assets are never shrunk).
- CI: a separate workflow `staging.yml` runs in parallel with `build.yml` and posts the check run "Staging build" (`ci_poll.py <sha> 300 --check "Staging build"`) and the artifact `app-staging`. Rejected: a step inside `build.yml` (about 3 minutes added to every run, and a R8 failure would have to be special-cased so main is not red).
- Evidence: first run green, app-staging.apk 2.1 MB (debug 17.6 MB: it carries unshrunk Compose and every extended icon). Whether R8 removed anything the app needs at run time is NOT known until the Self-test runs on it (checklist step 74).
- `v3-baseline` is this commit: the like-for-like reference for the perf budgets (debug and staging APKs both come from its CI runs; push of the tag builds them again if the artifacts expired).

### 19 Dec 2026, L1.1 to L1.4: the document core (3125143, 3f6bbff, c74bd7b, cca36cd; CI runs 50134521418, 50268580054, 50387723979, 50390110008 green, 720 tests; device: NOT TESTED)
- The document has TEN sections, one more than the brief: `project` (id, name, file paths, audio duration, last modified) holds the identity so no key sits outside a section. Read-only (shown, refused for the JSON editor and the AI, allowed for controls and undo): `/project/id`, `audioFilePath`, `audioDurationSec`, both envelope paths, `lastModifiedMs`, `/music/musicFilePath`, `/reference/imagePath`, `/sfx/N/filePath`. Under a starred path a value may be removed with its item or moved, never introduced or changed.
- Reading text: a script on its own (top-level script keys, or `{}`) is the script section and leaves every other section alone; a document with section keys resets the sections it omits to their defaults (the lean text omits defaults) except `project`, whose missing members keep their value; an object of unknown keys is REFUSED (it used to become an empty script).
- The JSON tree `J` is immutable (numbers keep their text). `PatchEngine` works on a copy-on-write transient: atomic, cost follows the changed paths, exact forward and inverse operations and exact size. Moved or copied values are released from in-place editing (the random inverse test found a cycle). Member order is not part of equality, so an undo may move a member inside a raw tree; typed sections are re-encoded in declaration order, so the text is stable.
- Caps replace 200 ops and 60,000 characters: 20,000 ops, 4 MB patch text, 32 MB document, each refusal names its cap. The document cap is measured on the sections a change touches (every section but the script is tiny), not as a running total of the whole document.
- Leniency (off in strict mode): `replace` of a missing member sets it; `add` into a null parent creates the list or object. `ScriptPatch` stays as the old script-relative adapter with its guards (roots, no whole lists, item shapes); the AI patch path in L1.5 adds them to document paths with `ScriptPatch.docPolicy`.
- `DocStore`: typed state is canonical, section trees are cached and rebuilt after a change, a change the typed state does not show is `Unchanged` (no revision, event or history step: the echo guard), 200-step history with coalescing by key (a drag is one step), listeners run after the commit in revision order, no coroutines (the app wraps it in a state flow). A change decodes the WHOLE touched section; the incremental element decode of C2 is not built (measure G9 before L2).
- `SettingsRegistry`: 93 settings (90 plus `app.theme`) in 13 groups with typed getters, so a renamed field breaks the build and defaults are never copied. Ranges are advisory (the engine accepts any value the data class holds). The Settings Sheet is generated into `assets/prompt/settings_sheet.txt` (9.7 KB, base prompt untouched) and a test keeps it current. G1 runs as `RigcheckGapTest` (no workflow change); `rigcheck.py gap` now measures reach from the document and says 93 of 93.
- `AppSettings` (`app.theme`: accent, mode, density) has today's look as its defaults; nothing reads it until L2. The editor text will use two-space indent with short scalar containers on one line (the old text used four spaces): a view change, no look change.

### 20 Dec 2026, L1.5: the view model works through the DocStore (d3c201a, e6e7824, d3b37ec, cb5f466; CI runs 50545900819, 50623426164, 50624451331, 50656517493 green, 757 tests; device: NOT TESTED)
- One writer (I13): `MainViewModel` owns one `DocStore`; `activeProject`, `amplitudeSettings`, `appSettings` and the editor text are projections that one listener fills (`onDocEvent`). `DocSingleWriterTest` reads the source and fails when a second writer appears. Rejected: a second state kept "in sync".
- Controls keep their typed signatures (`updateAppearance(appearance)`): `updateActive` is `DocStore.update(transform)`, an atomic typed read-modify-write that diffs only the sections whose typed value changed into the smallest change (history, events and per-path views see a field-level change; the script is never encoded for a control change: 0.2 to 0.4 ms on 10,000 layers in CI). Rejected: rewriting every call site to `set(pointer, value)` now (L2.2 does that screen by screen).
- A slider drag is one undo step by a time window (`GestureClock`: the same control base within 700 ms shares a coalesce key), because the screens report every tick without a gesture end.
- The editor text is the SCRIPT section: `EditorPresenter` keeps the draft, applies it after 400 ms through `applySectionText(script, ...)` (a pasted AI script with a stray top-level `appearance` key does not apply settings; the whole-document editor of L2.1 will use `applyText`). Invalid text changes nothing, keeps the draft, names line and column (I15). A change from elsewhere replaces a clean draft, or raises "changed elsewhere" and keeps a dirty one; the editor's own change is told by its source and not echoed (I14).
- One history for controls, the editor and the AI (200 steps), so Undo in the Patch dialog takes back the last change of any kind; redo exists, no button yet. Kept per project in `files/doc_history/<id>.txt` (last 50 steps) and tied to the save by the modification stamp `saveProject` now returns; a history with another stamp is ignored. Rejected: a Room column (I8), a document fingerprint (O(n) per save).
- AI patch = `AiPatch.apply` (parse, `ScriptPatch.docPolicy`, no new validator warning, one apply); it no longer re-sorts events and layers (the compiler sorts; indexes the AI read stay valid). The validator runs off the main thread after every change of what it reads, newest wins (`DocValidation` gives it its facts: three copies of the call are gone); warnings appear after the 400 ms pause instead of per keystroke.
- Evidence (G9 probe, CI, real codec, 10,000 layers): appearance 0.22 ms (budget 1), typed update 0.38; ONE SCRIPT FIELD 761 ms (budget 20, FAILS), script text apply 1.0 s, validator 1.7 s, editor text render 35 ms. The whole script is decoded after any script change: the incremental element decode of C2 is the next job (RESUME HERE, section 3).
- Device gate: Self-test document group (102 checks on the installed build, R8 included) and checklist step 75; the editor behaviours it lists (typing, patch plus undo, history after restart) are device-only.

### 21 Dec 2026, L2.0: a field change reads only its item; the validator sweeps (b3c8716, dbdcaf5; CI runs 50774828681, 50775464979 green, 774 tests; staging green; device: NOT TESTED)
- The `DocCodec` seam gets an optional item path (`itemLists`, `encodeItem`, `decodeItems`; default none, so a codec that cannot say costs nothing). `DocStore` takes it only when EVERY operation on a section is a field-level change inside an existing item (`script/events/i/...`, `script/overlayLayers/i/...`); everything else, and every doubt, takes the whole-section read, which keeps the answers and the error messages the store always gave. This supersedes the L1.3 note that a change decodes the whole touched section. Rejected: a second decoder that "mostly agrees" (a 700-step run compares both after every step), and item reads for adds and removes (a size change shifts indexes; not worth the risk).
- Not read alone: a time field that is text (a marker reference: the pre-pass needs the whole script and may drop the item), an unusable marker table (the pre-pass would clean it), a decode error. `markerWarnings` resets as a whole read resets it. Untouched items stay the same objects, so the store's own equality check is identity checks.
- The cached section tree is carried over with only the touched items re-encoded (the canonical form, not the patched raw tree) and its size corrected by the difference, so the next change does not encode again. Only the first script change after a load builds it (384 to 562 ms in CI on 10,000 layers, cold JIT): a background warm-up is an L3.3 job.
- Validator: the overlay clash rule, the text box rule and the crowded-screen rule were quadratic (50 million pair checks for 10,000 layers). `TimePairs` sweeps the start times and returns the first 200 pairs in the order of the old loops plus the exact total, so a script with 200 pairs or fewer reads exactly as before (goldens, and a random test against the old loops). GUARD, to classify in L3.1 as a safety clamp: a rule lists at most 200 pairs and one more line says how many more (the probe's script made 190,000 warning strings).
- Evidence (CI, real codec, 10,000 layers; before to after): script field 744 ms to 0.10 to 0.14 ms (budget 20), its undo or redo 0.09 to 0.19, appearance 0.11 to 0.18 (budget 1), one-field text apply 987 ms to 265 to 475, validator 1,109 ms to 92, editor text render 23 to 52. The equivalence run (354 applied, 264 refused, 82 unchanged, 306 item reads, 309 whole reads) gives the same on kotlinx and on the local twin.
- Device gate: the Self-test document group has one more check (103): a field of one layer read alone must give the whole read's answer on the installed build, R8 included.

## 21 Dec 2026, L2.1 (editor text)
- One renderer for both editor views: `DocTextView` (`DocJson.pretty` plus spans to depth 3); the script editor's text format changes with it (2-space, short containers on one line).
- A span is replaced alone only when its container stays multi-line (container of 2000+ characters, same kind of value, at most 32 ops); anything doubtful writes the whole text.
- A view switch never drops typing that cannot be applied: it is refused with a message.


### 22 Dec 2026, L2.1 done and L2.2a (6eaa204, 6f23f70; CI runs 50925760585, 50971671426 green, 786 tests; device: NOT TESTED)
- A text apply compares each script item with the current one, written with every field or lean (`engine/doc/TextItems.kt`), and reads only those that differ. Stricter than value equality (numbers must have the same characters), so anything unusual still reaches the decoder. Items added or removed, a change outside the two lists, a marker reference, an unusable marker table or most items rewritten take the whole read. Evidence: one-field text apply on 10,000 layers 424 ms to 59 ms (CI, real codec); 300 random text edits give the whole read's answer. Self-test document group: 105 checks.
- Registry controls: `ui/common/RegistryControls.kt` with the arithmetic in `engine/doc/ControlModel.kt`. A control shows the true value even outside its range; a drag clamps and snaps. Colour and text controls wait for the first group that needs them.
- `app.theme` is settable from JSON but nothing in the UI reads it, so it gets no control until the theme is applied.

### 22 Dec 2026, L2.2 done (e492ae6, 2a37b4c; CI runs 50974534801, 50976802080 green, 792 tests; device: NOT TESTED)
- The editor's Appearance, Export, Music and Reference controls are made from the registry; `ControlScreens` says which groups each place shows and a test fails if a setting has none.
- Kept by hand because they are not one setting: "Whole figure colour" (sets three), file pickers, sound-effect clips, presets, reset buttons.
- Nullable numbers (overlay start and duration) are text boxes: a 3,600 s slider is unusable and could not return to null.
- No control for `export/outputFormat`: no exporter reads it. The sheet's two WebM claims are corrected (I5: never tell the AI about what does not work).
- LOOK CHANGE (app UI only, no video change): choices are chips, the gradient and ground-line controls always show, 360p is offered for export.
- Fixed: chips compared `J` values by identity, so none would have lit (no choice control had shipped to a screen yet).

### 22 Dec 2026, L2.3 Live console and history (78b8469 + 4c0df6f; CI run 51024358813 green, 800 tests; device: NOT TESTED)
- The console is a fourth editor tab, so the preview above it keeps playing; the script editor's Patch dialog hosts the same composable (one console, not two). Tab icons removed to fit four labels (app UI only).
- A console patch is the AI patch path: same checks, one undo step, now off the main thread. Merge objects may name sections (`{"appearance":{...}}`); whole script lists still cannot be replaced.
- Judgment call: "Allow new warnings" (off by default) applies a patch whose only fault is new validator warnings. Why: the rule suits an AI review pass, but it must not block a deliberate live edit (O3). Rejected: always allowing them.
- History lines name field and value and never write out a container; a tap walks undo or redo to that step (`DocStore.stepTo`). Redo steps are still not kept on disk.

### 22 Dec 2026, L2.4 and L2.5 (991e89f, 490008d, 8f5104f; CI runs 51029180057 and 51030741137 green, 806 tests, staging 2.1 MB; device: NOT TESTED)
- L2.4: the preview rebuilds each derived list only when what it reads changes (pose timeline, captions, sound cues: events; overlays: events and layers); a test pins that. Rejected: a change bitmask (remember keys and identity checks do the same with less code). A scrub no longer stops the render loop, and a scrub while paused moves narration and music too (both read from the code; device: step 80).
- L2.5: the base prompt says when to answer with a patch. App control (Pack, off by default) appends the Settings Sheet and asks for settings as a separate merge object, never a whole document (a section left out takes its defaults).
- An object with keys but no script field is refused by the Script view and import: it was read as an EMPTY script (I15).
- CI: the informational rigcheck step stalled installing ffmpeg (run 51026602957); it now has an 8 minute limit. Its build and tests had passed.

### 22 Dec 2026, L3.1 cap review: 73 named constants (`rigcheck gap --all`)
Kind: S = safety clamp, keep. P = performance guard, keep and measure in L3.2. L = look or format default, keep (changing it changes pictures, I1'). C = creative cap, raised. Only scripts that were past an old cap (and warned) look different.

Raised (C): AudioReact MAX_ENTRIES 3 to 8 (cheap per frame); CameraReact MAX_WINDOWS 16 to 64; KineticText MAX_UNITS 40 to 80 (one texture per unit on GLES: measure); OverlayBehavior MAX_FOLLOW_DEPTH 4 to 8, MAX_LAG_SEC 1 to 5, MAX_FOLLOW_GAIN 2 to 10; OverlayCharts MAX_BARS 12 to 24, MAX_STAGGER 2 to 10; OverlayTransitions MAX_DURATION 3 to 15; OverlayCounters MAX_DURATION 10 to 120 (a count over a whole video); PromptPack MAX_TRANSCRIPT_CHARS 30000 to 100000.
S: AudioMath LIMITER_KNEE; AudioReact MAX_GATE, MAX_SCALE, MAX_GLOW, MAX_SIZE, MAX_RADIUS (output clamps); CameraReact MAX_ZOOM; OverlayCounters MAX_MAGNITUDE; ExportBackendPlan MAX_MBPS; DocJson MAX_DEPTH; DocPatch DEFAULT_MAX_OPS, DEFAULT_MAX_PATCH_CHARS, DEFAULT_MAX_DOC_CHARS; ScriptPatch MAX_PATCH_CHARS, MAX_OPS; TextRasterScale MAX_SCALE, MAX_DIMENSION, MAX_PIXELS; ReviewSheetPlan MAX_SIDE; Transcript MAX_CHARS.
P: OverlayEmitters MAX_RATE, CAP_ALIVE, FRAME_CAP; BandTrack MAX_FRAMES; DocText MAX_OPS; ExportLog MAX_LINES; EditorLimits MAX_WARNING_ROWS; GlesFrameRenderer MAX_GLOW_SIZES; TimePairs MAX_LISTED; ValidationReport DEFAULT_MAX_SCRIPT_BYTES; LiveConsole MAX_SHOWN_CHARS; HistoryText MAX_VALUE, MAX_PLACES; GlesExporter and DiagnosticsMedia MAX_IDLE_POLLS; GlesEligibility MAX_REASON; DiagnosticsMedia MAX_DECODED_SECONDS; PerfReport PREVIEW_WALL_CAP_MS.
L: CaptionFit DEFAULT_MAX_HEIGHT_FRACTION; TextLayoutMath MAX_WIDTH_FRACTION; FaceGeometry MOUTH_W_MAX, MOUTH_HMAX; ActVerbs LOOK_CAP, LOOK_MAX_HOLD, MAX_WINDOW; ActingParams CARRY_MAX_DEG_PER_SEC, GAZE_CAP, HEAD_TILT_MAX_DEG, MOUTH_W_MAX, MOUTH_HMAX, MOUTH_ROUND_MAX, MOOD_MAX; ScriptRules SAFE_MAX, MAX_SIMULTANEOUS_OVERLAYS (advice only: a warning, everything is still drawn); SrtWriter MAX_LINE; PromptPack MAX_SUGGESTED_MARKERS.
Not caps: ExportAspect LANDSCAPE; DiagnosticsDsp DEFAULT_MAX_SHIFT and GlesAcceptance MAX_* (test tolerances).

## 23 Dec 2026, session 32: L3.3, L3.2 and the L4.0 design note

- L3.3a: a project row over about 2 MB saved but could not be read back. Read in slices in one transaction, decoded off the main thread; no schema or format change (I8). Rejected: moving the JSON to files, or storing it lean (a changed default would alter old projects). Evidence (emulator): 11,064,104 characters, plain read `SQLiteBlobTooBigException`, sliced 600 to 1,208 ms.
- L3.3b: above 48,000 characters the editor edits 24,000-character parts (judgment, not measured on a phone). The main screen previews 4,000 characters.
- L3.3c: above 300 items the timeline draws covered pixel stretches; repair prompt items name at most 200 ids and the list stops at 100,000 characters. A safety clamp, not a creative cap.
- Export fix: the Canvas per-frame drain could take the end-of-stream buffer, so the final drain failed a finished export after 30 s. Emulator 12/14 before, 14/14 after. The failures dated from at least d3b37ec and had gone unread: read "Device smoke" after every push that triggers it.
- L3.2: material-icons-extended replaced by 10 paths (`ui/AppIcons.kt`, rendered and looked at). Debug APK 17.7 to 11.2 MB; staging stays 2.1 MB. Left until device numbers exist: per-frame allocations, the envelope drawn per sample on the timeline, follow-target lookup by scan.
- L4.0: the note is `docs/L4_DESIGN.md` (one new document, because the brief asks for a note and it is too long for this file). Proposes drawing before video (a change to J7, needs John). The emulator probe was removed after its run.

## 23 Dec 2026, session 33: L4.1 synth core

- John signed off `docs/L4_DESIGN.md`, all of section 7 (so drawing, L4.6, comes before video).
- `engine/audio/`: recipes to 44.1 kHz stereo, bit-exact (32-bit integer phase, StrictMath sine table and tan, local xorshift); checksum pinned in `SynthTest`, voices pinned to `tools/acting_proto/synth_proto.py`. Centre pan plays both sides at full level, as a mono import does. Recipes and songs share the export limiter.
- Beyond the note, to limit less: a pitch may be Hz written as a number, a pattern token may be a chord (C4+E4), a recipe without `len` keeps its echo tail, songs may run 600 s.
- Numbers (sandbox JVM, not a phone): low-pass -27 dB, square alias -44 dB, 16 filtered saw voices 47x real time.


## 23 Dec 2026, L4.2a: the audio section
- `ProjectDef.audio` (default empty, no Room change) is the document section `audio`, saved and patched like every other section.
- Cues are left out until playback exists, so the `at` format is not fixed early.

## 23 Dec 2026 (session 35): L4.2b, cues by name
- `audio.cues`: `{recipe|music, at, gain}`. `at` is a number or "@marker+0.3", kept as written (`CueTime`, its own serializer; the harness has a stand-in). Rejected: two fields (changes the signed-off JSON), lenient decoding (turns numbers into strings).
- A `soundEffect` name is an imported clip first, then a recipe. Gain is clamped 0..1 like clip volume, so preview and export agree.
- One pure planner (`SynthCues`). Export gives the rendered samples to the existing mixer; preview streams the same samples through `AudioMath.mixChunk`, so a scrub into a long sound plays from there. Rejected: WAV files through SoundPool (cuts long sounds, no seek).
- The self-test renders one recipe against a checksum pinned from the JVM, and reads a cue back. Its document group is 109 checks (it was 107; the documented 108 was wrong).

## 24 Dec 2026: L4.2c, the prompt and the Sounds tab

- Sounds travel as their own merge object for the Live tab, not inside the script: the script editor keeps taking a script only. Rejected: a whole-document paste (it resets the sections it leaves out).
- The prompt's example object is applied, planned and rendered by `PromptSchemaTest`, so it cannot drift from the code.
- The Sounds tab makes `SettingDef` rows per list index (`engine/doc/SoundItems.kt`) and reuses the registry's controls; list buttons are typed bank changes, one undo step each. Ids are not editable there.
- One item is open at a time, so control count does not grow with the bank.

- L4.3 (24 Dec 2026, a15a4e1): sound only. A script naming one of the 14 ids with no imported clip was silent with a warning; it now plays the preset. Imported clips are unchanged. No golden changed. Before and after plot: `synth_presets.py`.

## 25 Dec 2026: L4.4, imported pictures and sounds

- A `media` section (the library; text and AI edits cannot write it, and a document that leaves it out keeps it) plus overlay `type: "media"`. Placement needs no new editing machinery.
- A sound's level is `gain` (0 to 4) with its own `fadeIn`/`fadeOut` (default 0) and `anim[].gain`. Rejected: reusing enter/exit fades, whose 0.35 s default would blunt every short effect.
- A video lasts until its last media layer ends. Only media layers extend it, so no older export changes length.
- Trims are offsets into the decoded file, not copies. Removing an item removes its placements (one undo step); files are swept at the next project open once neither the library nor the saved history names them.
- One `MediaGeometry` and one image loader feed both renderers. Proven on the emulator by `MediaSmokeTest`.

## 26 Dec 2026: L4.6, drawings

- `d` is canvas fractions, M L C Q Z only; x/y move the drawing from where it was written, scale and turn act about its own centre.
- One geometry for both renderers: Canvas fills the contours (non-zero winding), GLES draws the same region as triangles with a half-pixel ramp. Translucent: written into a cleared buffer without blending, then laid over once. Rejected: rasterizing to a texture each frame (8 MB upload while a line draws itself).
- `reveal` runs along the whole layer's length, line after line; the fill fades in with it.
- The finger tool writes ordinary `path` layers, pinned to the screen by default, so a stroke lands where it was drawn.
- LOOK CHANGE (bug fix): without narration every layer sets the video's length; before, text or shapes alone gave 1 s. With narration unchanged.


## 26 Dec 2026: L4.5, video clips

- A video is one more `media` item (`kind` video, `hasSound`): placement, fit, keyframes, trim, gain and fades are the existing ones. Its sound goes through the imported-sound mixer.
- The frame at time t is chosen from the file's own index (sorted times, sync frames), so it is exact and seek-independent; a seek happens only backwards or past a later sync frame; only the wanted frame is converted. Past the end the last frame holds.
- MediaCodec to YUV, converted in Kotlin (checked identical to ffmpeg, BT.601 and 709), turned upright in the same pass. Rejected: `MediaMetadataRetriever` (measured 281 ms a frame in L4.0), a SurfaceTexture path (a second renderer path for Canvas).
- Changed from the design note: not "one video at a time" but at most 4 open decoders; more still show and the validator says they are slow (no creative cap).
- Emulator only: a seek 18 ms, frames in order 4 ms each at 368x640. Not measured on a phone, nor at 1080p.

## 26 Dec 2026: L4.7a, editing imported sound and picture

- `speed` 0.25 to 4 works like tape (faster is higher); a two-pass low pass at 0.4 of the new limit holds folding down. Rejected for now: pitch-keeping time stretch (more code, audible artefacts).
- `reverse` is for sounds only: a video picture run backwards would decode a group of frames for every frame shown.
- A shaped sound is a processed copy of just what is played; a plain one is still mixed straight from the decoded file.
- Colour is one 3 x 3 matrix and offset (`ColorAdjust`) used by both renderers; the GLES shader for it is built only when used.
- Proven on the emulator on both renderers (grey values and tone timing at speed 2). Filters and reverse are proven by unit tests only.

## 27 Dec 2026: L4.7b and L4.7c, driving sounds and the step grid

- A media layer opts in with `drives`: `narration` (mouth, acting, narration reactions) or `music` (music reactions); default `none`. Rejected: a third source name, which every reaction and the prompt would have to learn.
- The sound is analysed as heard (trim, speed, filters, volume, fades), each placement on its own loudness scale, so a quiet recording moves the mouth fully. Where it overlaps narration or music, the louder counts.
- Narration and imported sounds share one analysis (`EnvelopeMath`); on the emulator the same file read both ways differed by 0.0 and in no mouth class.
- The step grid is a view of `pattern`, writing through the same registry row; a tap rewrites only its own token. One bar on one canvas. No playhead in the grid.
- Fixed on the way: the shared preview player kept the previous project's narration when the new project had none.


## 27 Dec 2026: closing V3

- Gate review found `app.theme` settable but read by nothing (J3, O1). Built it rather than removing it: `ThemeSpec` (pure, defaults pinned) feeds `Theme.kt`; an unseen accent is moved toward white or black to 3:1; spacing scales screen density (dialogs keep the normal one). System bar icons now follow the app's mode, not the phone's.
- `export.outputFormat` stays stored and documented as not implemented. Rejected: removing the field (old projects carry it) and VP9 alpha export (new work, not a close-out fix).
- G9's two document budgets are asserted on the best of 15 runs (CI: 0.29 ms of 1, 0.46 ms of 20). Rejected: asserting the median, which shared runners make flaky. The device budgets stay null until a phone report exists.
- G10 runs the real `rigcheck.py stress` files through the import path. G15 compares the whole Canvas and GLES frame (0.15 of 255, limit 6.0).
- Gates G9, G10 and G14 are recorded as half met: the other half needs a phone.

## 28 Dec 2026: session 43 (T0, P1 to P3)

- T0: the walk is planned footsteps, hips over them, two-bone legs, every pose a pure function of time (`tools/acting_proto/walk_proto.py`). Measured: planted points 0 px, no leg short, no knee backwards. Waiting for John's yes.
- P1: frames are still drawn by the software Canvas (same pixels, mean difference 0.53 of 255); only the way into the encoder changed. The emulator measured it slower (720p 23.2 against 18.0 ms a frame), so `AUTO` times both once per size and keeps the faster. Rejected: assuming a phone behaves differently.
- P1: the GLES sharpness gate was already axis-aligned at 720p (P0.1c, P0.7); nothing more can be settled without a phone.
- P2: erase and point moves write ordinary `path` layers, one undo step per gesture; filled and repeated drawings are erased whole.
- P3: NO reversed copy of the file, against the plan's wording: the decoder keeps a window of YUV frames while going backwards. No transcode, no quality loss, no temporary files, same in preview and export. Reversed = what forward shows, backwards; sound follows.

## 29 Dec 2026: walk approved, handoff compacted

- John approved the walk prototype as shown, feet on walking or turned figures (old projects unchanged), and features 8 to 10 (stairs and slopes; sitting, falling, getting up; two figures holding or passing). Walking is now first, before P4.
- The log was compacted to what the next session needs; its history is at `git show 522a43b:IMPLEMENTATION_LOG.md`. The next-session message is now four lines, the standing direction lives in the log.

## Motion feel (31 Dec 2026)
- NATURAL (default) spreads a move over its authored duration with a 3.5% settle. CARTOON adds wind-up, 14% overshoot, a bounce, squash and stretch. SNAPPY is the old spring over normalized progress.
- Why the default changed: the old shape did 95% of a move in its first tenth. An event's `motion` carries forward.

## Figure style (31 Dec 2026)
- NATURAL: redrawn poses, hips placed from the legs so feet stay on the ground, head over the upper arms, nod and shake turn the face. CLASSIC: exactly the earlier drawing. Applies to all projects, old ones too (John's "every action must look natural").

## Walking (31 Dec 2026)
- `walk`, `turn`, `facing` on events; custom styles in top-level `walkStyles`. Footsteps are planned per canvas shape; drawing is one primitive list for Canvas and GLES.
- Feet: `appearance/walkFeet` (default on, for the whole video so they never pop), a walk's own `feet` overrides it.
- A gesture keeps the arms while walking and stays turned toward the viewer. Hip pop at walk start and end fixed in the prototype and the port.

## Second characters (1 Jan 2027)
- A figure layer with `events` or `talk` is an actor: a second PlaybackEngine, so nothing about the figure is written twice. Without them the old still figure is unchanged.
- Actor scale 1 = main figure size (the still extra keeps its 0.3 base). Layer x, y, scale, opacity, colour apply; layer rotation does not.
- One narration, many voices: `talk` windows give the mouth to that actor and close the main figure's, in the plain and the acted mouth.
- Actor captions and sounds join the script's. Actors are not targets of the script-wide checks yet.

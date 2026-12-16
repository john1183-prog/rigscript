# RigScript V2 — Architectural Decisions

This file exists so decisions are written down as they're made, not left
implicit — see the project's own working principle on this. It's the
second time this file has been written: the first version was lost when a
development sandbox reset wiped an unpushed session (see "History" below).
Everything in this version is verified against what's actually on `main`
as of commit `4ec852a`, not against what a prior session believed it had
pushed.

## History

- V2 development began with a design consultation on animation content
  creator workflows before any code was written.
- `a95bc24` and `7234495` ("V2:..." / "V2 fixes:...") landed the first
  wave: envelope file storage, eyes/expression/blink, camera pan/zoom/
  shake, rigid-vs-spring easing with spring as the default, idle fidget,
  export ETA, and the tap-to-seek event timeline strip.
- A later session attempted to add a second wave — captions, the sky/
  ground scene system, and the manual reference overlay — through nine
  incremental "RECOVERY N/9" commits after a sandbox reset wiped the
  working tree mid-session. Those commits were never actually pushed:
  when the branch was re-cloned in a later session, none of that work
  was present on `main` or on `version2`, despite a handoff document
  describing it as complete. Lesson taken: a commit only counts once
  `git push` has been confirmed to succeed against the real remote, not
  once `git commit` succeeds locally.
- `ecfa779` and `fb36363` ("V2 REBUILD 1/N" / "2/N") redid that second
  wave from scratch on `main` (post-merge) once the gap was discovered by
  direct inspection of the cloned repo rather than by trusting the prior
  handoff doc's claims.

## What's implemented

**Rendering / rig**
- FK-based stick figure rendering, head drawn last (z-order fix — a
  right-eye-smaller-than-left artifact traced to head-behind-limb draw
  order in certain poses).
- Eyes, eyebrows (eyebrows only draw for `WORRIED`/`ANGRY` — see
  `Expression.kt`), mouth shapes driven by audio amplitude/ZCR
  classification.
- `headScaleMultiplier` in `AppearanceSettings` — independent head-size
  scaling from `characterScale`, applied only to the head circle's
  drawn radius, not to any FK bone length or joint position.
- Face features (eyes/mouth) positioned as a fraction of head radius,
  not fixed offsets — fixes an eye/mouth overlap bug traced to head bone
  `normalizedLength` sitting close to `headNormalizedRadius` for some
  poses.

**Camera**
- Zoom/pan purely driven by `ScriptEvent.cameraZoom/cameraPanX/
  cameraPanY` — no automatic amplitude-derived camera behavior. This is
  deliberate, see "AI drives the pipeline" below.
- One-shot camera shake (`cameraShake`) decays over a fixed window from
  the moment it triggers; does not carry forward.
- Pan/shake divided by zoom before applying, fixing a bug where pan and
  shake silently compounded with zoom level.

**Scene system (V2 REBUILD)**
- `ScriptEvent.skyColor` / `groundColor` / `horizonY` — carry-forward
  semantics (like pose/expression/camera): a `null` value on a later
  event means "hold whatever was last set," not "clear it." All three
  are nullable end-to-end (`ScriptEvent` → `BakedKeyframe` → resolved
  `PlaybackEngine` state) so that a project with zero scene events
  renders through exactly the same solid/gradient background path as
  before this feature existed — the null case is not a special case in
  `RigRenderer`, it's the default path.
- `ScriptEvent.sceneShape` / `sceneAtmosphere` — one of `SceneShape`'s or
  `SceneAtmosphere`'s string constants (`engine/Scene.kt`). Same
  carry-forward semantics, but these default to `"none"` rather than
  null since `NONE` is itself a meaningful state, not an unset one.
- Scene shapes (`mountains`/`city`/`trees`/`clouds`) are cheap procedural
  silhouettes — no imported art — so they scale to any canvas size for
  free and re-color safely.
- `RigRenderer.constrainSceneColor()` enforces a minimum 50° hue
  separation from the figure's bone color and caps saturation at 0.45.
  This is enforced unconditionally in code, not left to AI prompt
  guidance — a scripted scene color can never visually compete with or
  blend into the figure regardless of what an AI-generated script asks
  for.
- Atmosphere effects (`rain`/`snow`/`fog`/`stars`) are drawn in screen
  space, after the camera transform is restored, so they read as a
  whole-viewport filter rather than an object that pans/zooms with the
  scene. Positions are a deterministic function of the current playback
  time (not a live random source), so preview and export produce
  identical frames for the same timestamp — same reasoning as the blink/
  fidget schedules.

**Captions**
- `ScriptEvent.caption` + `captionDurationSec` use BOUNDED-WINDOW
  semantics, explicitly not carry-forward: a caption shows for its
  duration and then disappears, rather than staying on screen until the
  next event sets a new one. This matches how captions are actually
  authored (one line per spoken beat) and avoids stale text surviving
  through unrelated later events.
- Extracted as a separate `CaptionCue` list
  (`TimelineCompiler.extractCaptions()`) rather than baked into
  `BakedKeyframe` — folding bounded-window data into a carry-forward
  structure would force every consumer to re-derive "is this still
  active," which is exactly the bug class bounded-window semantics
  exist to avoid.
- Rendered as a bottom-anchored, screen-space subtitle (fixed regardless
  of camera pan/zoom), via `StaticLayout` for wrapping.

**Reference overlay**
- `ReferenceOverlay` (`data/ReferenceOverlay.kt`) — manual, one-time-
  configured per project, image or text. Explicitly excluded from the
  AI script-generation pipeline: it's never read by `TimelineCompiler`
  and is not something the AI prompt should ever be asked to produce
  (see `PROMPT_CONSIDERATIONS.md`).
- Image variant decodes its bitmap once (on the render thread in
  preview, once up front before the frame loop in export) — never
  per-frame; decoding is I/O + allocation and must not happen in a hot
  draw loop.
- Drawn either before or after the figure's FK pass depending on
  `inFrontOfFigure`, but always within the camera transform (so it pans/
  zooms with the scene, matching a "diagram on a wall" mental model)
  — unlike captions/atmosphere, which are screen-space fixed.
- File I/O (import/remove) lives in `MainViewModel`, following the same
  boundary as audio import — see "AppRepository stays DB-only" below.

**Audio-reactive motion / transitions**
- Export reads the amplitude envelope via `tick()`, not `seekTo()` — a
  bug had exports with zero audio-reactive motion because the envelope
  was never sampled on the export path.
- `easeAllWithSpring` (default `true`) layers a physics spring-chase on
  top of every transition's base ease curve, not just events tagged
  `"spring"`. `"rigid"`-tagged events bypass this entirely, including on
  the seek path, not just during `tick()` — rigid is the explicit escape
  hatch for abrupt/mechanical cuts.
- Spring easing and amplitude envelope reading are unified between the
  preview and export code paths — these diverged silently at one point
  and are treated as a first-class parity concern now.
- `springEulerStep` returns a pre-allocated `FloatArray`, not a `Pair`
  — eliminates per-frame heap allocation in a hot loop.

**Expression / blink / fidget**
- Expression states use snap semantics (carry-forward, no
  interpolation) — same category as pose.
- Natural idle blinking (`naturalBlinkEnabled`, default on) and idle
  fidget (`idleFidgetEnabled`, default OFF — see rationale in
  `AmplitudeSettings.kt`) both use deterministic seeded schedules, not
  live randomness, for preview/export parity.
- Blink/fidget schedules refresh on their own `LaunchedEffect` in
  `EditorScreen`, independent of script edits — so changing
  `AmplitudeSettings` mid-session doesn't require an unrelated script
  edit to take effect.

**Export**
- Bulk `Bitmap.getPixels()` instead of per-pixel `getPixel()` in the
  export loop — the per-pixel version caused multi-hour export times.
- `RigRenderer` is a `class`, not an `object` — preview and export run
  concurrently against their own instances; a shared singleton caused a
  real race.
- Export progress reports an ETA (`exportEtaSec`) alongside raw percent.

**Storage / persistence**
- Envelope files (amplitude + mouth shape) are stored as binary files
  via `EnvelopeStore`, with migration-on-load in `MainViewModel` for
  projects saved before this existed (`readAmplitudeWithFallback` /
  `readMouthShapesWithFallback` read the new file-backed path and fall
  back to the deprecated inline field).
- `AppRepository` stays strictly DB-only. All file I/O — audio import,
  envelope files, reference overlay images — lives in `MainViewModel`.
  This boundary is intentional: `AppRepository` should never need to
  know about the filesystem.
- `AppDatabase` uses a `lateinit var instance` pattern to fix a cold-
  start seeding race.

**Background music**
- `BackgroundMusicSettings` (`musicFilePath`/`volume`/`narrationVolume`/`loop`)
  is a single project-level slot, mixed under the narration on export.
- Export-time mixing is real PCM work, not just muxing two tracks: decode
  both narration and music to PCM (`AudioMixer`), resample/channel-convert
  both to a common 44.1kHz-stereo format, mix sample-wise at their
  configured volumes, and re-encode to a single AAC track. This only runs
  when `backgroundMusic.musicFilePath` is actually set — every other
  export keeps the fast verbatim-copy audio path unchanged.
- Neither volume is normalized against the other — narration and music are
  independent multipliers on the mix, not two ends of a single balance
  slider. Deliberate: lets narration be ducked without needing to guess a
  compensating music level.
- Live preview uses a second, separate `MediaPlayer` alongside the
  narration player rather than real-time PCM mixing — small sync drift
  between them while scrubbing is an accepted preview-only tradeoff; the
  export path is what actually needs one correctly-mixed result.
- Flagged as the highest-risk unverified code in the project so far: it's
  the first code path exercising MediaCodec's audio decode/encode side at
  all (everything before it only used MediaCodec for video), and none of
  it has run against a real device/compiler yet.
- **Confirmed bug, on-device**: scrubbing/tapping the timeline while music
  was loaded caused it to cut off, loop wrong, or go silent. Root cause
  wasn't the PCM mixing math (`AudioMixer.mix()`'s modulo-based looping
  and clipping were correct on inspection) — it was `EditorScreen`'s
  `seekPlayback` calling `BackgroundMusicPlayer.seekTo()` with the raw
  FULL-TIMELINE position, un-adjusted for the music track's own (usually
  shorter) length. `MediaPlayer.seekTo()` takes whatever ms it's given
  literally; seeking past a track's own end leaves it clamped/stalled
  near EOS rather than wrapping. This only broke on an explicit seek —
  normal forward playback never hit it, since `MediaPlayer.isLooping`
  handles wraparound on its own once a track reaches its natural end.
  Fixed with a `seekMusicForTimelinePos` helper: modulo the seek position
  against `BackgroundMusicPlayer.durationMs` when looping, clamp/pause
  when not. The export path's own mixing was independently re-verified
  correct and didn't need a change.
- **Streaming mix (fixed a later session)**: `AudioMixer` used to build a
  full-length mixed `ShortArray` (`mix()`), overlay sound effects into it
  in place (`overlayAt()`), then hand the whole thing to `encodeAac()`,
  which made a SECOND full-length copy as a `ByteArray` before feeding
  the encoder. For a 10-minute stereo project that's ~400MB peak (narration
  + music + mixed array + encoder's byte copy, all resident at once) — a
  real OOM risk on low-end devices exactly for the longer-form educational/
  religious-teaching content this app targets. `mix()`, `overlayAt()`, and
  `encodeAac()` were replaced by a single `encodeMixedStreaming()` that
  mixes narration+music, overlays any sound effects intersecting that
  range, and feeds the AAC encoder — all per 4096-frame chunk, never
  materializing the full mixed output or a duplicate encoder-input copy.
  Cuts peak memory roughly in half (~200MB for the same 10-minute case).
  `decodeToPcm` itself is UNCHANGED — narration and music are each still
  fully decoded to PCM before mixing starts (one file's buffer at a time,
  released before the next), since that's a smaller, bounded cost per
  file and a true streaming *decode* would mean making the resampler
  stateful across chunk boundaries — real risk of introducing audible
  clicks at chunk seams with no on-device way to verify by listening.
  Verified byte-for-byte identical output against the old two-pass
  approach via a standalone numeric check (multiple chunk sizes, effects
  crossing chunk boundaries, effects running past the mix's end, looped
  music) before this was written into the file — not verified on-device,
  same caveat as the rest of this object.

**Sound effects**
- Per-project sound effect library (`SoundEffectClip`: `id`/`filePath`/
  `volume`), a growable list rather than a single slot — a project can
  have several distinct clips, each triggered independently.
- User-imported per project rather than drawn from a bundled catalog — a
  bundled CC0 library (Kenney assets) was the original plan, but wasn't
  pursued in the same session this was implemented because kenney.nl
  itself isn't on the sandbox's network allowlist.
  **Correction, verified in a later session**: this was too pessimistic.
  GitHub (which IS reachable) hosts real repackagings of Kenney's CC0
  packs — confirmed directly via the GitHub API, not assumed:
  `Calinou/kenney-ui-audio` and `Calinou/kenney-interface-sounds` both
  exist, are public, and (per their own descriptions) are Kenney's actual
  UI/interface sound packs repackaged for quick use. Both carry Kenney's
  CC0 terms. A bundled default library is therefore genuinely tractable
  from this environment and just hasn't been integrated yet — it's not
  blocked, only not-yet-done. The two approaches aren't mutually
  exclusive either way: bundled clips could be a richer default library
  alongside user imports, not a replacement for them.
- `ScriptEvent.soundEffect` + `soundEffectVolume` are one-shot, bounded to
  a single instant — same category as `cameraShake`, not `caption`
  (there's no "end," just a trigger). An unrecognized id is silently
  ignored rather than erroring, matching `SceneShape`/`SceneAtmosphere`'s
  graceful-degradation convention.
- Preview and export use genuinely different mechanisms, same split as
  background music: preview uses `SoundPool` (Android's low-latency
  one-shot mechanism) with edge-triggered firing in `PlaybackEngine`
  (fires exactly once when the playhead crosses a cue during forward
  `tick()` playback; never fires on seek/scrub, since scrubbing shouldn't
  replay every effect between the old and new position). Export instead
  hands the same cue list straight to `AudioMixer`, which decodes and
  overlays each clip into the mixed PCM buffer at its exact timestamp —
  no edge-triggering needed there since export already knows every
  timestamp up front.

**Dual-aspect export**
- `ExportSettings.dualAspectExport` produces both 9:16 and 16:9 as two
  separate output files in one export call, ignoring `aspectRatio` when
  set. Not just "run export twice": `VideoExporter` builds a list of
  `ExportTarget`s (one per aspect ratio, each with its own bitmap/canvas/
  encoder/muxer/output file) and drives them from a single shared frame
  loop — `PlaybackEngine.seekToWithAmplitude()` (the actual timeline/pose/
  expression/camera/scene resolution) runs exactly once per frame
  regardless of target count, and the audio (verbatim narration copy, or
  the background-music/sound-effect mix) is computed once and written
  into every target's muxer. Only the per-target draw + YUV convert +
  MediaCodec encode genuinely repeats — unavoidable, since two different
  pixel grids are two different encode jobs no matter what.
- This is why the figure/camera/scene composition works correctly across
  both aspect ratios with no special-casing: `RigRenderer` already
  expresses every position (root anchor, camera pan, scene shapes,
  caption/overlay placement) as a fraction of canvas width/height rather
  than fixed pixels, so calling `draw()` with a different canvas size
  naturally reframes correctly. Dual-aspect export didn't need any new
  composition logic — it's a consequence of a design choice already made
  for other reasons (screen-size portability).
- `VideoExporter.export()`'s return type changed from a single
  `ExportResult` to `List<ExportResult>` (each tagged with `aspectLabel`)
  to represent this — a normal export still returns a one-element list,
  so nothing about single-target export's behavior changed, just its
  return shape. `MainViewModel`/`EditorScreen` updated accordingly.

**Motion graphics overlay layers (Phase 1: text + shape)**
- Ported from a standalone web reference tool ("GMS" — a JS canvas motion
  graphics DSL with its own parser/interpreter/editor). The CONCEPTS were
  ported (text bursts, shapes, gradients, glow, enter/exit animation), not
  the DSL itself — `OverlayLayer` is new JSON fields on the EXISTING
  script schema, not a second parser/text format. Deliberate: the whole
  pipeline (Copy AI Prompt, semantic validation, the AI generator) is
  built around the AI writing ONE JSON format; a second syntax would mean
  context-switching between two languages in a single script, working
  against "script in, video out" with zero manual per-video work.
- Every layer is BOUNDED-WINDOW ONLY — `startSec` AND `endSec` are both
  required, with no carry-forward mode at all (unlike `ScriptEvent`'s
  pose/expression/camera/scene fields). This directly fixes a real bug
  found in the reference tool: a persistent text layer with no exit
  keyframe stayed on screen forever, so a later layer placed at the same
  screen position visually collided with it. Requiring both ends up front
  makes that bug class structurally impossible here, not just something
  the prompt has to remember to avoid — same "no prompt-only safety"
  philosophy as `constrainSceneColor()`. `ScriptValidator` additionally
  warns (doesn't block) when two layers' windows overlap AND land in the
  same slot/near-same position, catching the "deliberately placed wrong"
  version of the same mistake.
- All position/size fields are FRACTIONAL (0..1 of canvas width/height or
  min-dimension), never absolute pixels — same convention `RigRenderer`
  already uses everywhere (camera pan, scene shapes, root anchor). This is
  what makes these layers portable across dual-aspect export's two
  differently-sized targets for free, the same reason dual-aspect export
  itself needed no new composition logic. `fontSize` is specifically a
  fraction of canvas HEIGHT (not width, not a fixed sp value) so text
  reads at a consistent relative size on both a 9:16 and a 16:9 render of
  the same script — the concrete answer to "text shouldn't look tiny on
  one aspect ratio and huge on the other."
- Drawn INSIDE the camera transform (before `RigRenderer`'s
  `canvas.restore()`), not after it like captions/atmosphere — a
  deliberate difference from those two screen-space layers. Captions are
  meant to read like fixed subtitles the camera can't pan away from;
  these overlay layers are meant to feel like part of the composed scene,
  panning/zooming/shaking along with the figure when the camera moves.
  One shared camera drives both, per the same reasoning that put
  `cameraZoom`/`cameraPanX`/`cameraPanY` on `ScriptEvent` in the first
  place — a second independent camera for overlay layers was considered
  and rejected as unnecessary complexity for what a single camera already
  handles.
- `OverlayResolver` is a stateless pure function of (layer, timeSec), same
  spirit as `EasingMath` — there's no carry-forward state to bake into an
  intermediate compiled form the way `TimelineCompiler.compile()` needs
  for pose/camera/scene, so `TimelineCompiler.extractOverlayLayers()` only
  sorts, it doesn't thread any running state through the list the way the
  keyframe-baking loop does.
- Each layer's enter and exit phases reuse the SAME style-to-animation
  mapping (`OverlayResolver.animate()`), just played with progress running
  in opposite directions — an exit is the mirror image of an enter, not a
  separately-coded animation. `enterStyle`/`exitStyle` can still differ
  per layer (e.g. pop in, fade out) since each phase independently picks
  which style function to run.
- Export-time resolution is hoisted OUTSIDE the per-target loop in
  `VideoExporter` (`val resolvedOverlays = engine.currentOverlays` computed
  once, reused for every dual-aspect target) — `currentOverlays` is a
  computed property that re-walks every layer on each read, unlike
  `currentAngles`/etc. which are plain stored fields, so reading it inside
  the target loop would silently redo that walk once per target. Same
  "resolve once per frame regardless of target count" principle dual-aspect
  export already established for pose/camera/scene.
- Phase-1 scope cuts, deliberate: no physics, no particles, no
  groups/parenting, no per-property color keyframing beyond the static
  enter/exit opacity fade, no custom-cubic-bezier easing (the reference
  tool's `back` easing was ported as a fixed-constant formula, not a
  general bezier solver). These are candidates for a later phase, not
  rejected outright — see "On the horizon" below.
- `Paint.setShadowLayer`/`BlurMaskFilter`-based glow reasoned through as
  safe on both render paths (`VideoExporter`'s plain `Canvas(Bitmap)` and
  `AnimationSurfaceView`'s default `SurfaceHolder.lockCanvas()`, neither of
  which is the hardware-accelerated `lockHardwareCanvas()` path where
  these APIs are known to misbehave) — but this reasoning has NOT been
  confirmed on an actual device yet. Flagged as the highest-risk unverified
  part of this feature, same category as the background-music PCM mixing
  pipeline was when it first shipped.

**Motion graphics overlay layers, Phase 2 (physics/particles/groups)**
- The one real architectural change from Phase 1: overlay resolution
  split into TWO phases instead of one, because Phase 2's headline
  feature — attaching a layer to a stick-figure bone (`parentBone`) —
  depends on that bone's actual PIXEL position, which only exists inside
  `RigRenderer`'s own FK pass (canvas-size-dependent), while Phase 1's
  `currentOverlays` was resolved once by `PlaybackEngine` and shared
  across dual-aspect export's two differently-SIZED targets. Those two
  facts are in tension for a bone-attached layer specifically (dual-aspect
  targets have different `canvasW`/`canvasH`, so a bone's fractional
  position isn't necessarily identical between them). Resolved by
  splitting `OverlayResolver` into `resolveTimeBased` (physics, particle
  expansion, easing — still canvas-independent, still resolved once per
  frame and shared across targets) and `applyParenting` (bone/group
  compounding — canvas-dependent, now runs per-target INSIDE
  `RigRenderer.draw`, using that target's own bone anchors captured
  during its FK pass). The expensive part stays shared; only the cheap
  part (small list, addition/rotation math) repeats per target.
- `parentBone` attachment is POSITION-ONLY — does not inherit the bone's
  rotation. Tried rotation inheritance first and reverted it: an attached
  text/shape layer would flip upside down as an arm rotated past
  vertical, which reads as broken rather than "attached." `parentLayer`
  (layer-to-layer grouping), in contrast, DOES compound rotation/scale/
  opacity — the conventional meaning of "group," ported faithfully from
  the reference tool for that case since there's no equivalent "would
  look upside down" problem between two overlay layers the AI placed
  deliberately.
- Cycle handling: a `parentLayer` chain is walked with a visited-set +
  depth-8 cap in both `OverlayResolver.resolveWorld` (silently falls back
  to unparented rather than infinite-looping or stack-overflowing) and
  `ScriptValidator` (surfaces the same situation as a warning). Depth 8 is
  a deliberately generous cap — no real script should nest groups anywhere
  near that deep, so hitting it in practice means something's wrong, not
  a legitimate deep hierarchy being truncated.
- Physics (`physics: "projectile"|"bounce"`) is closed-form, not
  frame-simulated — required by the same constraint that shaped
  `OverlayResolver` from the start: `PlaybackEngine` can seek to an
  arbitrary timestamp with no history to replay. "bounce" specifically
  still counts as closed-form despite needing a small per-call loop: each
  flight segment between bounces is solved analytically (standard
  projectile kinematics via the quadratic formula), and the loop just
  finds which segment a given `t` falls into — it does not integrate
  position forward frame by frame. Capped at 40 bounce segments; a
  pathological gravity/damping combination that somehow exhausts this
  just rests the layer at the floor rather than erroring.
- Particles are BURST-ONLY for this phase — every particle in a
  `type: "particles"` layer spawns at `startSec`, not a continuous
  emission stream. Determinism (required so scrubbing to any timestamp
  reproduces the identical burst) comes from giving each particle index
  its OWN fresh `kotlin.random.Random(seed)` rather than pulling from one
  shared generator across a frame loop — a fresh seeded generator per
  index is trivially reproducible regardless of call order or how many
  times a frame gets re-resolved, without needing to port the reference
  tool's actual PRNG (mulberry32) to get the same guarantee.
- "arrow" (a `shape` value) points along a physics-driven layer's actual
  velocity direction (via central-difference sampling of its own
  trajectory function) rather than a static `rotationDeg` — a fixed angle
  would fight the motion and look wrong the instant the trajectory curves.
- Trails are sampled from the SAME closed-form trajectory function at
  several past instants, not accumulated per-frame history — consistent
  with everything else in this feature being a pure function of time, and
  it means a trail is correct immediately after a seek with no warm-up.
- Scope cuts made explicitly for this phase, not rejected outright:
  continuous (non-burst) particle emission, particle-on-particle physics/
  collisions, and a general cubic-bezier easing curve (still just the
  fixed-constant "back" overshoot from Phase 1). None of Phase 2's other
  pieces depend on these.
- Retroactively subsumed a separate horizon item, "procedural animated
  shapes with figure-shape interaction" — a `type: "shape"` overlay layer
  with `parentBone` set (optionally with `physics` too) already IS that: a
  procedural shape that follows and reacts to the figure. Removed from the
  horizon list rather than kept as a separate future item once this made
  it redundant.

**Motion graphics overlay layers, Phase 3 (in-app editor)**
- Scoped DOWN from the original roadmap description ("full in-app editor
  UI mirroring the reference tool — timeline scrubber, layers panel,
  properties panel"), on discovering a real precedent this project had
  already set for the POSE timeline: `ScriptEvent`s have NO structured
  properties panel at all — poses are edited purely as JSON text, with
  `EventTimelineStrip` as tap-to-seek navigation only and an "Insert
  pose" button that opens the pose library. Building a full slider/field
  properties panel just for overlay layers would give them MORE editing
  surface than poses get, breaking that consistency for no real reason —
  the JSON script text is the one edit mechanism for the whole script,
  poses and overlay layers alike.
- What actually shipped: `OverlayTimelineStrip`, a tap-only visual
  overview mirroring `EventTimelineStrip` exactly (same
  `detectTapGestures`-only pattern, same rationale — see that
  composable's doc comment, which applies here verbatim) but drawing
  each layer as a START-TO-END SPAN rather than a single tick, since a
  layer's whole window (not just its start) is usually the thing you're
  checking at a glance. Tapping seeks to the nearest layer's `startSec`.
- Plus an "Overlay" button (Compose `DropdownMenu`, a standard built-in
  widget, not custom gesture code) offering three presets — text burst,
  shape, particle burst — that insert a ready-made `OverlayLayer` at the
  current playhead time via `MainViewModel.insertOverlayLayer`, which is
  a direct copy of `insertScriptEvent`'s existing parse-modify-reserialize
  pattern: mutate the parsed `AnimScript`, re-encode to the script text,
  save. No new persistence mechanism, no raw text splicing.
- Deliberately NOT built: drag-to-move a layer, drag-to-resize a
  timeline span, long-press-to-delete, or any canvas-based visual
  placement — all for the exact reason `EventTimelineStrip`'s deferral
  note gives for poses: no way to compile-check or visually test Compose
  gesture code in this environment, so untested drag/long-press handling
  risks shipping something that looks correct in source but has a real
  on-device bug that only surfaces on an actual build.

**Switchable appearance presets**
- The presets half of "character variants" (the multi-character-in-one-
  project half is explicitly deferred — see "On the horizon" below).
  Save the active project's current `AppearanceSettings` under a name,
  browse/apply/delete a small library of them, reuse across any project.
- Storage mirrors `PoseDef`/`PoseEntity` deliberately — same small-named-
  reusable-library shape (`AppearancePreset`/`AppearancePresetEntity`),
  same DAO pattern, same repository-method shape. Not a new pattern
  invented for this.
- Added `appearance_presets` as a THIRD Room table via a real `Migration(1,
  2)`, not `.fallbackToDestructiveMigration()` — this app has real
  projects and a real pose library on the developer's phone now, and
  destructive fallback would silently wipe both the next time the app
  opens post-update, just to add one new, unrelated table. The migration
  itself is a single `CREATE TABLE IF NOT EXISTS`.
- UI is tap-only (apply on tap, delete via a trailing `IconButton`, save
  via a standard `AlertDialog` text prompt) — same interaction discipline
  as the overlay-layer list and timeline strips, no new gesture surface.

**Figure transform & colors promoted to script control**
- Extends `ScriptEvent` with 15 new carry-forward fields: `figureX`/
  `figureY`/`figureScale`/`headScale` (overrides `AppearanceSettings`'
  root position/scale — DISTINCT from `cameraZoom`: this moves/resizes
  the figure itself, camera moves the viewpoint around it) plus 9 color
  overrides (`boneColor`/`headColor`/`jointColor`/`bgColor`/
  `backgroundGradientColor`/`groundLineColor`/`mouthColor`/`eyeColor`/
  `eyebrowColor`) plus two snap (non-interpolated) toggles
  (`backgroundStyle`/`showGroundLine`).
- No new interpolation mechanism — every numeric field reuses
  `PlaybackEngine`'s existing `lerpNullableFloat`/`lerpNullableColor`
  helpers directly (already generic, already used for `skyColor`/
  `horizonY`), and every carry-forward field follows the exact
  `BakedKeyframe fromX/toX` pattern `cameraZoom`/`skyColor` already
  established. This was true mechanical extension of a proven pattern,
  not new design.
- One real design decision: these use skyColor's NULLABLE
  null-means-no-override pattern, NOT cameraZoom's non-nullable
  hardcoded-default pattern. cameraZoom's "1.0 = no zoom" is universally
  correct regardless of project; figure position/scale/color have no
  universal correct default — it depends entirely on the project's own
  `AppearanceSettings`, which is exactly what null falls back to.
- Bundled into one `FigureOverrides` data class passed as a single new
  `RigRenderer.draw` parameter, rather than adding 15 individual
  parameters — same pattern `ReferenceOverlay`/`AmplitudeSettings`
  already use for bundling related settings into one param.
- Found and fixed a real latent bug while wiring this in: scene-shape
  clash-avoidance (`constrainSceneColor`) was clamping against
  `appearance.boneColor` directly — a static reference that would have
  gone stale the instant a script event changed the figure's color,
  silently defeating the safety clamp for the rest of the video.
  `drawSceneShape` now takes the resolved `overrides` and clamps against
  the figure's CURRENT color instead.
- `bgColor` deliberately overrides BOTH `previewBgColor` AND
  `exportBgColor` uniformly — the preview/export split is a
  rendering-target implementation detail the script has no reason to
  know about; from the AI's perspective there's just "the background
  color."
- `backgroundGradientColor`/`groundLineColor` are inert unless
  `backgroundStyle`/`showGroundLine` are ALSO set to enable them
  (documented directly in `ScriptEvent`'s doc comment and the prompt) —
  same "setting a value doesn't guarantee a visible effect unless its
  enabling flag is also set" shape as `soundEffectVolume` being ignored
  when `soundEffect` is null.
- `ScriptValidator` gained a real (not just prompt-level) off-screen risk
  check for `figureX`/`figureY`/`figureScale` combinations, using a
  deliberately approximate fixed-fraction heuristic for the figure's
  typical reach from its root anchor (documented in code as an
  approximation, not exact bone-chain geometry) — flagging the
  UNDER-approximation risk honestly rather than pretending precision
  that would require actually walking the bone chain at validation time.
- Deliberately NOT promoted to script control: stroke width, joint
  radius, eye spacing/aspect/offset, and the various `show*` toggles
  besides `showGroundLine` — these read as rendering STYLE, not
  directorial STAGING, and animating them mid-video would look like a
  glitch rather than a choice.
- Figure-vs-overlay-layer overlap detection was deliberately deferred at
  the time this feature shipped, to land with the general content/safety
  guidance work instead — see that section below, which is where it
  actually landed.

**Content type guidance + overlay-vs-figure overlap check**
- Added a new CONTENT TYPE GUIDANCE section to the AI prompt: five
  distinct craft-guidance paragraphs (educational, religious/spiritual,
  product/business, narrative/storytelling, motivational/inspirational),
  each written for CONTRAST against the others rather than restating the
  mechanics already covered once. The AI self-classifies from the
  narration itself — no app-side content-type picker, no change to
  `buildPromptForClipboard()` — content type is usually obvious from the
  narration text, so pushing the classification to the AI (which already
  makes every other creative judgment call in this pipeline) costs
  nothing.
- Added the deferred figure-vs-overlay-layer overlap check to
  `ScriptValidator`, scoped to `type == "shape"` layers only — narrowed
  down from an initial broader version after it produced a real
  false-positive against this project's OWN demo script: a `slot:
  "center"` TEXT layer over a centered figure trivially overlaps by
  construction (center overlaps center), but text over the figure
  (emphasis text over the subject) is a normal, often-intentional
  composition, unlike a shape doing the same, which reads as clutter.
  Caught by actually running the new check against the demo rather than
  reasoning about it in the abstract — the same "verify, don't assume"
  discipline this project keeps re-learning applies to a validator's own
  heuristics, not just to prior session summaries.
- Uses a new `lastCarryForwardValue` helper (lightweight carry-forward
  lookup directly on the raw event list) rather than a full
  `TimelineCompiler` pass, matching the same universal-default
  simplification (0.5/0.5/1.0, not the project's real
  `AppearanceSettings`) the off-screen check already accepted.
- Fixing the demo script's own false-positive (the `wordmark_celebrate`
  layer) surfaced a second, independent bug worth its own mention: the
  figure's `figureX`/`figureScale` shift from the `present` event at
  6.0s was never reset before the celebrate beat, meaning the figure sat
  off-center for the second half of the demo. Fixed by resetting it at
  the natural point in the pose flow (right after the walk sequence,
  before celebrating) rather than only at the final event — narratively
  better AND fixes the overlap, not a trade-off between the two.

**Character variants — illustrative secondary figure (`overlayLayers` `type: "figure"`)**
- Deliberately the SMALL half of "character variants" — see the horizon
  list below for the large half (a true co-equal second speaking
  character) that's still deferred. This one is explicitly NOT that: no
  independent blinking, no audio-driven mouth-sync, no sub-timeline —
  one static pose/expression held for the layer's whole bounded window,
  same semantics every other overlay layer already has.
- Multiple simultaneous secondary figures are already possible for free
  — `overlayLayers` is a list, so however many `type: "figure"` entries
  the AI adds, however many can be active at once. No special-casing was
  needed for "more than two characters"; the existing bounded-window
  list architecture already generalizes.
- Reuses `x`/`y`/`slot`/`scale`/`color` from the existing schema rather
  than inventing figure-specific position/size/color fields — only
  `pose`/`expression` are new. BUILT-IN poses only (not the project's
  custom pose library) — a deliberate boundary, the same shape as
  `parentBone` only recognizing the fixed 10-bone rig rather than any
  project-specific concept; a supporting figure is meant to be generic/
  illustrative, not a second target for the project's own custom-pose
  creative investment.
- Chose the "duplicate, fully-isolated logic" implementation over
  refactoring `RigRenderer`'s main FK/face-drawing pipeline into a
  reusable function — explicit tradeoff, made deliberately: the
  duplicate-logic path touches ZERO existing code in the main figure's
  (already-shipped-but-unverified-on-device-at-time-of-writing) render
  path, at the cost of a second, simplified copy of FK-matrix-chaining
  and face-drawing logic that could in principle drift from the main
  figure's version over time. `drawSecondaryFigure`/`drawSecondaryFace`
  have their own dedicated Paint objects and a per-call LOCAL `Matrix`
  array — nothing shared with `bonePaint`/`headPaint`/the main `matrices`
  field.
- The secondary figure's face is a simple, static, expression-driven
  shape (round/narrow/wide eyes, a curved or straight mouth per
  expression) — NOT a reuse of the main figure's audio-driven mouth-
  shape system, since there's no audio channel for a supporting figure
  to lip-sync to in the first place.
- Caught a real bug before it shipped: the first draft of
  `drawSecondaryFigure` independently recomputed the layer's absolute
  canvas position/scale, duplicating work `drawGmsOverlay` had ALREADY
  done via `canvas.translate`/`scale` before dispatching to any type
  handler — meaning position and scale would have been applied twice.
  Found by re-reading `drawGmsOverlay`'s actual dispatch code before
  writing the new function, not by trusting memory of the convention
  from writing `drawGmsShape`/`drawGmsText` earlier in this same
  session — the same "verify against the real thing" discipline this
  project keeps re-learning, this time applied to code from minutes
  earlier in the same conversation, not a stale prior-session handoff.
- `ScriptValidator` warns (doesn't block) on an unrecognized/custom pose
  id, distinguishing that case in its message from a plain typo — a
  custom pose id is a reasonable thing to try that just isn't supported
  here, not obviously a mistake the way a typo is.

**Performance scan findings (bug/edit/new-feature triage, from real
on-device testing — a Kotlin compile error AND a real script-authoring
gap surfaced by an actual AI-generated script) — reported to and
approved by the person before implementing:**
- **Bug fixed**: a duplicate `lastCarryForwardValue` declaration in
  `ScriptValidator.kt` — one used bare (unqualified) `ScriptEvent`, which
  the file never imports, causing "Symbol not found" that cascaded into
  a string of confusing secondary errors at every call site. Root cause:
  added the function a second time without checking the first one (added
  a session ago) still existed. Swept every other file touched this
  session for the same class of mistake; found nothing else.
- **Edits (performance, no behavior change)**:
  - Particle bursts were allocating a `kotlin.random.Random` object PER
    PARTICLE, PER FRAME, for as long as the burst was active (20-30
    allocations/frame for a typical burst) — the exact same class of
    hot-path allocation this project already fixed once for
    `springEulerStep`. Replaced with `hash01`, a pure integer hash
    function (verified numerically for both correct 32-bit constant
    values — the first hand-conversion of the hex constants to signed
    Int literals was simply wrong, caught by checking with Python before
    using it — and for actually producing well-distributed output, not
    just compiling). Zero allocation, same determinism guarantee.
  - Particle bursts with `glow: true` were triggering `particleCount`
    separate `BlurMaskFilter` operations per frame (a real cost) for a
    visual difference barely distinguishable at typical particle sizes.
    Glow is no longer inherited per-particle; pair a glowing non-particle
    layer at the same beat if a glowing burst is genuinely wanted.
  - `drawSecondaryFigure` was allocating a fresh 10-`Matrix` array every
    frame it was active — now a reused field, same pattern the main
    figure's own `matrices` field already used. Safe to reuse across
    multiple simultaneously-active secondary figures: each call fully
    overwrites every element before reading it, single-threaded, no
    cross-call interference possible.
  - The bone-anchor map in `RigRenderer.draw` was allocated every frame
    whenever ANY overlay layer existed, even ones that never attach to a
    bone — now only allocated when at least one layer actually has
    `parentBone` set.
  - `drawGmsText`'s auto-shrink `Paint.measureText` call was recomputed
    every single frame a text layer was on screen, even though the
    result can't change over that layer's lifetime (text/fontSize/bold
    and canvas dimensions are all fixed once resolved). Now cached,
    keyed on exactly those inputs, with a defensive size cap.
- **New feature**: a `cross` shape (`overlayLayers[].shape`) — directly
  motivated by a real AI-generated script that tried to build a cross
  out of a single rotated `rect`, which can only ever be one bar in one
  orientation, never an actual cross. Reuses `width`/`height` as arm
  thickness / overall height rather than adding new fields — same
  "reuse what's there" approach as every other shape. Traditional Latin-
  cross proportions (crossbar ~1/3 down from the top, spanning ~60% of
  total height) hardcoded rather than exposed as fields, since a
  supporting decorative symbol doesn't need per-instance proportion
  control the way position/size/color do.
- **New fields**: `figureOpacity` (figure) and `inFrontOfFigure`
  (`overlayLayers`, mirroring `ReferenceOverlay`'s existing field of the
  same name) — both motivated by wanting motion-graphics-forward stretches
  to be a real creative option, not just the figure narrating everything
  with text pasted on top. See PROMPT_CONSIDERATIONS.md's own entries for
  the AI-facing reasoning; two implementation notes worth recording here:
  - `figureOpacity` wraps just the FK draw pass in a single
    `canvas.saveLayerAlpha()` rather than multiplying alpha into each
    individual Paint (bone/head/joint/mouth/eye/eyebrow) — one control
    point, nothing to miss. Skips the draw pass outright below ~0.001
    opacity (genuinely absent, not just an invisible draw call), and
    skips the saveLayerAlpha's offscreen buffer entirely at the default
    1.0 — the common case, since most frames won't have this scripted.
  - `inFrontOfFigure` needed the bone-anchor map `parentBone` parenting
    depends on to exist BEFORE the figure draws, not just before overlays
    draw (the old ordering). Rather than compute FK twice, the anchor map
    is now read off the existing matrix-computation pass — which already
    ran first, unconditionally — as its own small step, ahead of both the
    behind-figure overlay pass and the figure's own draw pass. Same
    numbers, earlier readout, no new forward-kinematics cost.
    `OverlayResolver.applyParenting()` is called once, early, on the full
    overlay list, then partitioned into front/behind — NOT called twice
    (once per group), which would have silently broken cross-group
    `parentLayer` references (a front-group layer parented to one in the
    behind group, or vice versa), since `applyParenting`'s id-lookup only
    sees whatever list it's given.
- **New feature**: a thermal-status safety net around both export paths
  (`MainViewModel.exportVideo`/`exportPreview`) — a coroutine polling
  `PowerManager.currentThermalStatus` every 5s alongside the existing
  wake lock, warning once (via the existing `_message` flow) at
  `THERMAL_STATUS_SEVERE`+, re-arming if the device cools back down and
  escalates again. Deliberately no auto-cancel — warn only, the person
  decides. API 29+; no-ops below that (this project's minSdk is 26).
  Motivated by a real, measured pain point: an 8-minute video's export
  taking 30-60 minutes with the device heating up and sometimes
  freezing, on the current software Bitmap/getPixels/argbToNV12 path.
  Deliberately scoped as its own standalone piece rather than folded
  into the GLES rewrite below, specifically so it ships well before that
  larger, separately-queued effort does.
- **Prompt guidance rewrite (item 2 of the agreed priority order,
  same session as item 1 above)**: extended `system_prompt.txt` with
  several retention-craft techniques (pattern-then-subvert pacing, a
  rare figure-isolation "pivot moment" using `figureOpacity`, an
  explicit simultaneous-visual-load cap, dual-aspect-aware safe zones,
  multi-figure crowd-building, a generalized loop-close device), tightened
  the "nothing static" threshold per explicit instruction that stillness
  should not be the default, and fixed a real pre-existing bug — the
  compact JSON schema comment was missing `"figure"` from the
  `overlayLayers[].type` enum even though it's documented correctly
  everywhere else in the same file. Full source-checked reasoning for
  what got ported vs. rejected from the candidate document this was
  based on is in `PROMPT_CONSIDERATIONS.md`'s own new entry — worth
  reading in full rather than summarizing twice, but the short version:
  several of its ideas turned out to already be handled (and more
  precisely, since they're calibrated per content type) by existing
  guidance, one technique (a director's-treatment XML preamble) would
  have broken every script import and was deliberately not adopted, and
  a few of its concrete values (figureX/figureScale used to fake hiding
  the figure) predated fields that now do that job properly.
- **Export quality fix (blockiness bug report, same session)**: a
  detailed external bug analysis came in claiming two root causes —
  16-byte stride misalignment (1080 isn't a multiple of 16) and per-
  frame coroutine/drain overhead — plus six proposed fixes. Verified
  each claim against actual source before acting, per this file's own
  established practice, rather than implementing wholesale:
  - `ExportSettings.dimensions()`'s even-only rounding was extended to
    full 16-byte alignment (subsumes evenness). Confirmed the encoder is
    fed via a raw tightly-packed `ByteBuffer` (`getInputBuffer().put()`),
    not the stride-aware `Image` API, and no `KEY_STRIDE` is set — so an
    unaligned width is a real, legitimate risk class here, not a
    strawman. In practice this only changes 1080p's short side
    (1080->1088) and 360p's (360->368); 720p was already aligned.
  - Default `bitrateMbps` raised 5->8. This is judged the more likely
    PRIMARY cause of a "recent" blockiness report specifically — the
    timing lines up with the prompt-guidance rewrite immediately before
    this (particles, glow, rapid scene changes are high-entropy content
    that starves visibly at a flat rate tuned for calmer motion), and
    the reported symptom (general blockiness) reads more like classic
    bitrate-starved macroblocking than stride-shear, which would be a
    constant, content-independent artifact rather than something that
    would newly appear now. Both fixes landed regardless, since stride
    alignment is legitimate defensive practice independent of which
    theory is primary — but if blockiness turns out to persist, look at
    bitrate/entropy before re-litigating the stride theory.
  - `KEY_I_FRAME_INTERVAL` raised 1->5 (standard practice, frees bits
    from redundant keyframes for a file with no scrubbing requirement of
    its own) and `KEY_BITRATE_MODE` VBR enabled, but gated behind an
    actual `isBitrateModeSupported()` capability check rather than set
    unconditionally — there's no device in this loop to confirm an
    unsupported mode fails gracefully rather than throwing on
    `configure()`.
  - Two of the six proposed fixes were deliberately NOT adopted:
    replacing `argbToNV12`'s `coroutineScope { async }` chunking with a
    raw `ExecutorService` + `CountDownLatch.await()` would introduce an
    actual blocking call inside coroutine code — a real anti-pattern
    risk — for a claimed win (per-frame coroutine launch overhead) that
    almost certainly isn't the dominant cost next to the O(pixels) YUV
    math and `Bitmap.getPixels()` memcpy that are the actual established
    bottleneck this whole session. Reducing `drainAvailable()` frequency
    from every frame to every 5th was also skipped — the per-frame call
    is already cheap (a non-blocking poll, mostly a no-op when nothing's
    ready), and draining LESS often trades that negligible saving for a
    real risk of the encoder's output-buffer pool filling up before the
    next drain — a risk this session's OWN bitrate increase makes
    somewhat worse, not better, since higher bitrate means larger output
    per frame. The existing conditional drain inside `queueFrame()`'s
    retry loop (only drains when an input buffer isn't immediately
    available) was already the correct, efficient pattern and wasn't
    touched.
  - Speed (the "1-2 week, 30-60s" framing for a GLES rewrite) wasn't
    re-litigated here — that's already item 4 of the agreed priority
    order with its own handoff document; this fix is scoped to the
    blockiness complaint specifically, which is separate from and
    doesn't block that work.
- **GLES handoff document upgrade + prompt rendering-cost note (same
  session as the blockiness fix above)**: the standing GLES handoff
  document (kept outside the repo, regenerated for John each time) was
  substantially rewritten — updated pipeline details to match the
  now-fixed encoder settings, an explicit "smoothness first, performance
  second, quality is a floor" priority framework per John's own stated
  priorities, and specific technical guidance the earlier draft didn't
  have: EGL's thread affinity (the current `withContext(Dispatchers.Default)`
  wrapping is a shared pool a coroutine can hop threads within after a
  suspension point, which is exactly wrong for a thread-affine EGL
  context — needs a dedicated thread, per the standard Grafika-style
  reference pattern), a note that GPU-side YUV conversion may use a
  different color range/matrix than the just-fixed software path's known
  BT.601 limited-range one and that this needs actual on-device visual
  comparison, and a "fall back, don't fail" instruction given the
  software path is now a known-good baseline, not just the old thing
  being replaced. Separately, `system_prompt.txt`'s COGNITIVE LOAD
  section was extended (not given a new section) with a note connecting
  effect density to real render/encode cost, not just viewer clarity —
  the same instinct applied for a second reason, prompted directly by
  the blockiness bug's likely cause. The actual fix for that bug lives
  in encoder settings, not the prompt; this is a complementary nudge.
- **Two small editor UI additions (same session)**: an "Add all" button
  next to the built-in sound-effect chips (`MainViewModel.
  addAllBuiltInSoundEffects`) — batches every starter-library sound not
  already present into one project update and one summary message
  rather than firing the existing single-add path's per-item message N
  times, and is safe to tap repeatedly (already-present sounds, matched
  by the built-in's own id, are skipped rather than re-added with a
  suffixed id). The copy logic itself was extracted from the existing
  single-add function into a shared private helper both now call, rather
  than duplicated. And a dismiss control + scroll cap (100dp) on the
  script-warnings list in `ScriptPanel` — warnings weren't being
  suppressed, just capable of growing unbounded and pushing the actual
  script text field down. `dismissScriptWarnings()` clears the display
  only; the next script-text-change re-validates and repopulates from
  scratch either way, same as `scriptWarnings` already gets wholesale-
  replaced (not appended to) on every validation pass — so a warning
  that's still genuinely true reappears next edit, dismissal isn't
  permanent suppression of a real issue.
- **GLES export rewrite — Phase 1 (EGL/thread/encoder scaffolding)**: the
  preview/export parity question left open in the "Deferred, with
  rationale" entry below is now decided — **export-only**, not a preview
  rewrite. Reasoning, tracked against the priority order in the GLES
  handoff doc: preview isn't the thing overheating/freezing (only export
  runs 30-60min pinned across cores), so rewriting it too adds new
  EGL-thread-affinity risk to a component that isn't broken, for no
  smoothness gain — priority 1 argues against the larger scope here, not
  for it. Priority 3 (quality-as-floor) is the real case for scoping
  both, but its cost is smaller than the binary framing suggested:
  `OverlayResolver` was already Canvas-agnostic pure data, and the FK
  bone-matrix pass was already split from the draw calls in the
  `figureOpacity`/`inFrontOfFigure` session specifically so a future GPU
  renderer could consume matrices as input rather than a draw side
  effect. The GLES backend is being built to consume those same
  already-resolved values rather than re-derive the animation logic, so
  parity risk is real but smaller than "two independent implementations."
  - Built this session: `GlesFrameRenderer.kt` (new) — a dedicated
    single-thread `CoroutineDispatcher` owns EGL init
    (`eglGetDisplay`/`eglInitialize`/`eglChooseConfig` with
    `EGL_RECORDABLE_ANDROID`/`eglCreateContext`/`eglCreateWindowSurface`
    against a `MediaCodec.createInputSurface()`) and every subsequent
    GLES call, for exactly the reason above — `VideoExporter.export()`
    already has a real coroutine-thread-hop point (`argbToNV12`'s
    `awaitAll()`), which is concretely why naive GL calls inside the
    existing `withContext(Dispatchers.Default)` structure would be
    unsafe. Pattern follows Android's Grafika sample
    (`CodecInputSurface`/`TextureMovieEncoder`).
  - `VideoExporter.exportGlesSmokeTest()` (new) — a standalone diagnostic
    that cycles 3 solid colors through a real Surface-input encoder via
    `GlesFrameRenderer`, muxes, and writes to the same `Movies/RigScript/`
    location as a real export (reuses `OutputTarget`). **Deliberately not
    called from `export()` yet** — Phase 1 can only clear to a color, not
    render the real figure, so wiring it into a real user's export today
    would silently replace their animation with a blank clip, which is
    the "quality is a floor" violation the whole rewrite exists to avoid.
    `MediaFormat.KEY_COLOR_STANDARD`/`KEY_COLOR_RANGE` set explicitly
    (BT.601/limited) to match the software path's known matrix — the
    color-equivalence concern from the handoff doc, addressed but not yet
    verified on-device.
  - `MainViewModel.exportGlesSmokeTest()` + a small "GLES export test
    (debug)" `TextButton` in `ExportPanel`, permission-gated the same way
    as the real export/preview buttons — the only way to actually trigger
    this from John's phone, since there's no shell into the running app.
    Both are explicitly temporary; remove alongside Phase 1 once later
    phases make GLES part of the real `export()` path.
  - **Not verified against a compiler or device from this environment** —
    this sandbox has no Android SDK/Gradle access either (confirmed via
    its network allowlist, not assumed). CI compiling this is the first
    checkpoint; John running the debug button on-device and confirming a
    3-color video actually comes out is the second, and the one that
    actually matters for EGL thread-affinity/driver-behavior correctness
    — exactly the class of bug this whole section's reasoning says won't
    show up in source review.
  - Next up: Phase 2 (bones/head/joints — solid + simple-gradient
    shaders, consuming the FK matrices above), then shapes/glow, then the
    text/caption/reference-overlay hybrid (StaticLayout → `Bitmap` → GL
    texture — including baking text glow into that same cached bitmap
    once rather than a live shader blur, since a text layer's
    content/glow settings are fixed for its whole lifetime the same way
    `cachedShrunkTextSize` already assumes).
- **GLES export rewrite — Phase 2 (bones/head/joints rendering)**: real
  shaders now, not a color cycle. `GlesFrameRenderer` gained
  `drawFigureFrame()` — round-capped bone lines and filled circles (head,
  joints) via SDF fragment shaders, anti-aliased to a constant ~1 screen
  pixel regardless of a segment's own length (an earlier draft used a
  fixed epsilon in length-normalised space instead, which would have
  made the torso's edge look different from a joint's; caught on review).
  `GlesFigureFrame` (new) carries one frame's resolved geometry as an
  ORDERED `DrawCommand` list, not grouped-by-type arrays — see below.
  - **`RigRenderer.computeFkMatrices` extracted** to a companion function
    — the FK pass in `draw()` is now a call to it, and it's also fixed a
    second, independent copy of the same maths that `worldEndpoints()`
    (touch hit-testing) carried on its own. This is the actual mechanism
    behind last session's "GLES backend consumes already-resolved values
    instead of re-deriving animation logic" claim — before this it was
    true in spirit (the FK pass was a separate STEP) but not in fact
    (there was no separate CALLABLE function GLES code could reuse
    without copy-pasting the loop). `VideoExporter`'s new diagnostic
    calls this same function, so there is now exactly one implementation
    of bone FK math, not three.
  - **Two real bugs caught on review, before either shipped — neither
    would have been caught by CI, only by careful reading**:
    1. A first draft of `GlesFigureFrame` grouped output as "all bone
       lines, then all joints, then the head last." `StickFigureRig.BONES`
       is ordered `[torso, head, upper_arm_r, ...]`, so the Canvas path
       actually draws the head SECOND — meaning limbs drawn afterward can
       visually occlude it (arm-in-front-of-face poses). The grouped
       version inverted that: head would always render on top. Fixed by
       having `GlesFigureFrame` carry an ordered `DrawCommand` list built
       in the same per-bone-index loop as `RigRenderer.draw`, replayed
       faithfully rather than re-derived.
    2. `drawCircle`'s first draft padded the draw quad beyond the true
       radius (room for AA falloff) but left the UV coordinates at a
       fixed ±1 regardless of that padding — meaning `length(uv)==1.0`
       landed at the PADDED radius, not the true one, so every circle
       (head, every joint) would have rendered about 2% larger than
       specified. Fixed by scaling UV by `pad/r` so `length(uv)==1.0`
       always means "exactly at radius r" no matter how much padding the
       quad itself carries.
  - `VideoExporter.exportGlesSmokeTest` upgraded in place (same name, same
    debug button — no reason to churn the UI John already has) to render
    the REAL active project's real timeline for a few seconds — same
    `PlaybackEngine`, same envelope/blink/fidget loading `export()` itself
    uses, same `computeFkMatrices` — rather than a synthetic pose, so this
    diagnostic actually tests whether GLES geometry agrees with a real
    export for a real pose. Bare skeleton only (no mouth/eyes/overlays/
    captions/scene yet) is expected at this phase, not a bug.
  - Still deliberately not called from `export()` — same reasoning as
    Phase 1, just pushed one phase further out: this still can't render
    the full picture (no face, no overlays, no captions), so it would
    still visibly regress a real export today.
  - Not verified against a compiler or device from this environment, same
    caveat as Phase 1 — CI compiling this is the first checkpoint; a
    real device showing a recognisable, correctly-proportioned, correctly
    z-ordered skeleton is the second.
  - Next up: mouth/eyes (interleaved right after the head `DrawCommand`,
    per that class's doc comment, to preserve the same z-order guarantee
    Phase 2 established), then shapes/glow, then text.
- **GLES export rewrite — Phase 2 bugfix (the exact bug Phase 1's own
  reasoning warned about, found on a real device)**: first on-device run
  of the real Phase 2 shader code failed immediately —
  `eglSwapBuffers failed`, no further detail. Root cause, confirmed by
  reading the actual call site rather than guessing: `drawFigureFrame`
  was deliberately written as non-suspend so a caller could drive many
  frames from inside one `withContext(dispatcher)` block rather than
  paying a dispatch per frame — but `VideoExporter.exportGlesSmokeTest`'s
  per-frame loop never actually added that wrapping, so `drawFigureFrame`
  was running on whatever `Dispatchers.Default` worker thread happened to
  resume the coroutine after `init()` suspended, not the thread the EGL
  context is current on. Every void-returning GL call in the function
  (`glClearColor`, `glDrawArrays`, `glUniform*`, ...) silently no-oped on
  the wrong thread; `eglSwapBuffers` is the one call with a checked
  return value, so it was the only one that visibly threw — which is
  exactly why the error pointed at the swap itself rather than anything
  upstream, and why it took real reasoning (not a quick guess) to trace
  back to a thread-affinity bug specifically.
  - Fix: the whole per-frame loop in `exportGlesSmokeTest` now runs
    inside one `withContext(glesRenderer.dispatcher) { ... }` — one
    dispatch for the entire multi-frame loop (matching what the design
    doc comment always said, just not what the code actually did),
    not one per frame and not zero.
  - Two additions made at the same time so the SAME mistake, if it
    recurs (here or in a later phase's new call site), fails immediately
    and specifically instead of needing this same reasoning again:
    `GlesFrameRenderer` now captures the thread `init()` actually ran on
    and asserts `drawFigureFrame` is called from that exact thread;
    every EGL failure check (`eglCreateWindowSurface`, `eglMakeCurrent`,
    both `eglSwapBuffers` call sites) now includes `eglGetError()`'s
    actual code rather than just a boolean pass/fail.
  - This is worth naming plainly: this is precisely the failure mode
    the GLES handoff doc spent the most words warning about before any
    of this code was written, and it happened anyway, on the very first
    real device run, because the warning lived in a doc comment instead
    of in an assertion. The fix here is as much "add the assertion that
    should have existed from Phase 1" as it is "fix this one call site."
- **GLES export rewrite — Phase 3 (mouth, eyes, eyebrows)**: brought the
  GLES export path to parity with `RigRenderer.draw()`'s face rendering —
  deterministic blink schedule, audio-driven mouth-shape/openness,
  expression-biased resting geometry, eyebrows for WORRIED/ANGRY.
  - **Shared-geometry extraction, not a second implementation.** Per this
    project's own standing rule (see Phase 2's `computeFkMatrices`
    precedent), the pure position/size math in `drawMouth`/`drawEyes`/
    `drawEyebrows` was extracted into three new `RigRenderer` companion
    functions (`computeMouthGeometry`, `computeEyeGeometry`,
    `computeEyebrowGeometry`), returning plain data (`OvalGeometry`,
    `EyeGeometry`, `EyebrowGeometry`, `LineSegment`). `RigRenderer.draw()`
    now calls these and hands the result to `canvas.drawOval`/`drawLine`;
    `GlesFigureFrame.fromFkMatrices` calls the exact same functions and
    emits `DrawCommand`s instead. Verified by diffing the extraction
    against the pre-existing Canvas code: every constant (0.42f anchor
    fraction, the four `MouthShape` width/height fractions, the
    expression width/position biases, `eyeVerticalOffsetNormalized`/
    `eyeSpacingNormalized`/`eyeAspectRatio`, the blink flatten curve, the
    eyebrow height/length/inner-lift constants) carried over unchanged —
    this is a refactor of *where* the math lives, not a rewrite of what
    it computes.
  - **New `DrawCommand` types: `Oval` (shared by the mouth and each eye —
    same shape, different size/position/color) and `Eyebrow` (kept
    distinct from `BoneLine` despite identical geometry, matching this
    class's own existing `Joint`/`Head` precedent of naming by meaning,
    not by shape).**
  - **New shader: gradient-corrected ellipse SDF, not the circle shader's
    UV-scale trick.** The circle shader's technique (scale UV by `1/r`,
    smoothstep `length(uv)`) doesn't extend cleanly to an ellipse: once
    `rx != ry`, the AA band's SCREEN-pixel width varies around the
    perimeter under a naive port of that same trick — exactly the class
    of bug this file's history already caught twice (the circle-padding
    bug, the line epsilon bug). Checked whether this would actually
    matter for real shapes here, not just in the abstract: `MouthShape.
    CLOSED` is `0.44f`×`0.05f` (~8.8:1) and a full blink flattens
    `eyeRadiusY` to `~0.12×` its resting value — both are genuinely
    eccentric, not near-circular, so the naive approach's distortion
    would be visible on exactly the shapes this feature exists to draw.
    `OVAL_FRAG` instead evaluates the implicit ellipse function
    `f(x,y)=(x/rx)²+(y/ry)²-1` and divides by its gradient magnitude
    per-fragment (a standard first-order approximation to true Euclidean
    distance from an implicit function), keeping the AA band ~constant in
    screen pixels at any eccentricity. Passes raw pixel offsets from the
    oval's center as the varying (`a_local`), not a length-normalised UV
    like the line/circle shaders — the gradient math needs real `rx`/`ry`
    in pixel units to be well-defined.
  - **Z-order**: mouth, then left/right eye, then eyebrows (if emitted),
    inserted immediately after `Head` and before the next bone — matches
    `RigRenderer.draw()`'s `showMouth`-then-`showEyes` call-site ordering
    exactly, preserving the interleaving `GlesFigureFrame`'s own doc
    comment has called out as load-bearing since Phase 2.
  - **`exportGlesSmokeTest` gap closed**: it already resolved `mouthShape`
    via `seekToWithAmplitude` (needed for lip-sync even pre-Phase-3), but
    was discarding `mouthOpenness`/`eyeOpenness`/`expression` entirely —
    `fromFkMatrices` had no parameters for them yet. Now reads
    `engine.currentMouthShape`/`currentAmplitude`/`currentEyeOpenness`/
    `currentExpression` right after `seekToWithAmplitude`, matching the
    real `export()` function's `RigRenderer.draw()` call site
    read-for-read.
  - Not verified against a compiler or device from this environment, same
    standing caveat as every prior phase — CI compiling this is the first
    checkpoint; a real device showing correctly-shaped, correctly-colored,
    correctly-blinking mouth/eyes is the second. The ellipse gradient math
    in particular has not been visually confirmed at the extreme end of
    `MouthShape.CLOSED`'s eccentricity — worth deliberately checking that
    shape specifically on first device run, not just a mid-range mouth
    shape that would look fine either way.
  - Next up: shapes + shape glow (two-pass Gaussian), then text/captions/
    reference-overlay via the texture-quad hybrid — per the phased plan
    this rewrite has followed since before Phase 1.
  - Also caught in the same pass, unrelated to the feature itself but
    worth naming per this project's own standing practice: `MainViewModel.
    exportGlesSmokeTest`'s doc comment, `VideoExporter.exportGlesSmokeTest`'s
    doc comment, and the debug button's own user-facing label text in
    `EditorScreen.kt` all still said "bones/head/joints only" / "bare
    skeleton" — true as of Phase 2, false as of this phase. Fixed all
    three; the `EditorScreen.kt` one is the one John would actually see
    on-device, not just something living in a comment.
- **GLES export rewrite — Phase 4 (background, scene shapes, atmosphere)**:
  brought the GLES export path to parity with `RigRenderer.draw()`'s
  background/scene/atmosphere rendering — solid/gradient/sky+ground
  background, mountains/city/trees/clouds, stars, ground line, fog/rain/
  snow. Same shared-geometry-extraction discipline as Phase 3: the pure
  math in `drawSceneShape`/`drawAtmosphere`/`drawStars`/`constrainSceneColor`
  moved into new `RigRenderer` companion functions (`computeMountainPolygon`,
  `computeCityBuildings`, `computeTreePositions`, `computeCloudPositions`,
  `computeStarPositions`, `computeRainDrops`, `computeSnowFlakes`,
  `constrainSceneColor` itself relocated from instance scope), returning
  plain data (`RectGeom`, `TreeGeom`, `StarGeom`, `RainDrop`, reusing
  `OvalGeometry` for circles since a circle is just an oval with equal
  half-extents). Every extracted constant verified unchanged against the
  pre-existing Canvas code via diff, same verification standard as Phase 3.
  - **`GlesFigureFrame` gains two new command lists, not one merged into
    `drawCommands`**: `sceneCommands` (world-space — mountains/city/trees/
    clouds, then stars, all before the figure) and `atmosphereCommands`
    (screen-space — fog/rain/snow, after the figure). Kept separate from
    `drawCommands` because that list's ordering guarantee is specifically
    about bone/head/face interleaving (see its own doc comment) — scene/
    atmosphere elements have no such per-bone relationship, matching
    `RigRenderer.draw()`'s own structurally separate code blocks for this.
  - **One new shader (`SOLID_VERT`/`SOLID_FRAG`), not four.** Deliberately
    NOT an SDF like the line/circle/oval shaders: those exist to hide a
    shape's own edge inside a ~1px AA transition because that edge is what
    a person actually looks at (a bone's silhouette, a joint, mouth/eye).
    Background bands, gradients, mountains, and buildings are the opposite
    case — large fills where a hard raster edge isn't a visible defect — so
    a plain per-vertex-color fill, GPU-interpolated, is correct and
    cheaper. Per-vertex (not a single uniform) color is what makes this one
    shader cover both a flat fill (same color at every vertex) and the
    background gradient (different top/bottom vertex colors) for free —
    one shader, two callers (`drawSolidRect`/`drawSolidGradientRect`), both
    routed through one `drawSolidFan` primitive using `GL_TRIANGLE_FAN`.
    Trees/clouds/stars/snow (circles) and rain/ground-line (lines) needed
    no new primitives at all — they reuse `drawCircle`/`drawRoundCappedLine`
    exactly as Phase 2 left them.
  - **Mountain polygon triangulated as a `GL_TRIANGLE_FAN` from its first
    vertex** — correct specifically because this shape (flat base under a
    monotonic zigzag ridge) is star-shaped from that corner, not because
    fan-from-first-vertex is a general polygon triangulator. Documented as
    such at the `Polygon` `DrawCommand` and `computeMountainPolygon` doc
    comments so a future concave scene shape doesn't reuse this trick
    somewhere it'd actually be wrong.
  - **Found and fixed a real subtlety, not just ported the math**:
    `groundLineYFraction` (the ground line's own y-position) and
    `horizonYFraction` (sky/ground band boundary + scene-shape anchor,
    resolved as `horizonY ?: groundLineYFraction`) are DELIBERATELY
    independent in `RigRenderer.draw()` — the ground line never consults a
    scripted `horizonY` override the way the background/scene elements do.
    An early draft of `GlesFigureFrame`'s new fields conflated these into
    one value, which would have silently misaligned the ground line from
    the sky/ground boundary the first time a script set `horizonY` without
    also moving `groundLineYFraction`. Caught on review (reasoned through
    against the Canvas call sites directly, not seen rendered) before it
    shipped; `GlesFigureFrame` now carries both as separate fields with a
    doc comment explaining why they must stay that way.
  - **GLES background/scene primitives are drawn exactly canvas-sized**,
    not oversized (3x canvas) the way Canvas's are. This is correct only
    because camera zoom/pan/shake isn't applied anywhere in the GLES path
    yet — a pre-existing gap from Phase 1, not something this phase
    introduces, but one this phase's background work is now sized against.
    Logged as its own Deferred entry (see below) with what fixing it
    properly would require, rather than silently sizing around a gap that
    isn't written down anywhere.
  - `exportGlesSmokeTest` gap closed the same way as Phase 3's: it now
    reads `engine.currentSkyColor`/`currentGroundColor`/`currentHorizonY`/
    `currentSceneShape`/`currentSceneAtmosphere` and the frame's own
    `timeSec`, matching `export()`'s real call site read-for-read.
  - Not verified against a compiler or device from this environment, same
    standing caveat as every prior phase.
  - CI compile failure caught on first real run (`OvalGeometry` has
    `halfWidth`/`halfHeight`, not `r` — three call sites in the Canvas-path
    refactor used the wrong field name; the GLES-path consumers of the
    same `compute*` functions already had it right, which is why this
    only surfaced on one side). Fixed same-day, see the follow-up commit.
  - **Confirmed working on John's actual device** after the fix — full
    figure plus background/scene/atmosphere rendering correctly through
    the GLES smoke test, using the updated `AnimScript.DEMO`'s city+rain
    → mountains+snow transition.
  - Next up: overlay shapes + shape glow (two-pass Gaussian, the
    `OverlayResolver`/`BlurMaskFilter`-based motion-graphics layer system —
    a distinct feature from this phase's `SceneShape` background elements,
    worth being explicit about so a future session doesn't conflate the
    two), then text/captions/reference-overlay via the texture-quad hybrid.
- **GLES export rewrite — overlay shapes + glow**: brought `type ==
  "shape"` overlay layers (rect/circle/line/arrow/cross) into the GLES
  path, including parenting-to-bone and a TRUE two-pass Gaussian blur
  glow (not an SDF approximation — see the decision point discussed and
  confirmed with John before starting).
  - **`OverlayResolver` needed zero extraction** — it already has no
    `android.graphics` dependency, so `resolveTimeBased`/`applyParenting`
    are called directly by the GLES path, the same functions Canvas
    calls. Only the actual DRAWING logic (`RigRenderer.drawGmsShape`'s
    per-shape geometry) needed extracting, into new `RigRenderer`
    companion functions `computeOverlayShapeParts` (returns local-space
    `LocalShapePart`s: `Rect`/`Circle`/`Line`/`Triangle` — a shape can be
    more than one part, e.g. "cross" = 2 rects, "arrow" = 1 line + 1
    triangle) and `localToWorld` (explicit rotation-matrix math — the
    GLES equivalent of Canvas's `translate`/`rotate`/`scale` calls, whose
    exact composition order was verified against the real call site, not
    assumed, before writing the formula).
  - **Found and fixed two real bugs during this file's own review, before
    either shipped**: (1) an overlay-shape gradient's reference point was
    initially compared against each rect PART's own local center, but
    Canvas's `LinearGradient` is set up ONCE per overlay and reused for
    BOTH rects of a "cross" — verified against the actual call site,
    which showed the gradient is anchored at the overall layer origin
    (y=0), not each part's center; a naive binary top/bottom split would
    also have made a "cross" crossbar show a much stronger gradient
    transition than Canvas actually renders (the crossbar sits in a
    narrow slice away from y=0, so it should show only a subtle color
    shift) — fixed with a proper per-vertex linear interpolation against
    the correct `halfSpan`, giving pixel-accurate parity rather than a
    coarser approximation. (2) A stray orphaned brace from a `str_replace`
    edit, caught by the routine balance-check, not a logic bug but
    recorded per this project's standing practice of logging what was
    caught, not just the final correct version.
  - **Glow: true two-pass Gaussian blur, with a new FBO ping-pong pair**
    (`glowFboA`/`glowFboB`, lazily allocated to the exact canvas size).
    Three passes: (1) shape drawn glow-colored into `glowFboA`, cleared
    to transparent first; (2) horizontal blur `glowFboA`→`glowFboB`,
    blending off; (3) vertical blur `glowFboB`→ whatever framebuffer is
    currently bound, blending on with a PREMULTIPLIED blend function for
    that one draw call only. The premultiplied-alpha handling is real,
    not incidental: blending the shape onto a transparent-cleared FBO
    with the ordinary blend function naturally produces premultiplied
    color in the stored texture (a mathematical consequence of blending
    onto a zero destination), and blurring that data linearly is
    well-behaved — blurring STRAIGHT (non-premultiplied) alpha instead
    would produce visible dark fringing at every soft edge. This
    reasoning is written out in full at `drawGlowShape`'s doc comment;
    worth reading before touching this code, not just trusting the
    summary here.
  - **Blur kernel is a fixed 9-tap normalised Gaussian**, not a
    continuously variable true-sigma kernel — the requested glow radius
    scales the texel step between taps rather than the kernel shape
    itself. Same "fixed-shape, scaled approximation" spirit as the
    Phase 3 ellipse SDF, documented the same way for the same reason:
    said plainly, not left for someone else to discover by comparing
    against Canvas's `BlurMaskFilter` output.
  - **Gradient scope, deliberately narrow**: only "rect"/"cross" overlay
    shapes support a gradient in GLES (per-vertex color on the polygon,
    same technique as the Phase 4 background gradient) — "circle"/
    "line"/"arrow" render solid-color only even if the script sets a
    gradient. Not an oversight: a circle has no natural top/bottom for a
    linear gradient without a second shader capability, and a gradient
    across a thin stroke would be barely visible in practice. A real
    scope cut, named as one.
  - **Scope, deliberately narrow overall**: only `type == "shape"`.
    `type == "text"`/`"figure"` overlays, particle trails, and captions
    all remain unimplemented in GLES.
  - `exportGlesSmokeTest` gained a real, previously-missing piece, not
    just a wiring gap like Phase 3/4's: it never called
    `loadOverlayLayers` at all, so `engine.currentOverlays` would always
    have returned empty regardless of what the script actually had. Now
    calls `it.loadOverlayLayers(TimelineCompiler.extractOverlayLayers(project.script))`
    during setup, matching `export()`'s real call exactly.
  - Not verified against a compiler or device from this environment, same
    standing caveat as every prior phase. The premultiplied-alpha glow
    compositing and the gradient-lerp fix are both real candidates for a
    subtle visual bug that would only show up on-device — worth
    deliberately testing a glow-enabled shape AND a gradient rect/cross
    specifically on first device run, not just confirming the figure
    still renders.
  - **Two CI compile failures caught on real runs, both fixed same-day**:
    (1) `GlesFigureFrame`'s tree-canopy/cloud-puff/snowflake circle draws
    used `.r` on an `OvalGeometry` result — that field doesn't exist,
    only `halfWidth`/`halfHeight` do. The GLES-path consumers of the same
    `compute*` functions already had it right; only the Canvas-path
    refactor had the typo, which is why it only surfaced on one side.
    (2) `LocalShapePart` was declared nested INSIDE `RigRenderer`'s
    `companion object`, which Kotlin does not expose as
    `RigRenderer.LocalShapePart` from another file — only companion
    FUNCTIONS get that unqualified-access shorthand, not companion-nested
    CLASSES. Every other `DrawCommand`-style sealed class in this
    codebase already avoided this by living directly in its class, not
    the class's companion; `LocalShapePart` just didn't follow that
    pattern when first written. Fixed by moving it to match. Both errors
    were things this sandbox's lack of a Kotlin compiler could never have
    caught — exactly the gap CI exists to cover, and did.

- **GLES export rewrite — camera phase (zoom/pan/shake)**: CI green on
  `ab46a5f` (after the companion-object fix below) and confirmed on-device.
  Brought
  `cameraZoom`/`cameraPanX`/`cameraPanY`/`cameraShakeIntensity` into the
  GLES path — the biggest architectural gap called out at the end of the
  overlay shapes + glow entry above. Applied to everything `RigRenderer.draw`
  applies it to (figure, scene shapes, ground line, behind/front overlays)
  and NOT to atmosphere, matching Canvas's own screen-space placement for
  fog/rain/snow exactly.
  - **Closed-form affine, verified before writing any Kotlin.** Canvas gets
    camera for free via `canvas.scale(zoom,zoom,cw/2,ch/2)` +
    `canvas.translate(tx,ty)` (a real matrix stack); GLES has no
    equivalent, so every already-resolved position/size has to be
    transformed explicitly. Derived by hand: `screenX = worldX*zoom +
    offsetX` where `offsetX = cw/2*(1-zoom) + panX*cw + shakeX` (same
    for Y; sizes/radii scale by `zoom` alone). Cross-checked against a
    Python simulation of Android's actual `Matrix` preConcat composition
    (translate→scale→translate for the pivot, then translate again) across
    5 zoom/pan/shake/canvas-size combinations — max absolute error
    `4.5e-13` (floating-point noise), not an approximation.
  - **New shared `RigRenderer` companion members**: `CameraTransform`
    (`zoom`/`offsetX`/`offsetY`, with `tx`/`ty`/`tLen` helpers),
    `computeCameraShakeOffset` (the deterministic sin/cos jitter, now
    shared — this one has to match Canvas bit-for-bit, not just visually,
    or a shaken clip would visibly diverge between preview and export),
    `computeCameraTransform`. `RigRenderer.draw`'s own inline
    shake-computation lines were refactored to call
    `computeCameraShakeOffset` — pure extract-method, verified as a
    same-formula/same-inputs/same-outputs diff, not a behavior change.
  - **Transform applied ONCE, at the very end, over already-resolved
    world-space geometry** — not threaded through the bone loop or the
    overlay parenting/local-to-world math, which all stay in pre-camera
    "world" pixel space exactly as before this phase. This matters beyond
    tidiness: overlay bone-parenting anchors are fractions of pre-camera
    bone positions, and in Canvas an overlay's world position is worked
    out in plain canvas-pixel space, only implicitly picking up whatever
    camera transform is active on the canvas at actual draw time. Applying
    camera any earlier in GLES (e.g. inside the bone loop) would risk a
    parented overlay's offset getting double-transformed. New
    `transformDrawCommand`/`transformSceneCommand`/`transformOverlayShapeDraw`
    functions in `GlesFigureFrame` do this final pass over `drawCommands`,
    `sceneCommands`, `behindOverlays`, and `frontOverlays`.
  - **Background quad is the one exception** — `GlesFigureFrame` doesn't
    pre-resolve it. `GlesFrameRenderer` now builds its own oversized (3x
    canvas, matching Canvas's `-canvasW..2*canvasW` safety margin) and
    camera-transformed background rect, reconstructing
    `RigRenderer.CameraTransform` from three new plain-float fields
    (`cameraZoom`/`cameraOffsetX`/`cameraOffsetY`) that `GlesFigureFrame`
    now carries specifically for this.
  - **Gradient background needed a 3-rect decomposition, not just
    stretching the existing 2-color quad over the oversized bounds** —
    caught while designing this, before writing it the naive way, not
    after. `drawSolidGradientRect` interpolates linearly across whatever
    `t`/`b` it's given; feeding it the oversized `bgT..bgB` span directly
    would have stretched the whole color transition across a mostly
    off-screen range, washing the visible gradient out to near-flat.
    Canvas avoids this because its `LinearGradient` is defined over the
    fixed `0..canvasH` range with `Shader.TileMode.CLAMP` extending the
    endpoint colors flat beyond it. Replicated with three stacked
    `drawSolidRect`/`drawSolidGradientRect`/`drawSolidRect` calls split at
    the camera-transformed original top (`y=0`) and bottom (`y=canvasH`) —
    solid above, real gradient across the original span, solid below.
  - **Ground line**: camera-transformed Y, and horizontally oversized
    using the same `bgL`/`bgR` bounds as the background, matching
    `RigRenderer.draw`'s own `-canvasW..2*canvasW` line span.
  - **`glowRadiusPx` scaled by `zoom` too**, for the same "camera zoom
    scales everything uniformly" reasoning as figure/scene sizes — NOT
    yet verified on-device in combination with an actual zoomed shot.
    Flagged explicitly rather than silently assumed correct: neither glow
    nor camera individually has on-device confirmation yet as of this
    phase, so their combination is two unverified things stacked, not one.
  - **Three stale doc comments/UI text found and fixed in the same
    session**, all still claiming camera wasn't implemented anywhere in
    the GLES path: `exportGlesSmokeTest`'s own doc comment and
    `MainViewModel`'s mirrored one (both still said "Phase 4" scope and
    "still no camera... anywhere"), plus `EditorScreen`'s debug-button
    caption — which was ALSO already stale about overlays before this
    session touched camera at all (said "still no overlays/captions"
    when the overlay shapes + glow phase had already shipped a phase
    earlier). All three fixed to reflect actual current scope: camera
    done, overlay shapes/glow done, only captions and text/figure
    overlays remain.
  - `exportGlesSmokeTest` had the same "resolved-then-discarded" pattern
    as Phase 3/4's original wiring gaps: `engine.currentCameraZoom`/
    `PanX`/`PanY`/`currentShakeIntensity` were already being resolved
    every frame via `seekToWithAmplitude` (the Canvas `renderer.draw` call
    in `export()` already reads all four), just never passed into
    `fromFkMatrices`. Now threaded through.
  - **CI green, confirmed on-device (John, same session as the fix
    below).** The gradient 3-rect decomposition and the glow-radius
    zoom-scaling weren't separately called out as checked — worth
    confirming specifically (a zoomed/panned shot with a background
    gradient, and separately one with a glowing overlay) rather than
    assuming general confirmation covered those two flagged risks too.
  - **CI compile failure on the first push, caught and fixed in a
    follow-up commit**: `CameraTransform` shipped declared INSIDE
    `RigRenderer`'s `companion object` — the exact bug class
    `LocalShapePart`'s own doc comment (overlay shapes + glow phase, the
    phase immediately before this one) already documented in detail,
    specifically so it wouldn't happen again. It happened again anyway —
    ~40 "Unresolved reference" errors (`CameraTransform`, `tx`, `ty`,
    `tLen`) from `GlesFigureFrame.kt` and `GlesFrameRenderer.kt`, all
    tracing to the one placement mistake. Fixed by moving `CameraTransform`
    to a direct nested class of `RigRenderer`, sibling to `LocalShapePart`,
    matching that entry's own precedent exactly — verified against
    `computeOverlayShapeParts` (a companion function that already
    successfully references `LocalShapePart` unqualified, confirmed
    compiling in CI) as the known-working pattern, rather than assumed
    from memory of Kotlin's scoping rules a second time.
    - **Grepped for the same pattern elsewhere, per standing practice,
      rather than considering this done once the one reported instance
      compiled.** Found `OvalGeometry`, `LineSegment`, `EyeGeometry`,
      `EyebrowGeometry`, `RectGeom`, `TreeGeom`, `StarGeom`, and
      `RainDrop` all currently share the identical companion-object
      placement — all latent, not live: none is currently referenced by
      an explicit type from outside this file, only ever consumed via
      inferred `val` types, which is why none of them has broken CI yet.
      Deliberately NOT moved in this pass — a genuinely separate,
      larger change with no urgency (nothing is broken), not something
      to fold into a CI-failure fix under time pressure. Flagged instead
      with a warning comment at the top of the companion object itself,
      naming all eight, so the third occurrence of this bug — if it
      happens — at least isn't a surprise to whoever hits it.
- **GLES export rewrite — text phase, sub-phase 1 of 3 (captions)**: first
  of three planned commits for text (captions, then `type == "text"`
  overlay layers, then reference overlay — image and text sub-cases).
  Scoping research beforehand found the "captions" item on the roadmap was
  actually three distinct Canvas text mechanisms, not one — including that
  `RigRenderer.drawReferenceOverlay` is NOT preview-only tooling as its own
  placement might suggest: `VideoExporter.kt` does pass the project's real
  `referenceOverlay` into `export()`'s Canvas call, so it's genuinely
  export-relevant and stays in scope.
  - **Approach for all three, decided once and shared across all three
    commits**: texture-quad hybrid — rasterize via Android's actual
    `Canvas`/`StaticLayout`/`TextPaint` (same engine
    `RigRenderer.drawCaption`/`drawGmsText`/`drawReferenceOverlay` already
    use — reusing real font shaping, gradients, and shadow-layer glow
    instead of reimplementing any of it in GLSL), upload as a GL texture,
    draw as a quad via a new `texProgram` shader. New infrastructure this
    sub-phase built: `TEX_VERT`/`TEX_FRAG`, `drawTexturedQuad` (generic,
    reused by the next two sub-phases), `ensureCaptionTexture` (rasterize +
    cache + upload), a `captionTextureCache` keyed on text + canvas w/h
    (dual-aspect export needs distinct textures per resolution, same
    reasoning as `cachedShrunkTextSize`'s own key), capped and evicted the
    same way.
  - **`captionBgPaint`/`captionTextPaint` are separate instances from
    `RigRenderer`'s own fields of the same name, deliberately not
    shared** — this renderer runs on its own dedicated thread, and
    `RigRenderer`'s preview drawing can run concurrently on a different
    one (preview animating while an export runs in the background);
    sharing a mutable `Paint` across two threads is a real data race.
    Values mirror `RigRenderer`'s exactly.
  - `GlesFigureFrame` carries only the RAW, unresolved `captionText` —
    same "GlesFrameRenderer resolves the one exception" split already
    established for the camera phase's background quad, for the same
    reason: rasterization needs Android `Bitmap`/`Canvas` APIs this class
    deliberately has zero dependency on, and the caching that makes
    rasterizing worthwhile at all has to live somewhere longer-lived than
    a per-frame data class anyway.
  - Screen-space, drawn last (after atmosphere) — matches
    `RigRenderer.drawCaption`'s own "after canvas.restore()" placement.
  - **Caught during the mandatory diff review, not by CI or on-device**:
    `texProgram = buildProgram(TEX_VERT, TEX_FRAG)` was duplicated —
    two identical lines in `init()`, compiling and immediately leaking a
    redundant GL program object (harmless at runtime, since the second
    assignment overwrites the first in the Kotlin field, but a real
    resource leak of the first compiled program, and sloppy regardless).
    Traced to a context gap mid-session, not a reasoning error — worth
    logging anyway per standing practice for bugs caught on review.
  - **Flagged, not yet verified**: the UV vertical-mapping assumption in
    `drawTexturedQuad` (Android `Bitmap` row 0 = top = texture v=0, no
    flip needed) is a classic, easy-to-get-backwards spot in Android GL
    code — right-side-up caption text on-device is the single most
    important thing to check first, ahead of anything else in this
    sub-phase.
  - Not verified against a compiler or device from this environment.
    Text overlays (bone-parenting, gradient, glow) and reference overlay
    (image + text sub-cases) are the next two commits, not yet started.
- **GLES export rewrite — text phase, sub-phase 2 of 3 (`type == "text"`
  overlay layers)**: reuses `drawTexturedQuad`/the rasterize-cache-upload
  pattern from sub-phase 1, plus the shape-overlay bone-parenting/
  `localToWorld` pipeline from the overlay-shapes phase.
  - **Real design decision, not just plumbing**: `RigRenderer.draw`'s
    overlay loop dispatches shape AND text layers from ONE ordered list
    (`for (layer in behindOverlays) { drawGmsOverlay(...) }`), so a shape
    and text overlay in the same group can be Z-ordered relative to each
    other, not just relative to the figure — confirmed by reading that
    loop, not assumed. A naive bolt-on `behindTextOverlays` list alongside
    the existing `behindOverlays: List<OverlayShapeDraw>` would have
    silently broken that relative order for exactly the kind of script
    DEMO's own `intro_badge` (shape) + `wordmark_intro` (text) already
    is. Fixed by restructuring `behindOverlays`/`frontOverlays` into a
    single `List<OverlayDraw>` (a new sealed `Shape`/`Text` wrapper) —
    real churn to already-shipped, CI-green, on-device-confirmed code
    from the camera and overlay-shapes phases, done deliberately rather
    than avoided for being inconvenient.
  - `GlesFigureFrame.buildOverlayTextDraw` does NOT call `localToWorld`
    itself — it can't, without knowing the rasterized text's local
    bounding box first, which needs a real `TextPaint` measurement only
    `GlesFrameRenderer` can do. It passes through origin/rotation/scale
    (pre-camera) plus style, and `GlesFrameRenderer.drawOverlayTextDraw`
    measures, then calls the SAME `RigRenderer.localToWorld` shape
    overlays use on the measured local corners.
  - Rasterization (`ensureOverlayTextTexture`) mirrors
    `RigRenderer.cachedShrunkTextSize`/`drawGmsText` — shrink-to-fit
    (`canvasW * 0.92f`, verified against actual source, not guessed),
    gradient, glow (padded bitmap margin so shadow blur isn't clipped at
    the texture edge), bold, alignment (`localL`/`localR` asymmetric
    around the origin depending on align, matching exactly where
    `Paint.Align` places text relative to the draw-call x coordinate).
  - **One flagged, not fully resolved discrepancy**: `drawGmsText` builds
    its gradient shader from raw (no-opacity) colors and applies opacity
    once afterward via `Paint.alpha` as a uniform multiplier.
    `ensureOverlayTextTexture` instead bakes opacity into each gradient
    stop's own alpha individually. Identical results only if both stops
    share the same starting alpha — near-certain in practice (script
    colors are consistently authored fully opaque, same assumption the
    shape-overlay gradient path already makes) but not proven for an
    arbitrary semi-transparent gradient color.
  - **Caught during my own review before commit**: a stray invalid
    `bold@ draw.bold` label (a typo, not valid Kotlin) in the first draft
    of `ensureOverlayTextTexture`; fixed immediately. Also explicitly
    re-checked (`git diff | grep | uniq -d`) for a repeat of sub-phase
    1's duplicate-line mistake — none found this time.
  - Fixed two more stale doc-comment spots surfaced while restructuring:
    `GlesFigureFrame`'s class-level scope comment and
    `buildOverlayShapeDraw`'s own doc comment both still said text/figure
    overlays were unimplemented.
  - Not verified against a compiler or device. Reference overlay (image +
    text sub-cases) is the last planned commit for this phase, not yet
    started.
- **GLES export rewrite — text phase, sub-phase 3 of 3 (reference
  overlay — image + text)**: completes the text phase. Reuses
  `drawTexturedQuad` (generalized to accept custom UV corners, for the
  image crop case) and the rasterize-cache-upload pattern, but is
  architecturally distinct from the first two sub-phases in one real way.
  - **Not a script-driven list item, unlike everything else in this
    phase**: `ReferenceOverlay` is a single global per-project entity
    (set once by the user in the editor, explicitly NOT part of the AI
    script pipeline — confirmed from that class's own doc comment) with
    its own independent `inFrontOfFigure`. `RigRenderer.draw`'s two call
    sites draw it at a FIXED point — always first in its behind/front
    group, before that group's ordinary overlay list, never interleaved
    within it — so this did NOT need the `OverlayDraw`-style ordered
    interleaving sub-phase 2 required. A new `ReferenceOverlayDraw`
    field (nullable, not a list) plus two fixed call sites in
    `drawFigureFrame`, mirroring `RigRenderer.draw`'s own two call sites
    exactly.
  - `GlesFigureFrame` calls `ReferenceOverlay.isVisibleAt` directly
    (reused, not reimplemented) for the visibility-window check, and
    accepts a raw `Bitmap?` reference as a genuine, if narrow, exception
    to its "zero Android Bitmap/Canvas dependency" rule — held as a
    plain pass-through reference, never touched here, which is a much
    lesser dependency than the active rasterization sub-phases 1/2
    correctly avoided needing in this class.
  - **IMAGE sub-case**: the source bitmap is uploaded as a texture ONCE
    (a single-slot cache compared by `Bitmap` identity, not content —
    there's only ever one reference-overlay image per project, so
    there's nothing to key by), and `ReferenceOverlay.cropLeft/Top/
    Right/Bottom` map directly onto `drawTexturedQuad`'s new UV
    parameters — cropping is purely a UV-range choice, never a
    re-upload, even if the crop changes.
  - **Real bug caught during design, before writing the draw call**: the
    aspect-ratio math for sizing the cropped image. The naive version —
    `(cropRight - cropLeft) / (cropBottom - cropTop)`, using the crop
    FRACTIONS directly — is wrong for any non-square source bitmap.
    `RigRenderer.drawReferenceOverlay` computes aspect from actual
    cropped PIXEL dimensions (`cropFraction * bitmap.width/height`), not
    the bare fraction difference. Caught by rereading that function's
    exact math before implementing, not after something looked wrong.
  - **TEXT sub-case**: single-slot cache again (same "only one at a
    time" reasoning as the image case), mirroring
    `RigRenderer.drawReferenceOverlay`'s TEXT case exactly — `textSize =
    sizePx * 0.3f`, `maxWidth = minDim(canvas) * 0.6f`, centered
    `StaticLayout`, optional backdrop rect. Always center-anchored (no
    `align` concept here, unlike `OverlayTextDraw` — confirmed from
    source, not assumed from the overlay-text sub-phase's pattern).
  - `exportGlesSmokeTest` now decodes `project.referenceOverlay`'s image
    ONCE up front (same pattern and same reasoning as `export()`'s own
    "I/O must never happen inside the per-frame loop" comment, read
    directly from that function before replicating it) and threads it
    through the `fromFkMatrices` call.
  - **Scoping note, not a defect**: unlike captions and overlay text,
    this sub-case genuinely can't be exercised by editing `AnimScript.DEMO`
    — reference overlay is deliberately outside the script pipeline
    entirely, requiring the user to configure one by hand in the editor
    (import an image, or type reference text) on a real project. No demo
    script change accompanies this commit for that reason.
  - Not verified against a compiler or device from this environment. This
    completes the planned scope of the text phase (captions, overlay
    text, reference overlay).
- **GLES export rewrite — error-hardening pass on `exportGlesSmokeTest`**:
  the next roadmap item after the text phase was originally framed as
  "build the fallback path." Investigated first rather than building
  blind: real `export()` still doesn't call GLES at all (only the smoke
  test does), so there's no actual integration point for a fallback to
  protect yet — building one in isolation would mean designing against a
  target that doesn't exist. Did the narrower, genuinely useful thing
  instead: hardened what's actually there today.
  - **Found `release()`/the smoke test's cleanup were already solid**,
    contrary to what I'd assumed going in — `glesRenderer.release()` runs
    from a real `finally` block wrapping the whole export attempt, and
    `release()` itself already guards every EGL/GL teardown step against
    partial-init state (`if (x != EGL_NO_Y)` throughout). Worth recording
    as a positive finding, not just building on top of an assumed gap
    that turned out not to be there.
  - **Named every one of the six shader programs** (`buildProgram`/
    `compileShader` now take a `name` param) — a link/compile failure's
    message now says WHICH of the six failed, not just a generic
    "Program link failed: <GLSL log>" indistinguishable from the other
    five.
  - **`buildProgram`/`compileShader` now clean up their own partially-
    created GL objects on failure** (orphaned shader objects on a compile
    failure; the failed program plus both shaders on a link failure) —
    not fixing a real leak (`release()`'s eventual `eglDestroyContext`/
    `eglTerminate` frees everything in the context regardless), but not
    leaving orphaned objects sitting around for however long a caller
    takes to notice and tear the context down either.
  - **Logs GL_RENDERER/GL_VENDOR/GL_VERSION on every successful `init()`**
    — genuinely new capability, not just hardening: this tool's whole
    purpose is catching device-specific GLES issues, and there was
    previously no record of which GPU/driver a successful run even used,
    only ever logged reactively after something already went wrong.
  - **Caught and fixed my own mistake before it became a repeat of this
    session's earlier companion-object bug**: my first draft added a
    SECOND `private companion object` block to hold the new `TAG`
    constant, not noticing the file already had one — two companion
    objects in one class doesn't compile. Caught during my own review
    before commit, merged `TAG` into the existing one instead.
  - **Fixed a stale doc comment surfaced by this exact investigation**:
    `init()`'s own doc comment said a caller "falls back to the software
    path" on failure — true of the ORIGINAL plan, not of what
    `exportGlesSmokeTest` (the only current caller) actually does today,
    which this pass's own research confirmed directly. Corrected to
    describe current behavior rather than read as an already-honored
    contract.
  - Not verified against a compiler or device from this environment. The
    actual fallback path remains not started, correctly — it needs a real
    integration point (GLES wired into `export()`) that doesn't exist
    yet. Next per the original roadmap is a real multi-minute stress test
    (needs the user's device, not code) before that wiring makes sense.

- **GLES export rewrite — real multi-minute stress test: CONFIRMED
  on-device.** The item at the top of this list's "next" note for
  several sessions. Two real runs via the (now permanent, see
  `exportGlesSmokeTest(stressTest = true)` above) stress-test button:
  a 7:04 (424s) real project and the 8-minute `AnimScript.DEMO`
  extension (~479.5s) both rendered at ~1x realtime — 424s and 481s
  respectively — with no reported slowdown, stall, or thermal/memory
  issue over either run. This is the actual target this stress-test
  work existed to hit, not the earlier 26s/54s spot-checks (good
  signal at the time, but short of "multi-minute").
  - Still outstanding from the same on-device session, not yet
    reported back: the "MOUTH DIAGNOSTIC" logcat line (added this
    session — see the mouth-bug Deferred entry below), a real-export
    timing comparison for the `argbToNV12` revert (this stress test
    exercises the GLES path, which never used `argbToNV12` at all —
    the regression is specifically in Canvas `export()`, so confirming
    the revert needs a timed real export, not this button), and visual
    confirmation of the two new combo events at 248-255s (gradient
    background + camera zoom/pan together, glow + camera zoom
    together) plus `shape_glow_reprise` at 300s — a render finishing
    in realtime confirms it didn't hang or overheat, not that any of
    these look correct.

- **Feature-check script + device video review: found and fixed two real
  bugs, closed out the mouth investigation.** Built a ~80s hand-authored
  test script (`feature_check.json`, delivered via `importScript`, not
  committed to the repo — one-off diagnostic, not project content) hitting
  every atmosphere, the two never-tested combos, both overlay types,
  script-level appearance overrides, all expressions, blink, and camera
  pan/shake in labeled, individually-timestamped segments. Reviewed the
  actual device output frame-by-frame with `ffmpeg`/PIL rather than relying
  on a verbal description.
  - **Overrides confirmed correct, precisely**, not just visually: sampled
    exact pixel colors at `figureScale`/`boneColor`/`headColor` override
    points and got near-exact matches (e.g. `(253,0,0)` for a `0xFFFF0000`
    red target), including that the "sticky"/carry-forward semantics work
    (a color set at one event correctly persists at a later event that
    doesn't touch that field).
  - **Snow bug, root cause found, NOT YET FIXED**: `computeSnowFlakes`/
    `computeStarPositions` in `RigRenderer.kt` draw circles with a
    hardcoded 2-3px radius, never scaled to canvas resolution — at real
    export resolution (1920x1088) they're barely-visible specks,
    indistinguishable at a glance from the star field, which uses the
    same tiny fixed size. Confirmed via source read and reproduced
    identically in both a landscape and a portrait render. This is
    shared code — Canvas `export()` draws it the exact same way — so
    this is a pre-existing, resolution-unaware sizing bug, not something
    the GLES rewrite introduced. Snow *is* correctly falling (confirmed
    motion across frames, vs. stars' fixed twinkle) — just too small to
    read as snow. **Next session: fix by scaling flake/star radius with
    canvas size** (e.g. tie to `minDim`, the same way other proportional
    sizing in this codebase works), not a flat pixel constant. Worth
    checking rain's stroke width for the same pattern while in there.
  - **New bug found (not the original mouth bug): eyes/mouth broke under
    head rotation, and it's now FIXED.** A wave-pose frame showed one eye
    as a normal oval and the other collapsed to a thin sliver at the
    head's edge; a non-rotated baseline frame showed both eyes fine.
    Root cause: eye/mouth *position* already correctly rotated with the
    head (the perpendicular-offset math), but their *shape* stayed
    screen-axis-aligned regardless — fine at rest since the two axes
    coincide, wrong under real rotation. In GLES specifically this meant
    the SDF ellipse test rejected most of one eye's footprint. Confirmed
    the same bug exists in Canvas (`canvas.drawOval` was equally
    axis-aligned) — never reported before because it was never tested
    under real head rotation until this video review.
  - **Fixed in `c253f3d`** (see that commit's full message for the
    complete technical writeup): `OvalGeometry` gained a `rotationDeg`
    field (default 0, so every non-facial oval caller — trees, clouds,
    snow — is unaffected); new shared `headRotationDeg` computes the
    head bone's rotation from its own rest pose; Canvas rotates via
    `canvas.rotate()`, GLES rotates the quad corners around `(cx,cy)`
    while keeping the SDF's own local test space untouched.
    `headRotationDeg`'s formula was numerically verified against
    synthetic 30° and -45° rotations before writing the Kotlin (both
    recovered exactly) — the usual discipline, but the GLES-side quad
    rotation itself has NOT been checked against a compiler or device.
    Also nudged both features upward per direct feedback they read too
    low: mouth anchor coefficient 0.42 → 0.36, `eyeVerticalOffsetNormalized`
    default 0.12 → 0.08 (new projects only).
  - **Original "mouth at bottom of head" bug: effectively superseded.**
    The diagnostic logging added earlier this session never got a
    device report back, and given the actual observed symptom turned
    out to be the rotation bug just described (not a resting-position
    bug — baseline frames show mouth correctly placed), it's reasonable
    to consider the original report explained by this fix. Worth a
    fresh look on the next device check to formally close it out, but
    don't reopen deep static investigation unless something concrete
    contradicts this.
  - **GLES audio: was completely silent, now fixed.** Discovered while
    reviewing the feature-check video that `exportGlesSmokeTest` had
    zero audio-muxing code at all — the mouth animates from the same
    envelope `export()` uses, but the previous output files carried no
    audio track whatsoever, so there was never actually a way to judge
    lip-sync by watching a result with sound on. **Fixed in `f7d1ea1`**:
    reuses `addAudioTrack`/`copyAudioTrack` verbatim — the exact helpers
    `export()`'s own `embedAudio` branch already uses — to mux a
    verbatim copy of the project's narration track. Deliberately no
    music/sound-effect `AudioMixer` mixing (that's `export()`'s job);
    this stays a diagnostic tool. Not verified against a compiler or
    device from this environment.
  - **Text overlay "upper" slot sits directly over the head** rather than
    clearly above it, in the feature-check video — not clearly a bug
    (might be intentional layout), flagged rather than assumed either way.

- **Snow/star/rain resolution-scaling fix: implemented, NOT yet
  device-confirmed.** Follows up on the "Snow bug, root cause found, NOT
  YET FIXED" entry directly above. `computeStarPositions`/
  `computeSnowFlakes` (shared by Canvas and GLES) had flat 2f/3f pixel
  radii, invisible at real export resolution — tied both to `min(w, h)`
  now, matching how every other proportional size in this file already
  works (see `boneStrokeNormalized`/`jointRadiusNormalized` usage
  elsewhere). While in there, checked rain's stroke width per the
  earlier entry's own suggestion to do so — it had the same flat-constant
  bug, AND Canvas/GLES disagreed with each other on the value (2f vs 1f),
  an unrelated pre-existing mismatch, fixed alongside this since it's the
  same root cause. Fraction values chosen (0.003 stars, 0.005 snow,
  0.0018 rain) are a reasoned guess, not a confirmed size — needs an
  actual look on the next device check like everything else in this
  list, not assumed correct just because the logic is straightforward.
  Verified: full diff review, brace/paren balance check on both changed
  files (`RigRenderer.kt`, `GlesFigureFrame.kt`). NOT verified: compiler
  — GitHub Actions/the commit-status API wasn't reachable this session
  (rate limit exhausted on the shared sandbox IP) — or device.

- **Walk cycle: analytic foot-plant hip-bob for walk_a/walk_b —
  implemented, jog_a/jog_b deliberately excluded, NOT device-confirmed.**
  Implements the priority-list decision above ("foot-plant IK for
  walk_a/walk_b, scoped as a walk-cycle-specific analytic correction, not
  a general arbitrary-target IK solver"), after confirming via source
  read that the root (pelvis) really is vertically static except for
  explicit script `figureY` overrides — see `StickFigureRig.kt`'s own
  header comment — so the hip stays dead-still while walk_a/walk_b's
  hand-authored leg angles scissor beneath it.

  Derivation: computed FK foot positions for walk_a/walk_b directly from
  `StickFigureRig.BONES`'/`BUILT_IN_POSES`' actual angle data (Python,
  not eyeballed) to find each pose's stance (planted) foot depth. The two
  depths differ (walk_a's stance foot: 0.19589 normalized units; walk_b's:
  0.23861) — the hand-authored poses aren't a perfect mirror of each
  other, confirmed by checking: bone *defaults* for the two legs mirror
  exactly (100° = 180-80°), but walk_a's own per-leg pose deltas don't
  mirror walk_b's the same way (e.g. 32° vs -28°) — likely intentional,
  for a less robotic-looking gait, not a bug. Target ground Y is the
  midpoint (0.21725), so a full walk_a<->walk_b cycle has zero net
  vertical drift.

  First implementation attempt (precompute each pose's offset from that
  midpoint, LERP the two offsets across the transition using the same
  eased progress as joint angles) was verified numerically in Python
  before being kept — and failed the check: it's exact at the two
  endpoints but drifts up to 0.06 normalized units (~65px at 1920x1088)
  at the transition's midpoint, because both legs pass through a more-
  extended, double-support-like configuration there that neither
  endpoint's precomputed offset accounts for. Rejected; not shipped.

  Second (implemented) version computes the correction fresh every frame
  from the CURRENTLY blended leg angles — `target - liveStanceDepth`,
  where `liveStanceDepth` is a small 2-bone FK calc done inline in
  `PlaybackEngine.resolveBaseAngles` (not reusing
  `RigRenderer.computeFkMatrices`, which is Android-`Matrix`-based —
  `PlaybackEngine` has no Android Graphics dependency today and this
  didn't seem like the place to introduce one for two sines). Verified
  numerically: zero drift at every sampled point across the transition,
  not just the endpoints, by construction.

  Applied the same technique to jog_a/jog_b before deciding to ship it —
  and rejected it. jog's own angle data needs the hip to swing up to
  0.18 normalized units (~196px at 1920x1088) at the transition's
  midpoint to keep the foot exactly planted, because jog's mid-blend
  passes through an even more exaggerated double-support-like
  configuration than walk's. That's worse, as a visual hip excursion,
  than the dead-still-hip bug it would be fixing — a pose-authoring
  problem (jog_a/jog_b would need a real mid-stride keyframe, not just
  this technique applied more broadly), not something this fix should
  paper over unverified. jog_a/jog_b keep today's existing (uncorrected)
  behavior; this doesn't touch them.

  Gated on `{fromPoseId, toPoseId} == {"walk_a","walk_b"}` (order-
  independent, via `Set` equality) — required threading `fromPoseId`/
  `toPoseId` through `TimelineCompiler`'s `BakedKeyframe` (previously
  baked straight to angle arrays with no retained pose identity).
  Gating on BOTH ends being walk_a/walk_b, rather than either end, means
  a transition into/out of a walk sequence just holds the correction at
  0f rather than live-correcting partway through an unrelated pose's own
  leg geometry — accepts a small, localized pop at walk-sequence entry/
  exit (correction jumps from 0 to walk_a's or walk_b's own live value
  at that boundary) as a real but bounded, disclosed limitation, rather
  than trying to eliminate it and risking a worse, less-understood
  artifact elsewhere. Root X is untouched — walk_a/walk_b remain
  walking-in-place, not translating across the canvas; that's a separate,
  bigger design question, out of scope here.

  Touches 6 files: `StickFigureRig.kt` (new `WALK_STANCE_TARGET_Y_NORMALIZED`
  + `WALK_POSE_PAIR` constants), `TimelineCompiler.kt` (`fromPoseId`/
  `toPoseId` on `BakedKeyframe`), `PlaybackEngine.kt` (new
  `currentHipBobOffset` field + the live FK calc), `RigRenderer.kt` (new
  `hipBobNormalized` param on `draw()`, applied to `rootY`),
  `VideoExporter.kt` (threaded at both the real Canvas `export()` call
  and the GLES smoke test's separate root computation), `AnimationSurfaceView.kt`
  (threaded at the live-preview `draw()` call). Deliberately did NOT touch
  `AnimationSurfaceView.kt`'s OTHER, separate `rootX`/`rootY` computation
  (the pose-editor hit-test/drag path, `worldEndpoints`) — that's for
  editing a single static pose, not playing an animated sequence, and a
  mysteriously-shifting root while someone's trying to drag a bone into
  place would be actively confusing, not a fix.

  Verified: full diff review; brace/paren balance on all 6 files (one
  file, `PlaybackEngine.kt`, shows a 1-off count from a PRE-EXISTING
  `(last, current]` half-open-interval comment elsewhere in the file —
  confirmed unrelated by isolating just the added lines, which balance
  exactly); confirmed only one `BakedKeyframe(` construction site and one
  `draw()` signature exist, so nothing was missed; confirmed the FK math
  numerically in Python before writing the Kotlin, twice (rejecting the
  first design, verifying the second). NOT verified: compiler (same
  GitHub Actions rate-limit situation as the snow/rain entry above) or
  device — this is a bigger, more central change than snow/rain (touches
  core playback/timeline/render code, not an isolated atmosphere effect)
  and needs a real look before trusting it, not just because the logic
  checks out on paper.

- **Background shapes: room + beach — implemented, NOT device-confirmed.**
  Answers the standing "expanded procedural background shape vocabulary"
  question that had been open for several sessions with no decision
  either way. Scoped to 2 new shapes, not an open-ended set — same
  reasoning as jog being excluded above: better to ship something small
  and checkable than something broad and unverifiable.

  Both reuse ONLY existing geometry primitives (`RectGeom`, `OvalGeometry`,
  and `TreeGeom` itself for beach's umbrellas) rather than introducing a
  new shape type — deliberately, since a new primitive would need its own
  from-scratch Canvas+GLES draw-command parity work with no way to verify
  it renders identically on both paths without a device. `room` is 3
  furniture-silhouette rects at the floor line (same "sits at horizonPx"
  composition as `computeCityBuildings`, just shorter/wider proportions
  and only 3 of them so they read as discrete pieces). `beach` is a fixed
  sun circle + 3 umbrella silhouettes built from `TreeGeom`'s own
  canopy+pole shape — tried an elliptical (flatter/wider) umbrella canopy
  first using `OvalGeometry.halfHeight`, then actually checked
  `drawSceneShape`'s Canvas code and GLES's `SceneDrawCommand.Circle` and
  found both only ever read `halfWidth` for a tree canopy — `halfHeight`
  is silently ignored by both, so the ellipse attempt would've rendered
  as a plain circle regardless. Reused the plain-circle version instead
  of the dead code that would've resulted.

  Numerically verified in Python (bounds-checked, not eyeballed) across
  landscape/portrait/ultrawide/square and horizon fractions 0.3-0.9
  before writing the Kotlin: first pass had umbrella canopy radius scaled
  off `horizonPx` (matching how city/tree *height* scales), which
  overflowed canvas width in portrait mode at a low horizon line, since
  `horizonPx` is based on `h` and can exceed `w` there. Fixed by scaling
  off `min(w, h)` instead — a horizontally-relevant size must never be
  derived from a quantity that can be dominated by the vertical
  dimension. Room furniture's per-piece width/height/position are literal
  hand-placed fractions (no natural repeating-pattern formula the way
  city's skyline has), checked the same way for overlap and on-canvas
  bounds across the same sweep.

  Touches: `Scene.kt` (new `ROOM`/`BEACH` constants), `ScriptValidator.kt`
  (added to `VALID_SCENE_SHAPE`), `RigRenderer.kt` (`computeRoomFurniture`,
  `computeBeachElements`, `BeachGeom`, both Canvas draw cases),
  `GlesFigureFrame.kt` (matching GLES draw cases), `system_prompt.txt` AND
  its byte-identical copy in `PROMPT_CONSIDERATIONS.md` (both updated
  identically, confirmed via diff after editing — the AI needs to know
  these values exist or it will never generate them, same as any other
  valid enum value).

  Verified: full diff review; brace/paren balance on all 4 touched Kotlin
  files; confirmed no other consumer of `SceneShape`'s internal `ALL` set
  needed updating; the geometry bounds-checking above. NOT verified:
  compiler (same rate-limit situation as everything else this session) or
  device — entirely new visual content, so this needs eyes on it more
  than any of today's other fixes, not less.

  **Also updated `AnimScript.DEMO`** to exercise this plus everything else
  outstanding from today (walk cycle, snow/star/rain sizing, GLES audio
  is smoke-test-only so NOT covered by this general export) in the one
  video the next device check will actually look at — new `room` (255s),
  `beach`+`stars` (258s) events inserted into the existing combo-test
  window between the two `stressCycle` batches, resetting cleanly back to
  `mountains`+`snow` before batch 2. This pushed batch 2's start from
  258.0s to 264.0s (a fixed literal in three places — the `stressCycle`
  call itself, its matching `stressCycleBlinks` call, and the boundary-
  math comment above the combo test — all three updated together, checked
  for any other stale `258.0` reference via grep after editing, found
  none). Total runtime grows by ~6s (~8:05 instead of ~7:59).

- **First real device video review of today's session's work: eye/mouth
  rotation, walk cycle, snow/star sizing, room/beach all CONFIRMED on
  screen; mouth position pushed further up (0.36 -> 0.24).** Reviewed
  `test_gles_test_1788007871315.mp4` (real Canvas `export()`, 1088x1920
  portrait, 486.5s video / 72.5s test narration audio) via `ffmpeg` frame
  extraction + pixel analysis, not eyeballing — same discipline as the
  "feature-check script + device video review" entry above.

  Confirmed working via pixel measurement, not just visual impression:
  - **Walk cycle hip-bob**: head-top Y measured at 537px (t=18.0s) vs
    510px (t=18.4s) — a real 27px vertical shift between two points in
    the same walk cycle. The hip is not dead-still; the fix is doing
    what it was built to do.
  - **Snow/stars**: both clearly visible as distinct dots in the actual
    export, not the "barely-visible specks" the original bug report
    described. Confirms the resolution-scaling fix, not just the source
    read that motivated it.
  - **Eyes**: both render as proper ovals in a non-rotated frontal frame
    (checked directly, pixel bbox measured). Did NOT get a clean
    confirmation on the ROTATED wave-pose frame specifically — only one
    eye was visible there, but the figure's raised arm crosses right
    through that part of the head in that exact pose, which is a
    plausible enough explanation on its own that this isn't being called
    a regression. Worth a dedicated look at an unoccluded rotated pose
    before fully closing this out.
  - **Room/beach**: both render as designed — furniture rects and
    umbrella circles visible, stars visible against beach's dark sky
    (that combination was this session's own choice, pairing beach with
    stars specifically to test both at once — beach alone, in a script
    that doesn't also set a night sky, would use whatever sky color that
    script picks, not always this dark).

  **New, minor, not fixed**: in both the room and beach frames, the
  MIDDLE furniture/umbrella piece sits almost exactly behind the
  character's own standing position and is mostly occluded by it. Not a
  bug — nothing renders incorrectly — just a wasted composition choice.
  `leftFractions`/`spacing` in `computeRoomFurniture`/
  `computeBeachElements` could shift that middle piece off-center. Left
  alone for now — noted here rather than fixed blind, since "would this
  look better" is exactly the kind of call that benefits from being
  bundled with other device-observed feedback rather than guessed at
  separately.

  **Mouth position — directly measured, then fixed.** Cropped and pixel-
  measured a frontal (non-rotated) frame precisely: at the existing 0.36
  anchor coefficient, the mouth's own bounding box sat 82% of the way
  down the visible head circle, its bottom edge only ~13px above the
  chin (head circle ~172px tall in that frame). Back-solved the head's
  actual `hy`/`ny` values from that measurement plus the eye anchor's own
  known coefficient (0.08, measured independently in the same frame) to
  get an exact pixel-to-coefficient mapping, rather than nudging by feel
  a second time. Landed on 0.24, targeting the mouth center at ~72% down
  — a real, visible correction (~17px up in that reference frame) without
  going as far as the 68%/0.19 alternative also computed. This is the
  math being exact about a chosen target, not the target itself being
  verified — "72% down looks right" is a judgment call this session made,
  not something Python confirmed. GLES needed no separate edit — it calls
  `RigRenderer.computeMouthGeometry` directly, same function, already
  shared.

  **Mouth amplitude/lip-sync — checked, inconclusive, not changed.**
  Tried to independently verify audio-amplitude-to-mouth-openness
  correlation: measured mouth pixel height at a quiet audio moment (RMS
  ~8.3k) vs. a loud one (~17.5k) 0.3s apart in a matched frontal pose —
  35px vs 41px, only a 1.17x ratio, well under the ~2x the openness
  formula's own range implies. But a separate side-by-side (closed vs.
  clearly open mouth, different frames) showed the full range clearly
  does get used elsewhere in this same clip, which weighs against "the
  lip-sync is broken" as the explanation. More likely this session's own
  naive 0.1s-window RMS proxy doesn't line up closely enough with
  `EnvelopeStore`'s actual extraction to make a fair two-point
  comparison — not verified either way, not confident enough to act on.
  Flagged rather than acted on; worth deciding by ear on playback rather
  than from this proxy measurement.

  NOT verified: compiler (same rate-limit situation as all session) —
  device confirmation IS what this whole entry is, for the parts of
  today's work a video could actually confirm, but the mouth position
  change itself is new since this video was recorded and hasn't been
  seen rendered yet.

- **DEMO shortened for fast iteration (~8min -> ~104s); caught a real
  orphaned-overlay bug in the process, plus fixed a pre-existing stale
  doc comment unrelated to this session.** `stressCycle`'s repeat count
  dropped from 7 to 1 per batch (both call sites) — this iteration is
  about confirming specific recent fixes, not the long-duration thermal/
  memory testing that repeat count exists for; bump it back up before
  relying on this for an actual stress run, nothing else about the
  mechanism changed. Added a "lazy"-pose hold (55s) for a clean, arm-
  unoccluded rotation check — the wave pose's raised arm crosses the
  head, which made the previous device video's single-eye observation
  ambiguous (rotation bug vs. arm occlusion, couldn't tell which).
  "lazy" has real torso+head rotation (22°/-14°) with its most-raised arm
  at only 28°, nowhere near the head.

  Retiming the tail (stressCycle batch 1 end moved from ~246s to ~54s)
  orphaned two `OverlayLayer`s that had hardcoded absolute timestamps
  tied to the OLD schedule: `combo_glow_zoom_test` (was 248.5-253.5s,
  meant to overlap the gradient+camera combo event) and
  `shape_glow_reprise` (was fixed at 300s). Neither is touched by editing
  the `events` list — `overlayLayers` is a separate list with its own
  independent absolute timestamps, easy to miss. Caught by grepping every
  `startSec =` in the file after the retime, not assumed clean. Retimed
  both to land inside the new schedule (58.5-62.5s overlapping the
  retimed combo event; 92-96s inside the now-much-earlier final
  `stressCycle` batch).

  Separately, found the class-level doc comment above `DEMO` was ALREADY
  describing content that didn't match the real event list — a "248-255s"
  window and a glow overlay timing that had drifted stale independent of
  and predating this session's own shortening (unclear which earlier
  change caused the drift; not investigated further, just fixed).
  Rewritten to describe what's actually there now, with an explicit note
  not to assume it'll stay accurate forever either — the mechanism for
  catching this (grep every `startSec`, cross-check against what the
  prose claims) is worth repeating next time this file gets touched, not
  just this once.

  Verified: full diff review; brace/paren balance; grepped for every
  `startSec =` in the file post-edit to confirm no other overlay was
  similarly orphaned; grepped for stale "8-minute"/old-timestamp mentions
  across the whole file, not just the section directly edited. NOT
  verified: compiler or device — this is script/data changes, not new
  rendering code, so the risk profile is different (a bad timestamp is a
  content bug, not a crash), but still unverified until it's actually run.

- **Second device video review: mouth 0.24 overlapped the eyes, reverted
  to 0.36; rotation fix now cleanly confirmed (no more ambiguity);
  discovered both review videos are the GLES smoke test, not the real
  Canvas export.** Reviewed `new_gles_test_1788027194118.mp4` the same
  way as the first (`ffmpeg` extraction + pixel measurement).

  **Mouth 0.24 was a real overcorrection.** Cropped/zoomed the head:
  eyes and mouth had merged into one connected blob, no gap at all.
  Measured precisely and found a genuine geometric constraint, not just
  a bad number: between the eyes' own bottom edge and the chin there's
  only ~47px of room at this head size, and the mouth needs ~37px of
  that just for its own height at a fairly open (not even fully-open)
  moment — leaving ~10px of slack to position it in at all. 0.36 turned
  out to sit almost exactly in the middle of that 10px window (+5px
  clear of eyes, +5px clear of chin) — it was already close to the best
  available position given the mouth's current max size, not actually
  the source of whatever read as "too low." Reverted to 0.36. Going
  meaningfully higher isn't safe without also shrinking the mouth's max
  height (`hFrac`) or the eyes — flagged as a real option, not acted on
  unilaterally a third time without it being asked for.

  **Rotation fix: no longer ambiguous.** The new `lazy`-pose check (added
  specifically for this) showed both eyes as clean, well-formed ovals
  under real head rotation, arms nowhere near the head. Combined with the
  first video's frontal-frame confirmation, this closes out the eye-
  rotation fix — no longer resting on an "the arm probably explains it"
  assumption.

  **Room/beach/walk cycle/snow**: all re-confirmed unaffected by the
  demo-shortening retime — walk cycle head-Y measured 537->510px, same
  27px shift as the first video, exact same timestamps.

  **Solved the video-length mystery**: the file was 291s, not the ~104s
  the retimed script should produce. Not a script bug — checked
  `exportGlesSmokeTest`'s signature and found `durationSec` is an
  independently-configured parameter (default 3f), unrelated to script
  content length entirely. Once the script's own ~103s of content ends,
  the export just holds the last pose while atmosphere (snow) keeps
  animating on raw elapsed time — confirmed by sampling frames well past
  103s and seeing the same held pose with visibly-different, still-
  falling snow. Spot-checked near the very end (288s) too — stable, no
  degradation.

  **Also newly noticed**: both this and the previous review video have
  filenames ending `_gles_test`, and `VideoExporter.exportGlesSmokeTest`
  is confirmed (by reading its own filename-construction line) to be
  the source of that exact suffix. Everything confirmed on-device this
  entire session has been through the GLES smoke-test render path
  specifically, not the real Canvas `export()` button. The underlying
  fixes are in shared compute functions both paths call, so this is
  still real confirmation of the logic — just worth being precise that
  it hasn't been seen through the actual production export path yet,
  which still isn't wired to GLES at all regardless.

- **Mouth back to 0.24; eyes moved up instead (eyeVerticalOffsetNormalized
  0.08 -> -0.03) — reframes the previous entry's conclusion.** Direct
  feedback: the 0.24 mouth position was correct, and the eyes/mouth
  overlap it exposed should be fixed by moving the eyes, not reverting
  the mouth a second time. The ~10px-of-total-slack constraint found
  previously was real, but the conclusion drawn from it — "0.36 is
  already near-optimal" — assumed the mouth was the side that had to
  move; it wasn't.

  Recomputed properly rather than re-guessing. Along the way, corrected
  an error in the previous session's own model: `r` (head radius) had
  been estimated from pixel measurement (~86px) instead of read from
  source, which is off from the real value — `headScaleMultiplier`
  defaults to 1.5, not 1.0 as assumed, giving `r = 0.048 * 1088 * 1.5 =
  78.3px`. This didn't invalidate the earlier clearance conclusion
  (that was built from empirically *measured* pixel positions, not from
  a theoretical `r`), but it mattered for computing the true worst case
  going forward: WIDE mouth shape at 100% amplitude gives half-height
  21.9px (`0.28 * 78.3`), the largest the mouth can ever get.

  Solved for the eye coefficient that clears that theoretical worst case
  by a small margin, then checked it against the empirically-observed
  real narration moment too (half-height 18.5px, from the previous
  video): -0.03 gives +0.2px clearance at the theoretical extreme
  (effectively zero-overlap even there) and +3.6px at the real observed
  case — versus the old 0.08's -11 to -15px of actual overlap in both
  checks. Negative is intentional: it places the eye anchor slightly
  toward the head tip from the head's own center, not toward the neck.

  Caught and fixed a real, separate bug this surfaced: `EditorScreen.kt`'s
  manual slider for this same field has a `0.0f..0.3f` range, which
  would have clamped a new project's own -0.03 default the moment anyone
  touched the slider. Extended to `-0.1f..0.3f`. Grepped for every other
  consumer of `eyeVerticalOffsetNormalized` to confirm nothing else
  reads it in a way that assumes non-negative.

  Verified: full diff review; brace balance (also found and confirmed
  PRE-EXISTING, not introduced, paren/bracket count drift in
  `EditorScreen.kt` — same false-positive pattern as `PlaybackEngine.kt`
  earlier this session, not chased down to its source this time since it
  provably isn't from this edit). NOT verified: compiler or device —
  this is the third mouth/eye positioning pass this session; genuinely
  want eyes on this before treating it as settled, more than any of the
  first two attempts.

- **Room/beach: repositioned furniture/umbrellas off the character's
  standing zone (previously noted as minor, fixed now); audited the
  whole DEMO script for landscape/portrait safety ahead of testing both
  orientations for the first time.** The middle piece in each was almost
  exactly behind `rootAnchorX`'s default 0.5, mostly hidden — room's
  `leftFractions` moved from `[0.08,0.42,0.62]` to `[0.03,0.22,0.72]`,
  beach's umbrellas switched from even `w/count` spacing (which put one
  exactly at x=0.5 by construction) to explicit positions
  `[0.10,0.25,0.85]`. Verified in Python, same landscape/portrait/
  ultrawide/square/horizon-fraction sweep as the original bounds check,
  that no piece's center now falls in the character's rough 0.30-0.62
  occupied band.

  Separately, audited the ENTIRE `DEMO` script (not just the code this
  session touched) for anything that could behave differently in
  landscape vs. portrait — grepped every `x`/`y`/`width`/`height`/
  `radius`/`figureX`/`figureY`/`cameraPan*`/`cameraZoom`/`horizonY`
  literal in the file for anything above 3.0 (a proxy for "looks like a
  raw pixel value, not a normalized fraction or a zoom multiplier around
  1.0"). Found nothing — the whole script is fraction-based throughout,
  consistent with how `OverlayLayer`'s own fields are typed (`x`/`y`
  default `0.5f`, not pixel-scale). No script CONTENT changes needed for
  orientation-safety specifically; this was a verification pass, not a
  rewrite. The only actual code change this round is the reposition
  above, which isn't orientation-specific either — it fixes the same
  overlap in every aspect ratio.

  Verified: full diff review; brace/paren balance on `RigRenderer.kt`;
  the geometry re-check in Python; the file-wide literal-value grep. NOT
  verified: compiler or device — landscape specifically has never been
  rendered and checked this session; everything confirmed so far has
  been portrait only.

- **Full pose-library audit (all 23 built-in poses) — one real fix found
  (point_up), everything else checked and cleared; DEMO extended with
  left/right/all caption-position tests, first time testing landscape
  alongside portrait.**

  Audit method, not eyeballing: (1) grepped every bone-id key used across
  every pose against the real bone IDs in `BONES` — zero typos, every
  key matches. (2) Computed actual elbow-bend angle (lower-arm absolute
  angle minus upper-arm absolute angle) for every pose with both arm
  segments set, rather than trusting the raw delta numbers looked
  reasonable — found `point_up`'s forearm bent 28° relative to the upper
  arm, an outlier against `point_right`/`point_left`'s own consistent
  +/-5° near-straight style for the same family of "pointing" gesture.
  Fixed `point_up`'s `lower_arm_r` delta from 18 to -5, giving it the
  same +5° bend point_right has (computed exactly, not approximated).
  (3) Computed foot/knee FK positions for `jump` and `sit` — the two
  poses with the largest leg deltas not already checked for the walk-
  cycle work — confirmed no self-intersection or inverted-looking
  geometry, and confirmed both mirror correctly (r/l are exact x-axis
  negations). Poses with real but small one-sided arm/leg deltas (lazy,
  confused's left arm, tired/excited/celebrate's leg nudges) were left
  alone — checked they're intentionally asymmetric/subtle, not missing a
  counterpart that would look broken, the same test applied to
  `point_up`. `sit`'s arms staying at the default standing hang while
  seated is a real, if minor, opportunity (resting-on-knees would read
  more natural) — noted, not changed; wasn't broken, just not maximally
  polished, and this pass was about correctness over polish.

  `point_up` is already exercised inside `STRESS_CYCLE_TEMPLATE`
  (offset 3.0s per repeat) — no new dedicated event needed for the fix
  to actually show up in the next export.

  **Caption-position tests**: top/center/bottom (upper/center/lower
  slot) were already covered by existing text overlays, but never left/
  right horizontal placement, and never more than one caption visible at
  once. Added sequential LEFT (71-74s) and RIGHT (74-77s) tests, then
  all four positions simultaneously (78-82s, distinct short words —
  TOP/BOTTOM/SIDE/EDGE — so each is identifiable at a glance in one
  frame rather than needing to track which is which). Held over the
  existing 70.0s `stand_straight` reset's neutral pose; overlays resolve
  independently of the pose timeline, so no new pose event was needed,
  only the overlay entries themselves.

  First attempt used invented `enterStyle` values (`slide_from_left`/
  `slide_from_right`) that don't exist — checked `OverlayResolver`'s
  actual `animate()` function before trusting them and found the real
  set is `fade`/`pop`/`zoom`/`slideup`/`slidedown`/`none`, with an
  `else` branch that silently falls back to fade-like behavior for
  anything else. Not a compile error (the field is a plain `String`) —
  would have been a silent content bug, the captions just fading instead
  of sliding as intended, discovered only by someone actually watching
  closely enough to notice a claimed "slide" wasn't one. Fixed to `pop`
  before that happened.

  This pushed `stressCycle` batch 2's start from 73.0s to 84.0s to make
  room — grepped every `startSec =` in the file afterward (same
  discipline as the previous retime) and confirmed `shape_glow_reprise`
  (92-96s) still lands inside the new 84-113s batch-2 window without
  needing its own retime; only the comment above it needed updating to
  the new numbers.

  **First time testing landscape.** Confirmed last round that the whole
  script is fraction-based with no hardcoded pixel values, so no script
  changes were made specifically for orientation — this round's
  additions (point_up, captions) don't introduce any new pixel-based
  values either, checked the same way.

  Verified: full diff review; brace/paren balance on both files; grepped
  every `startSec` post-edit; grepped every `OverlayLayer` field name
  used against the real data class definition (not just the enterStyle
  mistake — checked all of them, since that mistake was found only by
  chance of double-checking one specific field, not a systematic pass at
  first). NOT verified: compiler or device — landscape especially, since
  it's never been rendered at all this session.

- **2026-10-10 — V2 campaign kickoff: decisions recorded (docs only; no
  code changed).**
  A multi-session implementation campaign starts from `eb6b0b3`; the
  annotated tag `pre-v2-baseline` is the rollback point. The brief is
  `docs/CAMPAIGN_BRIEF.md`; the living state is `IMPLEMENTATION_LOG.md`.
  John's decisions of 2026-10-09: (1) GLES becomes the default export
  renderer only if it works flawlessly — a chat cannot prove that, so it
  will ship as `AUTO` with an on-device eligibility check (WP1.3/WP1.6);
  (2) pushing to `main` is allowed (fast-forward only, a tag per phase)
  and the other remote branches are removed (WP0.1b; outcome in the log);
  (3) audio-reactive visuals are wanted, as an AI opt-in (WP3.7) — this
  overrides the rejection of "Amplitude-reactive background motion" in
  "Explicitly rejected", which is annotated, not deleted; (4) acting
  intensity defaults to `NORMAL`; (5) clarifying questions during the
  campaign only when absolutely necessary. Every new feature is
  classified Craft or Direction (see "AI drives the pipeline" below).
  Verification: BY-READING only; no code, compiler or device involved.
  Not device-confirmed.

- **2026-10-10 — WP0.3: legacy fixtures, baseline JSON capture and synthetic
  envelopes (test infrastructure only; no app code changed).**
  Seven scripts under `app/src/test/resources/fixtures/` (the brief asks for
  six; the seventh, `07_edge_cases`, pins graceful degradation, I4): minimal;
  all 23 poses, 6 expressions and 8 eases; camera, scene shapes,
  atmospheres, captions; overlays of every type with `screenSpace`, `anim`,
  parenting, physics and trails; sound-effect cues (built-in, project
  library, unknown, volume above 1.0, two cues on one `timeSec`); a
  10-minute dense script (254 events, 131 layers); and edge cases that
  trigger every `ScriptValidator` warning plus unknown JSON keys. They are
  generated by `tools/fixtures/gen_fixtures.py` (deterministic, schema-key
  checked) and use only baseline fields. Never edit them for V2 fields: add
  new fixtures instead (I1).
  `fixtures/legacy_json/` holds the baseline serialization of
  `AppearanceSettings`, `ExportSettings`, `BackgroundMusicSettings` and a
  `ProjectDef`, captured by CI at `3b74f13` through a throwaway test
  (removed afterwards) and a new `CAPTURE|name|payload` channel in
  `.github/scripts/ci_report.py`. The sandbox cannot download artifacts but
  can read the check run, so tests publish data by printing `CAPTURE|` lines.
  Rejected: writing the legacy JSON by hand from the Kotlin source (would not
  prove "exactly as serialized"); reading CI artifacts (unreachable here);
  hand-maintaining the 53 KB dense script.
  Tests (25 in total after this WP): `FixtureParseTest` (every fixture parses
  through `AppJson.storage`, the call `MainViewModel` uses; coverage per
  fixture; validator wording derived by reading `ScriptValidator`),
  `LegacyJsonTest` (legacy JSON decodes to equal objects, from `{}` and with
  unknown keys: I12), `TestEnvelopesTest` (deterministic silence,
  speech-like and noisy envelopes at 30 fps for WP0.4; xorshift32, no
  clock). `ProjectDef.id` and `lastModifiedMs` default to a random UUID and
  the clock, so fixtures and tests always set them.
  Classification (A4): test infrastructure; neither Craft nor Direction.
  Verification: VERIFIED-BY-CI (run 38070446289 on `32b42ce`: build success,
  25 tests passed; capture run 38057935110 on `3b74f13`). Not
  device-confirmed.

- **2026-10-11 — WP0.4: golden snapshots of the shared engine and engine
  property tests (test infrastructure only; no app code changed).**
  `PlaybackEngine`, `TimelineCompiler`, `OverlayResolver`, `EasingMath` and
  `StickFigureRig` have no Android dependency, so they run on the JVM
  unchanged; no pure core had to be extracted. `EngineHarness` wires them like
  `VideoExporter` and drives them with `seekToWithAmplitude`.
  `GoldenSnapshot` writes, per fixture: validator warnings; a summary of the
  baked keyframes; caption and sound-effect cues; and 11 to 27 checkpoints
  (start, mid-transition and settled times of up to seven keyframes, plus six
  evenly spaced times) with joint angles, mouth, expression, eye openness,
  camera, figure overrides, scene, caption and the resolved overlays, rounded
  to 1e-4, using the synthetic speech envelope. Amplitude smoothing makes
  `seekToWithAmplitude` stateful, so every checkpoint replays 15 frames first,
  as an export would. The goldens are `app/src/test/resources/golden/` (7
  files, 200 KB), generated from the unchanged baseline engine and reviewed.
  `GoldenTest` always writes `app/build/golden-actual/` (CI uploads it as
  artifact `golden-actual`), compares at tolerance 1e-3 (decimal numbers
  numerically, everything else exactly), passes with a warning when a golden
  is missing, and prints the new text as `CAPTURE|golden:...` lines when a
  golden is missing or differs. For an intended change: regenerate, justify it
  here, never loosen the tolerance. A mutation check (the shake decay constant
  changed in a scratch copy) made the goldens fail as intended.
  Property tests (`EngineInvariantTest`): deterministic snapshots; no NaN or
  infinity on every frame of every fixture; seek independent of earlier seeks;
  cues and captions sorted and every cue fires once, in order; live playback
  equals seek within 1e-4 once an event has settled.
  Baseline findings, recorded and not fixed here: (1) during a transition the
  live path (`tick`: the named ease plus Euler spring smoothing, stiffness 320
  and damping 32, event spring parameters ignored) and the export path
  (`seekToWithAmplitude`: with the default `easeAllWithSpring = true` every
  non-rigid ease is replaced by `springAnalytical`, although the setting's own
  comment says the spring is layered on top of the ease) differ: B1's spring
  parity, owned by WP0.5; (2) a sound-effect cue at exactly `timeSec` 0 never
  fires in live ticking (`cue.timeSec > lastCueScanTimeSec`).
  Not covered: renderer output (Canvas and GLES pixels), `applyParenting`
  (needs bone anchors from the renderers' FK), custom project poses, real
  mouth shapes (zero-crossing based), idle fidget (default off), non-default
  `AmplitudeSettings`, audio mixing and MediaCodec.
  Also added `tools/localjvm`: a standalone Kotlin 2.0.21 compiler fetched
  from GitHub releases compiles the pure `engine/` and `data/` sources and the
  JVM tests with stubs for `@Serializable`, `android.util.Log`, `MouthShape`
  and JUnit, and runs them in about a minute. This replaces "CI is the only
  compiler" for pure code; Android-dependent code still compiles only in CI.
  Classification (A4): test infrastructure; neither Craft nor Direction.
  Verification: VERIFIED-BY-CI (run 38121349244 on `4072847`: build success,
  42 tests passed, goldens compared on Gradle with the real parser; locally 32
  tests via `tools/localjvm`). Not device-confirmed.

- **2026-10-11 — WP0.5: triage of the reported findings, spring parity and
  small fixes (Phase 0 closes).**
  Every item of the verify-first list was re-checked against HEAD and has an
  outcome. Fixed (pure code with local and CI tests, Android code compiled by
  CI only, none device-tested):
  - *Spring parity (B1), `2251960`.* `PlaybackEngine.tick` now resolves
    transitions with the same analytic evaluation as seek and export, so the
    preview shows what the export contains (before, the preview chased the
    eased value with a fixed stiffness 320 / damping 32 spring and ignored the
    event's own parameters: up to about 100 degrees apart mid-transition in
    the fixtures). The old chase survives only as a transient after a hot
    reload while playing (`loadTimeline(snapToCurrentTime = false)`), ending
    when converged; seek, reset and a snapping reload clear it. Direction
    chosen: the live path follows the export, because the export is the
    artefact people publish and the goldens pin it (unchanged). `SpringParityTest`
    (5 tests): live equals seek at every frame of every fixture, also with
    amplitude motion against the export loop, for six eases x six spring
    settings x overlapping or not x `easeAllWithSpring` on and off x 30 and 60
    fps ticks; the event's spring parameters change the live angles; a hot
    reload eases and then matches seek. Four of the five fail on the previous
    engine.
  - *Sound-effect cue at exactly 0 s, `2afe780`* (a WP0.4 finding): live
    ticking scanned (last, now] from 0, so a cue at 0 never played in the
    preview although the export mixes it; now it fires once at the start and
    after a restart.
  - *`rigid` as an overlay enter/exit ease (R10), `cf28053`:* accepted by the
    validator; `EasingMath.ease("rigid", t)` is 1, so it snaps.
  - *Canvas exporter, `087976f`:* targets already built are released when a
    later one throws (and a half-built target releases itself); `queueFrame`
    checks the input buffer and fails with both sizes (`KEY_MAX_INPUT_SIZE` is
    deliberately not set: for encoders it is only a hint and cannot be
    verified without devices); `drainUntilEndOfStream` fails after 30 s
    without output; the GLES smoke test uses the project's bitrate.
  - *`AudioPlayer`, `9e3ff5c`:* a generation counter makes a late `prepare`
    release its own player instead of overwriting or leaking; the completion
    listener is stored and applied when the player exists (nothing calls it
    today). *`AmplitudeAnalyzer`, `e6217ce`:* honours cancellation (rethrown,
    not turned into an empty result) and fails after 30 to 60 s without
    progress. *GLES TEMPORARY mouth diagnostic removed, `7f33781`:* logging
    only, its premise superseded by the rotation fix recorded below in this
    file; the roughly 2 px GLES offset (R1) stays with the GLES work packages.
  Verified and deferred (nothing changed):
  - *Unknown pose drops the whole event:* CONFIRMED (fixture 07: 11 events,
    10 keyframes; its expression, zoom and caption are lost). WP2.5.
  - *Two events on one `timeSec`:* CONFIRMED (fixture 05 at 13.5 s: the first
    pose is never visible, an instant 130 degree jump). WP2.5 (design).
  - *Overlapping transitions pop:* CONFIRMED only off the defaults. Largest
    bone jump when a second event starts 0.3 s into a 0.8 s transition: 0.001
    degrees with the default spring, 8.3 with a soft spring (60/6), 81 with
    `linear` and 103 with `ease_in_out` when `easeAllWithSpring` is off. The
    next transition starts from the previous target, not the current pose.
    Phase 2 (blend from the current pose).
  - *`springAnalytical` clamp discontinuity:* CONFIRMED for damping ratios
    below about 0.15: the value at t = 1 jumps (0.944 to 1.0 for 280/2, 1.116
    to 1.0 for 60/1) and the 1.5 clamp is reached; the default 280/28 peaks at
    1.008. Changing it changes exports of such scripts: Phase 2.
  - *Camera-shake aliasing:* CONFIRMED by arithmetic: `sin(137.5 t)` is 21.9
    Hz, above the 15 Hz Nyquist limit at 30 fps, and `cos(93.7 t)` is 14.9 Hz.
    Changing it changes every shaken export (I1); Phase 2 camera work.
  - *Fixed dt in amplitude motion:* CONFIRMED and wider than reported:
    `applyAmplitudeMotion` ignores its `dt` and smooths once per call, so the
    preview (render rate) and a 60 fps export smooth twice as fast per second as
    a 30 fps export. Planned fix: `1 - factor^(dt * 30)` with the real frame
    step passed by the exporter; goldens (30 fps) would not change. WP1.x,
    with the exporter work.
  Not a defect: *`copyAudioTrack` reusing one buffer* is the canonical
  extractor-to-muxer loop (`writeSampleData` copies synchronously). *GLES
  `figureAlpha`* is applied to all five command types; what differs is that
  Canvas composites the figure as one layer while GLES multiplies each
  primitive's alpha, so overlaps look different at partial opacity.
  Older open items, both ALREADY FIXED at HEAD: landscape zoom clamp (`3fddab3`;
  the 9:16 anchoring is in `RigRenderer`, `GlesFigureFrame`,
  `AnimationSurfaceView` and `VideoExporter`) and the DEMO ground line
  (`d04c069`; `AnimScript.DEMO` sets `showGroundLine = false` at the scene
  change).
  Classification (A4): bug fixes and parity (Craft-neutral, I1 kept: goldens
  unchanged). Verification: VERIFIED-BY-CI (run 38171565298 on `7f33781`: build
  success, 48 tests, 15 Kotlin warnings as before); pure code also run locally.
  Not device-confirmed.

- **2026-10-11 — WP1.1: shared export audio (`ExportAudioPlan` and `ExportAudio`).**
  The spec's `ExportAudio.kt` is split in two so the decisions run on the JVM:
  `ExportAudioPlan` (pure; 10 tests, also run by `tools/localjvm`) and
  `ExportAudio` (MediaCodec and MediaMuxer glue, compiled by CI only).
  `decideMode(embedAudio, hasNarration, hasMusic, sfxTriggerCount)` returns
  `NONE`, `PASSTHROUGH` or `MIX` exactly as the Canvas export always chose
  (mix when there is music or at least one resolvable cue, else copy the
  narration). `resolveCues` maps script cues to library clips (volume = clip
  volume times the cue multiplier, still unclamped until WP1.2) and reports
  unknown ids once each with the number of skipped cues. `afterMixFailure` keeps
  the narration when there is one and names the reason; `afterNarrationFailure`
  and `totalSec` (the one export-length formula, `max(scriptEnd, audio) + 1 s`)
  complete it. `ExportAudio.prepare` builds the plan once per export;
  `PreparedAudio.addTrack(muxer)` and `write(muxer, trackIdx, maxDurationUs)`
  (which returns warnings) replace the inline mixer, `addAudioTrack` and
  `copyAudioTrack` code in `VideoExporter.export`. Narration-only exports add
  the same track format and copy the same samples, so they are unchanged.
  What used to disappear silently is now a warning on `ExportResult.warnings`
  (new, default empty), listed under "Heads-up" in the export panel: cues whose
  clip is not in the library, a failed mix (with the reason, falling back to the
  narration), an unreadable narration, a narration copy that stops part-way.
  The GLES smoke test keeps its own narration-only copy through
  `ExportAudio.addNarrationTrack` and `copyNarration`; WP1.3 moves it onto
  `prepare`. Not covered by tests: everything that touches MediaCodec,
  MediaExtractor or MediaMuxer, and the Compose warning block.
  Classification (A4): Direction-neutral plumbing; behaviour change only where
  something used to be dropped without a word. Verification: VERIFIED-BY-CI
  (run 38302108439 on `a2bc242`: build success, 58 tests, 15 Kotlin warnings as
  before; the report's one "compiler error" line is a Kotlin daemon start-up
  message during KSP, the build succeeded). Not device-confirmed.

- **2026-10-11 — WP1.2: AudioMixer hardening and the shared audio math
  (`AudioMath`).**
  Pure and unit-tested (`AudioMathTest`, 13 tests, also run by
  `tools/localjvm`): `effectiveSfxVolume(clip, multiplier)` (the product
  clamped to 0..1, NaN as 0) is now the one volume rule, used by the preview
  player (`SoundEffectPlayer`) and, through `ExportAudioPlan.resolveCues`, the
  mixer; `softLimit` and `limitToShort` are the identity up to 0.89 of full
  scale and a tanh shoulder with the same slope above it (monotonic,
  odd-symmetric, never leaving the 16-bit range); `pcmToShorts` and
  `PcmConverter` convert 16-bit, unsigned 8-bit and float PCM for any
  chunking of the input; `mixChunk` forms the narration, music and effect sum
  and limits it once (bit-identical to the old two-stage hard-clip mix for
  normal levels, tested against a reference); `NoProgressWatchdog` has an
  injectable clock.
  `AudioMixer` (MediaCodec plumbing, compiled by CI only): every decode and
  encode loop has a no-progress watchdog (5 s) and a cancellation check and the
  codecs are always released; `drain(blockForEos)` now really waits for the
  end-of-stream buffer instead of returning on the first empty poll; decoding
  follows the decoder's OUTPUT format (rate, channels, `KEY_PCM_ENCODING`)
  after `INFO_OUTPUT_FORMAT_CHANGED`; `buildMixedTrack` returns a `MixResult`
  whose warnings name every input that failed to decode (each effect file is
  decoded once per file, not once per cue); `ExportAudio.prepare` appends them,
  lets cancellation propagate and receives the export job's `isActive`; the
  stale class comment is rewritten.
  Deliberate behaviour changes: (1) a cue multiplier above 1 no longer makes
  the export louder than the preview; (2) a mix above 0.89 of full scale is
  shaped instead of hard-clipped (normal mixes are unchanged); (3) when no input
  decodes at all the mixer returns no track, where before it could encode a
  silent AAC track for a script that only had effect cues, and the fallback
  (narration, else no audio) comes with a warning; (4) HE-AAC, float and 8-bit
  decoder output no longer produces a wrong rate or garbage.
  Not covered by tests: all MediaCodec behaviour (watchdog timing, the
  end-of-stream wait, format changes, cancellation), on a device or at all.
  Follow-up: `AmplitudeAnalyzer` still assumes 16-bit decoder output and the
  input header's rate for its envelope; give it the same output-format handling
  when its tests exist.
  Classification (A4): bug fixes and parity; Direction-neutral. Verification:
  VERIFIED-BY-CI (run 38658374170 on `3fc1749`: build success, 72 tests, 15
  Kotlin warnings as before); pure code also run locally (62 tests). Not
  device-confirmed.

- **2026-10-16 — WP1.3: GLES as a real export backend, renderer `AUTO`.**
  Four steps, each pushed and CI-checked on its own. (a) Pure rules, unit-tested
  (`GlesEligibilityTest` 17, `ExportBackendPlanTest` 23, `ExportSettingsRendererTest`
  4, `ExportSettingsJsonTest` 4 on CI only; all but the last run by
  `tools/localjvm`): `GlesEligibility` (states `Eligible`, `Ineligible(reason)`,
  `Unknown`; the cache key; the stored text form, which reads damaged text as
  nothing; the crash-marker rule), `ExportBackendPlan` (how `AUTO | GLES | CANVAS`
  resolves; what a GLES failure does at each stage; the probe rule) and
  `EncoderPlan` (size alignment, bitrate clamping). `ExportSettings.renderer`
  (`"AUTO"` default, JSON only; the legacy blobs still decode, `LegacyJsonTest`
  unchanged). (b) Trails. (c) `GlesExporter`, `ExportRouter`,
  `GlesEligibilityStore`, the multi-surface renderer. (d) The view-model and the
  Renderer controls.
  Decisions:
  - *`AUTO` resolution.* GLES only when the stored verdict for this build is
    `Eligible`; `Unknown` and `Ineligible` use Canvas; `GLES` and `CANVAS` force.
    Only the full on-device check (WP1.6) can produce `Eligible`, and it does not
    exist yet, so in this version `AUTO` uses Canvas on every device. That is the
    conservative reading of the brief ("until then, or if the check fails, use
    Canvas") and the Renderer help line says it. "Re-run GLES check" resets the
    verdict and the crash marker and runs the encoder capability probe only; a
    failed probe is stored as `Ineligible(reason)`, a passed probe changes
    nothing (it is not a pass of the check).
  - *Where the verdict lives.* SharedPreferences (`GlesEligibilityStore`), not the
    per-project `ExportSettings` JSON: it is a fact about the phone, not a
    project (no Room change, I8). The brief's "app version code" is not enough:
    `versionCode` is 1 in `app/build.gradle.kts` (VERIFIED-BY-READING), so a new
    debug build would inherit an old verdict. The "app version" string is
    `versionCode.lastUpdateTime` and the key adds `Build.FINGERPRINT`; the pure
    function takes both as plain strings and length-prefixes them.
  - *Crash-loop guard.* The marker (the key) is written before a check and
    removed after it; found at launch for the current key it records
    `Ineligible("crashed")` with no automatic retry; a marker from another build is
    just removed; the record is written before the marker is cleared. Only the
    check sets the marker, not real exports: a process death during a ten-minute
    export is indistinguishable from the person closing the app, so a marker there
    would switch GLES off by mistake. A native crash inside a real GLES export is
    therefore not recorded (known limit). Nothing sets the marker in this version
    (WP1.6 will); the launch rule is wired and tested.
  - *Fallback.* Failures before the first two seconds of frames (probe, init, the
    first frames) are GLES's, so they store `Ineligible(reason)`; a later failure
    (a full disk, a thermal stop) does not. `AUTO` then runs the whole export again
    on Canvas and puts "GLES failed: reason; exported with Canvas" in the result's
    warnings (shown under Heads-up); a forced `GLES` reports the error and offers
    "Retry with Canvas" (one export, the stored setting untouched). The brief only
    names init and the first frames; later failures falling back too, without a
    verdict, is the conservative choice (the person still gets a video). Output-file
    and audio problems are not GLES failures and propagate unchanged.
  - *Dual aspect.* One EGL context, one `EGLSurface` per encoder input surface
    (`GlesFrameRenderer(List<Surface>)`, the single-surface constructor remains),
    `eglMakeCurrent` only when the target changes (`makeCurrentTarget`), programs
    and textures shared by the context, `drawFigureFrame(frame, ns, targetIndex)`.
    The timeline is resolved once per frame; the FK matrices and the
    `GlesFigureFrame` are built per target. Caches that depend on the canvas size:
    captions and overlay text were already keyed by it; the reference-text texture
    is now a small keyed map (4) and the glow FBO pair a map keyed by size (4),
    because alternating two sizes through a one-slot cache would reallocate two
    full-frame textures every frame. Rejected: two renderers (two contexts, two
    threads, duplicated resources), which the brief also rules out.
  - *Trails.* `TrailGeometry` (pure, `TrailGeometryTest` 5) holds the numbers
    (stroke 0.6 of the layer size, segment opacity from the oldest to 0.6 of the
    layer's, a segment under 0.5 px is a dot); `RigRenderer.drawGmsTrail` reads
    them with the same arithmetic as before (tested against the original
    expressions), and `GlesFigureFrame` emits the segments as ordinary round-capped
    line commands (a circle for a dot) drawn just before their layer in the behind,
    front and screen groups, like Canvas. Rejected: expanding trails into faded
    layer copies in the resolver; it would change what Canvas draws (I1) and the
    goldens, and the trail is not a layer, only a chain of segments. Both paths
    use the same antialiasing as their other lines; any pixel difference is
    R3-type, not a logic difference.
  - *Exporter.* `GlesExporter` (new file) mirrors the Canvas path: the same
    `totalSec`, sizes (`ExportSettings.dimensions`, aligned up to the encoder's
    alignment when it asks for more, with a note), the project's fps and bitrate
    (clamped into the encoder's reported range, with a note), 5 s keyframe
    interval, VBR when supported, `ExportAudio` (honours `embedAudio`), the same
    `OutputTarget`, progress (0.90 headroom) and ETA. Different on purpose:
    surface input, BT.601 limited colour tags, the encoder created by the name
    that was probed. The end-of-stream wait gives up after 30 s without output and
    checks cancellation on every poll; the whole clean-up runs under
    `NonCancellable`, which also fixes a leak in the old smoke test (a cancelled
    coroutine cannot enter `withContext`, so the GL thread was never shut down).
    `exportGlesSmokeTest` is now a wrapper over it (single aspect, `_gles_test`,
    label "GLES figure test"; cancellation is rethrown instead of becoming a
    failure); the two debug buttons stay in the export panel until WP1.6.
    `OutputTarget` and `computeEtaSec` became `internal` for this.
  - *Not done here.* The amplitude-smoothing frame step (WP0.5 follow-up) is NOT
    changed: it would change exports of old scripts at 24 and 60 fps, which I1
    does not allow without an exception John has not given (OPEN QUESTION in
    `IMPLEMENTATION_LOG.md`; both backends share the engine, so they agree with
    each other either way). The background quick check, its scheduling and the
    mutex against a concurrent export belong to WP1.6 with the check itself.
  Classification (A4): export engineering and parity, Direction-neutral; trails
  are a parity fix (the script already asked for them). Verification:
  VERIFIED-BY-CI (runs 38813259669 on `6f968ea`, 38842935619 on `bdc0a2c`,
  38887540933 on `ecd2416`, 38887866754 on `7daed4f`: build success, 125 tests, 15
  Kotlin warnings as before). NOT device-confirmed: everything that touches
  MediaCodec, EGL or the screen (the encoder probe, surface creation, the
  multi-surface renderer, the end-of-stream wait, cancellation, the trail drawing,
  the panel).

- **2026-10-16 — WP1.4: GLES parity fixes, one item at a time.**
  Each item is verified against HEAD first; only what is CONFIRMED is changed. Outcomes (R10 is
  WP3.5's): R6, R7, R8, R9, R11, R2/R5 and R3 CONFIRMED and fixed; R1 and R4 NOT CONFIRMED, no
  change (to be measured on a device by the WP1.6 self-test):
  - *R7, `screenSpace` with a parent: CONFIRMED* (VERIFIED-BY-READING: `ScriptValidator`
    never mentions `screenSpace`; `OverlayResolver` copied the layer's own flag whatever
    its parent; both renderers split world and screen groups on that flag, so a parented
    layer in the other group would drift from its parent under camera moves). Fix, in the
    resolver (I3): PARENTING WINS. The effective space is world for a layer attached to a
    known bone, the parent's effective space for a resolvable `parentLayer` (so it travels
    down a chain from its root), and the layer's own flag only when nothing is attached (an
    unknown bone, an unknown parent id and a cycle all leave it unparented). The brief's
    wording was "ignore `screenSpace` when a parent is set"; taken literally that would turn
    a child of a screen-space parent into a world-space one, which is exactly the drift,
    so the child takes the parent's space instead. The validator warns only where an
    explicit `screenSpace: true` is overridden (a valid `parentBone`, or a parent layer
    that is in world space); a child that agrees with, or inherits from, a screen-space
    parent is not reported.
  - *R8, keyed opacity vs the exit style: CONFIRMED* (`finalOpacity` takes the keyed value
    and drops the exit multiplier). Behaviour kept (`anim` wins). New warning when
    `anim` keys opacity, the last keyed opacity is above 0.01 and `exitStyle` is not
    `"none"`: the layer cuts out at `endSec`; the text says to key a final opacity of 0 and
    set `exitStyle` `"none"`. No warning when the author already fades out with keyframes.
  - *R9, a property omitted from a middle `anim` keyframe: CONFIRMED* (the target value
    came only from the next keyframe, so the property held flat and moved only in the last
    segment). Fix: standard per-property interpolation, as in CSS keyframes: between the
    nearest keyframes that define the property (the layer's own value counts at t = 0), over
    the span between them, eased by the ease of the keyframe the span starts at; the last
    defined value holds after the last defining keyframe. When the two keyframes around the
    progress both define the property the arithmetic is the old one (a test writes the old
    formula out and compares). This is an I1 exception the brief names (`anim` is a days-old
    feature); it changes only scripts that leave a property out of a middle keyframe.
  - Golden: only `04_overlays` changed, regenerated by `tools/localjvm`; the diff is exactly
    the warning count 10 to 11 with the new R8 warning for `t_anim` (it keys opacity and keeps
    the default exit fade), and `t_anim`'s rotation at the snapshot time, 0.0000 to 14.9893:
    its first keyframes omit `rotationDeg`, its first definition is at the clamped t = 1
    (the fixture's t values 1, 2 and 3 all clamp to 1), so rotation now runs from 0 to 15
    across the window instead of holding 0. All other fixtures are unchanged.
  - *R6, overlay text wrap width: CONFIRMED* (VERIFIED-BY-READING: `buildOverlayTextLayout`
    fixed the width at `canvasW * 0.92f` whatever the anchor or alignment and positions the
    block from the anchor, so left-aligned text at x = 0.1 spans 0.1 to 1.02 of the canvas and
    text centred at x = 0.2 spans -0.26 to 0.66). Fix: `TextLayoutMath.availableWidthPx`
    (pure): the room between the anchor and the edge minus the 4% margin the old 0.92
    implied (left: to the right edge; right: from the left edge; centred: twice the smaller
    distance), capped at 0.92 so anything unconstrained is exactly the old width (tested for
    many canvas sizes), floored at 0.25 of the canvas so an anchor at the edge does not shrink
    the text to nothing (it overflows, as before), and rounded down to a fiftieth of the
    canvas so a moving anchor does not rebuild a layout every frame (it reflows in at most 50
    steps). Both renderers already call the one builder, `RigRenderer.buildOverlayTextLayout`,
    which now takes the width; the Canvas layout cache and the GLES texture cache include it.
    The anchor is the layer's resolved x; camera zoom, rotation and scale are ignored.
    Text that already fitted renders as before (lines are aligned inside the box, which is
    anchored at its left, centre or right edge, so glyph positions do not depend on its width).
  - *R11, caption box height: CONFIRMED* (the only limit was the room above the bottom margin,
    and the shrink-then-truncate loop existed twice, in `RigRenderer.drawCaption` and
    `GlesFrameRenderer.ensureCaptionTexture`). One pure `CaptionFit` now holds that loop
    (tested equal to the old loop over a grid of canvas sizes, limits, line limits and
    lengths) and both renderers call it. New `AppearanceSettings.captionMaxHeightFraction`
    (default 0.5, JSON only): the whole box may use that share of the canvas height; 1 or more
    removes the cap and an invalid value means no cap, so captions cannot vanish. Normal
    one to three line captions are far below half the screen and render as before. The GLES
    caption texture key includes the new value.
  - *R2 and R5, zoomed, scaled and rotated text is soft on GLES: CONFIRMED* (VERIFIED-BY-READING:
    `ensureOverlayTextTexture` rasterized every text once at its unscaled size, and
    `drawOverlayTextDraw` snapped the quad to whole pixels only when `rotationDeg == 0 &&
    scale == 1`, where `scale` already includes the camera zoom, so anything else was a 1x
    bitmap resampled by the GPU, while Canvas re-renders the glyphs at the final size).
    Fix: `TextRasterScale` (pure) rounds the on-screen scale (layer scale times camera zoom)
    to the nearest quarter octave (0.25 to 4; exactly 1 at scale 1), and the bitmap is made by
    drawing the already-wrapped, unscaled layout under a canvas scale of that value (so
    wrapping stays identical to Canvas, as the Canvas path also scales a finished layout), at
    most about 9% from 1:1 with the screen. The texture key includes the scale, so a zoom
    animation makes only a handful of bitmaps per text (tested: at most 6 across a 1x to 2.5x
    zoom, at most 17 over the whole range; the cache cap of 200 is unchanged). A bitmap over
    4096 px on a side or 8 MP falls back to the old 1x bitmap. The pixel snap now applies to
    upright text whose scale equals its raster scale to within 0.1% (always the case at scale
    1, so unscaled text renders exactly as before), using the bitmap's pixel size for the quad.
  - *R4, landscape GLES mouth faint: NOT CONFIRMED, no code change.* Both renderers call the
    same `RigRenderer.computeMouthGeometry` with the same inputs (end and start points, head
    radius `0.048 * scale * headScaleMultiplier`, shape, openness, expression); everything is
    proportional to `scale`, which is `w` in portrait and `h * 9/16` in landscape for both
    backends, so the geometry is orientation-independent in normalized units and identical
    between backends by construction. A numeric model of the GLES oval shader (first-order
    SDF, smoothstep half-band of 1 px) against exact area coverage for thin ellipses
    (rx 10 and 12 px, ry 0.6 to 5 px, mouth-sized) gives the GLES shader MORE ink than exact
    coverage (ratio 1.01 to 1.42) and the same visible width, so the shader does not explain
    "20 px against 24 px, 40% less ink". The old measurement came from the smoke-test
    exporter that has since been replaced by `GlesExporter` (same inputs as Canvas). To
    reopen: measure mouth ink on frames from the new exporter in landscape (the WP1.6 self-test
    is the place).
  - *R1, GLES figure about 1.75 px higher: NOT CONFIRMED by reading, no code change.*
    VERIFIED-BY-READING: `toClipX` and `toClipY` map continuous pixel coordinates exactly
    (pixel-centre convention, y flipped, viewport equal to the canvas size), and the capsule,
    oval and circle quads and their local coordinates are built from the same pixel
    coordinates with no offset, so no vertical offset exists in the code. The element pattern
    (text 0, rect about 1, figure about 1.75, mouth about 1.9) is not explained by a shared
    transform. Hypotheses for the device measurement (the WP1.6 offset estimator): the AA
    band shape (shader smoothstep of 2 px against Canvas area coverage), vertical chroma siting
    of the hardware RGB to YUV conversion against the software NV12 conversion, and a
    threshold-based silhouette fit.
  - *R3, GLES polygons are not anti-aliased: CONFIRMED* (VERIFIED-BY-READING: `drawSolidTriangles`
    and `drawSolidFan` are plain hard-edged per-vertex-colour triangles and the EGL config
    requests no samples; lines, circles and ovals have their own analytic AA). Approach: an
    analytic edge fringe, not multisampled EGL (a recordable multisampled config is not
    guaranteed and a driver-specific failure, black or corrupted frames, could not be seen
    from here; the fringe is the same on every driver). `PolygonFringe` (pure): for every
    boundary edge of a triangle list or fan (an edge used by exactly one triangle, vertices
    matched to 1/64 px) it makes a one-pixel strip just outside the edge whose colour is the
    polygon's and whose alpha falls from the polygon's own to 0, plus a wedge at each corner
    where exactly two boundary edges meet and are not collinear, so the strips join. It is
    drawn right after the polygon with the existing alpha blending and the existing solid
    shader, for scene `Triangles` (mountains, hills, buildings) and overlay `Polygon`
    commands (triangle, star, ...), not for rects (canvas bands and pixel-aligned boxes). A
    pixel whose centre is d pixels outside an edge gets alpha 1 - d. Known costs, accepted:
    a polygon grows by about half a pixel on average (the ramp starts at the true edge
    instead of being centred on it; the brief's own R3 evidence is about missing blended
    pixels, not size), concave corners get a little double fringe, and where two different
    colours meet the fringe of the later one blends over the earlier, like an AA'd edge.
    `GlesFrameRenderer.POLYGON_ANTIALIAS` is the one-line switch. Tests: `PolygonFringeTest`
    (11: strip and wedge counts, shared and interior edges, winding independence, outer
    vertices outside the shape at the set width, colour and alpha, degenerate and broken
    input, vertex noise). NOT seen on a device: whether the edges look right, and whether the
    half-pixel growth is visible on thin shapes, are the first things to look at.
  - Tests: `OverlayParityRulesTest` (20), `TextLayoutMathTest` (9), `CaptionFitTest` (9),
    `TextRasterScaleTest` (9), `PolygonFringeTest` (11), all pure and run by
    `tools/localjvm`; `CaptionSettingsJsonTest` (3, CI only).
  - Prompt docs (I5), done in WP1.5: `system_prompt.txt` and its mirror in
    `PROMPT_CONSIDERATIONS.md` now say that parenting wins over `screenSpace` (a layer on a bone is
    in world space, a child of a screen-space layer is in screen space); keyed opacity replaces the
    exit fade (end with an opacity keyframe of 0 and set `exitStyle` `"none"`); and a property left
    out of a middle keyframe interpolates between the nearest keyframes that set it, from the base
    value at t = 0, holding after the last one (the old "carries forward unchanged" wording is gone,
    because it would now be wrong). The null-property comments on the `anim` keyframe fields were
    reworded to match. Verified with `cmp` of the block between the first two fences of
    `PROMPT_CONSIDERATIONS.md` and the asset (57,772 bytes).
- **GLES acceptance rules and the DSP behind them (WP1.6a: pure code, no Android glue yet).** `DiagnosticsDsp`
  measures a tone's amplitude with a Hann-windowed Goertzel (fraction of full scale); the level of a tone inside
  +-50 ms windows around the SFX cues against the rest of the track (the weakest cue window is used, so one missing
  cue shows); and, on grayscale frames, the GLES-vs-Canvas offset (the best integer shift of the gradient-magnitude
  maps within +-3 px by normalized correlation, refined per axis by a parabola; positive means the GLES content is
  right of or below Canvas), the mean absolute difference, a Laplacian-variance sharpness ratio, an anti-aliasing
  census (pixels strictly between the darkest and the brightest of their 3x3 neighbourhood, which must span at
  least 32 gray levels) and the mouth ink ratio. `GlesAcceptance` holds the brief's thresholds as constants and turns
  the numbers into an `Evaluation` that maps to `GlesState`: on each of 4 frames offset <= 0.75 px, mean difference
  <= 6, sharpness ratio >= 0.90 and anti-aliasing ratio >= 0.85; video durations within 0.1 s; an expected audio
  source above amplitude 0.01 and an unexpected one below 0.003; an expected SFX at least 4 times louder at its cues
  than elsewhere.
  Rules: a NaN or a missing measurement fails, never passes; the ratios are one-sided, so a GLES that is sharper or
  smoother than Canvas cannot fail; the mouth ink (R4) is reported only; a failed GLES export short-circuits to
  `Ineligible` with the reason. The audio and mouth numbers are starting points chosen for the fixtures (440 Hz
  narration, 220 Hz music, 1 kHz bursts) and are to be tuned from device reports. Nothing here is device-verified,
  and R1 and R4 stay unconfirmed until the quick check runs on a phone. Tested on the JVM (42 tests; local run: 211
  passed; CI run 44942194255: 228 passed).
  Not in this step: fixture generation, decoding exported files, frame sampling, the Self-test screen and the quick
  check's scheduling (WP1.6b to d: Android code that needs CI to compile).
- **Self-test fixtures and media glue (WP1.6b: compiled by CI, not run on a device).** Craft, not Direction: nothing here
  touches the engine or the script schema (I1, I5 unaffected; no prompt change).
  `DiagnosticsFixtures` (pure) synthesises everything, so a run needs no bundled media: narration is 440 Hz for 6 s,
  music 220 Hz (6 s holds whole cycles, so it loops without a click), SFX are 1 kHz bursts of 100 ms (5 ms fades) fired by
  script cues at 1.0, 2.5 and 4.0 s through a temporary one-clip library. Levels are 0.3, 0.4 (x the 0.35 music volume)
  and 0.4, so the worst overlap is 0.84, under `AudioMath.LIMITER_KNEE` (0.89): the real mix is linear and no limiter
  distortion can leak a tone into a bin that must read as absent (an earlier draft at 0.5/0.4/0.6 would have reached 1.24).
  Every audio script ends at 6.0 s, so all seven cases export for the same 7.0 s (`ExportAudioPlan.totalSec`), which is
  therefore the one expected duration; the duration compared is the container's (video and audio), and the audio track's
  own length is kept separately for the report. The cue windows are centred on the middle of each burst, not on the cue:
  a +-50 ms window on the cue would see only half a burst (tested).
  Visual fixture: a figure on a mountain scene (the diagonal filled polygons of R3), a yellow text overlay rotated 12
  degrees and scaled 1.3 with the camera zooming to 1.25 at 1.6 s (R2, R5), and a wrapping caption, sampled at 0.6, 1.2, 2.0
  and 2.6 s of a 3 s export. `DiagnosticsFrames` finds the figure (the product's blue bone colour) and the text (yellow)
  in the CANVAS frame by colour and applies the same boxes to both frames, so no one guesses where the figure was drawn and
  a backend difference cannot move the box; sky and ground are colours that match neither test. The mouth region (R4,
  reported only) is the top 22% of the figure box, an approximation.
  `DiagnosticsMedia` (Android) decodes the first audio track to mono (output format change handled, float PCM converted),
  with a 60 s deadline, an idle limit and the caller's cancellation on every pass, so a hung codec ends as "no audio"
  and not as a hang; it extracts frames with `OPTION_CLOSEST` from one retriever; and an unreadable frame, or a figure or
  text that cannot be found, gives all-NaN metrics, which `GlesAcceptance.evaluate` always fails.
  `VideoExporter.export` and `GlesExporter.export` gain `outputDir: File? = null` as the LAST parameter (existing
  positional callers are unchanged) and `OutputTarget.create(..., outputDir)` a private-file variant, so the 14 audio
  exports and the parity exports never land in the person's gallery; `null` is exactly the old behaviour.
  Rejected: bundled media (size, and the numbers would not be known exactly); locating the figure from layout fractions
  (unverifiable from here); writing diagnostics to MediaStore (gallery clutter).
  Tests: `DiagnosticsFixturesTest` (18) and `DiagnosticsFramesTest` (8) run on the JVM (local run: 237 passed), among them
  a synthetic 7 s track for each of the seven cases that must pass `GlesAcceptance.evaluateAudioCell`, a dropped cue, a
  missing and an unexpected source that must fail it; `DiagnosticsFixturesJsonTest` (5, CI only) parses the real scripts
  with `AppJson` and validates them. CI run 45051188033: 259 tests passed, 15 Kotlin warnings, APK 17.2 MB.
  NOT verified: that Android's decoders behave as `DiagnosticsMedia` assumes (16-bit output unless the output format says
  float), that `OPTION_CLOSEST` returns the frame nearest the time on this device, that the colour tests survive the
  H.264 round trip (the tolerances are loose but untested on real output), and the mixer's own levels (the synthetic
  tracks model a linear mix, not the mixer). Nothing is wired to a screen or a caller yet (WP1.6c and d).
- **The Self-test, the quick GLES check and its scheduling (WP1.6c and d: Android glue; NOT DEVICE-TESTED).**
  Classification (A4): neither is Direction or Craft; they are diagnostics around the export, and they add no visible
  content to any video. Files: `DiagnosticsReport` (pure, tested: the verdict assembled from cells and parity, the text
  summary, a small JSON writer), `DiagnosticsRunner` (Android: exports, analysis, PNGs, report files, the smoke test and the
  quick check), `SelfTestScreen`, `DiagnosticsUi`, additions to `MainViewModel`, `MainNavGraph` and `SettingsScreen`.
  Decisions:
  (1) The full Self-test runs 14 cells (7 source sets on Canvas and on GLES, 360p) and the parity frames, writes
  `diagnostics_summary.txt`, `diagnostics_report.json` and one side-by-side PNG per frame (Canvas left, GLES right) to the
  app's external files dir, and rewrites a partial report after every cell so a native crash still leaves what finished.
  It shows the verdict the quick check WOULD give but never stores one: only the quick check produces `Eligible` (WP1.3).
  (2) The quick check is the same code path on fewer cells: the visual fixture on Canvas and GLES (four frames), the GLES
  narration+music+sfx mix and the GLES sfx-only case. Canvas is the yardstick: if the Canvas export fails, the result is
  INCONCLUSIVE, nothing is stored and the old verdict stays; a GLES export that fails or times out (90 s per export,
  cooperative cancellation) stores `Ineligible(reason)`; a bug in the glue or a cancellation is inconclusive too. The
  crash marker is written before and cleared after (`markCheckStarted` / `markCheckFinished`), so a native crash leaves
  `Ineligible("crashed")` at the next launch (WP1.3 rule).
  (3) Scheduling: when the verdict is `Unknown` the check runs once per launch, 10 s after the view model is created,
  and waits (every 20 s for about 10 minutes) while an export, a self-test or the editor's preview plays
  (`setPlaybackActive`, set from `EditorScreen`). "Re-run GLES check" now resets the verdict, runs the encoder probe and
  then the check.
  (4) Mutex: the brief asks for a mutex against a concurrent export. Diagnostics hold `DiagnosticsRunner.lock` (one
  diagnostics job at a time); against real exports the guard is the view model's own job flags, checked on the main thread
  before either side starts (`exportJob`, `diagnosticsJob`): a check is not started while an export runs, and a real
  export is refused with a message while a check runs. Rejected: making a real export wait on the mutex (an export would
  look hung for up to a minute) and cancelling the check for an export (more state for a rare case).
  (5) The Self-test screen is reachable from Settings in debug builds only (`ApplicationInfo.FLAG_DEBUGGABLE`, so no
  `buildConfig` feature is needed). The quick check stays reachable in every build through "Re-run GLES check" in the
  export panel. The two GLES debug buttons moved to the Self-test screen (they still render the open project; the 3 s one
  and the full-length one). The screen also has a fixture-based "GLES smoke test (3 s)" that needs no open project and no
  storage permission.
  (6) Low priority is approximated by timing (after launch, idle only), not by thread priority: the exporters switch
  dispatchers themselves.
  Verification: CI runs 45079262532 (WP1.6c; 273 tests, 0 failed) and 45079722472 (WP1.6d, after one fix commit; 273
  tests). The first WP1.6d push (`66bdd4b`) failed to compile (a duplicate `notify`), so `main` was red for one commit;
  fixed by `3aa1264`. Tests: `DiagnosticsReportTest` (13, JVM) and `DiagnosticsReportJsonTest` (1, CI only). NOT
  verified: every export, decode, PNG and screen here has never run on a phone; the thresholds are the brief's starting
  points and unmeasured; whether the background check noticeably stutters the UI; whether the 90 s timeout and the
  25 s target are realistic on slow phones.

- **WP2.1 — Acting plumbing and switch (V2 campaign, 2026-11-23; Phase 2, first step).**
  Classification (A4): the switch is a Craft intensity setting and adds no Direction; nothing in this step changes what
  is drawn. Phase 1 was complete and tagged (`v2-p1`) before this started (finish before expand).
  (1) `AppearanceSettings.actingIntensity: String = "NORMAL"` (`OFF`, `SUBTLE`, `NORMAL`, `BOLD`). A string, not an
  enum, so a project stored by any build decodes (I12); `ActingIntensity.parse` is the one place it becomes a value, and
  an unknown, blank or missing word reads as NORMAL (I4) while the stored text is kept as it was. No Room change (I8).
  (2) New pure package `engine/acting/`: `ActingIntensity`, `ActingParams` (the brief's parameter table, plus the
  anticipation and overshoot constants; nothing reads it until WP2.2), `ActingContext` (intensity, a stable seed, the
  amplitude envelope, `ActingTargets` for WP2.5), `ActingFrame` and `ActingLayer`. Seed: FNV-1a (64 bit) over the project
  id, so it never depends on the clock or the device (I2).
  (3) Signature deviation: the brief writes `ActingLayer.apply(base, ctx, t)`; it is `apply(base, ctx, t, out)`. The
  layer returns `base` itself (no work, no allocation) when the context is null or OFF, and otherwise `base` or `out`,
  and it never writes into `base`. Reason: the base angles are the engine's own state (the hot-reload spring chase
  integrates into them), so acted values must not be written back into them. Rejected: mutating `currentAngles` in
  place (it would corrupt the chase, pose capture and the goldens); putting acting in the renderers (I3).
  (4) `PlaybackEngine.renderAngles` is what the renderers draw: the very same array as `currentAngles` unless the layer
  produced a different pose, so legacy output is bit-identical by construction. `AnimationSurfaceView` (except while the
  pose editor is open, whose hit-testing works on the base pose), `VideoExporter` and `GlesExporter` read it; pose
  capture and the tests that read `currentAngles` keep the base. The engine runs the layer at the end of `tick`,
  `seekTo`, `seekToWithAmplitude`, `reset`, `loadTimeline` and whenever `actingContext` is set.
  (5) Fail-soft (I11): `ActingFault.guard` wraps the call, returns the base frame on any throwable and keeps the count and
  the first message (the pure engine has no logger it may use on the JVM); `PlaybackEngine.actingFault` exposes it.
  (6) Preview and export agree: the exporters build the context from the stored setting and the project id; the
  preview builds it the same way. The editor's A/B chip is preview-only and not stored: it flips the preview between OFF
  and the stored setting; exports always use the stored setting. Applying an appearance preset keeps the project's own
  acting intensity (a preset is a look; acting is a motion setting).
  (7) Only the angles are an output of the frame for now. Expression, eye and mouth outputs are added with WP2.3 and
  WP2.4 when something actually changes them, so this step adds no unused publish paths.
  (8) No visible effect yet, by design: every intensity returns the base frame until WP2.2 adds the first stage. The
  Appearance caption says so.
  Verification: `ActingLayerTest` (13 tests, JVM; the local suite passed 263 of 263 with the goldens unchanged),
  including bit-identical output at every intensity over all seven fixtures (export-order frames and 600 live ticks),
  determinism, seek equals sequential (1e-4) and fail-soft; `AppearanceActingJsonTest` (6 tests, CI only) decodes the
  baseline JSON captured before the field existed. CI: see the log. NOT verified: the Appearance selector and the A/B chip
  on a phone (Compose compiled by CI only).


- **WP2.2 — Acting motion model: per-joint timing, wind-up, settle, retarget (V2 campaign, 2026-11-24; Phase 2).**
  Classification (A4): CRAFT (how a pose change is executed), behind the intensity switch; it creates no Direction. The
  script still decides what moves and when; the cue time is kept (see "shape" below).
  What it does under SUBTLE, NORMAL, BOLD (OFF returns the engine frame itself, bit-identical, goldens unchanged): every
  bone runs its own clock by chain level (torso 0; head, upper arms, upper legs 1; forearms, lower legs 2; mapped from the
  real bone ids in `ActingMotionModel.levelOf`): lead/follow delay and duration stretch from `ActingParams`; an anticipation
  wind-back (moves of at least 12 deg in events of at least 0.25 s; it lasts `anticipationLeadSec` and ends exactly when the
  joint starts to move, so it needs no change to the event time); a damped settle kick (omega 14, zeta 0.55) that starts 40 ms
  before the eased shape arrives and fades to exactly zero 0.9 s later (exact landing); retarget when an event lands before a
  joint has settled (the new move starts from the acted position, and the old velocity carries on as v0*t*exp(-t/0.07), capped at
  720 deg/s, so there is no pop and no velocity step); a moving hold (two seeded sinusoids per bone, splitmix64 over the project
  seed, at most 0.3 deg, faded in after a joint settles). Walk and jog pose changes (either end a `walk_*`/`jog_*` pose) get
  lead/follow only: no wind-back, no kick, no hold. `rigid` events are untouched (no delay, no kick) and break any carry.
  Decision (shape): the acted joints use the SAME eased progress as the legacy engine (`easeAllWithSpring` spring, explicit
  `spring`, or the named ease), not the named ease alone. The first version honoured the named ease and the prototype strips
  showed the pose landing about 0.6 s after the cue, where the legacy spring lands within about 60 ms; that would break the
  sync the prompt asks the AI to author (`timeSec` where the emphasis falls). Consequence: the lead/follow is a few frames
  (25 ms per level at NORMAL), visible as a whip of forearm behind upper arm, not as a slow move. Rejected: honouring the
  named ease (late landing), and anticipating by moving the event time (changes Direction).
  Decision (overshoot budget): the legacy spring itself overshoots about 1 percent, so the kick is `cap - the shape's own
  overshoot` and the total never exceeds the brief's cap (3, 5, 8 deg); `spring`, `back`, `elastic_out`, `bounce` get no kick.
  Decision (how it meets the amplitude motion): the layer adds (acted pose - legacy pose) to the frame the engine computed, so
  breath, talk sway and fidget stay in the result exactly as before; the joint limits of the amplitude layer are applied to
  the result, widened to include the base value. The legacy pose is recomputed by `ActingMotionModel.legacyAngle`, pinned to
  the engine's `baseAngles` by a test (every bone, every 1/120 s of a script with retarget, rigid and walk events).
  Not acted (known limits, UNVERIFIED on device): `currentHipBobOffset` and the camera/scene/figure fields still follow the
  legacy pose (walk cycles get lead/follow only, so the hip bob is at most a few frames off); hot-reload chase frames carry the
  same delta; amplitude smoothing is unchanged (OPEN QUESTION in the log).
  I1 note: acting defaults to NORMAL (John, 2026-10-09), so with default settings an old script now renders with acting;
  setting Acting to OFF reproduces the old output exactly (VERIFIED-BY-TEST, `offLeavesEveryFixtureFrameBitIdenticalToTheLegacyEngine`
  and the unchanged goldens). The Appearance caption says what the three levels add.
  Look check (UNVERIFIED as final pixels): `tools/acting_proto/out/03_motion_strip.png` (OFF vs NORMAL vs NORMAL with a
  hand-drawn line) and `01`, `02`, `04` were viewed before porting; they show wind-up, overlap, settle and a retarget without a
  pop. The "hand-drawn line" rows are a look experiment in the Python drawer only; nothing like it exists in the app (it would be
  a renderer feature for both renderers; see the log, OPEN QUESTIONS).
  Files: `engine/acting/ActingMotion.kt` (new: `ActingMotion`, `ActingMotionModel`), `ActingLayer`, `ActingFrame.motion`,
  `ActingParams` (`anticipationLeadSec`, `holdDriftDeg` per level, the model constants), `PlaybackEngine.applyActing`,
  `EditorScreen` (caption only), `tools/acting_proto/`. Tests: `ActingMotionTest` (14: Python parity, hash parity, levels, legacy
  pose equals the engine, arrival and peak-velocity order, caps, exact landing, retarget, locomotion, hold, fixtures finite and
  bounded at every intensity, layer contract, determinism); `ActingLayerTest` now asserts identity for OFF only. Verification:
  VERIFIED-BY-CI run 45335918614 (build success, 306 tests, 0 failed) and VERIFIED-BY-TEST locally (277 passed, goldens
  unchanged). NOT device-tested; every constant is a starting point to tune after John compares OFF and NORMAL.

- **2026-11-24 — WP2.3 step 1: one shared `FaceGeometry` (pure refactor, no behaviour change).** The main figure's face math
  (`headRotationDeg`, mouth oval, both eyes, brows) already lived once in `RigRenderer.Companion` and was called by the Canvas
  drawer and by `GlesFigureFrame`; the secondary (overlay) figure's face constants were copied in both `RigRenderer.drawSecondaryFace`
  and the GLES overlay-figure code. All of it now lives in `engine/FaceGeometry.kt` (new, pure, no Android types), expressions moved
  verbatim. Result types are top-level (`FaceOval`, `FaceLine`, `FaceEyes`, `FaceBrows`, `SecondaryFaceGeometry`) because a type
  declared inside a companion cannot be named from another file (the recurring pitfall in this repo); the old companion types
  `EyeGeometry`, `EyebrowGeometry` and `LineSegment` are gone (nothing else used them), `OvalGeometry` stays for the scene shapes.
  The secondary face returns OFFSETS from the head centre, so each renderer still evaluates the same float additions as before
  (`mouthY + 0f` equals `mouthY`; `mouthY - x` equals `mouthY + (-x)`). Both renderers call it with the legacy parameters; the
  GLES overlay-figure branch lost its 3-way `when` for one `if (mouthCurved)`.
  Evidence the refactor changes nothing: `FaceGeometryTest` keeps the legacy functions, copied from `RigRenderer.Companion` at
  `9ed354c` (comments stripped, types renamed) as an oracle, and requires BIT-EQUAL results over a grid (mouth 10,800 cases, eyes and
  brows 4,320, covering upright, tilted, upside-down, sideways and zero-length heads, all 6 expressions, all mouth shapes and
  out-of-range openness, 3 head scales, 4 radii, two appearance settings). It also pins steady-state numbers for all six
  expressions that were derived BY READING the legacy code (written in the test comments), as the brief asks; step 2's
  `ExpressionBlender` must keep steady-state output equal to these. Renderers are not on the JVM, so the draw calls themselves are
  VERIFIED-BY-READING (the diff of both renderers is a pure call-site change) and by compile on CI. Files: `engine/FaceGeometry.kt`
  (new), `RigRenderer`, `GlesFigureFrame`, `FaceGeometryTest` (new, 7), `tools/localjvm` lists. Verification: local full suite 284
  passed, goldens unchanged; CI pending when written. NOT device-tested.

- **2026-11-25 — WP2.3 step 2a and 2b: the face prototype, and `ResolvedFace` with legacy-equal overloads.** Craft (A4): how a
  discrete expression is executed, behind the acting intensity. Step 2a is `tools/acting_proto/face_proto.py` (plots and strips
  `out/05` to `out/11`, looked at before any Kotlin): the expression blend is a smoothstep over `expressionBlendSec` between the
  parameter sets (eye x-radius, brow height, brow inner lift, mouth width and bias); a retarget starts from the value of the previous
  blend at the change time, so nothing pops. The eye HEIGHT has its own multiplier: a squint before `wide` (depth 0.35) and `angry`
  (0.25) that ramps in over the anticipation lead (40/60/80 ms) and ends exactly at the change, then the step response of an
  underdamped system (zeta 0.45, first peak near the end of the blend) plus a sine kick sized as the "take" (WIDE 10 percent,
  HAPPY 6, WORRIED 5, ANGRY 4, NORMAL 3, SQUINT none, scaled 0.5/1.0/1.4 by intensity); the terms of overlapping changes ADD (the system is
  linear), which removed a 0.14 step the first version had when two changes were 50 ms apart; everything is exactly neutral after 0.6 s.
  The plot shows the NORMAL peak at 1.084 (the brief says about 10 percent): the squint and the kick do not peak together; left as is
  (BOLD reaches 1.117) pending a look on a device. Brows exist on every expression under acting (normal flat 1.8, happy 1.95 with a
  slight arch, wide 2.3 high, squint 1.4 flat, worried and angry exactly the legacy numbers, in eye radii); legacy (acting OFF) still
  draws brows only for worried and angry. Gaze: one saccade per 2.1 s slot at a seeded offset in [0, 1.1] s, so intervals are
  1.0 to 3.2 s by construction (measured 1.002 to 3.182 over 5,000); the target of saccade k is a pure function of (seed, k) (45 percent
  near the centre, otherwise a seeded offset of 50 to 100 percent of the 18 percent cap), the move takes 60 ms, the head follows the eyes
  90 ms later over a 250 ms ramp and at most 3 degrees, and a shift above 12 percent of the head radius carries a blink with seeded
  probability 0.35 (measured 0.34). The first version moved the head in the same 60 ms as the eyes and the plot showed a twitch; the
  slower follow fixes it. The hash is splitmix64 on Long (identical in Python and Kotlin).
  Step 2b: `engine/ResolvedFace.kt` (new, pure, mutable and reused per frame: eye radius fraction, eye height multiplier, blink
  openness, gaze x and y, brows visible, brow height and inner lift, mouth width multiplier and bias) with `setLegacy(expression,
  openness)`; `FaceGeometry.mouth/eyes/brows` gained overloads that take it, and the legacy functions now delegate to the same private
  cores with the numbers the old `when` produced. The gaze offset is skipped when zero and the brows subtract it (they belong to the
  face, not the eyeballs), so the legacy path stays BIT-EQUAL: `FaceGeometryTest` runs the oracle `LegacyFace` against the new
  overloads over the same grids and adds 5 tests (gaze direction and head rotation, brows stay, height multiplier). `FaceEyes` gained
  two defaulted fields (`gazeDx`, `gazeDy`). No renderer changed in this piece. Verification: local full suite 289 passed, goldens
  unchanged; CI pending when written. NOT device-tested.

- **2026-11-25 — WP2.3 step 2c: the face model ported, wired through the engine and both renderers.** Craft (A4). New
  `engine/acting/FaceMotion.kt`: `FaceTimeline` (the expression that holds before the first change, and the change times, built from
  the keyframes by the legacy rule: the rightmost keyframe at or before the time wins, the first keyframe's expression holds from
  t = 0, a keyframe that merely carries the expression forward is no change, two keyframes at one time keep the later) and
  `FaceMotionModel` (the prototype's blend, anticipation squint and take, brows, gaze, head tilt and coupled blink, line for line,
  allocation-free with a per-thread scratch). `ActingMotion.face` holds the timeline; `ActingLevel` gained three trailing defaulted
  fields (`faceAnticipationSec` 0.04/0.06/0.08, `faceTakeScale` 0.5/1.0/1.4, `gazeScale` 0.6/1.0/1.0); the constants live in
  `ActingParams` (`FACE_*`, `GAZE_*`, `HEAD_TILT_MAX_DEG`). `ActingFrame` gained the inputs `eyeOpenness` and `blinkDurationSec` (the
  engine's own resolved blink, so script and natural blinks still work and the coupled blink takes the SMALLER openness) and the
  output `face`; `ActingLayer` fills it after the motion stage and adds the head tilt (at most 3 degrees, clockwise positive) to
  the head bone, clamped to the joint limits the same way as the motion stage. `PlaybackEngine.renderFace` is the acted face or null
  when Acting is OFF or there is no motion, and a null face means the renderers draw the legacy face from `expression`,
  `eyeOpenness`, `mouthShape` and `amplitude` exactly as before. `RigRenderer.draw` and `GlesFigureFrame.fromFkMatrices` take
  `face: ResolvedFace? = null` and call the `ResolvedFace` overloads of `FaceGeometry` when it is set; the three call sites
  (`AnimationSurfaceView`, `VideoExporter`, `GlesExporter`) pass `engine.renderFace`, except that the pose editor passes null (it draws
  the base pose, so it draws the base face). The mouth SHAPE and openness still come from the engine's amplitude path: WP2.4 owns the
  mouth, so the acted face carries only the expression-driven mouth width and bias for now. Gaze is idle only and never a script
  target (a target will arrive with `look_at`, WP2.5). Evidence: `FaceMotionTest` (15) pins the Kotlin model to
  `face_proto.py --emit-reference` (96 rows, 2 seeds, 3 levels, tolerance 2e-6, times chosen exact in float32) and the splitmix hash to
  8 Python values; steady state after the 0.6 s settle equals the legacy eye radius and mouth for all six expressions at all three
  levels (and the legacy brow numbers for worried and angry); continuity (no step above 0.08 in the eye height or 0.01 in the eye
  radius at 240 Hz, even with six changes within 1.1 s), bounds and finiteness; saccade intervals 1.0 to 3.2 s for 4 seeds over 3,000
  saccades; gaze at most 0.18 and tilt at most 3 degrees over 400 s at every level; coupled blink rate about 0.35; a level with no gaze has
  none; the face is a pure function (a shuffled evaluation order gives identical results); seek equals sequential on every fixture
  (rendered face and head angle); Off gives a null face and an untouched legacy state. The renderer edits are three call-site
  changes and are VERIFIED-BY-READING and by CI compile, NOT run on a device. Known soft spot: with Acting on and a script that
  never changes expression, brows still appear (flat, at 1.8 eye radii) because the brief asks for brows on every expression; if a
  character was designed without brows this is visible content the script did not ask for, so it is flagged in TEST_CHECKLIST for a
  look, and `FACE_BROW_*` is the one place to change it. Verification: local full suite 304 passed, goldens unchanged;
  CI pending when written. NOT device-tested.

- **2026-11-25 — WP2.4 Speech and mouth (Craft; Python prototype `tools/acting_proto/mouth_proto.py`, port `engine/acting/MouthMotion.kt`).**
  Classification (A4): CRAFT. The mouth only EXECUTES the amplitude and the classes the audio analysis already stored; no new visible
  content, no script field, nothing in the prompt. Under Acting (Subtle, Normal, Bold) the mouth is three continuous parameters (open,
  width, roundness, each 0..1) instead of one of four coarse shapes switched per frame. Design: the model is BAKED once from (envelope,
  mouth classes, `AmplitudeSettings.silenceThreshold`) into a track sampled at 120 Hz (four steps per 30 fps envelope frame, exact
  exponential coefficients) and the mouth at time t is a linear interpolation into it. So it is a pure function of the envelope and t:
  seek equals sequential (I2) and, unlike the legacy smoothing, the result does not depend on the export frame rate. This is why the
  brief's attack and release smoothing needed no closed form (the OPEN QUESTION about frame-rate independent smoothing still concerns
  the LEGACY `smoothedAmplitude` and stays open; I1). Steps per envelope frame: (1) class: CLOSED counts as MID (quiet but voiced speech
  opens a little; the legacy classes call it closed up to a linear 0.06), and a class change must last 2 frames, so one-frame blips are
  ignored; (2) gate: opens above th x 1.08, closes only after 0.10 s below th x 0.92 (hysteresis about 8 percent, sustained silence),
  th = the existing silence threshold; (3) targets: gate closed = closed mouth; open = the legacy class half-height at this amplitude,
  the legacy class half-width, and a roundness of up to 0.5 for loud WIDE vowels; (4) open follows its target with attack 35 ms and
  release 85 ms, width 60 ms and roundness 90 ms (co-articulation by smoothing between parameter sets); a closed mouth snaps to exactly
  0. Geometry: `FaceGeometry.mouth(..., face)` draws from the parameters when `ResolvedFace.mouthActed` (half-width 0.32 to 0.46 and
  half-height 0.025 to 0.28 of the head radius; roundness narrows by up to 12 percent and opens by up to 25 percent); otherwise the
  legacy shape table, bit-equal (`FaceGeometryTest.LegacyFace` unchanged and green, goldens unchanged). Steady state at a class and
  amplitude equals the legacy class oval (MID, NARROW and CLOSED exactly; a loud WIDE vowel differs by the roundness, deliberately).
  Plumbing: `ActingContext.mouthShapes` (both exporters and the preview pass the same stored classes, so preview equals export),
  `PlaybackEngine` bakes lazily and caches by identity of the envelope and classes and by the threshold, `ActingFrame.mouthTrack`,
  stage 3 of `ActingLayer`, a per-level `ActingLevel.mouthOpenScale` (0.85, 1.0, 1.15; clamped to 1). The legacy mouth stays when
  Acting is Off, when there is no envelope, when the envelope is not at 30 fps, or when `AmplitudeSettings.enabled` is false (that
  switch means "no audio reaction"); a bake failure is recorded by `ActingFault` and also leaves the legacy mouth (I11). Rejected:
  evaluating the mouth from the engine's per-call `smoothedAmplitude` (stateful, frame-rate dependent, would break seek equals
  sequential); a transcript or phoneme mouth (the brief excludes it); more than three parameters. Looked at before porting:
  `out/12` (step response), `out/13` (speech: envelope, class, gate, parameters, legacy against acted height), `out/14` (noisy worst
  case) and `out/15` (strips). Findings that changed the work: the first flicker metric (direction reversals) counted real syllable
  rhythm and failed, so the check counts visible JUMPS (a half-height step above 0.04 of the head radius between two 60 fps frames):
  on the noisy worst case the legacy mouth jumps 9.3 times a second and the acted mouth 0.5 (onsets only). Evidence: `MouthMotionTest`
  (10) pins the Kotlin track to `mouth_proto.py --emit-reference` (the envelope and 52 rows, tolerance 1e-3), steady state against the
  legacy oval through `FaceGeometry`, exact closure, the dip shorter than the hold, attack faster than release, jumps on a noisy
  envelope, bounds and finiteness with NaN and out-of-range input, determinism and sampling-order independence, 30 against 60 fps
  sampling, seek equals sequential through the engine, legacy mouth when OFF or without an envelope, level scaling. `FaceMotionTest`
  gained `theIdleGazeLooksInEveryDirection` (see the gaze note). The renderer path is unchanged (the existing call sites already pass
  the face); VERIFIED-BY-READING and by CI compile, NOT run on a device. Untuned on a device: all `MOUTH_*` constants and
  `mouthOpenScale`. Verification: local full suite 315 passed, goldens unchanged; CI pending when written. NOT device-tested.
- **2026-11-25 — Gaze directions confirmed (WP2.3 follow-up; no behaviour change).** John asked to confirm the figure can look in different
  directions. Idle gaze targets are drawn over the full circle (squashed to 70 percent vertically) up to the 18 percent cap, so left,
  right, up, down and the diagonals all occur: `tools/acting_proto/gaze_sheet.py` renders the face looking in nine directions
  (`out/16`) and the spread of 400 seeded targets (`out/17`, all four quadrants 89 to 109 each); `FaceMotionTest.theIdleGazeLooksInEveryDirection`
  asserts all four quadrants and a reach of more than half the cap left and right over 400 s at every level. Honest limits: the
  look is small by design (at most 18 percent of the head radius, a few pixels on a phone) and is idle only; a directed look
  (`look_at`, a bigger angle, a target) arrives with WP2.5 and would raise or bypass the cap there. The PIL drawer is not the app's
  renderer, so what the shift looks like in the app is for the device check.

- **2026-11-26 — WP2.5 step 1: intent-verb schema, optional `pose`, hold semantics (DIRECTION; schema additions).**
  Decision: `ScriptEvent` gains four optional fields, `act`, `actTarget`, `actIntensity` (0..1, default 0.7) and `emote`, and `pose` becomes optional
  (`String? = null`). Classification (A4): all four are DIRECTION (what the character does, authored by the script), so they execute at every acting
  intensity including OFF; only the Craft around them (timing, blending, idle gaze) is switched by the intensity. An event with no pose, or a pose that does
  not resolve, HOLDS the current pose (a keyframe with `from == to`, same pose id) and every other field of the event still applies. This fixes the B3 item
  where the compiler dropped the whole event (camera, scene, colors, expression, caption, sound) when its pose was unknown. Closed vocabulary (I4, one place:
  `engine/acting/ActVocabulary`): 10 verbs (`nod shake_head emphasize react_surprise react_think react_laugh react_sad look_at look_away point_at`), 9 emotes
  (`exclaim question sweat sparkle heart idea anger zzz dots`), `actTarget` grammar `left|right|up|down|camera|layer:<id>|x,y`. `BakedKeyframe` carries the four
  values (defaults at the end of the constructor) so the engine needs no second data path.
  Validator (all warnings, nothing throws): unknown pose (reworded: "keep their other fields but HOLD the current pose"), an event with nothing to apply,
  unknown verb, unknown emote, `look_at`/`point_at` without a valid target, `layer:<id>` that matches no layer, `actIntensity` outside 0..1 (clamped), two `act`
  verbs under 1 s apart (they add up). The prompt is NOT touched (I5): the fields are documented in WP4.4, so the prompt may lag but does not lead.
  I1 exception (the brief orders it): a script whose event names an unknown pose used to lose that whole event; now its other fields apply. Only fixture
  `07_edge_cases` (event `moonwalk`) contains one: its golden was regenerated, the diff is exactly that event's expression, zoom and caption taking effect plus
  the reworded warning; the other six goldens are byte-identical. Known trade-off: a hold keyframe that starts while the previous pose transition is still
  running makes the LEGACY pose jump to that transition's target (the same overlap pop any two overlapping pose events already have; the acted pose retargets
  smoothly, WP2.2).
  Rejected: `pose = ""` as the "absent" marker (nullable is the honest type; the encoded JSON of legacy events is unchanged because a pose is present).
  Files: `data/AnimScript.kt`, `engine/TimelineCompiler.kt`, `engine/ScriptValidator.kt`, `engine/acting/ActVocabulary.kt`, `ui/editor/EditorScreen.kt` (two labels),
  `IntentSchemaTest` (7 tests), golden `07_edge_cases`. Verification: VERIFIED-BY-TEST locally; CI see the log. NOT device-tested.

- **2026-11-26 — WP2.5 step 2: the `act` verb model (DIRECTION), IK pointing, aimed looks.**
  Decision: each verb is an ADDITIVE offset over the pose and face the engine (and, when on, the acting Craft stages) already produced, a pure function of
  time (I2). Shapes are `sin^2` lobes and smoothstep plateaus that start and end at exactly zero with zero slope, so a verb returns to the base pose
  with no pop and overlapping verbs simply add (the validator warns under 1 s). Direction (A4): verbs run at EVERY intensity, OFF included; the acting
  intensity only switches the Craft around them. With no verb window holding the time, OFF is still the no-work path (`ActingLayer.apply` returns the base frame
  itself; the goldens and the OFF bit-equality tests are unchanged). With a verb active at OFF the engine publishes a face built by `ResolvedFace.setLegacy`
  (proven bit-equal to the legacy geometry by `FaceGeometryTest`) plus the verb deltas, and the base angles plus the verb offsets.
  The ten verbs (a = `actIntensity`, default 0.7; amounts at a = 1; windows in seconds): `nod` head 16, torso 3, gaze down, lids 0.45; `shake_head` head 18
  over two cycles 0.6; `emphasize` torso 6, head -7, both arms 16/10, brows 0.35; `react_surprise` squint then take (eye height -0.35 then +0.50, eyes +0.045,
  brows +0.55), lean back 7 with arms up, settles by 0.7; `react_think` head 15, gaze up and aside, inner brows, 0.8; `react_laugh` 3.5 cycles of torso 3.5 / head
  -2.5 / arms 4, squint, wide mouth with a continuous opening, 1.0; `react_sad` slump (head 16, torso 5, arms 7), gaze down, inner brows, frown, held, 1.8;
  `look_at` gaze to the target held 2.0 s (or until the next gaze verb starts, the two cross-fade over 0.18 s so the gaze never jumps), `look_away` a
  glance aside and down (the side opposite a left/right target, else a seeded side from the start time) 0.8; `point_at` the nearer arm by two-bone IK
  (elbow down on either arm, clamped to 98 % of the reach), a small wind-back, rise 0.35, held to 1.55, back at 1.8, plus a 60 % look at the target.
  Look strength is NOT scaled by `actIntensity` (a look points where it points); every other verb is linear in it.
  Face rules: brow deltas apply only where brows are already drawn (the acting levels draw them on every expression, legacy only WORRIED/ANGRY), so a verb
  never makes a brow pop into existence at OFF; a laugh switches the mouth to the continuous parameters (open and width are the max of the speech mouth and
  the laugh); a directed gaze replaces the idle gaze by its weight (idle * (1 - w) + target).
  Targets: `left|right|up|down|camera` are fixed directions (`camera` = eyes centred); `x,y` are normalized screen coordinates; `layer:<id>` is resolved from the
  engine's own overlay layers (time-based position with layer-to-layer parenting, camera zoom/pan NOT applied, a layer parented to a bone falls back to its local
  position, a layer outside its window is unresolvable and the verb does nothing). Aimed verbs need the figure's place: `ActingStage` (aspect, pelvis anchor,
  character scale) rides in `ActingContext` from the appearance (preview: the view's aspect; export: the export aspect, 9:16 for dual aspect because the
  acting evaluation is shared by both targets) with the scripted figureX/Y/scale applied per frame; hip bob is ignored. A direction word for `point_at` points
  one arm length away that way.
  Prototype findings that changed the numbers (looked at, `tools/acting_proto/out/18..23`): the head bone is a 0.05 lever, so a 9 degree nod moved the head circle by
  under 1 % of the figure and was invisible, the head verbs were raised to 15 to 18 degrees and lean on the face (gaze, lids, brows); the first IK picked the
  elbow-up solution for high targets, fixed per arm (th2 sign by side). The strips judge motion shape only, not app pixels.
  Files: `engine/acting/ActVerbs.kt` (VerbParams, ActingStage, VerbOffsets, ActVerbTimeline, ActVerbModel), `ActingLayer` (stage 4 and the OFF path),
  `ActingContext` (stage, frame inputs), `PlaybackEngine` (timeline cache by identity, placement, layer targets), the three context sites, `tools/acting_proto/verbs_proto.py`,
  `ActVerbTest` (14 tests: 100 curve rows, 4 IK rows, 11 weight rows pinned to the prototype, return-to-zero for all ten verbs at a = 1, pure-function seek order,
  dropped invalid verbs, wrist-on-target, cross-fade, aimed looks, OFF and ON engine paths, layer targets), local harness stubs gained Double and message overloads.
  Verification: VERIFIED-BY-TEST locally (336 tests); CI see the log; NOT device-tested (tuning the amounts is a device job, see TEST_CHECKLIST).

- **2026-11-26 — WP2.5 step 3: emotes as ordinary overlay layers (DIRECTION).**
  Decision: an `emote` on an event expands, in shared code, into at most four ordinary `OverlayLayer`s parented to the head bone (`EmoteExpander`, called from
  `TimelineCompiler.extractOverlayLayers`, the one seam the preview and both exporters already use). So the shared resolver, the Canvas renderer and the GLES
  renderer need no new code (I3), seeking anywhere reproduces them (static data, I2) and nothing is stored per frame. A script without `emote` gets exactly its
  own sorted layers back (verified by test), so legacy output is unchanged. Nine marks: `exclaim` and `question` (a bold "!" / "?" that pops in and drifts up),
  `sweat` (a blue drop that slides down), `sparkle` (three glowing yellow dots, staggered), `heart` (a pink text heart), `idea` (a glowing bulb circle with a
  base), `anger` (a red cross rotated 45 degrees that pulses), `zzz` (three growing z, staggered), `dots` (three grey dots, staggered). Each mark lives 1.0 to 1.9 s
  (pop in 0.15, fade out 0.35). Its opacity is the figure's `figureOpacity` carried forward to the event, so a faded figure does not get a full-strength mark;
  a figureOpacity animated DURING the mark is not followed (the value at the event is used).
  Known limits, flagged for the device check (nothing here has been seen on a screen): (1) offsets and text sizes are canvas fractions tuned for 9:16, and a fraction of
  the width is 1.78 times larger on a 16:9 canvas, so on landscape the marks sit farther from the head and text marks are larger (the circle radius and font size
  use the smaller canvas side, offsets use width and height); a per-aspect scale in the resolver is the fix if it looks wrong. (2) The heart is the text glyph
  U+2665, drawn by the system font; if a device lacks it the mark shows a box, and the fix is a shape-built heart. (3) The marks are drawn in front of the
  figure and move with the head bone position only (position-only parenting), not its rotation.
  Files: `engine/EmoteExpander.kt`, `TimelineCompiler.extractOverlayLayers`, `EmoteExpanderTest` (5 tests). Verification: VERIFIED-BY-TEST locally (341 tests); CI see the log; NOT device-tested.

- **2026-11-27 — WP2.6 Mood idles (CRAFT; Python prototype `tools/acting_proto/mood_proto.py`, port `engine/acting/MoodMotion.kt`).**
  Decision: the idle breathing rate and depth and the talk/fidget sway follow the current expression (calm below 1, energetic above), scaled by the acting
  level, deterministic, and off while a walk/jog keyframe is active. Craft in the sense of A4: it changes how the body idles, never what the script says. The
  multipliers per expression (`ActingParams.MOOD_RATE`, `MOOD_DEPTH`, `MOOD_SWAY`; NORMAL 1.00 for all three, ANGRY 1.30 / 1.35 / 1.30, SQUINT 0.85 / 0.85 / 0.80,
  WIDE 1.40 / 1.25 / 1.15, WORRIED 1.35 / 0.80 / 0.85, HAPPY 1.10 / 1.10 / 1.25) are starting points, plotted and not measured on a device. Targets are
  1 + `moodScale` * (table - 1) with `moodScale` 0.5 / 1.0 / 1.4 for Subtle / Normal / Bold (a new `ActingLevel` field, default 0, so every old constructor call
  compiles), each clamped to 0.5 to 2.0. A mood settles over `MOOD_BLEND_SEC` 1.5 s (slower than the 0.18 s face blend: breathing does not change in a fifth of a
  second) and the gate fades over `MOOD_LOCO_RAMP_SEC` 0.35 s.
  Design (and why): (1) The breathing RATE changes, so the phase must be integrated: `phase = 2 pi f (t + W(t))` with `W(t) = integral of (rate - 1)`. `f(t) * t` would
  jump at every change. The blend is a left-to-right recurrence (the value at each change time is stored) instead of the face model's depth-capped recursion, which
  makes `W` exact in closed form (`BlendTrack`, O(log n) per frame, no per-frame integration) and keeps the rate and phase continuous, also when two changes overlap
  (proved by the 1 ms continuity test and a closed-form-vs-numeric-integral test). (2) The layer ADDS (acted - legacy) to the frame the engine built, like stage 1, so
  the legacy amplitude motion is never touched: `d = free * a * (depth * sin(2 pi f (t + W)) - sin(2 pi f t))` to the torso and `-0.5 d` to the head; with every
  multiplier 1 `W` is exactly 0 and `d` is exactly 0.0. (3) The sway is stateful in the legacy engine (smoothed amplitude), so the layer does not recompute it:
  `PlaybackEngine` now RECORDS what `applyAmplitudeMotion` added to the torso, head and upper arms (talk sway and fidgets) and the breath amplitude and frequency
  (`ampSway`, `ampBreathDeg`, `ampBreathHz`, passed to the layer in `ActingFrame`); the layer adds `free * (sway - 1) * recorded`. The recording uses the same Float
  operations in the same order, so the angles are unchanged (the golden snapshots and the whole local suite pass). It is cleared wherever a frame is built without
  amplitude motion (`seekTo`, `reset`, a snapping `loadTimeline`, and before every `applyAmplitudeMotion`), so a paused scrub gets no mood (it would otherwise add
  a phantom breath difference to a frame that has no breath). (4) Off during locomotion: the gate is one channel over the keyframes' `locomotion` flags (walk_/jog_
  poses, the same flag the motion model uses), blended over 0.35 s; inside a walk the mood adds exactly nothing, so the figure moves exactly as the legacy engine
  moves it. (5) OFF never runs the layer (unchanged contract), so the legacy path stays bit-equal. `moodScale` 0 in all three levels removes the feature (the tracks
  are not baked).
  Known, from the plots (`out/24` to `out/27`) and not device-checked: the breath is only about 1.4 to 1.9 degrees, so the mood is subtle on a phone by design; and
  where the mood fades back in after a walk the acted and the legacy breath are out of phase, so the 0.35 s cross-fade shows a notch of about 0.4 degrees (smooth,
  velocity-continuous, kept). The `warp` keeps accumulating during a walk (the mood is only gated, not paused), so after a long walk the acted breath is at an
  unrelated phase to the legacy one; harmless because the legacy breath is not drawn while the mood is on. Not scaled: the idle blink and the head tilt of the face model.
  Files: `engine/acting/MoodMotion.kt` (`BlendTrack`, `MoodModel`), `ActingParams` (`MOOD_*`, `moodScale`), `ActingMotion` (per-level tracks and the gate, baked once;
  a failing bake leaves no mood, I12), `ActingLayer` stage 1b, `ActingFrame`, `PlaybackEngine` (recording). Tests: `MoodMotionTest` (13: pinned to the prototype rows
  at NORMAL and BOLD, the warp integral, continuity, exact zero for an all-NORMAL timeline and inside a walk, a frame without amplitude motion untouched, the sway and
  breath formula, determinism, and engine runs: anger changes the idle breath, a walk keeps the legacy breath, OFF is the legacy frame). Verification: VERIFIED-BY-CI
  run 45916046958 (386 tests); `tools/localjvm` 354 before the push; NOT device-tested.

- **2026-11-27 — WP2.7 Phase 2 wrap: the showcase script, the A/B checklist, the tuning guide (DOCUMENTATION; no behaviour change) and the I12 review.**
  Discrepancy found and fixed: the brief (A-section item 8, WP2.7) says to "extend" `docs/samples/v2_showcase.json`, but it never existed (Phase 0 and Phase 1 did
  not create it, and nothing in the repo referred to it). It is created now (125 s: settle, moods, walk, the ten `act` verbs, the nine emotes, with captions that name
  the section on screen; the `logo` circle for `layer:logo` is at x 0.88 so the validator's overlap check stays quiet) with `docs/samples/README.md`, and
  `ShowcaseSampleTest` keeps it honest (parses, validates with no warnings, covers every verb, emote and expression and the walk poses, runs at all four acting levels
  with no fault and inside the joint limits, and shows the mood in the angry hold). `Fixtures` gained `scriptFromText` and `docSample` in both the Gradle and the local
  twin. One test assumption was wrong and is recorded: OFF equals the legacy frame only until the first `act` verb, because verbs are Direction and run at every
  level (WP2.5); the test says so. `TEST_CHECKLIST.md` gets section 3 (A/B steps 19 to 26: overlap and settle, soft expression changes, eye movement, mood breathing,
  the walk, verbs, emotes, the calmer mouth with narration and the Canvas/GLES export comparison) and the Phase 2 tuning guide (every `ActingParams` constant by what it
  does, the verb and emote places, and how to keep the Python twins and the pinned tests in step).
  I12 launch-safety review for Phase 2 (read, not run on a device): (1) Persisted settings added in Phase 2: only `AppearanceSettings.actingIntensity` (WP2.1);
  `AppearanceActingJsonTest` covers a blob saved before the field existed, a legacy project, an empty object, an unknown stored value (read as NORMAL) and a round
  trip, and `LegacyJsonTest` still decodes the baseline captures. `ScriptEvent` gained only optional fields with legacy defaults (`IntentSchemaJsonTest`: a legacy
  event decodes and round-trips). WP2.6 and WP2.7 add no persisted field. (2) Startup path: nothing in Phase 2 runs before a timeline is loaded; the acting layer is
  only reached through `PlaybackEngine.applyActing`, `ActingLayer.apply` runs inside `actingFault.guard` (any exception falls back to the base frame and is counted),
  and the one piece that builds outside that guard, `ActingMotion`'s constructor, now also contains the mood bake in a try/catch (a failure leaves no mood). (3) Screens
  touched in Phase 2: the Appearance "Acting" selector and the preview "Acting: ... (A/B)" chip (WP2.1); both read the stored value with a default. (4) New engine state
  per frame is a few floats (`ampBreathDeg`, `ampBreathHz`, `ampSway`), allocation-free. Result: no launch-safety defect found; nothing here was run on a device.

- **2026-11-27 — WP3.1 Kinetic text modes (`textMode`, `stagger`).**
  DIRECTION (A4): the AI opts in per text layer; the app never splits text on its own. Two optional overlay fields: `textMode` ("block" default, "word", "char") and `stagger` (seconds between units, default 0.1). Block text is the unchanged legacy path (I1: goldens did not move; the new fields are not in the golden dump).
  Timing (`engine/KineticText.kt`, resolved in `OverlayResolver.resolveTextUnits`, Python twin `tools/acting_proto/kinetic_proto.py`, plot `out/28` looked at before porting): unit i starts `i * stagger` after the layer and plays the layer's own enter style, duration and ease on its own (so `enterDuration` is the time of ONE unit); before its start a unit is hidden; after its enter it is the identity. The exit stays one for the whole layer. The stagger is squeezed so that `(n - 1) * stagger + enterDur <= window - exitDur` (the last unit is in before the exit), never negative. With `enterStyle` "none" the units appear one by one (a reveal; the typewriter case).
  Output: `ResolvedOverlay.textUnits: List<TextUnitState>?` (range, opacity, scale, offset), non-null for the WHOLE window in a unit mode (so the draw path does not change at the end of the enter and nothing pops), null for block text. In a unit mode the layer skips its own enter (otherwise the text would fade twice) and keeps its exit. `anim` and physics still act on the layer as before.
  Degradation (I4): an unknown mode, fewer than 2 units, or more than 40 units (char falls back to word, word to block) draws as one block; the validator says so (unknown value, a unit mode that cannot split the text, `textMode` on a non-text layer). The cap of 40 bounds the GLES bitmaps.
  Rendering (I3): one shared layout, `RigRenderer.buildOverlayUnitLayout` (the block's wrapped StaticLayout plus a box per unit: centre, width, baseline; the unit classes are top-level in `KineticText.kt` because a type nested in `RigRenderer`'s companion is not nameable from `GlesFrameRenderer`). Canvas draws each unit with `drawText` under its own translate and scale (about the unit's centre) and its own shadow. GLES rasterizes one small bitmap per unit and draws a quad, with the opacity in the quad alpha (colours stay opaque so a fade does not churn the shared 200-entry cache; the layer's own opacity is no longer baked into the colours in a unit mode). DEVIATION from the brief ("sub-rectangles of the cached text bitmap"): a sub-rectangle of one bitmap would carry the glow of the neighbouring words into a word that has not entered yet, which Canvas does not draw (it shadows each word itself); a bitmap per unit has exact parity by construction. The cost is up to 40 small bitmaps per layer, created on first use.
  Rejected: a per-unit exit (not asked for; the layer's fade is simple and predictable); drawing the whole block clipped to each word (n full layout draws per frame); a Float32 array of unit states (a list of 40 small objects per kinetic layer per frame is negligible next to the layer's own per-frame allocations).
  Known differences: the per-unit slide offset is in local pixels of the layer (block text slides in world space); with glow, at partial opacity, GLES composites the finished word at the quad alpha while Canvas composites glyph over shadow at their own alphas, a transient difference in the glyph-over-glow overlap; right-to-left text is not handled (the unit box assumes left-to-right).
  Files: `KineticText.kt` (new), `OverlayLayer.kt`, `OverlayResolver.kt`, `ScriptValidator.kt`, `RigRenderer.kt`, `GlesFigureFrame.kt`, `GlesFrameRenderer.kt`, `KineticTextTest.kt` (9; 102 rows pinned to Python), `ShowcaseSampleTest.itExercisesKineticText`, `docs/samples/v2_showcase.json` (section 6, 123 to 150 s), `TEST_CHECKLIST.md` section 4. The prompt is untouched (I5; WP4.4 documents the fields). Verification: VERIFIED-BY-CI runs 45996034272 (step 1, 398 tests) and 45996921812 (step 2, the renderers compile, 398 tests, 18 warnings = baseline); VERIFIED-BY-TEST locally (367). The renderers are VERIFIED-BY-READING and by compile only. NOT device-tested.

- **2026-11-29 — WP3.2 Behaviors (`behavior`: oscillate, orbit, drift, pulse, follow).**
  DIRECTION (A4): the AI opts in per layer; the app never adds motion on its own. One optional overlay field, `behavior` = `OverlayBehavior {type, prop, amount, amountY, periodSec, phase, clockwise, target, lagSec}` (all optional except `type`). It is a closed-form ADDITIVE offset on top of the layer's position, `anim`, physics and enter/exit, a pure function of the seconds since the layer's `startSec` (so seeking needs no history: the tests check seek equals sequential, and the resolver keeps no state). Evaluated in the shared `OverlayResolver.resolveOne` (I3): both renderers and the acting verbs' `layer:<id>` targets get it for free; no renderer file changed. Math in `engine/OverlayBehavior.kt` (`OverlayBehaviors`), Python twin `tools/acting_proto/behavior_proto.py`, plots `out/29`, `out/30` LOOKED AT before porting.
  Types. `oscillate`: `amount * sin(2 pi (t/period + phase))` on `x`, `y` (default), `scale`, `rotationDeg` or `opacity`; at phase 0 it starts at rest. `orbit`: an ellipse of radii `amount` (x, fraction of canvas width) and `amountY` (default the same) CENTRED on the layer's own x/y, so a child with `parentLayer` and x = y = 0 circles its parent; clockwise as seen on screen by default. `drift`: a smooth wander seeded from the layer id (its Java `hashCode`, the same 32-bit hash as the particles' `hash01`). `pulse`: a one-sided beat `amount * ((1 - cos)/2)^2` on `scale` (default) or `opacity`; 0 at rest, `amount` at the peak. `follow`: the movement of the `target` layer since the target's own start, `lagSec` late (0 to 1, default 0.25) and times a gain `amount` (default 1, clamped to plus or minus 2), so a layer placed beside its target stays beside it; the target's position is its anim, physics and own behavior but NOT its enter/exit slide (a slide-in is not motion to copy). Chains are followed four hops deep (`MAX_FOLLOW_DEPTH` 4): a longer chain or a cycle is cut there (deterministic, terminates), and the validator says so. A missing, blank or self target adds nothing.
  Found by looking at the plot: my first drift was lattice value noise (random values at fixed steps, smoothstep between), and the path plot showed straight segments with corners: velocity is zero at every node and x and y share the blend, so the layer glides to a point, stops, and goes on, which reads as mechanical. Replaced by a sum of three seeded sines (weights .55 / .30 / .15, so |value| <= 1 exactly; frequencies 1 / 2.13 / 3.71 of the fundamental, each jittered by 10 percent per layer and axis): continuous curves, never stops, bounded, closed form. `periodSec` for a drift is the slowest component's period.
  Bounds (I4, I11): every number is checked for finiteness (NaN or infinity reads as the default) and clamped (x, y, orbit, drift: plus or minus 1 of the canvas; scale offset plus or minus 2 and the result at least 0; rotation plus or minus 360; opacity plus or minus 1 and the result in 0..1; period at least 0.05 s; follow gain plus or minus 2, lag 0..1). Unknown type or prop does nothing and the validator says so (type, prop, follow without a usable target, a chain over four hops or a cycle, lag, gain and period out of range, `behavior` on a particles layer, which ignores it). A throw inside a behavior is caught and counted (`OverlayBehaviors.faultCount`) and the layer is drawn without it; nothing can reach playback or export. A layer with no behavior skips the new code entirely (I1: goldens unchanged, and a test shows that unknown types and props resolve bit-identically to no behavior).
  Decisions inside the brief's freedom. (1) `pulse` and `oscillate` do not offer `glowRadius`: the GLES text cache key includes the glow radius, so animating it would re-rasterize a glowing text every frame; WP3.7 (audio reactive) needs a quantization rule for it and can add the property then. (2) Trails: the physics trail is shifted rigidly by the current offset so its head stays on the layer (a per-sample offset would be more exact and is not worth it). (3) `follow` reads the target's own local motion, not a bone it is parented to, because bone anchors exist only for the current time and the lag needs the past; documented in `OverlayBehavior`. (4) `orbit` is an ellipse in canvas fractions, so equal radii are a circle in no aspect; the author can set `amountY` for the shape they want. (5) Layers with a blank id all drift the same (the seed is the id); the doc comment says to give ids.
  Also: `TextUnitState` (WP3.1) is now a `data class`. It was a plain class, so two resolves of a kinetic-text layer never compared equal and any equality test on resolved overlays would have failed for text layers; the change adds only equals, hashCode, copy and toString.
  Tests: `OverlayBehaviorTest` (12: 100 offset rows, 31 follow rows and 12 chain rows pinned to the prototype at 2e-5, determinism and seek equals sequential over 121 times, hostile numbers, shapes, additive on top of anim/enter/physics, legacy untouched, validator, JSON decode), `OverlayBehaviorJsonTest` (2, CI only), `ShowcaseSampleTest.itExercisesBehaviors` (section 7 of `docs/samples/v2_showcase.json`, 148.5 to 172 s; its follower wave is checked exactly: tail(t) = lead(t - 0.4), tail2(t) = lead(t - 0.8)). The prompt is untouched (I5; WP4.4 documents the field).
  Verification: VERIFIED-BY-CI run 46200521286 on `c72b048` (413 tests, 0 failed; this compiles `OverlayResolver`, `ScriptValidator` and the schema edits); VERIFIED-BY-TEST locally (379 passed, goldens unchanged). How the motions LOOK, and the two renderers agreeing, are NOT device-tested.

- **2026-11-29 — Fix: Quick Preview failed with "Failed to add the track to the muxer" (a WP1.1 regression), and the GLES verdict.**
  Reported from the device (John's screenshot: Export tab, project with a narration file, Canvas selected, "GLES is not possible on this device: no H.264 encoder with surface input", toast "Preview failed: Failed to add the track to the muxer"). Two separate things. (1) The toast is the regression: before the campaign `VideoExporter.addAudioTrack` wrapped `muxer.addTrack` in `runCatching` and returned -1, so a narration the MP4 muxer refused (WAV/PCM, MP3 and other non-AAC formats are refused) produced a silent video; my WP1.1 `ExportAudio.PreparedAudio.addTrack` called `muxer.addTrack` unguarded, so the exception ended the whole export or preview. The WP1.1 text said "nothing is dropped silently" and I tested the plan, not the muxer (MediaMuxer is not on the JVM, and CI only compiles it). Fix: (a) `ExportAudioPlan.canCopyIntoMp4(mime)` (AAC, AMR only); a narration planned as PASSTHROUGH whose MIME is not copyable is planned as MIX instead (decoded and AAC-encoded by `AudioMixer`, narration only), so the sound is now KEPT where the old code dropped it; (b) `PreparedAudio.addTrack` catches, logs, returns -1 and adds a warning ("The audio could not be added to the video (...); the video has no sound."), exposed as `allWarnings` and used by both exporters. If the mix itself fails, the existing fallback is the guarded copy, so the worst case is a video without sound plus a visible warning, never a failed export. (2) The GLES line is not a regression from "before the campaign" (GLES export did not exist then; Canvas export is what worked), but its wording was misleading: `MediaCodecList.findEncoderForFormat` answers null when no encoder accepts the exact size, bitrate, frame rate and colour keys, and I reported that as "no H.264 encoder with surface input". The probe now tries the strict lookup, then without the colour standard and range, then without those and the frame rate, then the encoder the platform picks by type (what the Canvas path uses); a wrong guess is caught by the real GLES check (a short export), which then reports a real error. When the probe still finds nothing, the message lists what the phone has ("found: <name> surface input yes/no, WxH yes/no; ..."), so the next report says why. `ExportBackendPlan.probeProblem` is unchanged (its strings are pinned by tests).
  Verification: VERIFIED-BY-TEST for the plan rule (`ExportAudioPlanTest.onlyAacAndAmrNarrationIsCopiedIntoAnMp4`, local 381 passed); the muxer, the re-encode of a WAV narration and the encoder ladder are Android code that only CI compiles: NOT device-tested. The first report that matters is whether Quick Preview works again with the same project, and what the Export tab says about GLES after Re-run GLES check.

- **2026-11-29 — T0: CI tooling, compact handoff log, emulator export smoke; AudioMixer tolerates an encoder that never signals the end.**
  Why: John asked for efficient sessions, and the device bug (a WP1.1 regression) showed that Android media glue is compiled by CI but never run. What: `IMPLEMENTATION_LOG.md` is a 19 KB handoff (the 112 KB log is in `docs/archive/`), `tools/brief.py` prints only the needed brief sections, `tools/ci/ci_poll.py` and `push_and_wait.sh` do leak gate, fast-forward push and CI wait in one call, and `.github/workflows/device-smoke.yml` runs `ExportSmokeTest` (the Self-test audio matrix through the real Canvas exporter, plus one GLES cell for information) on an API 30 emulator and posts a "Device smoke" check run; it is informational (`continue-on-error`) until it has been clean three times.
  Found by it on the first run: the device error reproduced ("Failed to add the track to the muxer", now guarded) and single-source mixes failed with "Audio encoder gave no output for 5 s while finishing". Run 2 (with the encoder state added to the message) showed the emulator's AAC encoder delivers all the audio but never signals the end, so `AudioMixer.encodeMixedStreaming` now accepts an encoder that has been silent 1.5 s after delivering audio up to within 250 ms of the end, and the result carries a warning (`EncodedAudioTrack.note` into `MixResult.warnings`); a truly stuck encoder still fails, with its state in the message. Result: Canvas 14 of 14 cells pass, GLES cell passes, narration-only WAV is re-encoded and kept.
  Not verified: a real phone (the emulator's software encoders differ from a phone's hardware ones); the tolerance is a guess of 1.5 s and 250 ms that the emulator supports and a phone has not seen.
- **2026-11-30 — T1: contact-sheet tool (`tools/contact`).**
  Tooling only, nothing in the app build. `sh tools/contact/run.sh [script.json] [--times ..|--range a:b:step|--n N] [--tile WxH] [--landscape] [--acting ..] [--out PNG]` runs the real `PlaybackEngine` (acting layer included) and `OverlayResolver` on the JVM at chosen times and draws figure (bones from `renderAngles` through `StickFigureRig`, face from `FaceGeometry`), overlay shapes, text, kinetic text units, secondary figures and captions with Java2D into one labelled PNG, so engine output can be looked at without a device. It reuses the `tools/localjvm` build (the pure engine is compiled once and cached by a content stamp; later runs take seconds). Not drawn: scene shapes, atmosphere, camera shake; text is `drawString`; the shape geometry is a hand copy of `RigRenderer.computeOverlayShapeParts`. Not pixel-identical to Android: composition, timing and motion review only, never proof of how a device looks.
  Verification: VERIFIED-BY-RUN (sheets of the showcase in portrait and landscape; the letter-by-letter kinetic text reads T, TYPE I, TYPE IT OUT as designed).

- **2026-11-30 — WP3.3 Named beats (`markers`, `"@name"` times) and the onset detector.**
  DIRECTION (A4): the AI names the moments, the app only resolves them. Optional top-level `markers` (name to seconds; a name is an identifier). Where a time in seconds is accepted (event `timeSec`, a `blinkEvents` entry, overlay `startSec` and `endSec`, an explicit list and nothing else) the script may write `"@name"`, `"@name+0.3"` or `"@name-0.2"`. The data classes stay numeric: `MarkerPrePass` (pure, over the 5-method `MarkerTree` interface) resolves the references in the parsed JSON tree BEFORE decoding, so the same code runs on kotlinx trees in the app (`ScriptText`) and on the local harness's trees (`LocalJson.decodeScript`).
  Never fatal (I4, I11): an item whose reference cannot be resolved (marker not defined, or text that is neither a number nor a reference) is DROPPED and `AnimScript.markerWarnings` (a `@Transient` field, not in the JSON) carries the sentence; `ScriptValidator` reports those first, also for an otherwise empty script. A time that resolves below 0 is set to 0 with a warning. A marker entry that is not a number, is negative, or has a name that cannot be written as `@name` is removed with a warning so it cannot break the decode; a marker value cannot itself be a reference (no chains).
  I1: a text with no `@` and no `"markers"` key takes the old `decodeFromString` call unchanged; any other text takes the tree path, in which untouched numbers stay the very same JSON values. Both decode sites in `MainViewModel` (editor paste, file import) and the test fixtures call `ScriptText.decode`. Known limit: the project stores the DECODED script, so after reopening a project the editor shows numbers (the `markers` table stays); the pasted text keeps its `@` references during the session.
  `OnsetDetector` (pure; Python twin `tools/acting_proto/onset_proto.py`, plot `out/31`): 3-frame mean, half-wave rectified flux, 3-frame mean, threshold mean + 1.4 sigma, strongest first with a 0.22 s gap (7 frames at 30 fps), time = peak frame minus one. Found by looking at the plot: it is syllable-level (a 3 Hz ripple inside a word also passes the threshold) and the strongest onsets are the word starts, so the prompt pack (WP4.2) takes the strongest N; the tests pin that property, not "no onsets inside words". Onsets only inform prompt text and never drive a visual (A4); nothing reads them yet.
  Tests: `ScriptMarkersTest` (13: grammar, resolver, every field, drops, clamp, bad tables, odd input, validator), `OnsetDetectorTest` (6, rows pinned to the prototype), `ScriptTextJsonTest` (7, CI only: the legacy corpus decodes identically, the glue, warnings not in the JSON), `ShowcaseSampleTest.itExercisesNamedBeats` (the sample now has a `markers` table, six references and one blink at 10.9 s; every other time resolves to what it always was).
  Verification: VERIFIED-BY-CI run 46368983510 on `6cd803a` (442 tests, 0 failed; this compiles `ScriptText`); VERIFIED-BY-TEST locally (401 passed, goldens unchanged). NOT device-tested: the editor path showing the dropped-item warning, and file import of a script with markers.

- **2026-11-30 — WP3.5 Validator findings with repair hints, five new rules, Copy repair prompt.**
  `ScriptValidator.report` returns a `ValidationReport` of `Finding {rule, severity, message, repairHint}` in a stable order: the marker pre-pass warnings (WP3.3), the older rules in the order they always ran, then `ScriptRules` (pure). `validate()` is now the report's WARNINGs as plain messages, so the editor list and every older test are unchanged (the message text of the older rules was NOT touched). Decision inside the brief's freedom: the older messages are classified into 44 rule ids by their start or a phrase in one table (`LEGACY`, first match wins) instead of rewriting 49 sites; the cost is that a reworded message silently falls to rule `other`, so `everyOlderRuleIsClassified` pins one fixture per rule and fails if any finding is `other`.
  New rules, all approximate and all suggestions (nothing here changes what the engine does): reads density (3 or more texts, captions and text layers, starting within 0.4 s; WARNING); text-box overlap (boxes estimated on a 9:16 canvas, 0.55 em per character, 1.2 line height; more than 20 percent of the smaller box while both are visible; pairs the older collision rule already reports are skipped; WARNING); text anchored outside 10 to 90 percent (INFO); the figure dead centre with no figureX/Y/Scale or camera change for more than 45 s (INFO); more than 8 overlays visible at once (WARNING). Spec items that already existed and only gained ids and hints: same-timestamp stacking, unknown act/emote/behavior/textMode, screenSpace with a parent, anim opacity with an exit style. Not built: unknown `transition` (the field does not exist before WP3.4).
  INFO findings are NOT listed in the editor (they would nag and inflate the warning count); they travel in `ValidationReport.toRepairPrompt()` as "Optional suggestions". The showcase shows acting, not framing, so it carries exactly one note (static framing), pinned by `ShowcaseSampleTest`. The prompt is "Your JSON had these problems; return the full corrected JSON only:" and a numbered list, each item with a "Fix:" sentence. Limit: a script with only INFO findings shows no warning card and so no button; the prompt can be copied only when at least one warning exists.
  UI: a Copy repair prompt button in the script editor's warning card (`MainViewModel.repairPromptText()`, set at the same three places as the warnings).
  Tests: `ScriptValidatorRulesTest` (14: a positive and a negative fixture per new rule, boundaries, stable order, every finding has an imperative hint, the prompt, validate is the warnings, the older rules classified), `ShowcaseSampleTest.theReportHasNoWarningsAndOneNoteAboutTheStaticFraming`.
  Verification: VERIFIED-BY-CI run 46414920244 on `3b45312` (457 tests, 0 failed; this compiles the button and the ViewModel edit); VERIFIED-BY-TEST locally (416 passed). NOT device-tested: that the button copies and the toast shows.

- **2026-12-01 — WP3.7 Audio-reactive overlays (`audioReact`; narration and music).**
  DIRECTION (A4): the AI opts in per layer, the engine only supplies the loudness the AI cannot hear (John's 2026-10-09 override of the old rejection stands; its annotation and the amendment of "AI drives the pipeline" were already in place). Optional `audioReact` = up to 3 `AudioReactEntry {prop, band, amount, smooth, source, gate}` on any non-particles overlay; a layer without it, or a caller without audio, takes the old path untouched (I1). Not in the prompt until WP4.4 (I5: `cmp` of the two copies passes, neither was touched).
  Analysis (pure `BandAnalyzer`/`BandTrack`; Python twin `tools/acting_proto/react_proto.py`, plots 32 and 33): Hann 1024 at 60 fps; bass 20 to 250, mid 250 to 2000, treble 2000 to 8000 Hz, all = RMS; each band's p95 maps to 1.0; presets tight/medium/slow = attack/release 40/90, 80/200, 150/400 ms; linear O(1) sampling, 0 after the end, so preview, export and a seek read the same number (I2). File `<projectId>_bands.bin` (`RBND` v1, stamp of path+size+mtime, smoothed variants rebuilt on load); `BandProvider` analyses lazily (only when a layer uses audioReact), both exporters wait for it, the preview shows nothing until it is ready; deleted with the project and on a narration re-import.
  Found by LOOKING at the plots (A8), two changes to the brief: (1) a pure 100 Hz tone leaks 46 dB down into mid at 44.1 kHz, so a 40 dB relative floor still normalized the leak to full scale; a band is silent below 2 percent (34 dB) of the whole signal's p95. (2) A one-pole follower never reaches a kick's peak (medium peaked at 0.5, slow at 0.4), so `amount` would not mean the swing written; each smoothed variant is re-scaled to its own p95, so `amount` is the swing at a typical peak.
  Evaluation, in the shared resolver after anim, physics, behavior and enter/exit: offset = amount x r x presence, r = 0 below `gate` and (level - gate)/(1 - gate) above (continuous; my choice), presence = min(enter/exit opacity and scale multipliers) so a reaction never pops a layer in (my addition). Default amounts are per property (scale, opacity 0.2; x, y 0.02; rotationDeg 8; glowRadius, radius 0.03; width, height 0.05) instead of one 0.2; amounts and results are clamped per property. An entry with an unknown prop, band, smooth or source, a fourth entry, width/height/radius on a layer that does not set that size itself (the resolver cannot see the renderers' defaults) and any entry on particles do nothing. `follow` and the acting verbs' `layer:<id>` targets ignore reactions (a gaze should not jitter with the music); a child inherits its parent's reaction through parenting.
  QUANTIZATION RULE for `glowRadius` (asked for in WP3.2): on a TEXT layer r is rounded to 8 steps, so a layer has at most 9 glow radii and the GLES text cache one raster each; shapes draw glow as geometry and react continuously. Plot 33: 4 steps is visibly coarse (10 px jumps on 1080), 8 follows within one 5 px step, 16 doubles the rasters for no visible gain. It lives in the resolver, so Canvas and GLES draw the same radius (I3).
  The music source is done here (the brief put it in Tier B) because it is the same code: `BandSources` repeats the music at its own length (`t mod duration`, as the mix plays `music[i % size]`); camera reactivity stays Tier B. Validator: ten warnings (`unknown-react-prop|band|smooth|source`, `react-too-many`, `react-on-particles`, `react-amount`, `react-gate`, `react-glow-off`, `react-size-missing`) and two INFO notes for audio the project lacks (`react-no-audio`, `react-no-music`; `report` takes optional `hasNarration`, `hasMusic`).
  Tests: `BandAnalyzerTest` 13 (rows pinned to Python), `AudioReactTest` 14, `ShowcaseSampleTest` +1 (section 8, 172.5 to 184.5 s); breaking the floor, the presence weight and the step count each failed exactly the matching test. LOOKED AT: the contact sheet with the new `--wav` option on the showcase section (bass circle pulses, voice circle swells, bar tilts, title halo widens; the sheet draws glow as stacked strokes, so real blur is not seen).
  Verification: VERIFIED-BY-CI run 46629809123 on 7277834 (485 tests, 0 failed). NOT device-tested: the MediaCodec decode (`BandDecoder`), the preview's lazy start, the exporters' wait, how a reaction looks on either renderer (a text glow is a blurred raster per step), the lag between sound and picture (smoothing makes a reaction trail the sound by tens of ms), the music loop point against the real mixer, cache invalidation on a replaced file.

- **2026-12-02 — WP3.4 Transitions and continuous emitters (`type: "transition"`; `emit` on particles).**
  DIRECTION (A4): the script places every transition and emitter, the engine only runs the motion. New optional OverlayLayer fields (I1): `style`, `duration` (0.4), `emit` (false), `emitRate` (10). Legacy layers resolve as before (a test resolves them next to the new ones; goldens unchanged). Kept OUT of the prompt until WP4.4 (I5).
  Transition: ONE full-frame rectangle per frame (1.02 of the canvas, screen space, in front of the figure, the layer's colour), closed form in p = (t - start) / duration. The window is `startSec .. startSec + duration` and `endSec` is not used (write endSec = start + duration, the validator still wants endSec > startSec). Wipes slide in over 40%, cover the frame from 40 to 60% (put the cut there) and slide out over 40%; flash is up in 12% then (1 - q)^3; fade_color dips with ease-in-out and the same 40/20/40 split. Closed form instead of the brief's rectangles with `anim`: same picture, no keyframe list built per frame (I7).
  Found by LOOKING at the plot (`tools/acting_proto/out/34_transitions.png`): the cubic eases crawl at both ends, so the frame looked covered from about 25% to 70% and a wipe read as a fade; the wipes use quadratic ones (own constants, not `EasingMath`).
  Emitter: particle k is born at `start + k / rate` and lives `particleLifetimeSec`; its position is the burst formula at its own age (hash of layer id and k, so seek equals sequential, I2). Rate clamped to 0.5..60. Caps: 200 alive per emitter (the newest) and 256 emitter particles per frame over all emitters; a burst is neither counted nor capped (legacy). Births stop at `endSec`, the last particles finish their life (visible until `endSec + lifetime`).
  A rect particle: a burst's rect has no size and draws at the renderers' default 0.3 x 0.15 of the canvas (seen in the contact sheet; legacy, NOT changed, I1, logged in the log's known issues); an emitter's rect is a square of side 2 x size.
  Validator, six warnings with repair hints: unknown or missing transition style; duration outside 0.1..3; `style` on a non-transition; `emit` on a non-particles layer; `emitRate` outside 0.5..60; rate x lifetime above 200. Transitions are left out of the overlap-in-time-and-position rule (they cover the frame by design).
  Tests: `OverlayTransitionTest` 16 (48 transition rows and 4 emitter rows pinned to `transition_proto.py`, covered frame, windows, clamps, caps, determinism, legacy untouched, validator) and `ShowcaseSampleTest` +1 (section 9, 185.5 to 200 s).
  Verification: VERIFIED-BY-CI run 46798997292 on 5d9db25 (502 tests, 0 failed). NOT device-tested: how it looks on a phone (the contact sheet is Java2D), both renderers drawing the covering rectangle without a seam at 9:16 and 16:9, and the cost of a particle stream.

- **2026-12-02 — WP3.7 (camera part) Camera reactivity (`cameraReact`: zoom and shake follow the audio).**
  DIRECTION (A4): the AI opens a window where the camera should react, the engine only supplies the loudness. New optional top-level `AnimScript.cameraReact` (null = none, I1: a test pins that no window, no audio, or a time outside every window leaves the scripted camera bit-equal). A window is `startSec`, `endSec`, `prop` (`zoom` | `shake`) and the band, amount, smooth, source and gate of an overlay `audioReact` entry.
  Evaluated ONCE in `PlaybackEngine`, after the camera the events set; preview, Canvas export and GLES export all read that, so parity is by construction (I3). offset = amount x gated loudness x presence, the overlay rule (`AudioReactions.gated`); presence ramps over 0.25 s at each window edge (at most half the window; my choice) so the camera never jumps when a window opens or closes (plot `tools/acting_proto/out/35_camera.png`, a kick train through it). zoom: default amount 0.08, limit 0.5, result clamped 0.1..5; shake: default 0.3, limit 1, result clamped 0..1 (it ADDS to a scripted shake). Windows add up, the first 16 count, a fault is recorded and the reaction skipped (I11).
  The band analysis (`BandProvider`, the editor's lazy start) and the no-audio INFO notes now cover overlay AND camera sources (`AudioReactions.sourcesUsed(script)`). Windows cannot use `@name` times (markers resolve only events and overlay layers). Kept OUT of the prompt until WP4.4 (I5).
  Validator, seven warnings with hints: unknown prop, band, smooth, source; endSec <= startSec; more than 16 windows; amount past the limit. A script with ONLY `cameraReact` (no events, no overlays) is not validated at all, because `legacyMessages` returns at once for it; real scripts have events.
  Tests: `CameraReactTest` 8 (9 rows pinned to `camera_react_proto.py`, ramp, hostile numbers, sources, the real engine with and without audio, validator) and `ShowcaseSampleTest` +1 (section 10, 200.5 to 212 s). The contact tool loads the windows: with the synthetic show signal the zoom label followed the kicks between 1.02 and 1.08.
  Verification: VERIFIED-BY-CI run 46837945507 on c99b77f (511 tests, 0 failed). NOT device-tested: that Canvas and GLES draw the same zoom and shake, how the existing intensity-to-jitter shake feels, and the first-play analysis wait for a project whose only reactions are the camera's.
- **2026-12-02 — WP3.6 Counters and bar charts (`textMode: "counter"`; `type: "chart"`).**
  DIRECTION (A4): the AI supplies the numbers and the timing, the engine only lays them out. Both are macros in the shared resolver (I3): a counter swaps the text layer's string (`OverlayCounters`), a chart expands every frame into a baseline `line`, `rect` bars and text labels (`OverlayCharts`), so Canvas and GLES draw ordinary primitives.
  Counter: `from`, `to` (Double, so billions stay exact), `format` (int, comma, dec1, dec2, percent, compact; unknown reads as int), `duration` (0.1 to 10, default 0.4), `enterEase`; `text` is a template with `{n}`. The value is quantized down to 1/15 s and is exactly `to` after `duration`: at most 15 new GLES text rasters per second (the overlay text cache holds 200, FIFO) and none after the count. Digits are proportional, so align left or right to stop a sideways wobble.
  Chart: `values` (at most 12, below 0 reads as 0), `labels`, `labelColor` (default white), `format`, `duration` (one bar), `stagger` (0 to 2), `enterEase`, `exitStyle` none or fade, `x y width height` (the box, default 0.7 x 0.4), `color`, `gradientColor`, `fontSize` (labels use half). Bars grow from the baseline in order; value labels are the FINAL numbers as static strings that fade in with their bar, so a chart never changes text per frame. `anim`, `physics`, `behavior`, `audioReact` are ignored on charts (warned). Reused fields: `duration`, `stagger`, `enterEase`, `exitStyle`, `exitDuration`; `style` stays transition-only.
  Pinned: 16 format rows, 7 counter values and 6 growth values from `chart_proto.py` in `OverlayChartTest`; plot `tools/acting_proto/out/36_chart.png`. The contact sheet caught a bad showcase layout (labels collided, the counter wrapped); fixed in the JSON, the engine was right.
  Validator, nine rules: chart-values, chart-too-many, chart-bad-values, chart-labels, count-duration, count-format, chart-ignored, chart-fields-off-type, counter-fields-off-type. Legacy bit-equal: old layers have `textMode` block and an old `type`.
  CI 46942472080 green. NOT device-tested: that both renderers draw the labels at the same size and place, and the look on a phone. Not in the prompt until WP4.4 (I5).
- **2026-12-02 — WP4.1 Optional timed transcript (`ProjectDef.transcript`).**
  The raw text lives in the existing project JSON blob (no Room change; default empty, so an old project loads unchanged). `Transcript.parse` reads SRT blocks and simple lines (`mm:ss`, `h:mm:ss`, `[mm:ss.s]`, optional `-` or `:` after the time); an untimed line continues the previous cue, text before the first time counts as ignored, a fraction is a decimal fraction (`,05` is 0.05), cues are sorted, empty text is dropped. `Transcript.format` (`m:ss.s text`) feeds the prompt pack. `Transcript.uncovered` lists spoken lines with no script event: pure and tested, NOT wired into the validator (it takes no transcript; wiring it as an INFO rule needs one optional parameter on `ScriptValidator.report` and the editor passing `project.transcript`). Word-timing hints were not built (not cheap).
  UI: a Transcript button and dialog in the script editor (paste or import a file, shows how many timed lines were understood). Pinned: `TranscriptTest`. Rendering untouched. NOT device-tested: the dialog and the file import.
- **2026-12-02 — WP4.2 Prompt pack and WP4.3 dialects.**
  `PromptPack.build` (pure): base prompt, optional dialect, the SFX library (the old Prompt button's text; equal to it with every option off, pinned), suggested beats (`OnsetDetector`, the strongest 16 named b1..b16 in time order, offered as optional `markers` with `"@name"` times), the transcript (cut at 30,000 characters with a note), output rules. A Pack button opens a dialog (style, beats, transcript); the old Prompt button is unchanged. The view model reads the assets, the envelope (at `ActingParams.MOUTH_ENV_FPS`) and the project.
  Dialects: `assets/prompt/dialects/*.txt` (story_host, soft_explainer, kinetic_type, diagram_kinetic, pulse_beat). Each ends with `EXAMPLE:` JSON lines that `PromptPackTest` decodes and validates with zero warnings (it caught two examples that overlapped the figure). Documented in `PROMPT_CONSIDERATIONS.md` in tilde-fenced blocks after the base prompt, which is untouched. The base prompt does not yet define the V2 fields the dialects name (textMode, counter, transition style, chart, behavior, audioReact, cameraReact, markers): WP4.4 must land before the pack is used for real.
  Lesson: a Kotlin KDoc containing a slash-star (a glob such as `dialects/*.txt`) opens a nested comment and breaks the build (CI 47047974835, fixed in c09944f). NOT device-tested: the dialog, the clipboard copy, the beat suggestions on a real recording.

- **2026-12-04 — WP4.4 Prompt rewrite (director style).**
  `system_prompt.txt` and its mirror block in `PROMPT_CONSIDERATIONS.md` (`cmp`-identical) rewritten: 57,772 to 35,791 bytes (limit 57,772, aim 48 KB). It had not been touched since Phase 1, so it now documents EVERY field added since: `pose` optional, `act`, `actTarget`, `actIntensity`, `emote`, `markers` and `"@name"` times, `textMode` word/char/counter, `stagger`, `behavior`, `audioReact`, `cameraReact`, `type` transition and chart, `style`, `duration`, `emit`, `emitRate`, `from`, `to`, `format`, `values`, `labels`, `labelColor`.
  Structure: contract, the silent director process (logline, arc, one motif, beats with what they read as), closed vocabularies, fields, carry-forward, markers, compressed craft (the retention formulas are kept), one section per V2 device, content types, never list, one example. The engine owns animation craft, so the text no longer teaches micro-motion.
  The old out-of-scope list denied per-word text and continuous emitters; both exist, so it is gone (still out: motion paths, masks, blend modes, per-word styling). Bursts advise `circle` particles (known issue 3b: the rect burst particle draws huge).
  Pinned by `PromptSchemaTest`: every field of the schema classes is named, every camelCase name in the prompt is a real field, every vocabulary value is listed, size at most 48 KB, the mirror is byte-identical, the example decodes and validates with no warning. NOT tested: how well a real model follows the new text (run the Pack button on a real narration).
- **2026-12-04 — WP4.5 Review sheet export.**
  `ReviewSheetPlan` (pure): 12 moments (half the moment an event's pose has landed, spread over the script; the rest an even grid; at least 0.35 s apart), two strips of 6 frames at 10 fps starting 0.1 s before the two biggest pose changes (at least 1 s apart; size = sum of the angle changes of the baked keyframe), cell layout with a 34 px label band, the cell size chosen over the column counts for the biggest frames, never upscaled, longest side at most 4096 (pinned for 360x640, 640x360, 1080x1920, 1920x1080). Sheet 2 is one row per strip. `review_prompt.txt` lists every frame, what to check, and the patch format of WP4.6 (its example op list is parsed by the real parser in the test).
  `ReviewSheetExporter` sets the engine up like `VideoExporter.export` and calls `RigRenderer.draw` with the same arguments (frames at most 640 px on the long side, no reference overlay); files go to `cache/exports/review` (the FileProvider's cache path) and are shared with `ACTION_SEND_MULTIPLE`. A Review button sits in the script editor. NOT device-tested: the render, the PNG look, the share sheet.
- **2026-12-04 — WP4.6 JSON patch apply with undo.**
  `ScriptPatch` (pure, own small JSON model so `"@name"` times stay strings until the decode): ops add, replace, remove over `/events/N/..`, `/overlayLayers/N/..`, `/blinkEvents/N`, `/markers/name` and `/cameraReact/N/..`; a patch is an array, or an object with `ops` or `patch`, fences ignored; at most 200 ops, 60,000 characters. Ops apply in order on a copy (indexes follow earlier ops, `/-` appends). Leniencies: replace of a missing member sets it, add to a missing top-level list creates it. Refused with a reason: bad path, whole list, index out of range, wrong item type, unsupported op, text that does not decode, and a patch that adds a validator warning the script did not already have (old warnings are not blamed).
  `PatchUndo` keeps the previous script text in one file per project in `filesDir/patch_undo` (no Room change), one level; Undo restores it once. `MainViewModel.applyPatch` and `undoPatch` return a Boolean and never throw; events and layers are re-sorted by time after a patch. Patch button and dialog in the script editor. NOT device-tested: the dialog, the file store on a device.


- **2026-12-04 — A burst's `rect` particle is a small circle (known issue 3b, John said yes).**
  `OverlayResolver.expandParticles` now resolves every burst particle as a circle of its own size (`radius` = the particle size, no width or height). Before, `particleShape: "rect"` gave the shape no size, both renderers fell back to the default rectangle (0.3 x 0.15 of the canvas) and a burst was a cloud of huge blocks (found with the contact sheet in session 17; looked at before and after in session 19). The fix is in the shared resolver, so Canvas and GLES change together. This is the one deliberate break of I1 in Phase 4: an old script with a rect burst now shows specks. An unknown shape such as `"star"` is now resolved as the circle it was already drawn as (warning unchanged). Emitters keep their rect as a square of side 2 x size. The prompt says a burst draws both shapes as small circles.
  Pinned: `OverlayTransitionTest` (a burst's rect resolves as a circle with a radius in the size range) and the goldens `04_overlays` (30 lines, rect to circle) and `07_edge_cases` (41 lines, star to circle), regenerated after checking that those were the only differences. NOT device-tested.

- **WP5.1 — Export presets 1:1 and 4:5, SRT share, transcript coverage (Tier B, DIRECTION: none, CRAFT of delivery).**

  `ExportSettings.dimensions` gets `"4:5"` (short side wide, 1.25 times as tall, aligned up to 16: 1080p is 1088 x 1360, 720p 720 x 912, 360p 368 x 464); `"1:1"` already existed and is now selectable. The settings panel and the preview chips list four shapes; the dual export stays 9:16 plus 16:9. `ExportAspect.fraction` is the one place that maps a label to width over height; the three exporters (Canvas, GLES, review sheet) used `16f / 9f else 9f / 16f` for the acting stage and now call `ExportAspect.stageFraction`, which is bit-equal for 9:16, 16:9 and unknown labels, and for the dual export (test). Figure size follows the existing rule (`width < height` uses the width, otherwise 9/16 of the height), so 4:5 draws the figure larger than 9:16 relative to the frame height and 1:1 draws it like landscape (smaller); looked at on the contact sheet, left as is.
  `SrtWriter` (pure): sorted cues, a cue still showing when the next starts ends there, cues under 0.05 s and empty text dropped, `HH:MM:SS,mmm` rounded to the millisecond, 42-character wrap at spaces (a longer word stays whole), LF endings. The SRT button in the script editor writes `cache/exports/captions/<project>.srt` (a path the FileProvider already shares) and opens the share sheet; it says so when the script has no captions.
  Known issue 3b closed: `ScriptValidator.report` takes the project transcript (optional, empty by default) and `ScriptRules.transcriptCoverage` adds the INFO rule `transcript-coverage` (count of uncovered lines, the first three named; an overlay layer start counts as something happening; silent for an empty script or transcript). INFO only, so the editor list and the patch refusal rule are untouched; it travels in the repair prompt.
  Pinned: `SrtWriterTest` (timestamps, wrap, overlap, sizes, legacy fractions bit-equal), `ScriptValidatorRulesTest` (three new tests). No schema field, so the prompt is untouched. NOT device-tested: the 1:1 and 4:5 exports on Canvas and GLES (encoder size support), the share sheet, how an SRT looks in a player.

- **WP5.2 — Optional hands and feet (Tier C, CRAFT of appearance, default off).**

  `AppearanceSettings` gets `showHands`, `showFeet` (both false), `handRadiusNormalized` 0.045 and `footLengthNormalized` 0.07 (fractions of the figure scale dimension; the bone stroke is 0.06). Purpose, as the brief says: let John judge whether the figure needs more body before more motion work. `LimbEnds` (pure) holds the geometry and both renderers call it: a hand is a filled circle in the bone colour at the end of each lower arm; a foot is a line, drawn with the bone stroke, from the ankle a quarter turn away from the shin direction toward the leg's own side (a hanging shin gives a horizontal toe pointing outward, and it turns with the shin). Canvas draws it right after its bone, the GLES command list gets a `Joint` (hand) and a `BoneLine` (foot) at the same place, so no new GLES command and the z-order matches. The Settings screen has two switches (Show hands, Show feet; preview and export). With both off the renderers only test the two booleans, so output is unchanged (I1); the contact sheet has `--hands` and `--feet`.
  Looked at: contact sheets at three times with the switches on and off (hands read as round mitts, toes point outward, the raised arm of section 1 ends in a hand). Not done on purpose: finger or toe detail, hands that follow the forearm angle, a hand colour of its own. Pinned: `LimbEndsTest` (off by default, the four end bones, toe geometry for every shin direction, a zero-length shin). NOT device-tested: both renderers drawing the same on a phone.

- **WP5.3 — A second speaking character: DESIGN NOTE ONLY, not built (Tier C).**

  Not implemented: every Tier A and B work package is done, but this is a refactor of the core (one figure is assumed by `PlaybackEngine`, `RigRenderer`, `GlesFigureFrame`, `ReviewSheetPlan` and the acting context) and none of Phase 1 to 5 has been device-tested yet. Adding it before John's device pass would put a core change on top of untested ground. Recommended architecture, for a later campaign:
  - Schema (all optional; the presence of `characters` switches the path on, so a script without it takes today's code and stays bit-identical, I1): `characters: [{ id, x, y, scale, boneColor, headColor, flip }]` with the implicit character `main` being today's figure and its appearance; `ScriptEvent.character: String?` (absent means `main`); `speakers: [{ startSec, endSec, character }]` windows, written by the AI (DIRECTION, like `emote`), saying whose mouth the single narration envelope drives. Outside every window the main character speaks, which is the legacy behaviour. One audio file only: two simultaneous speakers or a second audio track is out of scope.
  - Compile: `TimelineCompiler.compile` runs once per character id over that character's events (carry-forward stays per character) and returns a map; `main` is the existing list. Unknown character ids skip the event with a validator warning (I4).
  - Engine: split the per-figure state of `PlaybackEngine` (angles, blink and fidget schedules, acting state, resolved face, mouth) into a `CharacterState`; the engine owns a list and ticks each one; the existing public fields stay as a facade onto `main`, so every current caller and golden is untouched. The acting seed gains the character id so output stays a pure function of (script, envelope, settings, t) (I2). The mouth of the active speaker gets the envelope; a window edge crossfades the mouth openness over about 80 ms so it does not snap; the others get a closed mouth.
  - Draw: `RigRenderer.draw` and `GlesFigureFrame` loop over the characters (list order is the z-order), each with its own root, scale and FK pass; the Canvas figure body moves into a `drawCharacter` function. The existing `type: "figure"` overlay (`drawSecondaryFigure`, a simple static figure with no acting or mouth) stays as it is for illustrative figures; it supplied the isolated-paint pattern to copy, not the code. `parentBone` overlay anchors get an optional `parentCharacter`. The camera frames everything as now.
  - Checks and tools: validator rules for a speaker window naming an unknown character, overlapping windows, and two characters whose roots are within 0.2 of each other; the prompt documents the fields only when they ship (I5); the contact sheet and review sheet draw every character.
  - Order of work, each step green before the next: (1) data classes, parsing, compile per character, no rendering; (2) `CharacterState` refactor with the goldens bit-equal; (3) Canvas; (4) GLES and parity; (5) validator, prompt, showcase section, contact sheet. Files that change: `AnimScript.kt`, `TimelineCompiler.kt`, `PlaybackEngine.kt`, `RigRenderer.kt`, `GlesFigureFrame.kt`, `ActingContext`, `ScriptValidator`/`ScriptRules`, `ReviewSheetPlan`, `ContactSheet.kt`, the prompt assets and the showcase.
  - Risks: per-frame allocation with several characters (I7); the GLES command count and the Canvas-to-GLES parity of the extra figures; a lip-sync that is wrong whenever two people talk at once; acting verbs (pointing, look targets) assume one stage; the review sheet plan counts pose changes of one figure.

- **P0.1 — GLES gating after the device pass of 11 Dec 2026 (Tier A, Craft: diagnostics and routing only; no script renders differently, goldens untouched).**

  - Evidence (TECNO KL5, Android 14): GLES at 1080p 9:16 refused ("does not support 1088x1920"); GLES at 720p took a few minutes and matched Canvas within 0.9/255 mean difference. Self-test: audio 14/14; offset 0.09 px (limit 0.75); mean diff 0.77 (6.0); anti-aliasing 1.08 to 1.18 (0.85); only sharpness failed, 0.61 (0.90), measured on TILTED text at 360p, which is GLES's worst case.
  - (a) `ExportBackendPlan.Stage.PROBE_SIZE` is a probe size miss. `onGlesFailure` never stores `Ineligible` for it: AUTO runs Canvas for that export only, a forced GLES offers Retry with Canvas. Every other early failure still blames GLES as before.
  - (b) `rerunGlesCheck` always runs the 360p quick check; the open project's size probe is information on its own "Size probe" line (`ExportBackendPlan.sizeProbeLine`) and is never stored, so the reason no longer depends on which project is open.
  - (c) Sharpness now gates on axis-aligned text in a 720p Canvas and GLES export pair (`DiagnosticsFixtures.axisVisualScriptJson`, `SHARP_RESOLUTION`, `DiagnosticsRunner.measureSharpness`), limit 0.90 unchanged. The 360p tilted frames keep the offset, mean difference and anti-aliasing gates; their sharpness is listed as information. A GLES size miss at 720p only informs; any other GLES failure there fails the check; a failed Canvas 720p reference is INCONCLUSIVE; a missing pair fails (never a silent pass). The quick check grows by a 3 s export pair at 720p (time ESTIMATED at 10 to 20 s, not measured).
  - (d) The "does not support WxH" error carries `EncoderPlan.describeEncoder` per H.264 encoder: name, surface input, width and height ranges, `isSizeSupported` for WxH and HxW (as the "no encoder" error already listed encoders). No fallback ladder is built from guesses: John runs the report, a later session decides.
  - NOT device-tested: the axis-aligned 720p ratio on the phone is unknown until John runs Re-run GLES check and the Self-test (checklist step 65).

- **P0.2 — Evidence from the phone (Tier A, diagnostics only; no script renders differently).**

  - Share summary attaches the `diag_parity_*` and `diag_sharp_*` PNGs that the summary names (`ExportLog.pngNamesIn`) and `export_log.jsonl`. The PNGs sit in the report folder under Android/data, which Android 14 hides, so `DiagnosticsShare` copies them to `cache/exports/diag`, a folder the FileProvider already shares: manifest and `file_paths.xml` are untouched (I12). The summary text carries the newest 30 log lines as well, in case the target app drops attachments.
  - Export log: one JSON line per finished file, keys at, file, renderer, encoder, size, fps, seconds, retry; newest 200 lines kept. `ExportRouter` writes it for every export, previews included. `retry` is "none", "auto fallback from GLES after N s: reason" (`seconds` is then the Canvas part only) or "user retry with Canvas after a failed GLES export" (`MainViewModel` passes `retryNote`). Fail-soft (I11): a log problem never reaches an export.
  - `ExportResult` gained `renderer`, `encoder`, `width`, `height`, `fps` (all defaulted); `GlesExporter` fills them from its plan, `VideoExporter` from the encoder it created.
  - NOT device-tested: the attachments, the share sheet, and the log written by a real export (checklist step 66).

- **P0.3 — Caption line breaks decided once (Tier A). LOOK CHANGE (I1'): a caption can break at a different word than before; John tests on the device.**

  - Evidence: one caption wrapped "styles," / "two particle streams" in the Canvas 1088x1920 export and "styles, two" / "particle streams" in the GLES 720x1280 one.
  - Cause, by reading the code (NOT measured on the phone): `RigRenderer.drawCaption` and `GlesFrameRenderer.ensureCaptionTexture` ran the same `StaticLayout` code with the same `TextPaint` flags, so the renderer cannot be the cause at one size. The size is: the width limit scales with the canvas width, the text size with its height, glyph advances are rounded per size (not linear), and Canvas exports a requested 1080 as 1088 wide (+0.74 percent).
  - Decision: `CaptionFit.plan` fits and breaks the caption once on a reference canvas 1920 high (`REFERENCE_HEIGHT`), its aspect snapped to 9:16, 16:9, 1:1 or 4:5 when within 2 percent (`referenceWidth`: 1088x1920, 1080x1920, 720x1280 and 360x640 all give 1080). The shrink steps, the line limit and the ellipsis are decided there too. `CaptionLayouts` (Android) draws those lines at the real size, text size scaled by the height, with hard line breaks and a width of at least the widest line, so nothing wraps again; both renderers call it, and plans are cached.
  - Test: `CaptionBreaksTest` (pure, a fake measurer with rounded advances): same lines and text size at heights 360, 720, 1088 and 1920 and at 360x640, 720x1280 and 1088x1920, truncation at the same place, and a check that breaking per size does disagree for that measurer.
  - NOT device-tested: the StaticLayout glue and the real breaks (checklist step 67). The text size, box and position formulas are unchanged; only where the lines break can move.

- **P0.5 — Repair prompt that a fresh chat can answer (Tier B). One golden line changes (I1').**

  - (a) `ScriptValidator.undefinedMarkerHint`: the hint for `marker "x" is not defined` names the nearest defined marker with its time ("Did you mean @wave, 3.0 s?", `NearestName.closest`: case-insensitive edit distance within max(2, half the name), ties by distance then name); with none close it lists up to six defined markers by time; with no markers it names the missing one. The warning message is unchanged.
  - (b) The unknown-pose warning keeps its old text and appends, per unknown id, where it is used (`events[i]` and its time, five at most) and the nearest built-in id or "no close built-in id". Golden `07_edge_cases.txt` line 4 is the only golden line that moved, by exactly that appended text. Known limit: `i` counts the events kept after marker drops, so it can differ from the position in the JSON after a dropped event; the time is given for that reason.
  - (c) `ValidationReport.toRepairPrompt(scriptText, maxScriptBytes = 20 KB)` appends a fenced JSON block; over the limit (UTF-8 bytes) a one-line note says it was left out; `toRepairPrompt()` is unchanged. The editor's "Copy repair prompt" now includes the script and a small "no script" button copies the prompt alone (minimal UI; a redesign will replace it).
  - Tests: `RepairHintsTest` (markers {"wave":3.0} with "@wavee"; pose "waveee"; the limit and the note; the matcher). NOT device-tested (checklist step 68).

## AI drives the pipeline — the app doesn't second-guess it

Camera motion, scene colors/shapes, and captions are all purely
JSON-driven from the AI-generated script. The app does not derive any of
these automatically from audio amplitude or apply its own pacing logic
on top. This is the same reasoning that led to rejecting a tempo
multiplier (below): the AI already handles pacing and framing decisions
when generating the script, and the renderer's job is to execute that
faithfully, not to add its own opinions about e.g. "loud parts should
zoom in."

**Amended 2026-10-09 (V2 campaign, John's decision).** The principle above
stands and is now applied through a *Craft vs Direction* rule. DIRECTION
is what happens and when: poses, expressions, gestures, look targets,
camera, scene, captions, overlays, emotes, transitions, and which layers
react to audio. Only the AI-authored script may create Direction, and the
app never generates Direction from audio. CRAFT is how Direction is
executed: easing, overlap, overshoot, blending, blinks, eye
micro-movement, mouth smoothing. The engine owns Craft, deterministically,
behind an intensity switch. Anything that adds visible content the script
did not ask for is Direction: it becomes an AI opt-in field or ships
default-off. Audio-reactive visuals are now wanted (see the override note
under "Amplitude-reactive background motion" in "Explicitly rejected"):
the AI cannot hear the audio, so only the engine can supply loudness, but
the AI still decides which layers react and when.

## On the horizon (not yet started)

- Low-res preview before full export
- A CO-EQUAL second speaking character (its own audio track, independent
  mouth-sync, own pose timeline) — NOT the same thing as the
  `overlayLayers` `type: "figure"` supporting-character feature that
  shipped (see "What's implemented" below), which deliberately covers
  only the illustrative/descriptive case. A true second speaker still
  touches the core rig architecture directly (`RigRenderer`/
  `PlaybackEngine`/`ScriptEvent`/`StickFigureRig` are all built around
  exactly one figure — one FK rig, one appearance, one mouth-shape/blink
  system tied to one audio file) and still needs its own dedicated
  scoping pass: per-character pose events, per-character appearance, and
  critically, a way to know WHICH stretch of audio belongs to which
  speaker for mouth-shape purposes — none of that exists today even in
  outline form.
- A bundled built-in sound effect library — see the correction note
  below; this is more tractable than originally assessed and just hasn't
  been done yet, not blocked.

## Deferred, with rationale

- **P0.1d, P0.7, P0.4, P0.8 (session 23, 16 Dec 2026; none device-tested).**
  - P0.1d (`9dabac5`, Tier A): the GLES size probe is a real trial: `GlesExporter.trialSize` creates the encoder by name, configures it with the real format (surface input), `createInputSurface`, start, stop, release; only a thrown exception is a size miss (the Canvas path never asks `isSizeSupported`; the MTK encoders list heights up to 1440 yet encode 1088x1920). Cached in memory per codec, size and fps (`EncoderPlan.TrialCache`; a transient `CodecException` is not cached). A miss also tries the swapped size for the message only. DECISION: no landscape encode with a 90 degree orientation hint (the GL path would need a rotated target and it cannot be checked without the phone); the message says when HxW starts. A size the list refuses but a trial accepts adds a note.
  - P0.7 (`7f7dadf`, Tier A, LOOK CHANGE in GLES exports): the overlay text bitmap was rasterized at the on-screen scale rounded to a quarter octave (PARITY has scale 1.3, rasterized at 1.414), so text at rest was minified about 8 percent with bilinear filtering and never took the snapped 1:1 path (device: 0.51 to 0.62 against 0.99 for captions, which are scale 1). `TextRasterScale.rasterScale` is now the exact scale (kept in 0.25..4). Alpha was checked: same premultiplied upload and ONE / ONE_MINUS_SRC_ALPHA as captions. Price: one bitmap per distinct scale during a zoom or scale animation (Canvas redraws the glyphs every frame anyway). The 0.90 gate on the phone is not verified.
  - P0.4 (`9b11500`, Tier B, LOOK CHANGE where the gap failed): `FaceGeometry.mouthClearOfEyes` keeps the mouth top 0.07 r below the OPEN eye's lower edge along the neck axis (not the blink, gaze or take overshoot, so the mouth does not bob); an oval that already clears is returned unchanged (same object, bit-equal); otherwise it moves down, or is shortened if its bottom would pass 0.80 r. Both renderers call it only when the eyes are drawn. Evidence: `face_proto.py --mouth-gap`, sheets of six expressions times closed, half, wide open and the loud round vowel: 161 of 432 swept cases move, worst gap -0.37 r before, 0.07 r after. Legacy oracle tests untouched; no golden changed.
  - P0.8 (Tier C): `ValidationReport` merges findings with the same rule and fix sentence into one item that lists the ids (overlay-over-figure, figure-off-screen, parent-cycle, overlay-collision, text-box-overlap). The editor list and `validate` are unchanged.

- **RESOLVED (camera phase, see History above) — GLES export path has no
  camera zoom/pan/shake anywhere, Phase 1 through Phase 4** —
  `RigRenderer.draw()`'s `cameraZoom`/`cameraPanX`/`cameraPanY`/
  `cameraShakeIntensity` params are read from `engine.current*` and applied
  in the real `export()` call site (`canvas.save()` + `canvas.scale()` +
  `canvas.translate()`, wrapping background through figure), but
  `GlesFigureFrame.fromFkMatrices`/`exportGlesSmokeTest` have never taken
  or applied any of the four. Not something Phase 4 introduced — it's been
  true since Phase 1's FK matrices were first computed straight from
  `rootX`/`rootY`/`scale` with no transform layered on top. It became more
  visible in Phase 4 specifically because Canvas's background/scene
  rendering draws everything OVERSIZED (3x canvas) precisely to stay
  covered under a zoomed/panned camera — GLES's Phase 4 background/scene
  primitives are drawn exactly canvas-sized instead, which is correct
  ONLY as long as this gap remains (see `drawFigureFrame`'s own comment at
  the background-drawing call site). Fixing this properly means: (1)
  computing a camera transform matrix the same way `canvas.scale`+
  `canvas.translate` do, (2) applying it to every FK bone matrix before
  `fromFkMatrices` reads endpoints out of them, AND (3) re-sizing the
  Phase 4 background/scene primitives to the oversized convention Canvas
  already uses, all three as one unit — doing only part of this would
  make GLES either not respect camera moves at all (current state, at
  least consistent) or respect them for the figure but not the backdrop
  (worse — a visibly broken combination Canvas never produces). Deferred
  as one unit for that reason, not fixed piecemeal here.

- **GLES Phase 3: mouth renders at bottom of head, opens downward below
  it** — confirmed on first device run. The geometry in
  `computeMouthGeometry` places the mouth anchor at
  `hx + (nx - hx) * 0.42f * headScaleMultiplier` — i.e. 42% of the way
  from the head tip toward the neck. In the Canvas path (which uses the
  same extracted function as of Phase 3) that produces a mouth inside the
  head because `RigRenderer.draw()` draws the head bone tip-up (neck at
  bottom, crown at top), so "toward neck" is downward into the circle.
  Whether the GLES coordinates invert the y-axis relative to Canvas
  coordinates — the standard OpenGL clip-space vs. Canvas convention
  mismatch — was not verified on-device before Phase 3 shipped. The fix
  is likely a sign flip in `toClipY` or in the anchor offset direction
  inside `computeMouthGeometry` for the GLES path; needs on-device
  confirmation to determine which. Deferred deliberately — not fixing
  blindly from this environment without a way to verify the result.
  **UPDATE, likely superseded — see the "Feature-check script + device
  video review" entry under What's implemented, above:** the actual
  observed symptom turned out to be the eyes/mouth rotation bug, not a
  resting-position issue — baseline (non-rotated) frames from that
  session's video review show the mouth correctly placed. Left as
  written above rather than rewritten, per this file's own practice of
  recording what was actually decided at the time; treat the paragraph
  above as historical, not current status. Still worth a direct
  on-device look to formally close it out.

- **`argbToNV12` performance regression in Canvas export path** —
  identified across two commits: `dc1c11d` (smooth) → `88d7cb6` (no
  longer smooth, 30–60 min for 8-min video). Root cause: `argbToNV12`
  was rewritten from a simple synchronous loop into a `suspend` function
  that splits each frame into 4 chunks and launches them as
  `async(Dispatchers.Default)` coroutines. Three compounding problems:
  (1) coroutine dispatch/continuation overhead is a large fraction of the
  per-chunk work at 500K pixels/chunk; (2) `argbToNV12` is purely
  memory-bound — read an `IntArray`, write a `ByteArray` — and
  memory-bound workloads don't parallelize well on a shared mobile memory
  bus; (3) launching into `Dispatchers.Default` from within an already-
  running `Dispatchers.Default` context causes scheduling churn, not true
  parallelism, on a 2–4 core device. The same commit range also fixed
  `ExportSettings.dimensions()` so portrait 1080p exports now use the
  correct 1080×1920 canvas (3× more pixels per frame), amplifying the
  overhead further. Fix: revert `argbToNV12` to the single-threaded loop
  — zero allocation, no suspension, no thread contention. The correct
  code is at `dc1c11d` and doesn't need to be re-derived. Deferred
  because the Canvas export path is slated to be replaced entirely by the
  GLES Surface-input path; fixing a regression in code that's being
  retired is lower priority than finishing the replacement. If the GLES
  path takes longer than expected, revisit this first.

- **Surface-input export (OpenGL ES / `createInputSurface()`)** —
  confirmed to need a full OpenGL ES rendering rewrite, not a light
  retarget of the existing `lockHardwareCanvas()` path. Was deferred
  until there's a measured export-time baseline to justify the
  rewrite's cost against; that baseline now exists — an 8-minute
  video taking 30-60 minutes to export with the device heating up and
  sometimes freezing, reported after the argbToNV12 parallelization in
  `30d37e9`/`88d7cb6`, so the earlier bulk-`getPixels()` fix did NOT
  resolve this the way it resolved the prior multi-hour case. No longer
  deferred on the measurement question, and **no longer merely queued
  either — Phase 1 (EGL/thread/encoder scaffolding) landed, see the
  dated History entry above** for what was built and why.
  - Live preview (`AnimationSurfaceView`) currently shares the exact
    same `RigRenderer.draw()` Canvas path export uses via
    `holder.lockCanvas()` — this is why preview/export parity has held
    without much deliberate effort. **Resolved**: export-only, not a
    preview rewrite — see the History entry above for the full
    reasoning (tracked against the smoothness/performance/quality
    priority order) and the mitigation (GLES backend consumes the
    already-resolved FK matrices / `OverlayResolver` output rather than
    re-deriving animation logic, narrowing the drift risk rather than
    eliminating it).
- **Agreed priority order for currently-queued work** (this session,
  supersedes any earlier ordering — see this file's own note above
  about not letting docs describe stale state): (1) figureOpacity +
  inFrontOfFigure + thermal safety net — shipped this session, see
  above; (2) prompt guidance rewrite for motion-graphics-forward
  expressiveness — no code, already partially done as part of shipping
  figureOpacity/inFrontOfFigure's own prompt entries, may need a further
  pass once real AI-generated output using the new fields exists to
  react to; (3) a live visual overlay editor — tap to select, drag to
  reposition, mirroring `PoseEditorScreen`'s existing hit-test/drag/
  write-back pattern rather than inventing a new interaction model;
  (4) the GLES export rewrite above; (5) foot-plant IK for
  `walk_a`/`walk_b`, scoped as a walk-cycle-specific analytic correction,
  not a general arbitrary-target IK solver — **(5) is now implemented,
  NOT device-confirmed; see the "Walk cycle: analytic foot-plant hip-bob"
  entry above.** (4) and (5) deliberately
  ordered last — export/IK are both self-contained "under the hood"
  work, while (2) and (3) directly affect whether AI-generated output
  actually looks distinctive rather than samey, which was judged higher
  value to land first.
- **Full visual timeline editor** — scoped down to tap-to-seek only
  (`EventTimelineStrip`). Drag-to-reposition, long-press-to-delete, and
  tap-to-add were all originally scoped but explicitly cut: this
  environment has no way to compile-check or visually test Compose
  gesture code, and untested drag/long-press handling risks shipping
  something that looks correct in source but has a real on-device bug
  (gesture conflicts with parent scroll, wrong hit-test math, a drag
  threshold that never fires) that only surfaces on an actual build. The
  JSON text field remains the actual edit mechanism; the timeline strip
  is a navigation aid on top of it, not a replacement.

## Explicitly rejected

- **Tempo multiplier** — rejected as unnecessary given the AI already
  generates timestamped JSON with its own pacing; a manual multiplier
  would just let the app fight the AI's own timing decisions.
- **Silhouette mode** — redundant with the existing figure-color picker;
  a silhouette is just a figure color with implicit uniform fill, which
  the color picker already achieves without a separate mode/flag.
- **Amplitude-reactive background motion** — conflicts directly with "AI
  drives the pipeline" above, which this rejection predates but the same
  reasoning already covered: the app second-guessing narration loudness
  to move the background itself is exactly the "loud parts should zoom
  in" anti-pattern that section warns against. The AI can already produce
  the same effect with zero new code, since it's given the narration
  content directly and can write camera/scene changes into the JSON
  wherever it judges a moment deserves emphasis.
  **OVERRIDDEN 2026-10-09 by John; see WP3.7 of the V2 campaign brief
  (`docs/CAMPAIGN_BRIEF.md`).** The rejection above was about the app
  deciding on its own that loud parts should move things. John now wants
  audio-reactive visuals as Direction the AI opts into per layer
  (`audioReact`), evaluated deterministically from a stored envelope; the
  app still never adds reactivity by itself. The original text is kept
  unchanged for the record. Not yet implemented.
- **Auto-highlight reel as an app feature** — doesn't need to be one.
  "Highlight reel" decomposes cleanly into the existing model: trim/splice
  the best moments of the source narration into a new (shorter) audio
  file, start a normal new project with that audio, let the AI write a
  normal script for it. Every piece of that is already fully supported —
  there's no missing engine capability, just a workflow the prompt docs
  didn't call out explicitly until now (see PROMPT_CONSIDERATIONS.md).

## Key architectural facts

- `BakedKeyframe` and `CaptionCue` are both defined inside
  `TimelineCompiler.kt`, not separate files.
- `MouthShape` constants are defined inside `AmplitudeAnalyzer.kt`.
- `SceneShape` and `SceneAtmosphere` are separate objects in
  `engine/Scene.kt`, each with a `fromString()` that falls back to
  `NONE` for unrecognized input rather than throwing — a bad
  AI-generated value should degrade gracefully, not crash the render.
- Colors are ARGB `Long` (`0xAARRGGBB`) throughout `AppearanceSettings`
  and the new scene/overlay fields, for consistent JSON round-tripping.
  Where a raw hex literal above `0x7FFFFFFF` is needed as a `Paint`
  color (`Int`), it must be written with an explicit `L` suffix and
  `.toInt()` — Kotlin (unlike Java) does not implicitly widen an
  out-of-Int-range hex literal to fit; this caught several would-be
  compile errors during the scene/atmosphere rendering work.
- **`app/debug.keystore` is committed to the repo deliberately.**
  GitHub Actions runs on a fresh, stateless VM every build with no
  pre-existing `~/.android/debug.keystore`. Left unconfigured, AGP's
  default behavior is to auto-generate a brand new random debug keystore
  whenever that file is missing — meaning every CI build was silently
  signed with a DIFFERENT key, and Android correctly refuses to install
  an update signed with a different certificate than what's already on
  the phone (root cause of needing to uninstall before every single
  install, since the very first CI build). `app/build.gradle.kts` now
  explicitly points the `debug` signing config at this committed
  keystore (conventional `androiddebugkey`/`android` alias+passwords, the
  same values AGP's own auto-generated debug keystores always use) so
  every future build, on any machine, signs identically. This is a
  debug-only key never intended for Play Store distribution, so
  committing it carries none of the risk a release-signing key would.
  One-time consequence: the very next install after this fix still needs
  the uninstall-first treatment one last time (moving off whichever
  random key the last pre-fix CI build happened to generate onto this
  new stable one) — every install after that one should update in place.

- **Four-way video review: Canvas portrait/landscape, GLES portrait/landscape
  — everything confirmed; one new bug found (GLES secondary figure missing).**
  `new_test_9x16_1788738892995.mp4`, `new_test_16x9_1788738893524.mp4`,
  `new_test_gles_test_1788739601841.mp4`, `new_test_gles_test_1788740506300.mp4`.

  **Confirmed across all 4 renders via pixel measurement**: eyes at ~51-52%
  down the head (clear of mouth), mouth at ~76-77% down (clear of eyes and
  chin), walk cycle 26-27px bob (not dead-still), snow/stars visible,
  room/beach positioned off character, captions LEFT/RIGHT/all-four correct
  and legible. Rotation fix: 2 distinct eye clusters measured in lazy-pose
  frame across all 4 renders — no occlusion ambiguity remaining.

  **Canvas vs GLES parity**: face, scene shapes, atmospheres, captions all
  pixel-match between paths at matched timestamps.

  **One confirmed bug**: GLES does not render `"figure"`-type overlays
  (secondary figures). Orange secondary figure visible in Canvas at ~t=5s,
  absent in GLES. Root cause confirmed in source: `GlesFigureFrame.kt`
  line ~803 falls through to `null` for `"figure"` type — already noted
  in the class doc comment as unimplemented. Fix: implement the FK bone
  walk in `fromFkMatrices` for this type, mirroring Canvas's
  `drawSecondaryFigure()` which already handles it. Added to priority list.

  **Caption layout note**: in the all-four-simultaneously frame, "TOP"
  overlaps the head noticeably in portrait — `slot="upper"` at `y`=0.22
  puts it right at the figure's head height when the character stands at
  the default `rootAnchorY`. Not a rendering bug (it's rendering exactly
  where specified); just a useful data point that scripts placing "upper"
  text over a standing figure should use a lower font size or bump `y`
  down slightly.

- **Follow-up analysis of four-way video review: three more real issues found
  that the initial review missed.** Same four videos, more systematic
  second pass triggered by pushback on the initial "these are the only issues"
  assessment.

  **Issue 1 — Camera zoom useless in landscape (both paths):** At
  `cameraZoom=1.2f`, portrait figure goes from 41% to ~50% of canvas height
  (a subtle, intended effect). The SAME zoom in landscape takes the figure
  from 77% to ~92% of canvas height — nearly filling the entire frame, limbs
  filling the view, completely unusable. Root cause: `scale = minDim *
  characterScale`, and `minDim = min(canvasW, canvasH) = 1088` in both
  orientations, so the figure is the same size in pixels regardless of
  aspect ratio. In portrait (height=1920) that's 41% of frame height. In
  landscape (height=1088) that's 77% — already close to filling the vertical
  frame before any zoom is applied. The zoom formula itself is correct; the
  zoom VALUE that reads as "subtle" in portrait reads as "maxed out" in
  landscape. This needs either (a) orientation-aware zoom clamping or scaling,
  or (b) the demo script's zoom values being landscape-aware, or (c) both.
  Not fixed yet — documenting here as the real issue rather than a camera bug.

  **Issue 2 — Ground line carries forward through entire video (both paths):**
  `showGroundLine = true, groundLineColor = 0xFF4FC3F7` is set at t=0.0s and
  NEVER reset. Since `showGroundLine` is a snap field (carry-forward, no
  interpolation), the cyan line persists through every scene including
  mountains, room, beach — visually jarring in scenes where a cyan line
  doesn't belong. Fix: add `showGroundLine = false` to the t=1.5s event
  (scene transition to mountains) in `AnimScript.DEMO`. Or, if the intent
  is for the ground line to be on throughout: use a scene-appropriate color
  per scene. Neither is implemented yet.

  **Issue 3 — Secondary figure missing in GLES (confirmed more precisely):**
  Already documented in the initial review entry above. The zoomed-in
  orange figure visible in Canvas at t=4-5s is entirely absent from GLES.
  Confirmed `GlesFigureFrame.kt` line ~803 explicitly falls to `null`.

  **NOT confirmed as issues on re-analysis:**
  - Face (eyes/mouth) at open-mouth audio moment: re-examined zoomed. Eyes
    clearly separated from mouth — two distinct black circles with visible
    blue gap between them and the open mouth below. The overlap concern from
    the previous iteration (0.24 causing the eyes/mouth to merge) is fixed;
    the current positions (eyes 51-52% down, mouth 76-77% down at closed;
    mouth expands upward when open) leave adequate separation. Not reopening.
  - Walk cycle feet in landscape: feet land at 77% of canvas height,
    horizonY is 68% — feet are below the horizon by 102px, correct.
  - EDGE caption in landscape: cyan pixels confirmed present in the rightmost
    20% of the landscape frame in both Canvas and GLES.
  - Ground line at bottom of landscape: the visible cyan line IS the scripted
    ground line from t=0, not an artifact. It just needs to be reset.

- **Resolution of follow-up video issues & recent renderer fixes (`6a396a1`, `3fddab3`, `fb01edf`, `d04c069`, `4ec852a`):**
  The three issues documented in the follow-up analysis above, along with related
  renderer parity and overlay authoring gaps, have all been resolved and verified on device:

  - **GLES mountain geometry & gradient parity (`6a396a1`)**: Mountain geometry
    peak calculation and background gradient rendering parity unified between GLES
    and Canvas.
  - **Issue 1 resolved — Aspect-aware figure framing across orientations (`3fddab3`)**:
    Character scale dimension refactored from raw `minDim = min(w, h)` to
    `figureScaleDim = if (w < h) w.toFloat() else h * (9f / 16f)` across `RigRenderer`,
    `VideoExporter`, `AnimationSurfaceView`, and `GlesFigureFrame`. Anchoring scale
    to the 9:16 portrait reference prevents the figure from expanding to 77% of
    canvas height in 16:9 landscape before zoom, restoring camera zoom usability
    across orientations.
  - **Issue 3 resolved — GLES secondary figure rendering (`3fddab3`)**: Implemented
    `"figure"` overlay type in `GlesFigureFrame.kt` via `OverlayDrawCommand.Oval` and
    full FK matrix walk in `buildSecondaryFigureDraw`, matching `RigRenderer`'s
    Canvas implementation.
  - **Portrait-safe overlay text authoring guidance (`fb01edf`)**: Updated
    `PROMPT_CONSIDERATIONS.md` and `system_prompt.txt` with explicit planning heuristics
    for side-placed text in 9:16 portrait, accounting for horizontal text expansion
    relative to the central figure corridor.
  - **Issue 2 resolved — DEMO ground-line persistence (`d04c069`)**: Added
    `showGroundLine = false` to the `t = 1.5s` `ScriptEvent` in `AnimScript.DEMO`.
    Because `showGroundLine` is a snap field (carry-forward), setting it explicitly
    to `false` at the mountains scene transition ensures it is cleanly suppressed
    through all subsequent scenes (mountains, room, beach).
  - **Portrait DEMO caption clearance (`4ec852a`)**: Reduced `fontSize` from `0.07f`
    to `0.045f` for `caption_all_left` ("SIDE") and `caption_all_right` ("EDGE")
    in `AnimScript.DEMO`. Verified on physical device via exported MP4 pixel analysis:
    left clearance gap is 71 px (9.86% canvas width) and right clearance gap is
    55 px (7.64% canvas width), completely eliminating collision with the central figure.

- **V2 Overlay-Text Extension — Step 1: Caption Clamping + AppearanceSettings Wiring:**
  - **New `AppearanceSettings` caption fields & exact defaults**:
    - `captionTextSizeFraction: Float = 0.045f` (text size as a fraction of canvas height)
    - `captionMaxWidthFraction: Float = 0.88f` (maximum text block width as a fraction of canvas width)
    - `captionBottomMarginFraction: Float = 0.06f` (distance from bottom of canvas to bottom of caption box as fraction of canvas height)
    - `captionPaddingFraction: Float = 0.02f` (inner padding of caption box as fraction of canvas height)
    - `captionBgColor: Long = 0x99000000L` (semi-opaque black ARGB Long, identical to existing hard-coded `captionBgPaint`)
    - `captionTextColor: Long = 0xFFFFFFFFL` (white ARGB Long, identical to existing hard-coded `captionTextPaint` / `Color.WHITE`)
    - `captionMaxLines: Int = 0` (`0` means unlimited lines; positive integers enforce maximum rendered lines via `StaticLayout.Builder.setMaxLines` and end-line ellipsizing)
  - **Top-of-screen height clamp**:
    - Prevents caption boxes from extending off the top of the canvas (`boxTop >= 0f`). Available layout height is constrained to `(boxBottom - padding * 2f).coerceAtLeast(0f)`.
    - If layout height exceeds available height, `captionMaxLines` is applied (if positive) and `textSize` is iteratively reduced while preserving width constraints until the layout fits within available height or minimum font size is reached. If `layout.height` still exceeds `maxLayoutHeight` at minimum font size, a positive `fittingLines` count is derived from `maxLayoutHeight` and average line height and the `StaticLayout` is rebuilt with `setMaxLines(fittingLines)` and `TextUtils.TruncateAt.END` (decrementing `fittingLines` if needed until `layout.height <= maxLayoutHeight`), guaranteeing `layout.height + padding * 2f <= boxBottom` identically on Canvas and GLES.
  - **Backward compatibility & rendering parity**:
    - Projects without explicit caption appearance settings default to the exact existing values, maintaining pixel-identical rendering for non-overflowing captions.
    - The new fields and height clamping logic are wired into both Canvas (`RigRenderer.drawCaption`) and GLES (`GlesFigureFrame` and `GlesFrameRenderer.ensureCaptionTexture`) rendering paths, ensuring full visual parity across 9:16 portrait and 16:9 landscape.

- **V2 Overlay-Text Extension — Step 2: Overlay Text Word-Wrap:**
  - **Shared `StaticLayout` multiline wrapping (`RigRenderer.buildOverlayTextLayout`)**:
    - Replaced single-line `Paint.measureText` auto-shrinking for `type == "text"` overlays with automatic word-wrapping via Android `StaticLayout.Builder` within `maxWidth = (canvasW * 0.92f).toInt().coerceAtLeast(1)` (`lineSpacing = (0f, 1.1f)`, `includePad = false`).
    - Shared between Canvas (`RigRenderer.drawGmsText` + `cachedOverlayTextLayout`) and GLES (`GlesFrameRenderer.ensureOverlayTextTexture`) via `RigRenderer.buildOverlayTextLayout`, using each renderer's own thread-local `TextPaint` (`gmsTextPaint` / `overlayTextPaint` with `textAlign = Paint.Align.LEFT` and `Layout.Alignment` handling `"left"`, `"center"`, and `"right"`).
  - **Vertical centering & alignment preservation**:
    - Translates the layout vertically by `layoutTranslateY = -layout.height / 2f` so multiline blocks expand symmetrically upward and downward around the overlay's existing `(x, y)` anchor. For short 1-line text (`includePad = false`), `-layout.height / 2f + getLineBaseline(0)` equals `-(ascent + descent) / 2f`, preserving the exact single-line baseline position.
    - Translates horizontally by `layoutTranslateX` (`0f` for `"left"`, `-maxWidth / 2f` for `"center"`, `-maxWidth` for `"right"`) so horizontal alignment anchors accurately at local `x = 0` (`layer.x * canvasW`) across both single-line and multiline layouts.
    - Top-to-bottom `LinearGradient` spans `[0f, layout.height]` in the layout's translated coordinate space identically on Canvas and GLES.
  - **Single-word / unbreakable-token fallback**:
    - Sentences with multiple words wrap across lines at full requested `fontSize` (`canvasH * fontSizeFraction`) without shrinking.
    - Shrinks `textSize` only when an individual whitespace-delimited word/token exceeds `0.92f * canvasW` (or when a single-word token would be split across lines by `StaticLayout`), scaling proportionally and refining with a bounded guard loop down to `minTextSize = (canvasH * 0.01f).coerceAtLeast(1f)`.

- **V2 Overlay-Text Extension — Step 3: screenSpace Overlay Rendering:**
  - **New `OverlayLayer.screenSpace` field**: Added `screenSpace: Boolean = false` to `OverlayLayer`, propagated through `TimeResolvedOverlay.screenSpace` and `ResolvedOverlay.screenSpace`. Defaults to `false` for full backward compatibility; existing scripts omit the field and continue to render in world space transformed by camera zoom/pan/shake.
  - **Canvas implementation (`RigRenderer.draw`)**: Partitioned overlays into world-space (`!it.screenSpace`) and screen-space (`it.screenSpace`). World-space overlays remain inside the camera transform (behind/front of figure as configured). Screen-space overlays are rendered after `canvas.restore()` and atmosphere, before captions. Normal normalized `(x, y)` mapping (`canvas.translate(w * layer.x, h * layer.y)`), `scale`, `rotationDeg`, `opacity`, Step 2 multiline `StaticLayout` wrapping, alignment, and styling remain fully active while camera zoom, pan, and shake are completely bypassed.
  - **GLES implementation (`GlesFigureFrame` + `GlesFrameRenderer`)**: Added `screenOverlays: List<OverlayDraw> = emptyList()` to `GlesFigureFrame`. `fromFkMatrices` partitions `screenSpace` overlays and builds their draw commands directly in canvas coordinates without applying `transformOverlayDraw(it, camera)`. `GlesFrameRenderer.drawFigureFrame` draws `screenOverlays` after atmosphere commands and before captions, achieving pixel-exact parity with Canvas.

- **V2 Overlay-Text Extension — Step 4: Overlay `anim` Keyframes:**
  - **Schema & data model (`OverlayAnimKeyframe`)**: Added `@Serializable data class OverlayAnimKeyframe(val t: Float, val x: Float? = null, val y: Float? = null, val scale: Float? = null, val opacity: Float? = null, val rotationDeg: Float? = null, val ease: String = "linear")` and optional `val anim: List<OverlayAnimKeyframe>? = null` to `OverlayLayer`. Defaults to `null` ensuring 100% backward compatibility for existing scripts.
  - **Normalized `t` & deterministic evaluation**: `t` is normalized in `[0.0, 1.0]`, where `0.0` maps to `layer.startSec` and `1.0` maps to `layer.endSec`. Normalized progress `progress = ((timeSec - layer.startSec) / (layer.endSec - layer.startSec).coerceAtLeast(0.001f)).coerceIn(0f, 1f)` evaluates as a pure, stateless function of absolute playback time `timeSec`. Seeking and scrubbing directly to an arbitrary timestamp evaluates deterministically with zero replay loop. Pathological zero-duration layers are safely guarded against division by zero via `coerceAtLeast(0.001f)`.
  - **Interpolated properties & missing-property carry-forward**:
    - Interpolates `x`, `y`, `scale`, `opacity`, and `rotationDeg`.
    - Keyframes are sorted by `t` (clamped to `[0f, 1f]`). Virtual endpoints at `t = 0f` and `t = 1f` with `ease = "linear"` are prepended/appended if authored keyframes do not span `[0f, 1f]`.
    - In each segment `[k_i, k_{i+1}]`:
      - If both surrounding keyframes define a property (explicitly or via prior carry-forward), the property interpolates smoothly from the earlier value to the later keyframe's explicit value via `startVal + (targetVal - startVal) * easedT`.
      - If only the earlier keyframe defines the property, the earlier value carries forward without change throughout the segment (`targetVal == null -> startVal`).
      - If a later keyframe introduces a property that was never previously set at or before `k_i`, it starts from the layer's base resting value (`baseX`, `baseY`, `layer.scale`, `layer.opacity`, `layer.rotationDeg`) before interpolating into the target keyframe value.
      - If a property is never introduced across the entire keyframe sequence, it retains the base `OverlayLayer` value throughout.
  - **Segment easing semantics & closed vocabulary**:
    - Easing string `ease` on keyframe $k_i$ governs the interpolation segment beginning at $k_i$ and ending at $k_{i+1}$. The final keyframe's `ease` has no subsequent segment and does not affect interpolation.
    - Reuses the project's closed vocabulary via `EasingMath.ease`: `linear`, `ease_in`, `ease_out`, `ease_in_out`, `bounce`, `elastic_out`, `spring`, `back`, and `rigid`.
    - Added `"rigid" -> 1f` to `EasingMath.ease` so `rigid` immediately snaps to the segment's target value at progress $\ge 0$, maintaining unity with `PlaybackEngine`'s rigid event transition convention. Unrecognized easing strings gracefully fall back to linear `t`.
    - `ScriptValidator.validateOverlayLayers` checks keyframe `ease` values against `VALID_OVERLAY_ANIM_EASE`, reporting visible editor warnings for unknown ease names.
  - **Precedence over enter/exit transforms**:
    - When `anim` is present, animated properties explicitly controlled in `anim` (`hasAnimX`, `hasAnimY`, `hasAnimScale`, `hasAnimOpacity`, `hasAnimRotation`) take direct precedence over enter/exit transform offsets/multipliers (`offsetX`, `offsetY`, `scaleMul`, `opacityMul`), completely preventing double-application (e.g. keyframe opacity fading does not double-multiply with `enterStyle = "fade"`).
    - Other enter/exit transforms not controlled by keyframes (e.g. enter fade when only `x`/`y` are animated) and all non-transform layer features (`parentBone`, `parentLayer`, `screenSpace`, glow, text wrapping, etc.) remain fully functional.
  - **Parenting & Canvas/GLES parity**:
    - Animation resolves into local properties (`localX`, `localY`, `localScale`, `localRotationDeg`, `opacity`) inside Phase 1 (`OverlayResolver.resolveOne`), feeding into `TimeResolvedOverlay`.
    - Phase 2 `applyParenting` compounds local transforms into `ResolvedOverlay` world/screen coordinates once for Canvas and once for GLES with identical results, preserving `parentBone`, `parentLayer`, and `screenSpace` behaviors without duplicate interpolation logic in either renderer.

- **V2 Overlay-Text Extension — Step 5: Documentation Synchronization & Closed-Vocabulary Discipline:**
  - **Synchronized documentation surfaces**: Updated `app/src/main/assets/prompt/system_prompt.txt`, `PROMPT_CONSIDERATIONS.md`, and `V2_DECISIONS.md` to document the completed 5-step overlay-text extension.
  - **Documented multiline text word-wrapping**: Documented automatic word-wrapping at `~0.92` canvas width, vertical centering around `(x, y)` anchors, baseline preservation for single-line text, alignment anchoring (`left`, `center`, `right`), and unbreakable-token shrink-to-fit fallback.
  - **Documented `screenSpace`**: Documented `screenSpace: Boolean = false` schema field, viewport anchoring bypassing camera zoom/pan/shake, preservation of normalized `(x, y)` coordinate space, and non-collision-aware positioning guidelines.
  - **Documented `anim` keyframes & easing semantics**: Documented `OverlayAnimKeyframe` schema (`t`, `x`, `y`, `scale`, `opacity`, `rotationDeg`, `ease`), normalized `t` in `[0.0, 1.0]`, deterministic absolute-time scrub evaluation with zero replay, missing-property carry-forward, initial base-value fallback for newly introduced properties, segment easing starting at keyframe $k_i$, and the closed 9-value easing vocabulary (`linear`, `ease_in`, `ease_out`, `ease_in_out`, `bounce`, `elastic_out`, `spring`, `back`, `rigid` with `"rigid"` instant snap).
  - **Documented enter/exit precedence**: Made explicit that animated properties in `anim` take precedence over enter/exit offsets and multipliers (`offsetX`, `offsetY`, `scaleMul`, `opacityMul`) to prevent double-application, while non-animated enter/exit transforms remain active.
  - **Closed-vocabulary & intentional out-of-scope discipline**: Formalized strict adherence to documented enums and explicitly reinforced out-of-scope boundaries:
    - Motion-path curves (e.g. bezier trajectories)
    - Per-character or per-word animation (karaoke text reveals)
    - Layer blend-modes or masks
    - Continuous particle emitters (bursts remain single-beat)
    - Timeline editor UI
  - **Byte-identical prompt synchronization**: Verified byte-for-byte identity between `system_prompt.txt` and the production prompt block in `PROMPT_CONSIDERATIONS.md` via byte comparison.

- **Fullscreen Script Editor destination (`ScriptEditorScreen`) & Canvas layout normalization:**
  - **Problem & diagnosis**: In `EditorScreen`, the Script tab's JSON text field previously resided inside the shared `Column` alongside the preview canvas, `AudioBar`, `AmplitudeWaveform`, `EventTimelineStrip`, `OverlayTimelineStrip`, and scrubber `Slider`. None yielded when the software keyboard opened, even with the preview canvas shrunk to a 14% height workaround. The `imePadding` relayout caused an abrupt layout jump and squeezed the text field into an unusable sliver.
  - **Dedicated destination**: Added navigation route `editor/{projectId}/script?time={time}` with `ScriptEditorScreen`, mirroring `PoseEditorScreen`'s architecture. Contains ONLY: minimal top bar (back navigation icon, title, live parse status indicator), action row (Prompt, Import, Pose, Overlay menu at `currentTimeSec`), warnings/errors block, and `BasicTextField` filling all remaining screen space with scoped `imePadding`.
  - **Canvas height normalization**: Replaced the `if (selectedTab == 0) 0.14f else 0.38f` workaround with a uniform 0.38f across all tabs in `EditorScreen`. Re-enabled the preview aspect toggle across all tabs. Removed root `imePadding` from `EditorScreen`.
  - **Script tab entry point (Option A)**: `EditorScreen`'s Script tab now renders `ScriptSummaryPanel` with event/overlay counts, duration, live validation indicator, a monospace read-only preview card, and a prominent "Edit Script" button (tapping either the button or preview card navigates to the fullscreen editor, preserving the current playhead timestamp for overlay insertions).
  - **Single source of truth & state preservation**: `MainViewModel` remains the authoritative source of truth (`_scriptText`, `_scriptError`, `_scriptWarnings`, `_activeProject`). When navigating between `EditorScreen` and `ScriptEditorScreen`, `MainViewModel` preserves in-progress raw text and validation state across backstack pushes and pops with zero data loss and no second source of truth.
  - **Pose Library integration**: Opening the pose library from `ScriptEditorScreen` reuses the existing `POSES` composable wiring (`parentEntry.destination.route.startsWith("editor")`), inserting the chosen pose directly into `MainViewModel` and popping back into `ScriptEditorScreen`.

- **Appearance tab sub-categories reorganization & pinned Presets strip:**
  - **Problem & diagnosis**: `AppearancePanel` in `EditorScreen` previously rendered nine distinct sections sequentially in a single massive vertical `Column`: Presets, Colors, Character, Scene, Audio Response, Motion & Face, Reference Overlay, Background Music, and Sound Effects. This required excessive vertical scrolling to reach audio or reference controls, and made navigating between related visual settings cumbersome on mobile screens.
  - **Five-category grouping**:
    1. **Character**: Colors (figure, preview/export background) + Character & Face controls (scale, stroke width, joint radius, root anchor X/Y, show joints in preview/export, show grid, show mouth, mouth color, head size, neck length, show eyes, eye color, eye spacing, eye vertical position, eye aspect ratio, eyebrow color, eyebrow expression hint) + "Reset appearance to defaults" action.
    2. **Scene**: Background gradient (style toggle, bottom gradient color) + Ground line (toggle, color picker, Y-fraction position slider).
    3. **Motion**: Audio Response controls (enable amplitude motion, silence threshold, talk torso amplitude, head nod amplitude, talk frequency, smoothing, arm sway, idle breath amplitude) + Motion & Face controls (spring feel on every transition, natural idle blinking, idle fidget during pauses, fidget amplitude) + "Reset audio response to defaults" action.
    4. **Reference**: Reference Overlay controls (None / Image / Text selector, image picker/remover, 4-way crop sliders, text input, text color, backdrop switch, position X/Y, size slider, in-front-of-figure toggle).
    5. **Audio**: Background Music controls (music picker/remover, music volume, narration volume, loop toggle) + Sound Effects (clip list with ID rename, delete, volume slider, add sound effect picker, and bundled CC0 starter sound library chips with "Add all").
  - **Persistent pinned Presets strip**: `Presets` remains a persistent horizontal strip pinned above the `ScrollableTabRow` sub-category selector rather than becoming a sub-category. Because presets alter cross-cutting visual properties across colors, character geometry, and scene styling, keeping the preset strip permanently accessible allows users to apply or save presets from any sub-category without navigating away.
  - **Visual language & nested scrolling discipline**: Uses Material 3 `ScrollableTabRow` with matching `surface`/`primary` colors and `16.dp` edge padding, consistent with the top-level Script/Appearance/Export `TabRow`. Pinned `PresetsStrip` sits above the category selector, separated by a subtle divider. Only the selected sub-category's controls are rendered below the tab row inside an independent vertically scrollable container (`Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)`), eliminating nested vertical scrolling conflicts and preserving independent scroll positions per category.
  - **Zero behavioral or rendering changes**: All 18 callbacks, pickers, dialogs, defaults, ranges, and conditional visibility rules were preserved verbatim without touching underlying appearance data classes or rendering pipelines.

- **Consolidated draggable timeline (`ConsolidatedTimeline`) & intentional reversal of tap-only timeline interaction:**
  - **Problem & diagnosis**: `EditorScreen` previously rendered four separate stacked controls between `AudioBar` and the top `TabRow`: `AmplitudeWaveform`, `EventTimelineStrip`, `OverlayTimelineStrip`, and a separate scrubber `Slider`. These occupied separate vertical bands, required users to grab a small dedicated slider thumb rather than manipulating the timeline surface directly, and suffered from horizontal coordinate misalignment because Material 3 `Slider`'s internal thumb inset did not match the edge-to-edge `Canvas` strips above it.
  - **Explicit design reversal**: Earlier V2 decisions (`EventTimelineStrip` and `OverlayTimelineStrip`) deliberately restricted timeline strips to tap-only (`detectTapGestures`) navigation while relying on a separate `Slider` for scrubbing. This decision is **intentionally reversed**: consolidating the amplitude waveform, overlay layer spans, event markers, and playhead into a single direct-manipulation surface makes drag-to-scrub immediately discoverable, guarantees pixel-exact alignment across all layers, and eliminates the redundant scrubber `Slider`. (Note: event/overlay creation and property editing remain driven by the JSON script and toolbar actions rather than drag-to-edit-event handles).
  - **Shared `Canvas` & layering order**: `ConsolidatedTimeline` renders all timeline layers inside one shared `Canvas` using a unified `timeToX` / `xToTime` mapping over `[0, size.width]`:
    1. **Waveform / track baseline**: Subtle rounded track container + center baseline (ensuring visibility before audio is imported) + audio amplitude bars (`primary @ 0.45f`, up to 85% height).
    2. **Overlay spans**: Rounded horizontal bars in the upper band (`tertiary @ 0.82f`, spanning `[startSec, endSec)`).
    3. **Event markers**: Vertical ticks (`primary @ 0.90f`) topped with circular pips at each `ScriptEvent.timeSec`.
    4. **Playhead**: Full-height high-contrast vertical line + top handle cap at `scrubberPos`.
  - **Direct drag + tap-to-nearest snapping (`awaitEachGesture`)**: Keyed on `Unit` with `rememberUpdatedState` so `scrubberPos` updates never cancel an active drag. Continuous horizontal dragging maps pointer `x` directly to project time (`[0f, totalDuration]`) and invokes `seekPlayback`. A simple tap (within `touchSlop`) snaps to the nearest `ScriptEvent.timeSec` or `OverlayLayer.startSec` within an `18.dp` hit radius (preserving the existing `"pose @ 1.5s"` and `"id 1.0s–3.0s"` inspection labels), or seeks directly to the tapped timestamp when tapping open timeline space.
  - **Animated expand/collapse target**: Normally compact (`36.dp` canvas + `16.dp` clock/label header), expanding smoothly via `animateDpAsState` (`Spring.DampingRatioNoBouncy`) to `68.dp` immediately on touch-down/drag and settling back `1200ms` after pointer release without affecting horizontal coordinate mapping.

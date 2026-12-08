# RigScript V2: release notes

Status: every change below is VERIFIED-BY-CI (compiled, unit tests green, see `IMPLEMENTATION_LOG.md` for run ids) and NOT device-tested. `TEST_CHECKLIST.md` lists what to try on a phone, newest steps last.

## Phase 1: export you can trust
- One shared audio unit for every export path; a hardened mixer (streaming mix, tolerant finish on encoders that never send the end marker).
- OpenGL ES as a real export backend, chosen by `AUTO` after an on-device check; parity fixes with the Canvas renderer.
- Self-test and diagnostics screen, quick check, a Quick Preview muxer regression fixed.

## Phase 2: acting
- Acting intensity (Off, Subtle, Normal, Bold; Normal is the default): per-joint timing, wind-up, settle, moving holds.
- Face: blended expressions, brows, gaze; speech with continuous mouth opening from the envelope.
- Intent verbs and emotes in the script; mood idles (breathing follows the expression).

## Phase 3: motion graphics
- Kinetic text (word and character modes), behaviors (oscillate, orbit, drift, pulse, follow), counters and charts.
- Named beats (`markers`, `"@name"` times) and an onset detector.
- Transitions, continuous emitters, audio-reactive overlays and camera (`audioReact`, `cameraReact`).
- Validator with rule ids, repair hints and a Copy repair prompt.

## Phase 4: the AI loop
- Optional timed transcript; prompt pack; five dialects; a rewritten base prompt that documents every field.
- Review sheet export (frames and motion strips plus a review prompt) and JSON patch apply with undo.

## Phase 5: breadth
- Export shapes 1:1 and 4:5 beside 9:16 and 16:9; SRT subtitles from the script's captions with a share button.
- Validator INFO note `transcript-coverage` for spoken lines with nothing happening.
- Optional hands and feet (Settings, off by default).
- Design note for a second speaking character (`V2_DECISIONS.md`, WP5.3), not built.

## Compatibility
Scripts and projects from before V2 load and render as before: every new field is optional with a legacy default, and the legacy JSON captures and goldens are tests. The Room schema was not changed.

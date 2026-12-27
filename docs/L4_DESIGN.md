# L4.0 design note: audio, drawing, media, removing the built-ins

Status: SIGNED OFF by John, 23 Dec 2026 ("Yes to all"). L4.1 and L4.2 are built (`engine/audio/`, the Sounds tab); so is L4.3 (the presets are generated Kotlin, not JSON text), L4.4, L4.6, L4.5 (video: at most 4 decoders rather than one video at a time) L4.7a (speed, reverse, filters, colour), L4.7b (imported sounds drive the mouth and reactions) and L4.7c (the step grid). Every part is built.

## 0. Measured first (L4.0 experiments)

| What | Result | Where |
|---|---|---|
| Synth, 16 voices with a filter each, 30 s | 63 to 75x real time | JVM, sandbox CPU |
| Three cue recipes, deterministic | 3 to 13 ms each (numpy) | `tools/acting_proto/synth_proto.py` |
| Low-pass at 1800 Hz on noise, 7-9 kHz vs 0.1-1 kHz | one-pole -12.3 dB, state-variable -27.6 dB | same |
| 2637 Hz square, alias energy under 15 kHz | naive -15.6 dB, PolyBLEP -45.2 dB | same |
| 1,000 cubic strokes, 32 segments each | about 1 ms warm, 21 ms cold, 64,000 vertices | JVM |
| Decode a 12 MP JPEG: full, 1/2, 1/4 | 66 ms (45 MB), 37 ms (11 MB), 28 ms (2 MB) | emulator, run of a006d21 |
| Texture upload 512, 1024, 2048 square | 0, 2, 24 ms | emulator, software GL |
| Video 1088x1920, `MediaMetadataRetriever` exact frame | random median 2.6 s (max 4.0 s), consecutive 281 ms | emulator |

A phone is slower than the sandbox and differs from the emulator. These show orders of magnitude only; the device numbers come from the final device pass.

## 1. What all four share

- **One document, one patch path.** New sections `audio` and `media` (and `drawing` inside the script) go through `DocStore.apply`, so undo, the two views, the Live tab and AI patches work with no new mechanism.
- **Registry.** Scalar settings of recipes, placements and styles are `SettingDef`-style rows, per item (a new "item schema": the same fields, addressed under a list index). This is the one extension the registry needs.
- **I3.** The engine resolves time to plain state; renderers only draw.
- **Stored size.** Recipes and paths are small. Media and samples are files in the project folder; the document holds ids. The sliced row read (L3.3a) covers big documents.
- **Degrade.** Unknown kinds and fields warn and are skipped. A missing file draws a placeholder and warns.

## 2. Synthesized audio (L4.1, L4.2)

**Already there:** `AudioMixer` (mix, soft limit, streaming AAC), `AudioMath.PlacedEffect`, sound cues on events, markers, onsets and bands. A rendered cue is just another PCM effect, so the mixer does not change shape.

```json
"audio": {
  "recipes": [{"id": "chime", "len": 1.2, "seed": 1, "voices": [
    {"wave": "sine", "note": "C5", "at": 0.0, "dur": 0.9, "adsr": [0.005, 0.3, 0.25, 0.4], "gain": 0.3,
     "slideTo": null, "filter": {"type": "low", "hz": 4000, "q": 0.7}, "lfo": null}],
    "delay": null}],
  "music": [{"id": "bed", "bpm": 96, "bars": 8, "seed": 3, "tracks": [{"recipe": "pluck", "pattern": "C4 . E4 . G4 . E4 ."}]}],
  "cues": [{"recipe": "chime", "at": 3.5, "gain": 0.8}, {"music": "bed", "at": "@intro"}]
}
```

- An event's existing `soundEffect: "chime"` also resolves to a recipe id (imported clip first, then recipe), so today's scripts and the AI's habit keep working.
- Primitives: sine, triangle, saw, square (PolyBLEP), seeded noise; ADSR; state-variable low, high, band; one LFO (pitch, gain or cutoff); one delay; a note pattern with tempo.
- **Format:** 44.1 kHz, mono per voice with a `pan`, mixed to the mixer's stereo. At most 32 sounding voices and 30 s per recipe (guards, named when hit). Peak held by the existing soft limiter; no loudness normalising.
- **Parity:** one pure renderer to a ShortArray, cached by a hash of the recipe. Preview and export read the same samples. Sine and noise use integer phase and a local generator so a recipe renders bit-exactly on every device.
- **Budget:** render at least 20x real time on the phone; cache at most 20 MB.
- **Tests:** determinism, envelope timing, spectrum (the two filter and alias numbers above as thresholds), null test against the export mix, speed.
- **UI:** a Sounds tab: list, audition button, registry sliders per voice. Music patterns are edited as text.

## 3. Drawing and synthesized backgrounds (L4.6)

**Already there:** overlay layers (window, enter and exit, anim keyframes, parenting, behaviors), `PolygonFringe` anti-aliasing for GLES, `TrailGeometry`, scene shapes and background styles.

One new overlay `type: "path"`, so it inherits every overlay feature:

```json
{"type": "path", "startSec": 0, "endSec": 8, "d": "M0.1 0.8 C0.3 0.6 0.6 0.9 0.9 0.7",
 "stroke": 4294967295, "strokeWidth": 0.01, "fill": null, "reveal": [0, 1.5],
 "repeat": {"count": 12, "dx": 0.07, "dy": 0, "jitter": 0.01, "seed": 4}}
```

- `d` accepts only `M L C Q Z` with absolute canvas fractions. `reveal` draws the stroke on over time (the start of the hand-drawn feel). `repeat` covers radial and grid backgrounds together with `rotate`.
- A shared pure tessellator gives triangles with per-vertex width; Canvas and GLES draw the same triangles (I3). The later hand-drawn phase is then a filter on those points and widths, not a second renderer.
- The drawing tool: finger strokes, simplified (Douglas-Peucker), written as `d`. The tool and the JSON are the same data.
- Today's background styles are not converted; recipes are added beside them (converting would change old looks for no gain).
- **Budget:** 2 ms per frame for 200 visible strokes on the phone. **Tests:** parse round trip, tessellation goldens, Canvas/GLES parity, seeded repeat determinism.

## 4. Media on the timeline (L4.4 images and audio, L4.5 video)

**Already there:** the reference overlay (image, crop, window, both renderers), file import and copy into the app, the mixer for audio clips, overlay placement and keyframes.

```json
"media": [{"id": "m1", "kind": "image", "name": "map.jpg", "width": 4000, "height": 3000}],
"script": {"overlayLayers": [{"type": "media", "media": "m1", "startSec": 2, "endSec": 9,
  "x": 0.5, "y": 0.4, "width": 0.8, "fit": "cover", "trimSec": 0, "gain": 1}]}
```

- The library entry is `readOnly` (John imports; the AI places by id). Placement is an overlay layer, so windows, fades, keyframes and order need nothing new.
- **Files are copied** into the project folder. The originals are never written.
- **Images:** decoded off the main thread, downsampled to at most 2048 px on the long side, cached (64 MB budget, least recently used). GLES uploads once per cached bitmap.
- **Audio clips:** trimmed PCM into the mixer as placed effects; long clips stream as music does.
- **Video (after images are green and measured):** `MediaMetadataRetriever` is ruled out (281 ms even for consecutive frames). Export decodes forward with `MediaCodec` and takes the frame at `t - startSec + trimSec`; preview may show the nearest cached frame while scrubbing. A frame at t is defined by the file and t alone (I2). Limit: one video visible at a time at first. Heat and speed are measured on a 3-minute export before anything is promised.
- Missing file: a labelled placeholder plus a warning. Formats: what Android decodes (JPEG, PNG, WebP; MP3, AAC, WAV; H.264 MP4).

## 5. Removing the built-in audio (L4.3)

- Inventory: 14 files in `assets/sfx`, `BuiltInSoundEffects`, the editor's browse list, `importBuiltInSoundEffect`, `ExportAudioPlanTest`, `LegacyJsonTest`, `project_def.json`.
- 14 preset recipes with the same ids, shipped as JSON text. Clips already imported into projects are files and stay.
- They will sound similar, not identical. I compare spectrograms side by side before deleting; John's ear is the final judge at the device pass.

## 6. Order and size

L4.1 synth core, L4.2 synth in the app, L4.3 replace built-ins, L4.4 images and audio clips, L4.6 drawing, L4.5 video. **Change from the brief (J7):** drawing before video, because drawing is pure Kotlin that CI can verify, it feeds the hand-drawn phase, and video can only be proven on a device.

## 7. Decisions for John (the recommendation stands unless changed)

1. Sign off this design and start L4.1. **Recommended: yes.**
2. Order: drawing before video. **Recommended: yes.**
3. Video clips carry their own sound. **Recommended: yes, with `gain` 0 to mute.**
4. The 14 replacement sounds may differ a little from today's. **Recommended: accept.**

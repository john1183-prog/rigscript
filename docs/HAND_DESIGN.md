# Design note: the hand-drawn look

Status: **AWAITING SIGN-OFF** (27 Dec 2026). No product code yet. Prototype: `tools/acting_proto/hand_proto.py`, drawing the real engine's poses (`hand_demo.json`, acting Normal). The face in the prototype is simplified; the app keeps its own.

## What was looked at
- The prototype's video, sheets and strength comparison. The hand line makes limbs readable where today's thick bars merge, above all with the arms down.
- `ClaudeAnimationBase` and `PDoomVideo`. What carries over: line "boil" reseeded a few times a second and keyed per element so one moving thing does not shake the rest; poses held for two frames ("on twos"); an ink stroke that starts heavier than it ends; paper grain and vignette. What does not: their watercolour brush (a browser library). Their timing rules (one thing to read at a time) belong in the prompt, not the engine.

## The ingredients
All are project settings, all off by default, so no stored project changes. Each gets a control, a Settings Sheet line and JSON from the one registry.

| Setting (`appearance/...`) | Off | Proposed "on" | What it does |
|---|---|---|---|
| `handWobble` | 0 | 0.22 | the line strays from true, by a share of its width |
| `handTaper` | 0 | 0.6 | pressure: heavier start, lighter end |
| `handBoilFps` | 0 | 8 | how often the line is redrawn (0 keeps it still) |
| `handHoldFps` | 0 | 12 | poses held, as in drawn animation; camera, text and sound stay smooth |
| `paperGrain` | 0 | 0.5 | grain and vignette over your own background colour |

With wobble or taper above 0 the figure is drawn as strokes: each arm and leg one line with a soft elbow or knee, a slightly curved back, the head a ring drawn once that overshoots its start.

## Where it sits
- New pure package `engine/hand/`: figure and shapes become strokes, strokes become triangles. Canvas and GLES draw the same triangles (I3), through the path mesh drawings already use. No second renderer.
- Determinism (I2): the noise is an integer hash of (element name, drawing number), and the drawing number is `floor(t * handBoilFps)`. A seek gives the same picture as playing to it. Kotlin is pinned to the Python by reference rows.
- Overlays: shapes, drawings and chart bars get the same line; a layer can say `"hand": false`. Text is left as it is.

## Cost
- A figure is about 7 strokes, a few thousand vertices. The L4.0 experiment tessellated 1,000 cubic strokes in about 1 ms on a desktop JVM, so a figure is expected to be far below 1 ms. **Not measured on a phone.**
- Many drawn shapes are cached per drawing number (8 a second rebuilds, not 30). Paper is made once and laid over each frame; its export cost gets measured on the emulator before it is kept.

## Order of work
1. H1: the stroke core, pure, with reference rows and contact sheets.
2. H2: the figure on both renderers, the settings, emulator parity.
3. H3: shapes, drawings, charts.
4. H4: paper, the prompt, checklist steps.

## Not in this phase
Watercolour, a handwriting font, new poses, and the planted-foot walk (on your deferred list; say if you want it here).

## Decisions for you (the recommendation stands unless you change it)
1. Off by default, switched on by you or the AI. **Recommended: yes.**
2. The head as a drawn ring rather than a filled disc. **Recommended: ring.**
3. Strength: the middle of the comparison, boil 8 a second. **Recommended: yes.**
4. Holding poses at 12 a second belongs to the look. **Recommended: yes, as its own setting.**
5. In this style, draw the head after the arms, because the wave crosses the face (it does today too). **Recommended: yes, in this style only.**

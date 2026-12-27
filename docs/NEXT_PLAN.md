# Plan after V3

Written 27 Dec 2026 from John's answers. No code for any of it yet. Aim: nothing a person or an AI wants to make should be blocked by the app, and it stays light.

## Signed off
The hand-drawn look (`docs/HAND_DESIGN.md`), with John's changes recorded there. Prepare the figure for a 3D look, turning and rotation. The hand style is optional, switchable, and works on any number of secondary figures at once. Do the limits left by V3.

## Facts found in the code (27 Dec)
- Canvas export: software bitmap, `getPixels`, then an ARGB to NV12 loop in Kotlin, one frame after another (`VideoExporter.kt`). Splitting that loop across threads was tried before and was far slower: do not repeat it.
- The 15 minute run (3:42 at 1080p 9:16) used Canvas. GLES was refused at 1080p then (fixed in 9dabac5, not tried on the phone since) and failed the self-test's text sharpness (0.61, needs 0.90), which also keeps `AUTO` on Canvas.
- A secondary figure is one frozen pose with a fixed face and no mouth, drawn by separate code in each renderer.

## Order
1. **T0, turn prototype** (Python, video): joints with depth, turning, front to back, the face moving round the head. Needs John's yes before porting. Do not wait for it: go on with 2 to 6.
2. **P1, export speed.** Time each stage first. Likely fixes: draw to the encoder's input surface (no CPU colour conversion), and make GLES text pass the sharpness check. Done: before and after per frame from the emulator. Claim nothing about the phone.
3. **P2, drawing edits.** Erase whole strokes, erase parts of a stroke (the path is split), drag points. The result is still plain path layers, one undo step each.
4. **P3, video reverse.** Make a reversed copy once, keep it, play it forward. Say its size before making it. Then, if they fit: speed and colour keyframes, speed that keeps the pitch.
5. **P4, export formats.** GIF, an animated format with transparency (APNG or animated WebP, whichever measures better), a PNG sequence, one still frame, sound only. Write the small containers here rather than add a library. WebM only if the phone has an encoder; check whether Android can store its transparency before offering that.
6. **H1, stroke core** (independent of the turn work).
7. **F1, one figure model** (after T0's yes): a skeleton that is data, joints with depth, `turn` per figure, any number of figures, each with its own poses, expressions, gestures, mouth and style over time. At `turn` 0 an old project must look as it does today.
8. **H2 to H4** on that model, with the style switchable per project and per figure.
9. The features John picks below.

## Suggested features (John picks in the session message)
1. Any character, not only a stick figure: skeleton and shapes as data (animals, objects, creatures). Design F1 so this fits.
2. Puppeteering by touch: drag while it plays, and keyframes are written into the document.
3. Expressions for numbers: a property follows time, loudness or the beat. Small, safe, compiled once.
4. Reusable groups: build a thing once, place many copies.
5. Depth scenes: layers at distances, camera parallax, ground shadows.
6. Morphing between drawings; masks, gradients, blend modes.
7. Soft parts that swing by themselves: hair, capes, tails.
8. Planted-foot walking and "walk to here" (on the deferred list).

## Unchanged
No phone testing until the whole roadmap is done. Old projects load and look the same. Preview and export match. The later phase (lighter, faster, more intuitive) still follows.

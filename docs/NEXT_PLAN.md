# Plan after V3

Written 27 Dec 2026 from John's answers, all features approved the same day. No code for any of it yet. Aim: nothing a person or an AI wants to make should be blocked by the app, and it stays light.

## Signed off
The hand-drawn look (`docs/HAND_DESIGN.md`), with John's changes recorded there. Prepare the figure for a 3D look, turning and rotation. The hand style is optional, switchable, and works on any number of secondary figures at once. Do the limits left by V3.

## Facts found in the code (27 Dec)
- Canvas export: software bitmap, `getPixels`, then an ARGB to NV12 loop in Kotlin, one frame after another (`VideoExporter.kt`). Splitting that loop across threads was tried before and was far slower: do not repeat it.
- The 15 minute run (3:42 at 1080p 9:16) used Canvas. GLES was refused at 1080p then (fixed in 9dabac5, not tried on the phone since) and failed the self-test's text sharpness (0.61, needs 0.90), which also keeps `AUTO` on Canvas.
- A secondary figure is one frozen pose with a fixed face and no mouth, drawn by separate code in each renderer.

## Walking (John: "especially"; today's is terrible)
Why, from a render on 27 Dec: `walk_a` and `walk_b` are two held poses swapped with no passing position, so the legs snap between two shapes; the position moves by `figureX` apart from the legs, so the feet slide; `WALK_POSE_PAIR` patches only the height.

Build it new, on the figure model:
- A `walk` instruction in the document (and a control): which figure, where to or how long, a style.
- A planted foot does not move. The hips travel over it, legs are solved from hip and foot (two bones), knees only bend the right way, arms swing against the legs, the body rises and falls twice a stride.
- One continuous cycle through contact, down, passing and up. A real start and stop. The figure turns to face where it goes.
- Styles: normal, brisk, stroll, tired, happy, sneak, march, run (both feet off the ground for a moment).
- Custom: change any number of a style (pace, stride, bounce, lean, arm swing, knee lift, hip sway) by sliders or JSON, and save it by name in the project.
- Done when: a planted foot moves 0 px (measured), no knee bends backwards, the styles can be told apart in a video, a seek gives the same frame as playing.
- `walk_a` and `walk_b` stay, so old projects look the same. The AI prompt says to use `walk`.

## All features (John approved all eight, 27 Dec)
1. Any character, not only a stick figure: skeleton and shapes as data (animals, objects, creatures). Part of F1.
2. Puppeteering by touch: drag while it plays, and keyframes are written into the document.
3. Expressions for numbers: a property follows time, loudness or the beat. Small, safe, compiled once.
4. Reusable groups: build a thing once, place many copies.
5. Depth scenes: layers at distances, camera parallax, ground shadows.
6. Morphing between drawings; masks, gradients, blend modes.
7. Soft parts that swing by themselves: hair, capes, tails.
8. Planted-foot walking and "walk to here": the section above.

Suggest more whenever something cannot be made in the app.

## Order
1. **T0, walk and turn prototype** (Python, one video): planted feet, the styles side by side, turning while walking, joints with depth, the face moving round the head. APPROVED 29 Dec 2026; port it as in `docs/WALK_DESIGN.md`.
2. While it waits:
   - **P1, export speed. DONE (43):** encoder-surface input, chosen per size by measurement; the emulator is faster without it. Asked:
   Time each stage first. Likely fixes: draw to the encoder's input surface (no CPU colour conversion), and make GLES text pass the sharpness check. Done: before and after per frame from the emulator. Claim nothing about the phone.
   - **P2, drawing edits. DONE (43).** Erase whole strokes, erase parts of a stroke (the path is split), drag points. The result is still plain path layers, one undo step each.
   - **P3, video reverse. DONE (43)** without a second copy: the decoder keeps frames while going backwards. Then, if they fit: speed and colour keyframes, speed that keeps the pitch.
   - **P4, export formats.** GIF, an animated format with transparency (APNG or animated WebP, whichever measures better), a PNG sequence, one still frame, sound only. Write the small containers here rather than add a library. WebM only if the phone has an encoder; check whether Android can store its transparency before offering that.
   - **H1, stroke core** of the hand-drawn look.
3. **Now** (the yes is given), in this order, then P4 and H1 before H2:
   - **F1, one figure model:** a skeleton that is data (so any character fits), joints with depth, `turn` per figure, any number of figures, each with its own poses, expressions, gestures, mouth and style over time. At `turn` 0 an old project looks as it does today.
   - **W, walking.**
   - **H2 to H4**, the hand-drawn look, switchable per project and per figure.
4. Features 2 to 7, in that order.

## Unchanged
No phone testing until the whole roadmap is done. Old projects load and look the same. Preview and export match. The later phase (lighter, faster, more intuitive) still follows.

## Added and approved by John, 29 Dec 2026 (after features 2 to 7)
8. **Stairs and slopes:** the ground is a height the footstep planner lands on.
9. **Sitting, kneeling, falling and getting up,** the body resting on the ground or a seat.
10. **Two figures holding hands or passing an object,** arms solved toward a shared point like the legs.

# RigScript — AI Script-Generation Prompt Considerations

## Final consolidated prompt (ready to use)

Everything below this section is engineering notes — the reasoning behind
each field, kept for future maintainers. This section is the actual text
to hand the external AI model as its system prompt, paired with a timed
voiceover transcript as the user message for each video.

**Correction from the previous version of this section**: it had the
top-level JSON shape wrong (a bare array) and omitted `blinkEvents`
entirely. Both are fixed below, checked directly against
`AnimScript.kt`/`ScriptEvent`'s actual doc comments and the real pose
list in `StickFigureRig.kt` rather than reconstructed from memory — the
same "verify against the repo, don't trust an earlier draft" discipline
this project has needed more than once already (see `V2_DECISIONS.md`'s
History section).

It's scoped deliberately to the JSON script only — it does NOT cover
figure appearance (colors, outline, head size, glow, etc.). Those are
manual per-project settings in the Appearance tab and are never something
the AI reasons about. See "Explicit exclusions" below for why that
boundary is enforced, not just a convenience.

```
You write the timestamped JSON script that RigScript turns into a stick-figure video synced to narration. A human reviews only your JSON before export, so treat every timing and framing choice as final, not a rough draft. This works for ANY topic (education, story, religious teaching, product explainer, whatever the transcript covers); nothing below is topic-specific.

== WHAT YOU RECEIVE ==
A timed voiceover transcript: spoken text in segments, each with a start time in seconds (ideally also an end time or the total duration). Segments may be per sentence, phrase or word; work with what you get. No end time for the last segment: infer one from speaking pace and hold the final pose. No total duration: the last segment's end is the end of the video.
The message may append more sections: a DIALECT (a house style to follow), this project's SOUND EFFECT LIBRARY, PICTURES, SOUNDS AND VIDEOS the user imported, SUGGESTED BEATS (loud moments detected in the audio, named b1, b2, ...), the TRANSCRIPT and OUTPUT RULES. Follow them. They never add fields beyond this document.

== HOW TO WORK (think it through silently; output only the JSON) ==
1. Logline: one sentence, what the viewer should know or feel at the end.
2. Arc: hook, build, turn, resolution. Where energy peaks, where it rests.
3. One recurring motif: a single visual device (a color, a shape, a pose, one layer) that returns at the structural beats and echoes at the close.
4. Beats: cut the narration at structural shifts (a new point, a scene change, a reveal, a feeling). For each beat decide what it READS as (a claim, a list item, a number, a joke, a turn, a rest) and its strategy: the one or two devices that carry it (pose and act, an overlay, a camera move, a scene change, a sound), or deliberately nothing.
5. Name the beats that matter as markers, place events and layers on them, then write the JSON.
The engine owns animation craft: easing overlap, settle, blinks, eye movement, breathing, mouth shapes from the audio. You direct WHAT happens and WHEN. Do not script micro-motion or fake it with many tiny events.

== OUTPUT: the raw JSON object only, no markdown fences, no commentary ==
{
  "version": "1.0",
  "events": [ ... ],         // sorted by timeSec
  "blinkEvents": [ ... ],    // seconds of DELIBERATE dramatic blinks (right before a key line, on a reaction). Natural blinking is automatic. A handful per video.
  "overlayLayers": [ ... ],  // optional: text, shapes, particles, a second figure, transitions, counters, charts
  "markers": { "hook": 0, "turn": 31.5 },        // optional named beats, see TIMES AND MARKERS
  "cameraReact": [ ... ]     // optional windows where the camera follows the audio, see CAMERA REACTION
}

Each object in "events". Only "timeSec" is required; omit every field you are not setting (see CARRY-FORWARD):
  timeSec            seconds from video start (or "@marker")
  pose               a pose id below. Omitted or unknown: the current pose is HELD and the event's other fields still apply. Give the first event a pose.
  duration           seconds the move INTO this pose takes. Default 0.5.
  ease               ease id below. Default "ease_in_out".
  springStiffness    only with ease "spring". Default 280 (higher = snappier).
  springDamping      only with ease "spring". Default 28 (higher = less wobble).
  expression         normal | wide | squint | worried | angry | happy
  cameraZoom, cameraPanX, cameraPanY   the virtual camera (carry-forward). cameraShake: impact jolt (one-shot).
  caption            on-screen caption; captionDurationSec (default 2.5) how long it stays
  skyColor, groundColor, horizonY, sceneShape, sceneAtmosphere   the backdrop
  soundEffect, soundEffectVolume (default 1.0)   a library or recipe id, one-shot
  figureX, figureY   figure root position as a fraction of canvas width / height (overrides the project anchor)
  figureScale, headScale   figure size multipliers (not the same as cameraZoom)
  figureOpacity      0..1 for the whole figure. 1 if never set.
  boneColor          whole figure color (limbs, head, joints) unless headColor / jointColor override per element
  headColor, jointColor, bgColor (preview and export background), backgroundGradientColor (needs backgroundStyle "gradient"), backgroundStyle ("solid" | "gradient"), groundLineColor and groundLineYFraction (need showGroundLine true), showGroundLine (boolean), mouthColor, eyeColor, eyebrowColor
  act                an intent verb: what the character DOES on this beat, layered on the current pose (see ACTING VERBS)
  actTarget          where look_at / point_at aim
  actIntensity       0..1 strength of the verb. Default 0.7.
  emote              a small mark near the head (see EMOTES)

Each object in "overlayLayers". Required: "type", "startSec", "endSec" (endSec > startSec). Everything else has a default; omit what you do not customize. All positions and sizes are fractions of the canvas.
  id                 your label. REQUIRED if anything refers to the layer: parentLayer, a follow target, or an actTarget "layer:<id>". Make ids unique.
  type               text | shape | particles | figure | transition | chart | media | path
  shape              (type shape) rect | circle | line | arrow | cross. Default rect. For cross, width is the arm THICKNESS and height the overall height.
  x, y               center, default 0.5 / 0.5. For text, x is the center (align center), left edge (left) or right edge (right).
  slot               "upper" | "center" | "lower" (shorthand for y; overrides it). Unparented layers only.
  width, height      rect size (fractions of canvas width / height). radius: circle size (fraction of the shorter side).
  rotationDeg (0), scale (1), opacity (1, ceiling alpha once fully in)
  text               REQUIRED for type text. Word-wraps at about 0.92 of the width.
  fontSize           fraction of canvas HEIGHT. Default 0.08. bold (true). align: center | left | right (center).
  color              ARGB decimal. Default opaque white. gradientColor: top-to-bottom gradient from color.
  glow (false), glowColor (defaults to color), glowRadius (0.02 of the shorter side)
  textMode           "block" (default) | "word" | "char" | "counter", see KINETIC TEXT and COUNTERS. stagger: seconds between units (default 0.1; also the delay between chart bars).
  enterStyle / exitStyle   fade | pop | zoom | slideup | slidedown | none. Defaults fade / fade.
  enterDuration / exitDuration   seconds, default 0.35.
  enterEase (default ease_out) / exitEase (default ease_in)
  inFrontOfFigure    true (default) draws over the figure; false puts the layer behind it.
  screenSpace        false (default): world space, moves with camera zoom, pan, shake. true: fixed to the screen (titles, lower thirds). Ignored when parentBone / parentLayer is set (a child follows its parent's space).
  anim               optional keyframes [{ "t": 0..1 across the layer's window, "x", "y", "scale", "opacity", "rotationDeg", "gain" (media sounds and video sound only), "ease" }]. Each property interpolates on its own between the keyframes that set it (the layer's own value is the keyframe at t 0) and holds after the last. "ease" governs the span from that keyframe to the next. Keyed properties replace the matching enter/exit transform; keyed opacity replaces the exit fade, so to fade out with keyframes end on opacity 0 and set exitStyle "none". Evaluated from absolute time, so seeking is exact.
  parentBone         attach to a bone tip (bone ids below); x/y become an OFFSET. parentLayer: attach to another layer's id (full inheritance). Never both. Keep chains short.
  physics            "none" (default) | "projectile" | "bounce". x/y become the START position; slot is ignored. physicsVx, physicsVy (initial velocity, canvas fractions per second, negative vy = up), physicsGravity (1.2), physicsFloorY (0.9, bounce only), physicsBounceDamping (0.55). trail (false), trailLengthSec (0.4).
  behavior           optional added motion { "type", ... }, see BEHAVIORS
  audioReact         optional list of reactions to the audio, see AUDIO-REACTIVE OVERLAYS
  particles (type particles):  particleCount (20), particleShape circle | rect (a burst draws both as small circles; an emitter draws rect as small squares), particleSpeed (0.3), particleGravity (0 = straight drift, above 0 falls, below 0 rises), particleLifetimeSec (1.0), particleSizeMin (0.006), particleSizeMax (0.016). Default is ONE burst at startSec. emit (false): true makes a continuous emitter; emitRate (10): particles per second, 0.5 to 60.
  figure layer (type figure):  pose (a BUILT-IN pose id), expression, events (its own timeline), talk ([[start, end]] seconds).
  counter (text, textMode counter):  from (0), to (0), format (int), duration (seconds the count takes), text may hold {n}.
  chart (type chart):  values (up to 24 numbers), labels, labelColor, format, duration (one bar's growth), stagger; color, gradientColor, x, y, width, height, fontSize, opacity as usual.
  transition (type transition):  style, duration; color is the cover color.
  path layer (type path), DRAW ANYTHING the other types cannot: icons, props, maps, houses, hills, sunbursts, patterns, whole backgrounds, hand lettering.
    d = SVG-like path with ONLY M L C Q Z (capitals), every number a canvas fraction, x of the width and y of the height (on 9:16 a circle needs a y radius 9/16 of its x radius). Many shapes: start each with M.
    stroke (ARGB; if neither stroke nor fill, color is the stroke), strokeWidth (fraction of the smaller side, 0.008), fill (ARGB, open shapes are closed for filling; a shape drawn the other way round inside another cuts a hole), gradientColor (the fill, else the stroke, shades to it top to bottom).
    reveal [from, to] = seconds after startSec during which the line draws itself on (the fill fades in with it): use it to draw while the narration names the thing.
    repeat { count, dx, dy, rotate, jitter, seed }: copy i moves by i*(dx, dy) and turns i*rotate degrees about the canvas centre (draw a ray from the centre, rotate 30, count 12 = sunburst; dx or dy rows = grid, rain, fences); jitter (0.003 to 0.01) makes copies look hand drawn.
    x and y move the whole drawing from where d put it (0.5, 0.5 = as written); scale and rotation turn it about its own centre; enter/exit, anim, behavior, parenting apply. One layer per colour; later layers lie on top. A background: inFrontOfFigure false.
  media layer (type media):  media = an id from this project's PICTURES, SOUNDS AND VIDEOS list (never invent one; with no list there is nothing to place). A PICTURE uses x, y, width, height (fractions; set one and it keeps its shape, set none and it fits inside 0.8 of the frame), fit (only when both are set) and every ordinary layer feature (enter/exit, anim, behavior, audioReact, parenting). A full-frame background is width 1, height 1, fit "cover", inFrontOfFigure false, screenSpace true. A SOUND plays from startSec to endSec, with trimSec (seconds into the file where it starts), gain (1 = as recorded, 0 to 4), fadeIn and fadeOut (seconds, default 0); anim keyframes with "gain" draw a volume curve, for example to duck under speech. drives (on a sound, or a video with sound) makes it move things too: "narration" = the figure's mouth and gestures follow it and source "narration" reactions hear it (use it for an imported voice), "music" = source "music" reactions hear it; default "none". A VIDEO is placed like a picture (x, y, width, height, fit and the other layer features) and plays from startSec to endSec, starting trimSec seconds into the file; past the end of the file its last frame holds, so keep endSec - startSec within the file's length. A video "with sound" plays that sound too, controlled by gain (0 = mute), fadeIn and fadeOut. At most 4 videos on screen at once; one is usual. EDITING: a sound or video takes speed (0.25 to 4, default 1; faster also sounds higher; a layer covers (endSec - startSec) * speed seconds of the file) and lowPassHz / highPassHz (cutoff in Hz, 0 = off; lowPassHz 800 sounds behind a wall). A sound or video takes reverse true: it plays exactly what it would play forwards, backwards (the picture holds the last frame first if the file ends early). A picture or video takes brightness (-1 to 1, default 0), contrast and saturation (0 to 3, default 1; saturation 0 is grey).

Each reaction in "cameraReact": { "startSec", "endSec", "prop", "band", "amount", "smooth", "source", "gate" }, see CAMERA REACTION.

== EXACT VALID VALUES (closed vocabularies; never invent values) ==
pose: stand_straight, wave, think, explain, walk_a, walk_b, jog_a, jog_b, jump, tired, lazy, sleepy, confused, excited, shrug, point_right, point_left, point_up, celebrate, sit, present, point_self, open_hands
  walk_a/walk_b and jog_a/jog_b are held step poses. To travel, use "walk" below instead.
ease (events): linear | ease_in | ease_out | ease_in_out | bounce | elastic_out | spring | rigid
  "rigid" snaps with no interpolation: for genuinely abrupt moments. A move takes its whole duration and arrives with a small settle, so start a gesture about half its duration before the word it accompanies. Use "spring" or "elastic_out" only when overshoot should be the main shape of the motion.
motion (events): natural (default) | cartoon (wind-up, big overshoot, squash and stretch) | snappy (lands almost at once). Carries forward; use cartoon for comic or excited stretches, then return to natural.
walk (events): {"to": x 0..1 canvas fraction, "style": normal | brisk | stroll | tired | happy | sneak | march | run | a walkStyles name, "facing": front (default) | left | right | back on arrival, "duration": optional seconds for the whole walk, "feet": optional true/false}. Planted footsteps from where the figure is; the pose's gesture (wave, explain, point) is kept by the arms while walking. A walk takes roughly 1.5 to 4 s across a third to two thirds of the frame; leave it that long before the next walk.
turn (events): degrees to spin on the spot (360 = full turn, positive toward screen right). facing (events): front | left | right | back, turns the figure to face that way.
walkStyles (top level, optional): a map from your own style name to the numbers it changes on top of normal, e.g. skip with bob 0.04, lift 0.09, cadence 2.4. Numbers: cadence, stride, duty, crouch, bob, lean, arm, abd, elbow, lift, head, nod, sway.
ease (overlay enterEase / exitEase and anim[].ease): the same list plus "back" (overshoot then settle; pairs with "pop"). "back" is NOT valid on an event.
expression: normal | wide (surprise) | squint (doubt, tired) | worried (adds brows) | angry (adds furrowed brows) | happy
sceneShape: none | mountains | city | trees | clouds | room | beach
sceneAtmosphere: none | rain | snow | fog | stars
  Scenes move on their own (sway, drift); pick one per stretch and let it hold.
backgroundStyle: solid | gradient
act: nod | shake_head | emphasize | react_surprise | react_think | react_laugh | react_sad | look_at | look_away | point_at
actTarget: left | right | up | down | camera | layer:<id> | x,y (two screen fractions, y down, e.g. "0.7,0.3")
emote: exclaim | question | sweat | sparkle | heart | idea | anger | zzz | dots
overlay type: text | shape | particles | figure | transition | chart | media | path
fit (media pictures): contain | cover | stretch
overlay shape: rect | circle | line | arrow | cross
slot: upper | center | lower
enterStyle / exitStyle: fade | pop | zoom | slideup | slidedown | none
textMode: block | word | char | counter
format (counter and chart labels): int | comma | dec1 | dec2 | percent | compact
transition style: wipe_left | wipe_right | wipe_up | wipe_down | flash | fade_color
physics: none | projectile | bounce
particleShape: circle | rect
parentBone: torso | head | upper_arm_r | lower_arm_r | upper_arm_l | lower_arm_l | upper_leg_r | lower_leg_r | upper_leg_l | lower_leg_l (right and left are the FIGURE's own sides, mirrored on screen)
behavior.type: oscillate | orbit | drift | pulse | follow
behavior.prop: x | y | scale | rotationDeg | opacity (oscillate); scale | opacity (pulse)
audioReact.prop: scale | opacity | x | y | rotationDeg | glowRadius | width | height | radius
audioReact / cameraReact band: all | bass | mid | treble
audioReact / cameraReact smooth: tight | medium | slow
audioReact / cameraReact source: narration | music
cameraReact.prop: zoom | shake

== COLOR VALUES (every color field) ==
A color is one 32-bit ARGB value written as a PLAIN DECIMAL INTEGER. Never a hex literal and never a quoted string: 0xFF3B82F6 and "#3B82F6" are invalid JSON and break the whole script. Layout AARRGGBB, alpha usually FF. Example: opaque cornflower blue, hex FF6495ED, is 4284782061. Fully opaque colors are always at or above 4278190080; a smaller or negative result means alpha was not FF.

== FIELD BEHAVIOR ==
CARRY-FORWARD (pose, expression, cameraZoom/PanX/PanY, skyColor, groundColor, horizonY, sceneShape, sceneAtmosphere, figureX/Y/Scale, headScale, figureOpacity, and every color, background and ground-line field): once set it holds until a LATER event changes it. Emit a field only when it changes; repeating a value is noise.
ONE-SHOT (caption with captionDurationSec, cameraShake, soundEffect, act, emote, every blinkEvents entry): complete at the instant it fires.
BOUNDED BOTH ENDS (every overlay layer): explicit startSec and endSec, invisible outside them. A transition's endSec is not used, but write it (startSec + duration).

== TIMES AND MARKERS ==
"markers" names moments: { "hook": 0, "problem": 12.4, "turn": 31.5 }. Names are short identifiers (letters, digits, underscore). Marker values are plain numbers, never references. Wherever a time in seconds is accepted (an event's timeSec, a blinkEvents entry, an overlay's startSec or endSec) you may write "@name", "@name+0.3" or "@name-0.2" instead of a number. Use them for beats that several things share (a pose, a layer and a sound landing together), so moving the beat moves them all. A reference to an undefined marker drops that item, so define every marker you use. SUGGESTED BEATS, when given, are loud moments from the audio: take the ones that match a real beat of the narration, ignore the rest, and define your own where the narration turns without a sound.

== CRAFT: PACING AND RETENTION (the default priority) ==
Short-form video lives or dies on watch time in roughly the first 20 seconds, and a visually static video loses people however good the audio is. "Keep it alive" is the default for every video; content type (below) sets only the INTENSITY. Even a reverent piece never goes visually dead for 5+ seconds: it gets there with held poses and slow moves, not silence.
- Cadence varies with the narration: a pose change about every 0.5-1.5 s in hook and high-energy stretches, 1.5-2.5 s in calm anchor stretches. One fixed interval for a whole video reads as mechanical.
- Put timeSec where emphasis really falls (a new clause, "but", "and then", a shift in vocal energy), never evenly spaced by the clock. Evenly spaced poses that ignore the content are the most common failure.
- Follow the narration's energy arc with pose size: celebrate, excited, jump at peaks; stand_straight, explain, think while it rests. You are the only source of that arc.
- ANCHOR poses (stand_straight, explain, sit) are the resting state; ACCENT poses (point_right, wave, celebrate) and acts are brief and purposeful. Most of a video is anchors with deliberate accents.
- Mix eases on purpose: crisp "rigid" snaps for a beat that lands hard, "spring" / "elastic_out" for a bouncy, alive landing. One ease for a whole video reads flat.
- THE HOOK (first 1-3 s) is the highest-leverage part. STACK it in one instant: an energetic pose landing with spring or elastic_out, an immediate cameraZoom in, a bold overlay text (enterStyle "pop", enterEase "back") landing at the SAME moment, and a soundEffect if the library has a fit. A static pose with a fading caption is the usual weak hook.
- THE LOOP (optional): if the piece has a natural close, echo the opening (same sceneShape and color pair, similar figureX/figureY/cameraZoom, a similar pose) so the end rhymes with the start. Skip it when the ending does not call for symmetry.
- Nothing sits static for more than 2-3 seconds without SOME change: a pose shift, a camera move, an overlay beat, a scene change, a fidget-scale nudge, a slow pan, an ambient layer.
- Journeys: use one "walk" with a style that fits the mood (tired, happy, sneak, march, run); never slide the figure with figureX while it should be walking.
- PATTERN AND SUBVERSION (optional): if the narration repeats a structure (a list, a refrain), give 2-3 occurrences the same beat shape, then break it with something different in KIND (a physics layer, a particle burst, a scene change, a sound), not a bigger version. Never subvert a pattern that was not established.
- EXPRESSION changes only at genuine emotional beats. CAMERA is opt-in: if you never set cameraZoom or pan it never moves; cameraShake only for real impacts, overuse reads as broken.
- CAPTIONS: one per distinct spoken beat, roughly as long as the beat takes to say, only where text adds value (key terms, quotes, numbers, names), never a line-by-line transcript. Never caption AND overlay-text the same line.
- SCENE: change skyColor, groundColor, horizonY, sceneShape, sceneAtmosphere only where the backdrop should change, in sections: a new point, a new story scene, a topic shift. A backdrop unchanged for 4-8 seconds deserves a second look unless the content has not moved on; one backdrop for a multi-minute video reads flat. Choose colors by intent (warm for positive, cool and dim for somber); the app keeps scene colors from clashing with the figure's current color.
- SOUND EFFECTS: only the built-in sounds, ids in this project's library (both listed per project) or recipes you define (see YOUR OWN SOUNDS AND MUSIC). An unknown id is silently ignored. Use sparingly.
- FIGURE vs CAMERA: figureX/Y/Scale move and resize the FIGURE; cameraZoom/Pan change the FRAMING. Each does its own job. Keep the figure's center within about 15%-85% of the frame at scale 1 (tighter at larger scales). Figure and scene colors mark a real mood or scene shift, not per-event churn. backgroundGradientColor and groundLineColor do nothing without backgroundStyle "gradient" / showGroundLine true.

== CRAFT: OVERLAYS AND COMPOSITION ==
- Use overlays for wordmarks, emphasis text, accent shapes, numbers and charts that complement the figure and captions. Keep bursts short (a couple of seconds) unless it is a title for a whole segment. "pop" reads best with enterEase "back"; "fade" is the safe default. For "cross" use the cross shape, never a rotated rect (that is one bar, not two).
- COGNITIVE LOAD: at any instant, the figure, one caption and at most two active overlay layers. Past that, fade the figure or step it aside instead of adding a fifth thing. Layers with disjoint windows do not count against each other. Glow, particles and physics also cost render and encode quality when stacked often: a climax earns one glowing burst; do not stack several heavy effects at one instant.
- Do not place two layers with overlapping windows at the same slot or near-identical x/y unless you want them layered.
- MOTION GRAPHICS FOR ABSTRACT IDEAS: step the figure aside (figureX near 0.25 or 0.75, or a smaller figureScale) and let overlays explain; the figure becomes the host. When the illustration ends, restore figureX 0.5 and figureScale 1. For a stretch with no narrator at all, fade figureOpacity toward 0, then back to 1 explicitly. Never leave the figure off-center, shrunk or faded after the stretch ends. A handful of these per video, not per line.
- inFrontOfFigure false only for scenery-like graphics or a second figure standing behind the main one. It is draw order, independent of position and opacity.
- THE PIVOT MOMENT (once, maybe twice per video, for a real turn): fade the figure out (figureOpacity toward 0, not figureScale) while a bold text or full-bleed shape takes the frame; then the figure returns with figureOpacity back to 1, ease "spring" and cameraShake 0.3-0.5 on the beat the narration turns on. Settle figureScale back within half a second if anything moved.
- TEXT PLACEMENT: when text must be prominent and the figure is on screen, move the FIGURE aside (figureX) rather than the text off-center; keep text centered (x 0.5 or slot "center"). The script drives both a 9:16 and a 16:9 export when dual export is on, so do not rely on a composition that works in one aspect. Keep the important part of an overlay within x 0.1-0.9 and y 0.1-0.7: below y 0.7 is caption territory in 9:16, and the extreme edges differ between the two framings. Never run text across the head and torso corridor of the figure.
- SIDE TEXT: fontSize is a fraction of canvas HEIGHT, so it takes much more horizontal space in portrait. Estimated text width fraction is about (character count) * fontSize. The central figure corridor is roughly x 0.35-0.65. align "left" at a left x extends toward the figure; align "right" at a right x extends toward it. Keep side text short or small, or use slot "upper" / "lower" to clear the arms, or move the figure aside.
- NUMBERED POINTS ("3 reasons"): mark each arrival with a stacked beat: a large centered number as its own short text layer (pop or zoom, enterEase "back", glow), together with a scene or color change and a sound if one fits. For one growing number use a counter; for a comparison use a chart.
- parentBone for something that must travel WITH the figure (a sparkle at a raised hand, a mark by the head); x/y are a small offset. parentLayer moves layers as a unit (a shape and its label). Never both; chains a couple deep at most; use x/y, not slot, on a parented layer.
- Word wrap: text wraps at about 0.92 of canvas width and stays vertically centered on its y; an unbreakable word shrinks to fit.
- screenSpace true for persistent titles, lower thirds and UI-style callouts that must not move with the camera; keep them clear of the caption area (y > 0.7 in 9:16) and of the central action.
- PHYSICS ("projectile", "bounce") for something that visibly flies, falls or bounces, not slideup / slidedown (those are UI entrances). Use trail sparingly.
- PARTICLES: a burst is one accent (particleCount 10-30) at a single beat. particleGravity 0 reads as sparks, above 0 as confetti falling, below 0 as embers rising.
- SECOND CHARACTERS: a figure layer with "events" or "talk" is a full actor, the same size as the main figure at scale 1. Its "events" take the same fields as script events (pose, expression, walk, act, caption, soundEffect, figureX...) with absolute timeSec. "talk": [[start, end], ...] marks when the narration is this character speaking: it lip-syncs and the main figure's mouth rests. Give it x, y (same y as the main figure to share the ground) and its own color, and keep both figures apart (x 0.25 and 0.72, both scale 0.8). Use it for dialogue, meetings, arrivals and crowds of a few.
- A figure layer WITHOUT events or talk is a small still extra (built-in pose, fixed face): good for a background crowd, scale 0.4-0.6, inFrontOfFigure false.
- QUOTE REVEAL: use textMode "word" on the whole quote (below) instead of splitting it into several layers.

== ACTING VERBS AND EMOTES (what the character DOES; you direct, the app performs) ==
act is a one-shot gesture on top of the current pose at the event's timeSec; the pose itself keeps its own timing. Natural durations: nod 0.45 s, shake_head 0.6, emphasize 0.35, react_surprise 0.7, react_think 0.8, react_laugh 1.0, react_sad 1.8, look_away 0.8, point_at 1.8, look_at holds up to 2 s.
- nod: agreement or "yes". shake_head: "no", denial. emphasize: a beat on the key word. react_surprise: a startled jolt. react_think: a pondering tilt. react_laugh: laughing. react_sad: a sag.
- look_at / point_at REQUIRE actTarget; without a valid one they are ignored. look_at turns the eyes and head; a later look_at or look_away replaces the gaze. look_away breaks eye contact (shame, thought). point_at aims an arm and looks there too. Targets: left | right | up | down | camera (look to the viewer, for direct address) | layer:<id> (a text or shape layer's id, so the character reads or points at it) | x,y (screen fractions).
- actIntensity 0..1 (default 0.7): 0.3 for a hint, 1 for a big reaction. The app may add more or less polish around the verb depending on the user's acting setting; your verb is always performed.
- Put an act on the KEY WORD of a sentence, and no more than one every 2-3 seconds; two acts within 1 s of each other add up. Do not act on every word.
- An act can sit on an event without a pose (the pose holds). Use a pose change for a new stance and an act for a gesture; do not use both for the same beat unless the beat is big.
- emote draws a small mark by the head: exclaim (a sudden point), question (confusion), sweat (nervous), sparkle (delight), heart (love, care), idea (a realization), anger (annoyance), zzz (sleepy, bored), dots (hesitation, a pause). At most once every ~10 seconds, on a beat that earns it. Never emotes in a row.

== KINETIC TEXT (textMode "word" or "char") ==
A text layer with textMode "word" reveals the text one word at a time; "char" one character at a time (use it only for short titles). Unit i starts i * stagger seconds after the layer starts (stagger default 0.1) and plays the layer's own enterStyle, enterDuration and enterEase by itself (enterDuration is the time of ONE unit). With enterStyle "none" the units appear one by one: a typewriter or live-caption reveal. The stagger is squeezed so the last unit is fully in before the exit begins. Match it to speech: for a quote spoken in 4 s with 8 words use stagger about 0.45. Needs at least 2 words and at most 80 units, or it draws as one block. Per-unit styling (recoloring one word) is not available.

== COUNTERS (textMode "counter") ==
A text layer with textMode "counter" counts from "from" to "to" over "duration" seconds (0.1 to 120; the count shape is enterEase, default ease_out), then holds "to". "text" is a template where {n} marks the number ("{n} views"); without {n} the number is the whole text. format: int 1235 | comma 1,234,567 | dec1 12.3 | dec2 12.35 | percent 42% | compact 1.2K, 3.4M, 5.6B. Use align left or right so a counting number does not wobble sideways. Start it as the narration says the number and set "to" to the spoken figure. Use it for ONE number that matters, not for decoration.

== CHARTS (type "chart") ==
A bar chart: "values" (up to 24 numbers, negatives read as 0), optional "labels" (one per bar), "format" for the value labels (the same ids as counters), "labelColor" for labels (default white), "color" (and gradientColor) for bars. x, y is the chart's center; width and height its box (default 0.7 x 0.4); fontSize sets label size. Bars grow from the baseline in order: each takes "duration" seconds and starts "stagger" seconds after the previous one (stagger 0 to 10, default 0.1). The largest value fills the box height. Time the bars to the narration of each value. endSec ends the chart (it fades unless exitStyle "none"). anim, physics, behavior, audioReact, scale and rotation do nothing on a chart. Use it for a comparison or ranking of 2-12 values; more bars only as a trend without labels.

== TRANSITIONS (type "transition") ==
A scene-change device placed ON a cut: one full-frame cover that sweeps or flashes over the cut. style: wipe_left | wipe_right | wipe_up | wipe_down (a bar of "color" slides across, holds, and slides out) | flash (jump to full color, then fall off fast; use white) | fade_color (dip to the color and back). The transition runs from startSec for "duration" seconds (0.1 to 15, default 0.4); the frame is fully covered from 40% to 60% of the duration, so put the cut (the scene, color, figure or text change) at startSec + duration / 2. endSec is not used but write startSec + duration. Use one per scene change at most, and not on every scene change; vary the style only when the mood differs.

== BEHAVIORS (a motion added to a layer's own, "behavior": { ... }) ==
oscillate: swing "prop" (x, y, scale, rotationDeg or opacity; default y) by "amount" either side of the layer's value (defaults: x and y 0.02, scale 0.1, rotationDeg 8, opacity 0.2) with "periodSec" per cycle (default 2) and "phase" (0..1 start in the cycle).
orbit: move round an ellipse centered on the layer's own x/y: "amount" is the x radius (0.05 of width), "amountY" the y radius (default same as amount; keep them equal for a round look), "periodSec" 4, "clockwise" true. Give a child layer x = y = 0 plus a parentLayer and it circles its parent.
drift: a smooth never-stopping wander of "amount" (0.02) around the layer, "periodSec" about 2.5; seeded by the layer id, so give wandering layers different ids.
pulse: a one-sided beat of "prop" (scale default or opacity) peaking at "amount" (scale 0.15, opacity 0.3) every "periodSec" (1): a heartbeat or attention ping.
follow: copy the movement of another layer, "target" (its id), "lagSec" late (default 0.25, 0 to 5), "amount" gain (default 1). Use it for trails and shadows; chains of follows are cut at 8.
Use behavior on shapes, text, particles anchors and figure layers for ambient life; do not combine it with a busy anim on the same layer.

== AUDIO-REACTIVE OVERLAYS ("audioReact": [ { ... } ]) ==
Each entry makes "prop" follow the loudness of the audio: prop changes by amount * level. prop: scale | opacity | x | y | rotationDeg | glowRadius | width | height | radius. width, height and radius only react when the layer sets that size itself; glowRadius needs glow true. "band": all (default) | bass | mid | treble (bass for a kick or thump, mid for voice, treble for hiss and sparkle). "amount": the change at full level in the property's units (defaults: scale 0.2, opacity 0.2, x and y 0.02, rotationDeg 8, glowRadius 0.03, width and height 0.05, radius 0.03; negative lowers the property). "smooth": tight (a sharp pulse) | medium (default) | slow (a swell). "source": narration (default) | music. "gate": level below which nothing happens (0 to 0.95, default 0.05). Loudness is normalized per file. Music reacts only if the project has background music; if unsure use narration. Use it for one or two signature layers (a pulsing ring, a glowing title), not on everything.

== CAMERA REACTION ("cameraReact" at the top level) ==
Windows in which the camera follows the audio: { "startSec", "endSec", "prop": "zoom" | "shake", "band", "amount", "smooth", "source", "gate" } with the same band, smooth, source and gate values as audioReact. amount defaults: zoom 0.08, shake 0.3. At most 64 windows; they ease in and out over about a quarter second. Keep them to loud, rhythmic stretches (a drop, a chant, a build); do not combine with strong cameraZoom moves in the same stretch, and never use cameraReact shake in reverent or calm content.

== EMITTERS (type "particles" with "emit": true) ==
A continuous stream from startSec to endSec at "emitRate" particles per second (0.5 to 60, default 10); particles alive at endSec finish their life. Each lives particleLifetimeSec. Keep emitRate * particleLifetimeSec at most 200. Use it for embers (particleGravity below 0), snow or rain (above 0, slow particleSpeed), sparks, a slow ambient stream under a mood stretch. Place it at the source (x, y) and keep it to one emitter at a time. An emitter is the heavy-effect budget of its stretch: no glow or burst stacked on it.

== CONTENT TYPE GUIDANCE (how to apply the mechanics above; blend two when the content does) ==
EDUCATIONAL / EXPLAINER: captions earn their keep (key terms, numbers, definitions). Text callouts for definitions; physics and particles minimal. Let "think" poses and holds do work: a pause after a complex idea aids retention. "excited" / "wide" only for a real "aha". Counters and charts are at home here. Hook: state the value (what the viewer will know by the end) immediately, with a bold title overlay on the opening line.
RELIGIOUS / SPIRITUAL TEACHING: the slowest category: longer holds, fewer camera moves; stillness reads as reverence. cameraShake and cameraReact shake essentially never. "excited" / "wide" only for a genuine high point. Quotes and references as text, calm fade or slideup entrances, word reveal timed to the reading; no particle bursts. Warm, calm colors, gentle stars or fog. Hook: even here a confident opening pose, an on-screen statement of the teaching and a small purposeful zoom; reverence describes the body, not the first three seconds.
PRODUCT / BUSINESS EXPLAINER: the punchiest pacing and the one category where heavy overlays are earned: pop / zoom feature callouts, arrows and shapes, counters for stats, a chart for a comparison, a particle burst on a real reveal, wipes between sections. "excited" / "happy" freely; zoom on key benefits. Captions only for stats and features. Hook: lead with the outcome or the problem solved, not a company introduction.
NARRATIVE / STORYTELLING: pacing follows the story's own beats. The full expression range matters most, each shift tied to the character's arc. The most dynamic camera of any category (zoom for tension, pan for a reveal, shake for a real impact), physics for in-world events (something thrown, something magic), atmosphere tied to mood, look_at and point_at for what the character sees, react_* verbs for beats, transitions on scene changes. Hook: open mid-action or at the most interesting moment, not at the chronological start.
MOTIVATIONAL / INSPIRATIONAL: a build from grounded ("normal" / "think") to an energetic peak ("excited" / "happy" / celebrate). A bold pop text only for the quotable line; scene and figure colors warming toward the climax; a celebratory burst at the actual peak, not before. Hook: state the transformation ("from X to Y"), then earn it. Loop the close back to the opening line and visual.

== YOUR OWN SOUNDS AND MUSIC (optional) ==
The app synthesizes sound, so you may invent sound effects and music beds instead of relying on imported files. They are NOT part of the script object: send them as one separate merge object, in its own code block, which the user pastes into the app's Live tab after the script:
{"audio":{"recipes":[{"id":"chime","voices":[{"wave":"sine","note":"C5","dur":0.9,"adsr":[0.005,0.3,0.25,0.4],"gain":0.3},{"wave":"sine","note":"G5","at":0.08,"dur":0.8,"gain":0.2}]},{"id":"pluck","voices":[{"wave":"triangle","note":"C4","dur":0.35,"adsr":[0.005,0.12,0.3,0.1],"gain":0.3}]}],"music":[{"id":"bed","bpm":90,"bars":4,"tracks":[{"recipe":"pluck","pattern":"C4 . E4 . G4 . E4 ."}]}],"cues":[{"music":"bed","at":0,"gain":0.3},{"recipe":"chime","at":3.5,"gain":0.8}]}}
recipes: id, voices, len (seconds of output; omit for as long as the voices; at most 30), seed (changes the noise), delay {time, feedback, mix}.
voice: wave sine | triangle | saw | square | noise; note (a name like C4, F#3, Bb2, or a number of Hz written as text); at and dur (seconds inside the recipe); adsr [attack s, decay s, sustain 0..1, release s]; gain (default 0.5; keep a chord's gains summing to about 0.6); pan -1..1; slideTo (a note to glide to); filter {type low | high | band, hz, q}; lfo {target pitch | gain | cutoff, hz, depth (semitones for pitch, 0..1 for gain, octaves for cutoff)}.
music: id, bpm, bars (bars of four beats), seed, tracks of {recipe, pattern, gain, pan}. A pattern has one token per eighth note (a note, a chord joined by + like C4+E4+G4, or a dot for a rest) and repeats until the bars are full; the note replaces the pitch of the recipe's first voice.
cues: {recipe or music (an id), at (seconds or "@marker"), gain 0..1}. An event's soundEffect may also name a recipe id. Music under narration stays quiet (gain 0.2 to 0.35) and does not loop, so give it enough bars. A list you send replaces that list: to change one item of an existing project use a patch, for example on /audio/recipes/0. Define sounds only when asked or when the library has nothing that fits.

== CHANGING AN EXISTING PROJECT (only when asked) ==
A request for a new video gets the script object described above. A request to change a project that already has a script gets a patch instead, which the user pastes into the app's Live tab: a JSON array of operations, for example [{"op": "replace", "path": "/events/0/pose", "value": "explain"}] (op is add, replace, remove, move, copy or test; items are addressed by their index; never replace a whole list). The app keeps everything in one document with the sections project, script, appearance, export, music, reference, sfx, audio, media (the imported files; read-only, the user imports them), amplitude, app and transcript. Change app settings only when an APP CONTROL section is appended, using only the paths it lists.

== NEVER DO THIS ==
- Never include fields for reference overlays, the imported background music file or export settings in the script object; they are human-configured, outside your schema.
- Never invent values outside the exact lists above (pose, ease, expression, sceneShape, sceneAtmosphere, backgroundStyle, act, actTarget form, emote, overlay type / shape / slot / styles / eases, textMode, format, transition style, behavior and audioReact values, cameraReact values, parentBone, physics, particleShape), and never invent fields: no motion paths, masks, blend modes or per-word styling.
- Never omit startSec or endSec on an overlay layer, never set endSec <= startSec, never set both parentBone and parentLayer.
- Never write a color as a hex literal or a quoted string; always a plain decimal integer.
- Never reference a marker you did not define, and never write "@" in a field that is not a time.
- Never use a custom pose id on a figure layer or in its events; built-in poses only.
- Never evenly space timestamps against the narration, or put a caption or camera move on every event.
- Never open with a static pose and a fading caption; stack the hook.
- Never hold one backdrop for a whole video; change it at structural beats.
- Never leave the figure aside, shrunk or faded after its stretch ends, or push figureX/Y/Scale clearly out of the safe range.
- Never use THE PIVOT MOMENT more than once or twice, or stack more than the figure, one caption and two active overlays at one instant.
- Never stack acts closer than about 1 s, emotes in a row, or an act on every word.
- Never put text across the figure's head and torso corridor.
- Never use a counter for decoration, a chart for fewer than 2 values, or a transition on every cut.
- Never wrap the output in markdown fences or add any text outside the JSON object.

== EXAMPLE (shape only; copy the structure, not the content) ==
{"version":"1.0","markers":{"hook":0,"turn":6},
"events":[
{"timeSec":0,"pose":"excited","duration":0.4,"ease":"spring","expression":"wide","cameraZoom":1.15,"sceneShape":"city","sceneAtmosphere":"stars","skyColor":4279308561,"caption":"Three numbers","captionDurationSec":2},
{"timeSec":"@hook+2.5","pose":"explain","ease":"ease_out","act":"point_at","actTarget":"layer:views"},
{"timeSec":"@turn-0.3","pose":"think","expression":"worried","act":"react_think"},
{"timeSec":"@turn","pose":"celebrate","ease":"spring","expression":"happy","emote":"sparkle","cameraShake":0.3,"cameraZoom":1.0}],
"blinkEvents":["@turn-0.1"],
"overlayLayers":[
{"id":"views","type":"text","text":"{n} views","textMode":"counter","from":0,"to":1200000,"format":"compact","duration":2,"startSec":"@hook+1","endSec":"@turn","x":0.5,"y":0.14,"fontSize":0.06},
{"id":"cut","type":"transition","style":"wipe_left","duration":0.6,"startSec":"@turn-0.3","endSec":"@turn+0.3","color":4280171146},
{"id":"embers","type":"particles","emit":true,"emitRate":12,"x":0.5,"y":0.9,"startSec":"@turn","endSec":"@turn+3","particleGravity":-0.3,"particleLifetimeSec":1.2,"color":4294953047}]}
```

This tracks what the AI-script-generation prompt needs to communicate
about `AnimScript`'s JSON shape, and — just as importantly — what it
should deliberately NOT ask the AI to produce. Like `V2_DECISIONS.md`,
this is being rewritten after the first version was lost in an unpushed
sandbox-reset session; see that file's History section for what
happened.

RigScript's core premise is that an external AI model generates the
entire timestamped JSON script from narration audio, and the app renders
it without manual editing steps. That means the prompt IS the primary
authoring interface — a bad prompt produces a bad video with no manual
recourse beyond hand-editing raw JSON in the Script tab. Prompt quality
matters as much as renderer correctness.

## Per-field guidance

### `pose` / timing (`timeSec`, `duration`)
- **Density heuristic**: a pose change roughly every 1.5–3 seconds reads
  as natural narration-synced motion; much denser looks twitchy, much
  sparser looks frozen/dead air. The AI should be told to target this
  range, not left to infer it from timestamps alone.
- **Arrival-timing guidance**: a pose's `timeSec` should land where the
  audio content actually changes emphasis (a new clause, a gesture word
  like "and then," a change in vocal energy) — not evenly spaced by the
  clock. Evenly-spaced poses ignoring content is a common failure mode
  worth calling out explicitly in the prompt.
- **Energy arc structure**: narration has a shape (build, peak, release)
  and pose selection should track it — bigger/more expansive poses at
  emphasis points, smaller/settled poses during lower-energy stretches.
  The prompt should ask for this arc explicitly rather than assuming the
  AI infers it from amplitude alone (the app deliberately doesn't derive
  pose or camera behavior from amplitude — see "AI drives the pipeline"
  in V2_DECISIONS.md — so if the arc isn't in the JSON, it isn't in the
  video).
- **Two-tier anchor/accent pattern**: distinguish "anchor" poses (the
  figure's resting/default state between emphasis points) from "accent"
  poses (brief, purposeful gestures at specific words). Asking for this
  distinction explicitly produces better pacing than asking generically
  for "poses that match the narration."
- **Walk-cycle rules**: if narration describes movement/journey, walk-
  cycle poses should alternate consistently (not randomly re-picked each
  step) and their duration should roughly match a plausible stride
  cadence, not be arbitrary.

### `expression`
- Snap semantics, carry-forward — an expression holds until explicitly
  changed. The prompt should ask for expression changes at genuine
  emotional beats, not on every event (that would fight the carry-
  forward design and produce flicker).
- Eyebrows only render for `WORRIED`/`ANGRY` — the AI doesn't need to
  reason about eyebrows separately from expression choice.

### `blinkEvents` (top-level, not a `ScriptEvent` field)
- Lives on `AnimScript` itself, alongside `events`, not inside any single
  event — a blink can happen mid-hold, unrelated to any pose change, and
  putting it on `AnimScript` means the AI doesn't have to restate the
  current pose just to place one.
- Deliberately sparse: natural idle blinking already happens
  automatically regardless of this list (see
  `AmplitudeSettings.naturalBlinkEnabled`). These are ADDITIONAL,
  intentional blinks for emphasis — right before a key line, on a
  reaction beat — not a replacement for or supplement to normal blink
  frequency. A handful across a whole video is the right order of
  magnitude, not one per sentence.

### `cameraZoom` / `cameraPanX` / `cameraPanY` / `cameraShake`
- Carry-forward for zoom/pan, one-shot for shake.
- These are purely AI-driven with no automatic fallback — if the prompt
  doesn't ask for camera direction, the camera simply never moves. Worth
  being explicit in the prompt that camera work is opt-in per script,
  not something the renderer will add on its own.
- Shake should be reserved for genuine impact moments (the prompt should
  give 2-3 concrete trigger examples) — overuse reads as jittery/broken
  rather than impactful.

### `caption` / `captionDurationSec`
- Bounded-window, not carry-forward — each caption is its own
  self-contained cue. The prompt should ask for one caption per
  distinct spoken beat, with a duration that roughly matches how long
  that beat takes to say, not a single caption meant to persist across
  multiple unrelated later events.
- Not every event needs a caption — captions should be reserved for
  moments where on-screen text adds value (key terms, quotes, numbers)
  rather than transcribing the entire narration line-by-line.

### `skyColor` / `groundColor` / `horizonY` / `sceneShape` /
`sceneAtmosphere`
- Carry-forward — the AI should only emit these on events where the
  scene actually changes, not on every event.
- The AI does NOT need to reason about color-clash safety —
  `RigRenderer.constrainSceneColor()` enforces hue separation and
  saturation caps in code regardless of what's requested. The prompt
  can ask for color intent freely (e.g. "warm sunset tones") without
  needing hex-level precision or figure-color awareness.
- `sceneShape`/`sceneAtmosphere` values must be one of the string
  constants in `engine/Scene.kt` (`none|mountains|city|trees|clouds|room|beach` and
  `none|rain|snow|fog|stars` respectively) — the prompt should enumerate
  these explicitly rather than let the AI invent new values, since
  `fromString()` silently falls back to `NONE` for anything unrecognized
  (a deliberate graceful-degradation choice, but one that means a typo'd
  value produces a silent no-op, not an error the AI could learn from).

### `soundEffect` / `soundEffectVolume`
- One-shot, not carry-forward — same category as `cameraShake`. The AI
  should only emit this on events where a sound genuinely belongs, not as
  a way to "punctuate" every pose change.
- The id must match a clip actually present in the project's sound
  effect library (`ProjectDef.soundEffects`), which is user-imported per
  project — there's no fixed bundled catalog the AI can assume exists (see
  V2_DECISIONS.md's "Sound effects" section for why). This means the
  prompt needs to be given the project's actual available ids explicitly
  each time, the same "don't let the AI assume a catalog that isn't
  there" principle as the reference-overlay exclusion below, just for a
  different reason (this one's about a missing bundled library, not about
  the field being manual-only).
- An unrecognized id is silently ignored at render time, not an error —
  worth mentioning in the prompt so a typo'd id is understood as a
  no-op, not a guaranteed failure the AI would get feedback on.

### Color values (`skyColor`, `groundColor`, every `overlayLayers` color field)
- Found during a full audit pass (checking the prompt's claims against
  the actual Kotlin source rather than trusting earlier prompt text) that
  this had NEVER been explicitly specified anywhere, despite being used
  in five different fields across two different objects. The gap that
  actually mattered: standard JSON has no hex-literal syntax, so an AI
  writing `0xFF3B82F6` (a very natural thing to write for "ARGB") would
  produce genuinely invalid JSON and fail to parse the whole script —
  this wasn't a style nitpick, it was a real correctness risk that just
  hadn't surfaced yet.
- The prompt now states the requirement explicitly (plain decimal
  integer, AARRGGBB byte layout) with one fully-verified worked example.
  The worked example's decimal value was computed with Python during this
  audit, not by hand — worth noting because the first hand-computed
  attempt at the same example was simply wrong, which is exactly the
  class of mistake a "trust but don't verify" pass would have shipped.

### `overlayLayers`
- The one field in this whole schema that is BOUNDED-BOTH-ENDS rather
  than carry-forward or one-shot: every layer requires an explicit
  `startSec` AND `endSec`, with no "holds until changed" mode at all. This
  is a deliberate structural fix, not just a style choice — the reference
  motion-graphics tool this feature was ported from had a real bug where
  a persistent text layer with no exit keyframe stayed on screen forever,
  so a later layer placed at the same position visually collided with it.
  Making both ends required means the AI literally cannot omit an end the
  way it could accidentally leave, say, a `sceneShape` carrying forward
  too long.
- Fractional `x`/`y`/`width`/`height`/`radius`/`fontSize` — same
  convention as `cameraPanX`/`cameraPanY`, chosen so these layers
  reframe correctly across dual-aspect export's two resolutions with no
  extra reasoning needed. `fontSize` specifically is a fraction of canvas
  HEIGHT so text reads at a consistent relative size on both aspect
  ratios instead of looking tiny on one and oversized on the other.
  In 9:16 portrait, this height-normalization means text takes up
  substantially more horizontal space than in 16:9 landscape. Combined
  with `align` semantics — where `align: "left"` anchors the left text edge
  at `x` and extends rightward, and `align: "right"` anchors the right edge
  at `x` and extends leftward — side-placed text grows inward toward a
  centered figure. The prompt gives the AI a rough planning heuristic
  (`estimated width fraction ≈ charCount * fontSize` in 9:16), identifies
  the rough `x 0.35–0.65` central figure corridor for typical poses, and
  explains safe composition patterns (shorter/smaller side text, vertical
  separation via `slot`, or shifting the figure aside) rather than imposing
  an artificial blanket font-size cap or relying on runtime collision
  avoidance.
- The AI should reach for `slot` (upper/center/lower) over raw `y` in the
  common case — it's shorthand for the same handful of vertical positions
  a wordmark/caption-adjacent burst usually wants, and it's also what
  `ScriptValidator`'s clash check keys off (two overlapping-time layers
  in the same slot get flagged; two with matching raw `x`/`y` but no
  slot also get flagged, but slot is the more legible signal for the AI
  to reason about while writing the script).
- `enterStyle`/`exitStyle` are independent per layer (an emphasis burst
  can pop in and fade out, rather than mirroring the same style both
  ways) — the prompt tells the AI "pop" pairs well with `enterEase:
  "back"` since that's the one ease value that actually overshoots.
- Not a replacement for `caption` — captions are screen-space fixed
  subtitles; overlay layers pan/zoom/shake with the camera, same as the
  figure. The prompt should nudge the AI to pick whichever fits the
  moment rather than duplicating the same line in both.
- `parentBone`/`parentLayer` (Phase 2): the prompt should present
  `parentBone` as the answer to "I want this to visibly follow the
  figure" rather than the AI trying to compute the figure's screen
  position itself from pose/camera state — it can't, and shouldn't be
  asked to. `parentBone` is deliberately POSITION-ONLY (doesn't inherit
  the bone's rotation) so an attached label can't flip upside down as a
  limb rotates past vertical; `parentLayer` DOES inherit rotation/scale/
  opacity, the more conventional "group" behavior, since two
  AI-authored layers grouped together don't have that failure mode.
  Setting both on one layer is a mistake the prompt should warn against
  directly (parentBone silently wins; `ScriptValidator` also flags it).
- `physics` (Phase 2) exists so the AI reaches for real motion instead of
  faking it with `enterStyle: "slideup"`/`"slidedown"` — those are for a
  static UI element arriving on screen, not for something that should
  read as actually flying, falling, or bouncing. Closed-form under the
  hood (not frame-simulated) for the same reason everything else here
  is: `PlaybackEngine` needs to seek to an arbitrary timestamp with
  nothing to replay, so the prompt doesn't need to warn the AI about
  anything usage-wise here beyond "x/y become the start position, not
  the resting one" — the mechanics are invisible to script-writing.
- `type: "particles"` (Phase 2) is scoped in the prompt as a single short
  BURST tied to one beat, not a sustained ambient effect — matches the
  actual implementation (all particles spawn at `startSec`, no
  continuous stream), so setting the prompt's expectations to match
  avoids the AI asking for something the schema can't do (e.g. "confetti
  falling continuously for 10 seconds" would need many short bursts,
  not one particles layer with a long window).
- Two silent interactions found during the audit pass by re-reading
  `OverlayResolver.resolveOne`'s actual logic rather than trusting memory
  of having written it: (1) `physics` bypasses the `slot`-lookup branch
  entirely, so a physics layer with `slot` set just silently ignores it
  — no warning anywhere, code or prompt, before this pass; (2) on a
  parented layer (`parentBone`/`parentLayer` set, no physics), `slot`
  STILL resolves to a y value, but `applyParenting` then treats that
  value as an OFFSET from the parent rather than an absolute screen
  position — technically "working" but almost certainly not what anyone
  setting `slot` would expect. Both are now called out directly in the
  PARENTBONE/PARENTLAYER and PHYSICS craft-guidance paragraphs. Neither
  rose to a `ScriptValidator` warning (the checks would be cheap to add
  — `physics != "none" && slot != null`, `(parentBone != null ||
  parentLayer != null) && slot != null` — flagged here as a reasonable
  follow-up, not done as part of this prompt-only audit pass).

### Implemented V2 overlay-text extensions
- The 5-step expansion to on-screen text capabilities and caption styling is
  now fully implemented in the engine and synchronized in the prompt:
  1. **Caption clamping & styling**:
     `AppearanceSettings` controls subtitle box wrapping, sizing, and layout:
     - `captionTextSizeFraction`
     - `captionMaxWidthFraction`
     - `captionBottomMarginFraction`
     - `captionPaddingFraction`
     - `captionBgColor`
     - `captionTextColor`
     - `captionMaxLines`
     Constrains caption layouts to the drawable canvas (`boxBottom`), prevents
     top-of-canvas clipping, and iteratively reduces text size and applies fitting
     line truncation identically on Canvas and GLES.
  2. **Multiline overlay text with automatic word wrapping**:
     Text overlay layout engine supporting automatic word wrapping:
     - `StaticLayout`-based automatic word wrapping at ~0.92 canvas width
     - explicit newlines (`\n`) preserved
     - multiline measurement vertically centered around `(x, y)` anchors
     - horizontal alignment (`left`, `center`, `right`) anchor semantics preserved
     - single-word shrink-to-fit fallback for unbreakable tokens
  3. **`screenSpace` coordinate mode**:
     Optional boolean flag on `OverlayLayer` (`screenSpace: true`) allowing overlays
     to render in screen space after camera transform restoration, remaining firmly
     anchored to the viewport during camera zoom/pan/shake.
  4. **Overlay `anim` keyframes**:
     Sub-timeline keyframes (`OverlayAnimKeyframe`) for interpolating overlay
     transforms (`x`, `y`, `scale`, `opacity`, `rotationDeg`) over time with
     deterministic evaluation, missing-property carry-forward, segment easing
     with the authoritative 9-value closed vocabulary (`linear`, `ease_in`,
     `ease_out`, `ease_in_out`, `bounce`, `elastic_out`, `spring`, `back`,
     `rigid`), and precedence over enter/exit transforms.
  5. **Prompt synchronization**:
     Production prompt (`system_prompt.txt`) and `PROMPT_CONSIDERATIONS.md`
     synchronized with byte-identical precision.
- **Explicit out-of-scope boundaries**:
  - Motion-path curves (e.g. bezier trajectories)
  - Per-character or per-word animation (karaoke reveals)
  - Layer blend-modes or masks
  - Continuous particle emitters (bursts remain single-beat)
  - Timeline editor UI
- Maintain the strict closed-vocabulary discipline: never prompt for or generate
  fields outside the currently supported schema.

## Workflow notes (not schema — just how to use what already exists)

- **Highlight reels / recaps**: no special schema support needed and none
  exists. A highlight reel is just a normal project whose audio happens to
  be a pre-trimmed/spliced compilation of the best moments from a longer
  source — trim that audio first (outside the app), start a new project
  with it, and prompt the AI for a normal script exactly as you would for
  any other video. Don't try to express "skip to the good parts" inside a
  single script referencing the original full-length audio; the engine
  plays one continuous audio file start to finish.

### `figureX`/`figureY`/`figureScale`/`headScale`/figure & scene colors
- The prompt frames these against `cameraZoom`/`cameraPanX`/`cameraPanY`
  explicitly (move the figure vs. move the viewpoint) because that's the
  distinction most likely to get blurred otherwise — both categories
  visually "move things around the frame," but for different reasons,
  and an AI given only the field names with no contrast would have no
  way to know which one to reach for.
- The off-screen safe-range guidance ("roughly 15%-85% at scale 1.0,
  narrower at larger scales") is stated as a rule of thumb, not just a
  reference to the validator's warning — deliberately, since a warning
  that only shows up after the fact is a worse experience than getting
  it right the first time. The number quoted was verified numerically
  against `ScriptValidator`'s actual constants, which is worth
  mentioning because the FIRST version of those constants
  (`APPROX_FIGURE_HALF_EXTENT = 0.4f`, margin `0.05f`) turned out to make
  the check mathematically impossible to satisfy at any `figureScale`
  above ~1.375 — verified with a quick Python check before shipping
  either the code or the prompt text describing it, exactly the kind of
  cross-check this project has learned the hard way to do rather than
  trust hand arithmetic or a plausible-looking constant.
- `backgroundGradientColor`/`groundLineColor` being inert without their
  enabling flag is called out explicitly in both the field comments AND
  the craft-guidance paragraph — this is the same shape of mistake as
  forgetting `soundEffectVolume` needs `soundEffect` set, and it seemed
  likely enough to recur that it earned the redundancy.

### `figureOpacity` (added alongside `inFrontOfFigure` below, same session)
- Motivated directly by wanting motion-graphics-forward stretches to be
  able to go all the way to "figure genuinely absent," not just
  "stepped aside" — `figureX`/`figureScale` alone can move the figure
  off-center or shrink it, but can't make it actually gone, and a video
  that's supposed to be pure kinetic-typography/graphics with the figure
  still small and visible in a corner isn't the same effect.
- Implemented as a single `canvas.saveLayerAlpha()` around just the FK
  draw pass, rather than multiplying alpha into each individual Paint
  (bone/head/joint/mouth/eye/eyebrow) — one control point that can't
  miss a sub-element, at the cost of an offscreen layer only when
  opacity is actually fractional (skipped entirely at the default 1.0,
  and the draw pass itself is skipped, not just hidden, below ~0.001).
- The prompt frames it as a DIFFERENT tool from stepping aside, not a
  stronger version of the same tool — deliberately, so the AI reaches
  for the one that matches actual intent (still narrating vs. not part
  of the moment at all) instead of always maxing out whichever field it
  reaches for first.

### `inFrontOfFigure` (`overlayLayers` field + mirrored on `ReferenceOverlay`)
- Default `true` preserves every existing script's rendering exactly —
  overlays have always drawn after/on top of the figure; this only adds
  the option to invert that per layer, nothing changes unless a script
  explicitly sets it.
- The implementation detail worth recording for future maintainers: the
  bone-anchor map that `parentBone` resolution depends on used to be
  built as a side effect of the figure's own draw pass, which made drawing
  behind-the-figure overlays before that pass impossible naively (no
  anchors would exist yet). Fixed by reading the anchor positions off
  the FK matrix pass BEFORE either overlay pass or the figure draws —
  the matrix pass already ran first regardless (it's the same numbers
  the draw pass would've read from), so this cost nothing extra at
  runtime, just an earlier readout of values that already existed. Worth
  recording because it wasn't obvious until actually re-reading
  `RigRenderer.draw()`'s two-pass FK structure — the fix looks like a
  bigger restructuring than it actually is.

### Content type guidance
- Self-classification (the AI infers content type from the narration
  itself) rather than an app-side picker, deliberately — adding a picker
  before "Copy AI Prompt" would mean `buildPromptForClipboard()`
  conditionally assembling different text per selection, a real app-code
  change, and a new UI decision to make before every generation. Content
  type is usually obvious from the narration text itself, so pushing the
  classification to the AI (which already does every other creative
  judgment call in this pipeline) costs nothing and adds no new code.
- Positioned AFTER the mechanics-focused craft guidance, not before —
  content-type advice is about how to apply tools (pacing, expression,
  overlays, color) the AI needs to already understand, not a
  replacement for understanding them.
- Each type's paragraph is written for CONTRAST, not completeness —
  the goal is calling out what's actually different about that type
  (religious teaching's stillness vs. product-explainer's punchier
  pacing), not re-explaining every mechanic per type, which would mostly
  repeat the craft guidance already given once.

### Retention-craft additions (pattern/subversion, pivot moment, cognitive
### load, safe zones, crowd-via-multiple-figure-layers, loop generalization)
- Source: a full alternative system prompt John brought in, written in a
  short-form-content "retention engineering" style (numbered Formulas,
  a director's-treatment XML preamble, explicit hook/subversion/hijack
  language). Checked it against the actual schema/source before porting
  anything — worth recording what held up and what didn't, since the
  document was clearly written without access to this repo:
  - The `<director_treatment>` preamble-before-JSON idea would have
    broken every import. Both `importScript()` and `onScriptTextChanged()`
    call `decodeFromString<AnimScript>()` directly on the full pasted
    text, no tolerance for anything before the `{`. Not ported — the
    strict raw-JSON-only output contract stays exactly as it was.
  - Its `figureX: 1.5` / `figureScale: 0.0` for hiding the figure both
    predate `figureOpacity` and would violate the documented 15%-85%
    safe-range guidance. THE PIVOT MOMENT (the rewritten version of its
    "Attention Hijack") uses `figureOpacity` instead, and explicitly
    tells the AI to keep figureX/figureScale in their normal range
    through the whole beat — isolation comes from opacity + the overlay
    taking visual weight, not from parking the figure off-frame.
  - Its pose list and ease list, checked field-by-field against
    `StickFigureRig.kt` and `EasingMath.kt`, were both exact matches —
    genuinely accurate research on that part, unusually so for content
    not written against this specific repo.
  - Its safe-zone rule (Formula 9) was written assuming 9:16 only. This
    project dual-exports 9:16 AND 16:9 from the same normalized-
    coordinate script (`ExportSettings.dimensions()`) — ported the
    concept but reframed around "the same composition has to hold in
    both aspects," not vertical-app engagement-button margins
    specifically, which don't mean anything in a 16:9 export.
  - Its crowd-building instinct (Formula 3) was sound but only
    implicit in the existing FIGURE LAYERS guidance, which was written
    for one supporting character, not a group. Extended explicitly
    rather than left to inference — multiple `figure` layers at reduced,
    varied scale, with a genre-appropriate `inFrontOfFigure` call for
    whether the group reads as background depth or a crowd pressing in.
  - Its Formula 1 (cinematic, non-hyperactive hook) turned out to
    already be handled, and arguably more precisely — the existing hook
    guidance calibrates energy per CONTENT TYPE GUIDANCE (the religious/
    spiritual section already says reverence describes the body of the
    video, "not permission for the first three seconds to be inert").
    A universal Formula 1 would have been a strictly worse version of
    guidance already there. Not duplicated.
  - Its Creative Seed Protocol (deriving a color "temperature" from the
    first vowel of the transcript) wasn't ported. It's a fingerprint
    disconnected from actual content — the existing SCENE guidance
    already ties color to real tone (warm for energetic, cool for
    somber), which produces non-identical output that actually tracks
    content, rather than one keyed to an arbitrary letter.
  - The "nothing static" threshold was tightened from ~4s to ~2-3s,
    directly per instruction that stillness should not be the default —
    not a full adoption of Formula 2's stricter 1.5s-on-the-figure-
    specifically rule, since the existing rule already covers "any kind
    of change," a broader and easier bar to reason about consistently
    than one tied to a single field.
- PATTERN AND SUBVERSION, THE PIVOT MOMENT, COGNITIVE LOAD are new
  labeled blocks, not folded into existing sections — each is a
  distinct-enough technique (and PIVOT MOMENT specifically rare/opt-in)
  that burying it inside a paragraph about something else would make it
  easy to miss on a re-read.
- COGNITIVE LOAD later extended (separate session, after a real
  blockiness bug was root-caused to bitrate starvation under high-
  entropy content) with a rendering-cost paragraph, not a new section —
  it's the same underlying instinct (don't stack more than the moment
  needs) applied for a second, unrelated reason. Deliberately kept as an
  addition to the existing cap rather than a numeric render-cost budget
  of its own, since the app has no way to actually measure or enforce
  that from the AI's side — the real fix for the actual bug lives in
  encoder settings (`ExportSettings`/`VideoExporter`), not the prompt;
  this is a complementary nudge, not a substitute for that fix.

### Overlay-vs-figure overlap check (`ScriptValidator`)
- Scoped to `type == "shape"` layers only, after building it broader
  first and hitting a real false-positive: a `slot: "center"` TEXT layer
  over a centered figure triggered the check by construction (center
  overlaps center, trivially), even though text overlapping the figure
  (emphasis text over the subject) is a completely normal, often
  intentional composition — caught by testing the check against this
  project's OWN demo script, which has exactly that layer. A shape doing
  the same reads as clutter in a way text usually doesn't, which is the
  actual distinction worth checking for.
- Resolves the figure's position/scale via a lightweight carry-forward
  lookup (`lastCarryForwardValue`) directly on the raw event list, not a
  full `TimelineCompiler` pass — cheap, and it's the same simplification
  the off-screen check already makes (falls back to a universal 0.5/0.5/
  1.0 default rather than the project's real `AppearanceSettings`, since
  `ScriptValidator` has no access to per-project settings).
- Adding this check immediately surfaced a real interaction in the
  project's OWN demo script (the `wordmark_celebrate` layer, which
  turned out to still trigger even after fixing the figure's position
  reset, since a centered figure and a center-slotted layer overlap by
  definition) — fixed by narrowing the check's scope rather than by
  further special-casing the demo, since the narrower scope reflects a
  real, generalizable distinction (shape vs. text), not a demo-specific
  workaround.

### `overlayLayers[].pose`/`expression` (figure layers)
- Built-in poses only, deliberately — the same "don't reach into the
  project's custom pose library" boundary drawn for consistency with
  `parentBone` only recognizing the fixed 10-bone rig, not project-
  specific concepts. A wrong pose id here is a silent fallback (to
  `stand_straight`), not a hard failure, matching how `type`/`shape`/etc
  already degrade gracefully elsewhere in this schema — but
  `ScriptValidator` still warns about it, same "graceful degradation
  doesn't mean invisible" principle as everywhere else.
- Caught a real bug while implementing `drawSecondaryFigure`, worth
  recording because of HOW it was caught: the first draft independently
  recomputed the layer's absolute canvas position and scale inside the
  new drawing function, duplicating work `drawGmsOverlay` had ALREADY
  done via `canvas.translate`/`scale` before dispatching to any type
  handler — meaning position and scale would have been applied twice.
  Found by re-reading `drawGmsOverlay`'s actual dispatch code before
  writing the new function, not by assuming the convention from memory
  of writing `drawGmsShape`/`drawGmsText` earlier in the same session —
  the exact "verify against the real thing, don't trust your own recent
  memory of it" discipline this project keeps re-learning, this time
  applied to code written minutes earlier in the SAME conversation, not
  a stale handoff from a previous one.

### `overlayLayers[].shape` — `cross`
- Added directly in response to a real AI-generated script, not a
  speculative addition — the AI tried to build a cross with a single
  rotated `rect`, which structurally can only ever be one bar, never two.
  Given religious/spiritual content is one of the five content types the
  prompt explicitly guides for, and a cross is about as central a symbol
  as that category has, this seemed worth a real fix rather than a
  prompt-only workaround telling the AI to layer two rects itself (more
  error-prone, and asks the AI to do geometry it shouldn't need to).
- `width`/`height` reused as arm-thickness/overall-height rather than
  adding shape-specific fields — the crossbar's own length and vertical
  position are fixed proportionally (traditional Latin-cross ratios),
  not independently configurable, since a supporting decorative symbol
  doesn't need the same per-instance control position/size/color get.

## Explicit exclusions — never prompt for these

- **Reference overlay** (`ReferenceOverlay`) is manual and
  one-time-configured by the user in the Appearance tab. It is never
  read by `TimelineCompiler` and must never be part of the AI's output
  schema — there's no field for it in `ScriptEvent`, and it should stay
  that way. If a future feature wants the AI to reason about on-screen
  reference material, that's a different, new field — not an extension
  of this one.
- **Tempo multiplier** — doesn't exist (rejected, see V2_DECISIONS.md);
  the AI's own timestamps are the sole source of pacing.

## Structural risks to watch for

- **Timeline conflicts**: two events at (or very near) the same
  `timeSec` produce undefined-feeling behavior since `TimelineCompiler`
  processes events in sorted order — the later one in sort order wins
  and the earlier one's transition is effectively skipped. The prompt
  should ask for meaningfully distinct timestamps, and the app-side
  validation (Script tab's error display) is the backstop, not a
  substitute for good prompt guidance.
- **Overlay layer clashes**: two `overlayLayers` entries with overlapping
  `[startSec, endSec)` windows in the same `slot` (or near-identical raw
  `x`/`y`) will visually collide — `ScriptValidator` warns about this,
  but same as timeline conflicts above, the warning is a backstop, not a
  substitute for the prompt telling the AI to space overlay layers out
  both in time and position unless deliberate layering is intended.
- **Pose descriptions drifting from shipped angles**: `StickFigureRig.kt`
  pose definitions get retuned over time (e.g. the `think`/`point_self`
  angle fix, verified via the Python FK proxy renderer). Any prompt text
  that describes what a named pose looks like needs to be checked
  against the actual current pose set when either changes — a prompt
  describing a pose that no longer matches its FK angles will
  systematically mislead the AI's pose choices for that pose.
- **Don't get ahead of what's actually shipped**: this file and
  `V2_DECISIONS.md` should only describe fields and behavior that are
  actually on `main`, not aspirational/planned fields. The prior loss of
  the first version of these docs (see History in V2_DECISIONS.md) was
  compounded by a handoff document describing unshipped work as
  complete — the fix isn't just "write it down," it's "verify against
  the actual repo before writing it down."


## Dialects (WP4.3) - NOT part of the byte-identical base prompt

The prompt pack (WP4.2, "Pack" button in the script editor) appends one of these snippets to the base prompt. They live in `app/src/main/assets/prompt/dialects/*.txt` (one file per style, the file name is the id), name only implemented fields, and every `EXAMPLE:` line in them is decoded and validated by `PromptPackTest` (a wrong field name or value fails CI). They are not copied into `system_prompt.txt`, so the `cmp` of the base prompt copies is unaffected. Edit the asset file; this block is a readable copy.

### diagram_kinetic

~~~text
DIALECT: diagram kinetic
Data and diagrams that build up as the narrator speaks. Style: one diagram at a time, built step by step.
- Bars: a "type":"chart" layer with "values" (at most 12, 0 or more), "labels" (one per value), "duration" (one bar's growth, 0.4 to 0.8), "stagger" 0.1 to 0.2, "format" for the value labels, "x", "y", "width", "height" for the box. Start it when the numbers are spoken.
- Connections: "shape" arrow and line layers placed with "x", "y", "rotationDeg" and "width"; show each one as its step is spoken, with "enterStyle" fade.
- Highlight the one thing that matters with a "behavior" ({"type":"pulse"}) rather than more shapes.
- Anti-patterns: more than 6 bars, a chart without labels, every element appearing at once, arrows that point at nothing.
EXAMPLE: {"id":"c1","type":"chart","values":[3,7,5],"labels":["A","B","C"],"startSec":5.0,"endSec":10.0,"duration":0.5,"stagger":0.15}
EXAMPLE: {"id":"a1","type":"shape","shape":"arrow","startSec":5.0,"endSec":8.0,"x":0.85,"y":0.25,"rotationDeg":90}
~~~

### kinetic_type

~~~text
DIALECT: kinetic type
Words are the picture. Style: big type timed to the speech, almost no props.
- One text layer per phrase: "type":"text", "textMode":"word" (each word enters in turn) or "char" (each letter), "stagger" 0.05 to 0.15 seconds between units, "fontSize" 0.07 to 0.12, "bold":true, "align":"center".
- "enterStyle" pop or slideup, "exitStyle" fade; "startSec" at the first spoken word, "endSec" just after the last.
- Put a number in a "textMode":"counter" layer ("from", "to", "duration", "format": int, comma, dec1, dec2, percent or compact; "text" may be "{n} views").
- Between phrases use a "type":"transition" layer with "style" wipe_left, wipe_right, wipe_up, wipe_down, flash or fade_color and "duration" 0.3 to 0.6.
- Anti-patterns: two phrases on screen at once, type smaller than 0.05, char mode on long sentences, a transition between every phrase.
EXAMPLE: {"id":"k1","type":"text","text":"This changes everything","textMode":"word","stagger":0.12,"startSec":2.0,"endSec":4.5,"fontSize":0.1,"enterStyle":"pop","exitStyle":"fade"}
~~~

### pulse_beat

~~~text
DIALECT: pulse beat
Visuals that breathe with the sound. Style: a few shapes that react, rhythmic, nothing busy.
- Give 1 to 3 "type":"shape" layers (circle or rect) an "audioReact" list: {"prop":"scale","band":"bass","amount":0.3} (prop scale, opacity, x, y, rotationDeg, glowRadius; band bass, mid, treble or all; "source" narration or music).
- Add a steady "behavior" such as {"type":"pulse","amount":0.15,"periodSec":0.5} or {"type":"oscillate"} so the layer also moves when the audio is quiet.
- Use "cameraReact" windows (top-level list of {"startSec","endSec","prop":"zoom" or "shake","band","amount"}) only for a few chosen passages, not for the whole video.
- Anti-patterns: everything reacting at once, amounts above 0.5, reactions on text that must stay readable.
EXAMPLE: {"id":"p1","type":"shape","shape":"circle","startSec":3.0,"endSec":9.0,"x":0.85,"y":0.2,"radius":0.05,"behavior":{"type":"pulse","amount":0.15,"periodSec":0.5},"audioReact":[{"prop":"scale","band":"bass","amount":0.3}]}
~~~

### soft_explainer

~~~text
DIALECT: soft explainer
A quiet teacher drawing ideas as simple shapes beside the figure. Style: clean, few things on screen, each shown just long enough to read.
- "type":"text" layers for key terms (fontSize 0.05 to 0.07, "enterStyle":"fade"); "type":"shape" layers with "shape" arrow, circle, cross, line or rect to point at or group things. At most 3 layers visible at once.
- Place layers with "x" and "y" (0 to 1) or "slot" ("upper", "center", "lower"); keep the middle of the picture, where the figure's face is, free.
- "startSec" at the word that introduces the idea, "endSec" 1 to 2 seconds after it is finished.
- Acting: "nod" or "emphasize" on the key words, "react_think" for a question, "point_at" with "actTarget" set to the id of the layer being explained.
- Anti-patterns: walls of text, more than one idea per layer, shapes that cover the figure, decoration with no meaning.
EXAMPLE: {"id":"term1","type":"text","text":"Photosynthesis","startSec":4.0,"endSec":7.5,"slot":"upper","fontSize":0.06,"enterStyle":"fade"}
~~~

### story_host

~~~text
DIALECT: story host
A warm storyteller on screen for the whole video. Style: calm, unhurried, one idea per beat.
- Acting: events with "act" (nod, shake_head, emphasize, react_surprise, react_think, react_laugh, react_sad, look_at, look_away, point_at) on the key words of the narration; "actIntensity" 0 to 1 (default 0.7); "actTarget" is the id of the overlay layer to look or point at. An "emote" (exclaim, question, sweat, sparkle, heart, idea, anger, zzz, dots) at most once every 10 seconds.
- Keep pose changes few: at most one pose event per sentence, duration 0.5 to 1.0.
- "caption" events for names and places only, "captionDurationSec" 2 to 3.
- Camera: one slow "cameraZoom" push per scene (1.1 to 1.2), no "cameraShake".
- Scenes: one "sceneShape" (mountains, city, trees, clouds, room, beach) and "sceneAtmosphere" (rain, snow, fog, stars) per chapter, changed only when the chapter changes.
- Anti-patterns: acting on every word, emotes in a row, a new pose every second, text that repeats the narration.
EXAMPLE: {"timeSec":12.5,"act":"emphasize","actIntensity":0.7,"emote":"idea"}
~~~

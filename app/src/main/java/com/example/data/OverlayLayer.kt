package com.example.data

import kotlinx.serialization.Serializable

/**
 * A single AI-authored motion-graphics overlay layer — text bursts,
 * wordmarks, and simple shapes (rects/circles/lines) composited on top of
 * the stick-figure animation. This is the JSON-schema half of the "GMS"
 * (motion graphics) feature ported from a standalone web reference tool —
 * see V2_DECISIONS.md's "Motion graphics overlay layers" section for the
 * full rationale, including why this became new fields on the EXISTING
 * script format rather than a second DSL/parser.
 *
 * Deliberately BOUNDED-WINDOW ONLY (every layer has an explicit
 * [startSec]/[endSec]) — unlike [ScriptEvent]'s carry-forward fields,
 * there is no "holds until changed" mode for an overlay layer. This is a
 * direct fix for a real bug class found in the reference tool: a
 * persistent text layer with no exit keyframe silently stayed on screen
 * forever, so a LATER layer placed at the same slot/position visually
 * clashed with it. Requiring both ends up front means that bug class
 * can't occur here by construction, not just by prompt guidance — same
 * "no prompt-only safety" philosophy as [AppearanceSettings]'s scene-color
 * clamping.
 *
 * Position/size fields are ALL fractional (0..1 of canvas width/height,
 * same convention [RigRenderer] already uses everywhere else), not
 * absolute pixels — this is what makes dual-aspect export "just work" for
 * these layers with no special-casing, the same reason it already works
 * for the figure/camera/scene composition (see V2_DECISIONS.md's
 * "Dual-aspect export" section).
 *
 * [id]             Optional human-readable label, purely for
 *                  [com.example.engine.ScriptValidator]'s warning messages
 *                  and as a [parentLayer] target — never otherwise read by
 *                  the renderer.
 * [type]           "text" | "shape" | "particles" | "figure" | "transition" | "chart" (bars, WP3.6) |
 *                  "media" (an imported picture or sound, L4.4)
 *                  (a full-frame scene-change wipe, flash or colour dip, WP3.4). See
 *                  [com.example.engine.OverlayResolver]. A "particles"
 *                  layer expands into many individual shape particles at
 *                  resolve time — see the Phase 2 particles section below.
 *                  A "figure" layer draws a SECOND, simplified stick
 *                  figure for illustrative/descriptive purposes (e.g. "she
 *                  told her friend..." — a supporting figure alongside the
 *                  main one) — see the FIGURE LAYERS section below. Not a
 *                  co-equal animated character: no independent blinking,
 *                  no audio-driven mouth-sync, no sub-timeline — one
 *                  static pose held for the layer's whole window. Reuses
 *                  [x]/[y]/[slot]/[scale]/[color] for position/size/color;
 *                  only [pose]/[expression] below are new fields specific
 *                  to this type.
 * [shape]          Only used when [type] == "shape": "rect" | "circle" |
 *                  "line" | "arrow". "arrow" draws a line with a
 *                  triangular head pointing along [rotationDeg] — or,
 *                  for a [physics]-driven layer, along its current
 *                  velocity direction instead (a static [rotationDeg]
 *                  would fight the motion and look wrong).
 * [startSec]       When this layer's enter animation begins.
 * [endSec]         When this layer is fully gone. Must be > [startSec].
 * [x]/[y]          Center position, fraction of canvas width/height.
 *                  Ignored for the y-axis if [slot] is set.
 * [slot]           Optional convenience shorthand for [y]: "upper" | "center"
 *                  | "lower". Overrides [y] when set; [x] is unaffected.
 * [width]/[height] Shape size for "rect", fraction of canvas width/height.
 * [radius]         Shape size for "circle", fraction of min(canvasW, canvasH).
 * [rotationDeg]    Static rotation in degrees. Not itself animated in this
 *                  phase (see V2_DECISIONS.md's Phase-1 scope note).
 * [scale]          Static scale multiplier on top of the enter/exit
 *                  animation's own scale.
 * [text]           Required when [type] == "text".
 * [fontSize]       Fraction of canvas HEIGHT — same convention the
 *                  reference tool used, chosen specifically so text reads
 *                  at a consistent relative size across both dual-aspect
 *                  export resolutions rather than looking tiny on one and
 *                  huge on the other.
 * [bold]           Text weight.
 * [align]          "left" | "center" | "right", horizontal text alignment
 *                  relative to [x].
 * [color]          ARGB Long, same convention as [AppearanceSettings].
 * [gradientColor]  If set, fills the shape/text with a top-to-bottom linear
 *                  gradient from [color] to this, instead of a flat fill.
 * [glow]           Whether to draw a soft glow behind this layer.
 * [glowColor]      Defaults to [color] when null.
 * [glowRadius]     Fraction of min(canvasW, canvasH).
 * [enterStyle]     "fade" | "pop" | "zoom" | "slideup" | "slidedown" | "none".
 * [enterDuration]  Seconds, measured from [startSec].
 * [enterEase]      One of [com.example.engine.EasingMath]'s ids.
 * [exitStyle]      Same vocabulary as [enterStyle], played in reverse.
 * [exitDuration]   Seconds, measured backward from [endSec].
 * [exitEase]       One of [com.example.engine.EasingMath]'s ids.
 * [opacity]        Ceiling alpha (0..1) once fully "in" — lets a layer be
 *                  deliberately translucent throughout, independent of the
 *                  enter/exit fade multiplier.
 *
 * ── Phase 2: groups/parenting ───────────────────────────────────────────
 * [parentBone]     Attaches this layer to a stick-figure bone's tip —
 *                  one of "torso" | "head" | "upper_arm_r" | "lower_arm_r"
 *                  | "upper_arm_l" | "lower_arm_l" | "upper_leg_r" |
 *                  "lower_leg_r" | "upper_leg_l" | "lower_leg_l" (see
 *                  [StickFigureRig.BONES]). When set, [x]/[y] become an
 *                  OFFSET from the bone's current position instead of an
 *                  absolute canvas position — e.g. a small glow layer with
 *                  parentBone="lower_arm_r" and x=0/y=0 sits exactly on
 *                  the figure's right hand and follows it through every
 *                  pose. Position-only: this layer does NOT inherit the
 *                  bone's rotation (see [OverlayResolver]'s doc comment
 *                  for why — mainly so attached text doesn't go upside
 *                  down when an arm rotates past vertical).
 * [parentLayer]    Attaches this layer to another overlay layer's [id]
 *                  instead of a bone — full transform compounding
 *                  (position, rotation, scale, opacity all inherit from
 *                  the parent), unlike [parentBone]'s position-only
 *                  attachment. If both [parentBone] and [parentLayer] are
 *                  set, [parentBone] wins and [parentLayer] is ignored —
 *                  [com.example.engine.ScriptValidator] warns about this.
 *                  A cycle (a layer parenting itself, directly or through
 *                  a chain) is also warned about and safely broken at
 *                  render time rather than hanging.
 * [inFrontOfFigure] Whether this layer draws after the figure (true,
 *                  default — original behavior) or before it (false —
 *                  the figure then draws on top, hiding whatever this
 *                  layer overlaps). Mirrors [com.example.data.ReferenceOverlay]'s
 *                  own field of the same name. Independent of [parentBone]/
 *                  [parentLayer] — a layer can be behind the figure and
 *                  still bone-parented to it.
 * [screenSpace]     Whether this layer renders in screen space (true) after
 *                  the camera/world transform is restored, or in world space
 *                  (false, default) transformed by camera zoom/pan/shake.
 *                  PARENTING WINS: a layer with a [parentBone] or a
 *                  resolvable [parentLayer] ignores its own flag and draws in
 *                  the space of what it is attached to (world space for a
 *                  bone; the parent layer's own effective space for a layer),
 *                  because it would otherwise drift from its parent whenever
 *                  the camera moves. [com.example.engine.ScriptValidator]
 *                  warns when an explicit true is overridden.
 * [anim]           Optional sub-timeline keyframes ([OverlayAnimKeyframe])
 *                  interpolating position, scale, opacity, and rotation
 *                  over [startSec..endSec]. When present, takes precedence
 *                  over enter/exit transforms for animated properties. That
 *                  includes opacity: keyframed opacity REPLACES the exit
 *                  fade (the layer simply ends at its last keyed opacity),
 *                  so to fade out, key a final opacity of 0 and set
 *                  exitStyle "none" ([com.example.engine.ScriptValidator]
 *                  warns about the combination that would cut out). Each
 *                  property interpolates between the nearest keyframes that
 *                  DEFINE it, so leaving it out of a middle keyframe does not
 *                  make it hold (see [OverlayAnimKeyframe]).
 *
 * ── Phase 2: physics ─────────────────────────────────────────────────────
 * Closed-form (not frame-by-frame simulated) motion, computed fresh from
 * elapsed time on every call — same reasoning as everything else in this
 * schema: [com.example.engine.PlaybackEngine] needs to be able to seek to
 * an arbitrary timestamp without replaying history, so "simulate forward
 * from frame 0" was never an option. See [OverlayResolver] for the actual
 * math (including how repeated bounces are handled without iterating
 * frame-by-frame).
 * [physics]        "none" | "projectile" | "bounce". When not "none",
 *                  this REPLACES [x]/[y] as the resting position (measured
 *                  from [startSec]) — [enterStyle]/[exitStyle] still apply
 *                  their opacity/scale animation on top, just not their
 *                  position offset (slideup/slidedown make no sense
 *                  layered on top of real motion).
 * [physicsVx]      Horizontal velocity, fraction of canvas width per second.
 * [physicsVy]      Initial vertical velocity, fraction of canvas height per
 *                  second. Negative = launched upward.
 * [physicsGravity] Downward acceleration, fraction of canvas height per
 *                  second squared. Default tuned to read as "natural" at
 *                  typical [physicsVy] magnitudes, not a real-world value.
 * [physicsFloorY]  Only used when [physics] == "bounce": fraction of
 *                  canvas height the layer bounces off.
 * [physicsBounceDamping] Fraction of vertical speed retained after each
 *                  bounce (0..1). Bounces are capped once speed decays
 *                  below a small threshold, after which the layer just
 *                  rests at [physicsFloorY] rather than bouncing forever.
 * [trail]          When true, draws a fading motion trail behind a
 *                  physics-driven layer, sampled from the SAME closed-form
 *                  trajectory function at several past instants (not
 *                  accumulated per-frame history) — same "pure function of
 *                  time" reasoning as the rest of this feature. No-op for
 *                  non-physics layers.
 * [trailLengthSec] How far back in time the trail samples from.
 *
 * ── Phase 2: particles ───────────────────────────────────────────────────
 * A `type == "particles"` layer expands into [particleCount] independent
 * burst-emitted particles, ALL spawned at [startSec] (a single burst, not
 * a continuous stream — see [OverlayResolver] for why that scope cut was
 * made). Each particle gets its own deterministic pseudo-random angle/
 * speed/size — same particle index always produces the same result no
 * matter when it's resolved, which is what makes this scrub-safe; see
 * [OverlayResolver]'s particle section for exactly how.
 * [particleCount]      How many particles in the burst.
 * [particleShape]      "circle" | "rect", drawn per-particle.
 * [particleSpeed]      Max initial outward speed, fraction of canvas
 *                      min-dimension per second — each particle gets a
 *                      random speed up to this, not all the same.
 * [particleGravity]    Optional downward acceleration on particles,
 *                      fraction of canvas height per second squared (0 =
 *                      particles drift outward in straight lines, e.g. a
 *                      spark burst; >0 = they arc and fall, e.g. confetti).
 * [particleLifetimeSec] How long each particle lives before fading out —
 *                      same for every particle in the burst; stagger comes
 *                      from their randomized spawn angle/speed, not from
 *                      randomized lifetime.
 * [particleSizeMin]/[particleSizeMax] Per-particle radius range, fraction
 *                      of canvas min-dimension.
 *
 * ── kinetic text (WP3.1; only used when [type] == "text") ───────────────
 * [textMode]      "block" (default, the whole text enters as one) | "word" |
 *                  "char". In a unit mode every word (or character) plays the
 *                  layer's [enterStyle]/[enterDuration]/[enterEase] on its own,
 *                  each starting [stagger] seconds after the previous one; the
 *                  exit is still one for the whole layer. A text with fewer than
 *                  2 units, or more than 40 (char falls back to word, word to
 *                  block), is drawn as a block. Unknown values read as "block"
 *                  ([com.example.engine.ScriptValidator] warns). With
 *                  [enterStyle] "none" the units appear one by one (a reveal).
 * [stagger]       Seconds between units (default 0.1). Squeezed so the last
 *                  unit has finished entering before the exit starts.
 *
 * ── behavior (WP3.2) ────────────────────────────────────────────────────
 * [behavior]      Optional [OverlayBehavior]: a closed-form, ADDITIVE motion on top of everything above (the layer's
 *                  position, [anim], [physics], the enter/exit animation), a pure function of the time since
 *                  [startSec] so it needs no history and can be seeked to. See [OverlayBehavior] for the five types.
 *                  Not used by "particles" layers ([com.example.engine.ScriptValidator] warns).
 *
 * ── audioReact (WP3.7) ───────────────────────────────────────────────────
 * [audioReact]    Optional list (at most 3 used) of [AudioReactEntry]: properties of THIS layer that follow the loudness of the
 *                  narration or the music, a band of it (bass, mid, treble or all) at a time. The AI decides what reacts and
 *                  by how much; the engine only supplies the loudness the AI cannot hear (Direction, never added by the app).
 *                  An ADDITIVE offset applied after [anim], [physics], [behavior] and the enter/exit animation, weighted by
 *                  how far the layer has entered or left (so a reaction never makes a layer pop in). Not used by "particles"
 *                  layers. See [AudioReactEntry].
 *
 * ── figure layers (only used when [type] == "figure") ───────────────────
 * A supporting, illustrative second figure — see [type]'s doc comment
 * above for why this is deliberately NOT a co-equal animated character.
 * [pose]           One of the BUILT-IN pose ids only (the same 23 poses
 *                  documented for [com.example.engine.StickFigureRig] —
 *                  NOT the project's custom pose library, deliberately:
 *                  custom poses are a per-project creative choice for the
 *                  MAIN figure, while a supporting figure is meant to be
 *                  generic/illustrative). Held for this layer's entire
 *                  [startSec]/[endSec] window — no interpolation, no
 *                  sub-timeline. Defaults to "stand_straight" if omitted
 *                  or unrecognized.
 * [expression]     One of the 6 canonical expression values (see EXACT
 *                  VALID VALUES). Drives a simple static face (eyes/mouth
 *                  shape per expression) — there is no audio channel for
 *                  a supporting figure to lip-sync to, so its mouth is
 *                  always a fixed shape, not animated.
 */
/**
 * A single keyframe within an [OverlayLayer.anim] sequence.
 *
 * [t]           Normalized timestamp in [0.0, 1.0], where 0.0 is [OverlayLayer.startSec]
 *               and 1.0 is [OverlayLayer.endSec].
 * [x]           Horizontal center position as fraction of canvas width. Null to leave this keyframe out of x.
 * [y]           Vertical center position as fraction of canvas height. Null to leave this keyframe out of y.
 * [scale]       Scale multiplier. Null to leave this keyframe out of scale.
 * [opacity]     Ceiling alpha in [0.0, 1.0]. Null to leave this keyframe out of opacity.
 * [rotationDeg] Rotation angle in degrees. Null to leave this keyframe out of rotation.
 *
 * Each property is interpolated on its own between the nearest keyframes that DEFINE it (the layer's own value
 * counts as the keyframe at t = 0, and the last defined value holds after the last keyframe that defines it). A
 * keyframe that leaves a property null is simply skipped for that property, so omitting it from a middle keyframe
 * does not make the value hold: it keeps moving across that keyframe. [ease] is the ease of the keyframe a span
 * starts at (for that property).
 * [ease]        Easing curve applied to the segment between this keyframe and the next keyframe.
 *               Defaults to "linear". One of [com.example.engine.EasingMath]'s closed vocabulary.
 */
/**
 * A closed-form motion added on top of an [OverlayLayer]'s own animation (WP3.2). Every type is a pure function of
 * the seconds since the layer's [OverlayLayer.startSec]; nothing is simulated, so any time can be sampled directly
 * (preview scrub, export and the acting verbs' `layer:<id>` targets all agree). Offsets are in the same fraction-of-canvas
 * units as the layer's own x/y (so they scale with both export aspects), added AFTER anim/physics/enter-exit.
 * Python twin: `tools/acting_proto/behavior_proto.py`.
 *
 * [type]      "oscillate" | "orbit" | "drift" | "pulse" | "follow". An unknown type does nothing
 *              ([com.example.engine.ScriptValidator] warns).
 * [prop]      oscillate: "x" | "y" (default) | "scale" | "rotationDeg" | "opacity". pulse: "scale" (default) | "opacity".
 *              An unknown prop does nothing.
 * [amount]    The size of the motion, null = the type's default: oscillate = the swing either side of the layer's value
 *              (x/y 0.02, scale 0.1, rotationDeg 8, opacity 0.2); orbit = the x radius (0.05, fraction of canvas
 *              width); drift = the x range (0.02); pulse = the peak (scale 0.15, opacity 0.3); follow = how much of the
 *              target's movement is copied (gain 1; 0.5 = half, negative mirrors it, at most 2 either way).
 * [amountY]   orbit / drift only: the y radius or range (fraction of canvas height); null = same as [amount].
 *              Equal values give an ellipse that follows the canvas shape, not a pixel-round circle.
 * [periodSec] Seconds per cycle (oscillate 2, orbit 4, pulse 1); for drift the period of its slowest wander (2.5),
 *              the finer wobble is faster. At least 0.05.
 * [phase]     Where in the cycle the layer starts, as a fraction (0.25 = a quarter in). oscillate and pulse start at
 *              rest with phase 0; orbit starts at its right-hand point; drift ignores it (it is seeded by the layer id).
 * [clockwise] orbit only (default true), seen on screen.
 * [target]    follow only: the [OverlayLayer.id] of the layer to follow.
 * [lagSec]    follow only: how many seconds behind the target (default 0.25, 0 to 1).
 *
 * oscillate swings a property sinusoidally; orbit moves the layer round an ellipse CENTRED on its own x/y (give a
 * child layer x = y = 0 and a [OverlayLayer.parentLayer] and it circles its parent); drift is a smooth, never-stopping
 * wander seeded from the layer id (give layers different ids, a blank id drifts the same as any other blank id);
 * pulse is a one-sided beat (0 at rest, [amount] at the peak, then back); follow copies the target's movement
 * since the target's own start, [lagSec] late, so a trail or a shadow can chase a moving layer. follow reads the
 * target's own motion (position, anim, physics, behavior) in the layer's own space, not a bone it is parented to, and
 * a chain of follows is followed at most 4 hops deep (a cycle or a longer chain is cut there).
 */
@Serializable
data class OverlayBehavior(
    val type: String = "",
    val prop: String? = null,
    val amount: Float? = null,
    val amountY: Float? = null,
    val periodSec: Float? = null,
    val phase: Float = 0f,
    val clockwise: Boolean = true,
    val target: String? = null,
    val lagSec: Float = 0.25f
)

/**
 * One audio reaction of an overlay layer (WP3.7): [prop] changes by `amount * level` where `level` is the loudness of [band] of
 * [source], smoothed with [smooth], with nothing below [gate] (continuous: the level is re-mapped so it is 0 at the gate and 1
 * at full level). The loudness is normalized per file so a quiet recording reacts as much as a loud one.
 *
 * [prop]    "scale" | "opacity" | "x" | "y" | "rotationDeg" | "glowRadius" | "width" | "height" | "radius". width, height and
 *            radius only react when the layer sets that size itself (the renderers' own defaults are not visible to the
 *            resolver). glowRadius needs `glow: true` to be seen; on a text layer it moves in 8 steps (one cached raster per step).
 * [band]    "all" (default) | "bass" | "mid" | "treble".
 * [amount]  The change at full level, in the property's own units (null = the property's default: scale 0.2, opacity 0.2,
 *            x and y 0.02, rotationDeg 8, glowRadius 0.03, width and height 0.05, radius 0.03). Negative values lower the property.
 * [smooth]  "tight" (a sharp pulse) | "medium" (default) | "slow" (a swell).
 * [source]  "narration" (default) | "music".
 * [gate]    Level below which nothing happens, 0 to 0.95 (default 0.05).
 *
 * An entry with an unknown prop, band, smooth or source does nothing ([com.example.engine.ScriptValidator] warns).
 */
@Serializable
data class AudioReactEntry(
    val prop: String = "",
    val band: String = "all",
    val amount: Float? = null,
    val smooth: String = "medium",
    val source: String = "narration",
    val gate: Float = 0.05f
)

/**
 * One camera reaction window (WP3.7, camera part; the script's top-level `cameraReact`): from [startSec] to [endSec] the camera
 * [prop] (`zoom` | `shake`) follows the loudness of [source] (`narration` | `music`) in [band], smoothed by [smooth], by [amount]
 * (zoom: 0.08 by default, shake: 0.3). Same band, smooth, source and gate vocabulary as [AudioReactEntry]. See
 * [com.example.engine.CameraReactions].
 */
@Serializable
data class CameraReactWindow(
    val startSec: Float = 0f,
    val endSec: Float = 0f,
    val prop: String = "zoom",
    val band: String = "all",
    val amount: Float? = null,
    val smooth: String = "medium",
    val source: String = "narration",
    val gate: Float = 0.05f
)

@Serializable
data class OverlayAnimKeyframe(
    val t: Float,
    val x: Float? = null,
    val y: Float? = null,
    val scale: Float? = null,
    val opacity: Float? = null,
    val rotationDeg: Float? = null,
    val ease: String = "linear",
    /** Volume at this point, only for a `media` layer whose item is a sound. */
    val gain: Float? = null
)

@Serializable
data class OverlayLayer(
    val id: String = "",
    val type: String,
    val shape: String = "rect",
    val startSec: Float,
    val endSec: Float,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val slot: String? = null,
    val width: Float? = null,
    val height: Float? = null,
    val radius: Float? = null,
    val rotationDeg: Float = 0f,
    val scale: Float = 1f,
    val text: String? = null,
    val fontSize: Float = 0.08f,
    val bold: Boolean = true,
    val align: String = "center",
    val color: Long = 0xFFFFFFFFL,
    val gradientColor: Long? = null,
    val glow: Boolean = false,
    val glowColor: Long? = null,
    val glowRadius: Float = 0.02f,
    val enterStyle: String = "fade",
    val enterDuration: Float = 0.35f,
    val enterEase: String = "ease_out",
    val exitStyle: String = "fade",
    val exitDuration: Float = 0.35f,
    val exitEase: String = "ease_in",
    val opacity: Float = 1f,
    // Phase 2 — groups/parenting
    val parentBone: String? = null,
    val parentLayer: String? = null,
    // Z-order relative to the primary figure — mirrors ReferenceOverlay's
    // own inFrontOfFigure field. Default true matches this feature's
    // pre-existing behavior (overlays always drew after/on top of the
    // figure), so an existing script's rendering is unchanged.
    val inFrontOfFigure: Boolean = true,
    // Step 3 (V2): when true, renders in screen space after camera/world
    // transform is restored, unaffected by camera zoom/pan/shake. Default false.
    val screenSpace: Boolean = false,
    // Step 4 (V2): optional sub-timeline keyframes for interpolating position,
    // scale, opacity, and rotation over [startSec..endSec].
    val anim: List<OverlayAnimKeyframe>? = null,
    // Phase 2 — physics
    val physics: String = "none",
    val physicsVx: Float = 0f,
    val physicsVy: Float = 0f,
    val physicsGravity: Float = 1.2f,
    val physicsFloorY: Float = 0.9f,
    val physicsBounceDamping: Float = 0.55f,
    val trail: Boolean = false,
    val trailLengthSec: Float = 0.4f,
    // Phase 2 — particles (only used when type == "particles")
    val particleCount: Int = 20,
    val particleShape: String = "circle",
    val particleSpeed: Float = 0.3f,
    val particleGravity: Float = 0f,
    val particleLifetimeSec: Float = 1.0f,
    val particleSizeMin: Float = 0.006f,
    val particleSizeMax: Float = 0.016f,
    // Figure layers (only used when type == "figure")
    val pose: String? = null,
    val expression: String? = null,
    // A figure layer with `events` or `talk` is a full actor (see engine.Cast): its own poses, walks and turns over time, the same
    // fields as script events with absolute times. `talk` = [start, end] second pairs when the narration is THIS figure speaking.
    val events: List<ScriptEvent>? = null,
    val talk: List<List<Float>>? = null,
    // Kinetic text (WP3.1, only used when type == "text"); the defaults are the legacy block text.
    val textMode: String = "block",
    val stagger: Float = 0.1f,
    // Behavior (WP3.2): an additive closed-form motion; null = none (legacy scripts are untouched).
    val behavior: OverlayBehavior? = null,
    // Audio reaction (WP3.7): properties that follow the loudness of the narration or music; null = none (legacy scripts untouched).
    val audioReact: List<AudioReactEntry>? = null,
    // Transitions (WP3.4, only used when type == "transition"): style is wipe_left | wipe_right | wipe_up | wipe_down | flash | fade_color
    // (color is the layer's color); the transition runs from startSec for `duration` seconds (clamped 0.1..3) and endSec is not used.
    val style: String? = null,
    val duration: Float = 0.4f,
    // Emitters (WP3.4, only used when type == "particles"): emit = true spawns emitRate particles per second from startSec until
    // endSec (rate clamped 0.5..60) instead of one burst; the particles alive at endSec finish their life.
    val emit: Boolean = false,
    val emitRate: Float = 10f,
    // Counters and charts (WP3.6). A text layer with textMode "counter" counts from `from` to `to` over `duration` seconds, shown with
    // `format` (int | comma | dec1 | dec2 | percent | compact); `text` may hold {n} where the number goes. A layer of type "chart" draws
    // bars for `values` (at most 12) with optional `labels`, `labelColor` for the labels, `format` for the value labels; `duration` is
    // one bar's growth time and `stagger` the delay between bars. Doubles for from/to so a count to billions stays exact.
    val from: Double = 0.0,
    val to: Double = 0.0,
    val format: String = "int",
    val values: List<Float>? = null,
    val labels: List<String>? = null,
    val labelColor: Long? = null,
    // Imported media (L4.4, only used when type == "media"): `media` is the id of a picture or a sound of the project.
    // A picture uses x, y, width, height and `fit` (contain | cover | stretch); a sound uses trimSec (where in the file it
    // starts), gain (0 to 4) and fadeIn / fadeOut seconds, and keyframes may set its gain.
    val media: String? = null,
    val fit: String = "contain",
    val trimSec: Float = 0f,
    val gain: Float = 1f,
    val fadeIn: Float = 0f,
    val fadeOut: Float = 0f,
    // L4.7b: what an imported sound also moves: "narration" (mouth, acting, narration reactions), "music" (music reactions).
    val drives: String = "none",
    // Editing (L4.7). `speed` 0.25 to 4 plays a sound or video faster or slower (faster sounds higher); `reverse` plays a
    // sound or video backwards; lowPassHz / highPassHz filter it (0 = off). brightness (-1 to 1), contrast and saturation (0 to 3,
    // 1 = as it is) adjust a picture or video.
    val speed: Float = 1f,
    val reverse: Boolean = false,
    val lowPassHz: Float = 0f,
    val highPassHz: Float = 0f,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    // Drawing (L4.6, only used when type == "path"). `d` holds M L C Q Z with absolute canvas fractions; x/y move the drawing
    // from where it was written (0.5/0.5 = not at all), and scale/rotation act about its own centre. `stroke` null = `color`
    // when there is no `fill`, else no stroke; strokeWidth is a fraction of the smaller side; gradientColor shades the fill
    // (else the stroke) top to bottom; `reveal` = [from, to] seconds after startSec over which the stroke draws itself.
    val d: String? = null,
    val stroke: Long? = null,
    val strokeWidth: Float = 0.008f,
    val fill: Long? = null,
    val reveal: List<Float>? = null,
    val repeat: PathRepeat? = null
)

/**
 * Copies of a path (L4.6): copy i is moved by `i * (dx, dy)` canvas fractions and turned `i * rotate` degrees about the canvas
 * centre. `jitter` (fraction of the smaller side) shakes every written point, the same way for the same `seed`.
 */
@Serializable
data class PathRepeat(
    val count: Int = 1,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val rotate: Float = 0f,
    val jitter: Float = 0f,
    val seed: Int = 0
)

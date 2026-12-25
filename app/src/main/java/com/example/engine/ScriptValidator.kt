package com.example.engine

import com.example.data.AnimScript
import com.example.data.MediaItem
import com.example.engine.draw.PathRules
import com.example.engine.media.MediaRules
import com.example.data.ScriptEvent
import com.example.engine.acting.ActVocabulary

/**
 * Semantic validation for an [AnimScript] that's already valid JSON — catches
 * the class of mistake JSON parsing can't: an unrecognized pose id, an
 * unknown `ease` string, a `sceneShape`/`sceneAtmosphere` value outside the
 * allowed set, a `soundEffect` id that doesn't exist in this project's
 * library, or events crowded onto (near-)identical timestamps.
 *
 * None of these are hard failures at render time — every one of them is
 * handled with graceful degradation elsewhere (an unknown pose is skipped
 * with a log line in [TimelineCompiler], an unknown ease falls through to
 * linear in [EasingMath], an unknown expression/sceneShape/sceneAtmosphere
 * falls back to its default). That graceful degradation is the right choice
 * for render-time robustness, but it also means a mistake in an
 * AI-generated script is otherwise SILENT — the video just quietly renders
 * without that pose, effect, or scene change, and the person watching it has
 * no way to know something was dropped. This class exists to surface those
 * mistakes as visible warnings in the editor instead, without changing any
 * of the underlying render-time leniency.
 *
 * Deliberately returns human-readable strings rather than a structured
 * result type — the only consumer is a warning list in the Script tab, and
 * a richer structured type would be over-engineering for that.
 */
object ScriptValidator {

    private val VALID_EASE = setOf(
        "linear", "ease_in", "ease_out", "ease_in_out", "bounce", "elastic_out", "spring", "rigid"
    )
    private val VALID_SCENE_SHAPE = setOf("none", "mountains", "city", "trees", "clouds", "room", "beach")
    private val VALID_ATMOSPHERE  = setOf("none", "rain", "snow", "fog", "stars")

    private val VALID_OVERLAY_TYPE  = setOf("text", "shape", "particles", "figure", "transition", "chart", "media", "path")
    private val VALID_OVERLAY_SHAPE = setOf("rect", "circle", "line", "arrow", "cross")
    private val VALID_PARTICLE_SHAPE = setOf("circle", "rect")
    private val VALID_PHYSICS = setOf("none", "projectile", "bounce")
    private val VALID_TEXT_MODE = setOf("block", "word", "char", "counter")
    private val VALID_OVERLAY_STYLE = setOf("fade", "pop", "zoom", "slideup", "slidedown", "none")
    private val VALID_OVERLAY_SLOT  = setOf("upper", "center", "lower")
    // Ease values valid for enterEase/exitEase — same set VALID_EASE covers
    // plus "back" (added specifically for overlay pop/zoom styles, not used
    // anywhere in ScriptEvent). "rigid" is accepted: EasingMath.ease("rigid", t)
    // is 1, so an enter or exit with it snaps to the final state with no easing
    // (R10: it used to be reported as unknown and "treated as linear").
    private val VALID_OVERLAY_EASE = setOf(
        "linear", "ease_in", "ease_out", "ease_in_out", "bounce", "elastic_out", "spring", "back", "rigid"
    )
    private val VALID_ANIM_EASE = setOf(
        "linear", "ease_in", "ease_out", "ease_in_out", "bounce", "elastic_out", "spring", "back", "rigid"
    )

    private val VALID_BACKGROUND_STYLE = setOf("solid", "gradient")

    /**
     * Rough, deliberately approximate estimate of how far the figure's limbs/
     * head typically reach from its root anchor, as a fraction of canvas
     * min-dimension at figureScale==1.0 — used ONLY to flag "this combination
     * of figureX/figureY/figureScale probably crops the figure," not as a
     * precise geometric bound. Getting this exactly right would mean walking
     * the actual bone chain at render time; this is a cheap heuristic for the
     * editor's warning list, not a hard constraint anywhere in the renderer.
     *
     * Chosen together with [OFF_SCREEN_MARGIN] so the safe range at
     * figureScale==1.0 works out to roughly 15%-85% (the number actually
     * quoted to the AI in the prompt's FIGURE TRANSFORM & COLORS guidance —
     * verified numerically, not by hand, after an earlier pair of constants
     * turned out to make the check mathematically impossible to satisfy at
     * any figureScale above ~1.375, which would have made every combination
     * above that scale warn regardless of position).
     */
    private const val APPROX_FIGURE_HALF_EXTENT = 0.25f
    private const val OFF_SCREEN_MARGIN = 0.1f

    /**
     * WP3.5: the older rules' messages (text unchanged, so every existing test and the editor list still match) classified by their
     * start or a phrase: a stable rule id and ONE imperative repair sentence each. Order matters (first match wins). A message that
     * matches nothing becomes rule "other" with a generic hint; ScriptValidatorRulesTest fails if a rule of the old set does.
     */
    private val LEGACY: List<Legacy> = listOf(
        Legacy("unknown-pose", "Replace each unknown pose id with a built-in pose id, or remove the pose field from that event.", start = "Unknown pose id(s)"),
        Legacy("empty-event", "Give each empty event a pose or another field, or delete it.", start = "Event(s) with no pose and no other field"),
        Legacy("unknown-act", "Use only these act verbs: ${ActVocabulary.VERBS.joinToString()}, or remove the act field.", start = "Unknown act verb(s)"),
        Legacy("unknown-emote", "Use only these emotes: ${ActVocabulary.EMOTES.joinToString()}, or remove the emote field.", start = "Unknown emote(s)"),
        Legacy("act-stacking", "Leave 3 to 4 seconds between act verbs, or remove some of them.", start = "act verbs at "),
        Legacy("act-target", "Give the act a valid actTarget: left, right, up, down, camera, layer:<id> or x,y.", contains = "needs a valid actTarget"),
        Legacy("act-target-layer", "Point actTarget at the id of an existing overlay layer (layer:<id>), or use another target.", contains = "actTarget layer"),
        Legacy("act-intensity", "Set actIntensity between 0 and 1.", contains = "actIntensity"),
        Legacy("unknown-ease", "Use only these ease values: ${VALID_EASE.sorted().joinToString()}.", start = "Unknown ease value(s)"),
        Legacy("unknown-scene-shape", "Use only these sceneShape values: ${VALID_SCENE_SHAPE.joinToString()}.", start = "Unknown sceneShape"),
        Legacy("unknown-atmosphere", "Use only these sceneAtmosphere values: ${VALID_ATMOSPHERE.joinToString()}.", start = "Unknown sceneAtmosphere"),
        Legacy("no-sound-effects", "Remove the soundEffect fields, because this project has no sound effects imported.", start = "Script references sound effect id(s)"),
        Legacy("unknown-sound-effect", "Use only sound effect ids from this project's library, or remove the soundEffect field.", start = "Sound effect id(s) not in"),
        Legacy("unknown-background-style", "Use only these backgroundStyle values: ${VALID_BACKGROUND_STYLE.joinToString()}.", start = "Unknown backgroundStyle"),
        Legacy("figure-off-screen", "Keep figureX and figureY roughly between 0.15 and 0.85 at figureScale 1, or reduce figureScale.", contains = "likely crop the figure"),
        Legacy("overlay-over-figure", "Move the layer away from the figure with x, y or slot, or attach it with parentBone if the overlap is intended.", contains = "may overlap the figure"),
        Legacy("same-timestamp", "Give every event its own timeSec, at least 0.01 s apart, or merge their fields into one event.", start = "Two or more events share"),
        Legacy("unknown-overlay-type", "Use only these overlay types: ${VALID_OVERLAY_TYPE.joinToString()}.", start = "Unknown overlay layer type(s)"),
        Legacy("unknown-overlay-shape", "Use only these overlay shapes: ${VALID_OVERLAY_SHAPE.joinToString()}.", start = "Unknown overlay shape value(s)"),
        Legacy("unknown-enter-style", "Use only these enterStyle values: ${VALID_OVERLAY_STYLE.joinToString()}.", start = "Unknown overlay enterStyle"),
        Legacy("unknown-exit-style", "Use only these exitStyle values: ${VALID_OVERLAY_STYLE.joinToString()}.", start = "Unknown overlay exitStyle"),
        Legacy("unknown-enter-ease", "Use only these enterEase values: ${VALID_OVERLAY_EASE.sorted().joinToString()}.", start = "Unknown overlay enterEase"),
        Legacy("unknown-exit-ease", "Use only these exitEase values: ${VALID_OVERLAY_EASE.sorted().joinToString()}.", start = "Unknown overlay exitEase"),
        Legacy("unknown-keyframe-ease", "Use only these ease values in anim keyframes: ${VALID_ANIM_EASE.sorted().joinToString()}.", start = "Unknown overlay keyframe ease"),
        Legacy("unknown-slot", "Use only these slot values: ${VALID_OVERLAY_SLOT.joinToString()}, or leave slot out and set x and y.", start = "Unknown overlay slot"),
        Legacy("unknown-particle-shape", "Use only these particleShape values: ${VALID_PARTICLE_SHAPE.joinToString()}.", start = "Unknown overlay particleShape"),
        Legacy("figure-layer-pose", "Use a built-in pose id for figure layers, or remove their pose.", start = "Overlay figure layer(s) with a pose id"),
        Legacy("unknown-physics", "Use only these physics values: ${VALID_PHYSICS.joinToString()}.", start = "Unknown overlay physics"),
        Legacy("unknown-text-mode", "Use only these textMode values: ${VALID_TEXT_MODE.joinToString()}.", start = "Unknown overlay textMode"),
        Legacy("text-mode-units", "Use textMode block for text with fewer than 2 words, or write more words.", start = "Text layer(s) with textMode word/char"),
        Legacy("text-mode-on-non-text", "Remove textMode from layers that are not text.", start = "textMode is only used by text layers"),
        Legacy("unknown-behavior", "Use only these behavior types: oscillate, orbit, drift, pulse, follow.", start = "Unknown overlay behavior type(s)"),
        Legacy("unknown-behavior-prop", "Use only the props the behavior type supports, as listed in the message.", start = "Unknown behavior prop value(s)"),
        Legacy("behavior-on-particles", "Remove behavior from particles layers.", start = "behavior is not used by particles"),
        Legacy("behavior-period", "Set periodSec to ${OverlayBehaviors.MIN_PERIOD_SEC} or more.", start = "Behavior periodSec below"),
        Legacy("follow-target", "Set the follow target to the id of another overlay layer.", start = "Follow behavior(s) whose target"),
        Legacy("follow-lag", "Set lagSec between 0 and ${OverlayBehaviors.MAX_LAG_SEC}.", start = "Follow lagSec outside"),
        Legacy("follow-gain", "Set the follow amount between -${OverlayBehaviors.MAX_FOLLOW_GAIN} and ${OverlayBehaviors.MAX_FOLLOW_GAIN}.", start = "Follow amount (gain) outside"),
        Legacy("follow-chain", "Shorten the follow chain to ${OverlayBehaviors.MAX_FOLLOW_DEPTH} hops and remove any follow cycle.", start = "Follow chain(s) of more than"),
        Legacy("unknown-react-prop", "Use only these audioReact props: ${AudioReactions.PROPS.joinToString()}.", start = "Unknown audioReact prop"),
        Legacy("unknown-react-band", "Use only these audioReact bands: ${BandIds.NAMES.joinToString()}.", start = "Unknown audioReact band"),
        Legacy("unknown-react-smooth", "Use only these audioReact smooth values: ${SmoothIds.NAMES.joinToString()}.", start = "Unknown audioReact smooth"),
        Legacy("unknown-react-source", "Use only these audioReact sources: ${AudioReactSource.SOURCE_NAMES.joinToString()}.", start = "Unknown audioReact source"),
        Legacy("react-too-many", "Keep at most ${AudioReactions.MAX_ENTRIES} audioReact entries per layer.", start = "audioReact has more than"),
        Legacy("react-on-particles", "Remove audioReact from particles layers.", start = "audioReact is not used by particles"),
        Legacy("react-amount", "Use smaller audioReact amounts (scale at most ${AudioReactions.LARGE_SCALE_AMOUNT}), so the reaction stays a nudge.", start = "audioReact amount(s) beyond"),
        Legacy("react-gate", "Set the audioReact gate between 0 and ${AudioReactions.MAX_GATE}.", start = "audioReact gate outside"),
        Legacy("react-glow-off", "Set glow to true on the layer, or react another property.", start = "audioReact glowRadius has no effect"),
        Legacy("react-size-missing", "Set width, height or radius on the shape layer before reacting it, or react another property.", start = "audioReact width, height and radius only"),
        Legacy("unknown-transition-style", "Use only these transition styles: ${OverlayTransitions.STYLES.joinToString()}.", start = "Unknown or missing transition style"),
        Legacy("transition-duration", "Set the transition duration between ${OverlayTransitions.MIN_DURATION} and ${OverlayTransitions.MAX_DURATION} seconds.", start = "Transition duration outside"),
        Legacy("style-not-transition", "Remove style from layers that are not transitions.", start = "style is only used by transition layers"),
        Legacy("emit-not-particles", "Remove emit from layers that are not particles, or make the layer a particles layer.", start = "emit is only used by particles layers"),
        Legacy("emit-rate", "Set emitRate between ${OverlayEmitters.MIN_RATE} and ${OverlayEmitters.MAX_RATE} particles per second.", start = "Emitter emitRate outside"),
        Legacy("emit-cap", "Lower emitRate or particleLifetimeSec so that their product stays at most ${OverlayEmitters.CAP_ALIVE}.", start = "Emitter(s) with more than"),
        Legacy("unknown-camera-prop", "Use only these cameraReact props: ${CameraReactions.PROPS.joinToString()}.", start = "Unknown cameraReact prop"),
        Legacy("unknown-camera-band", "Use only these cameraReact bands: ${BandIds.NAMES.joinToString()}.", start = "Unknown cameraReact band"),
        Legacy("unknown-camera-smooth", "Use only these cameraReact smooth values: ${SmoothIds.NAMES.joinToString()}.", start = "Unknown cameraReact smooth"),
        Legacy("unknown-camera-source", "Use only these cameraReact sources: ${AudioReactSource.SOURCE_NAMES.joinToString()}.", start = "Unknown cameraReact source"),
        Legacy("camera-window-empty", "Make endSec greater than startSec on these cameraReact windows, or delete them.", start = "cameraReact window(s) with endSec"),
        Legacy("camera-too-many", "Keep at most ${CameraReactions.MAX_WINDOWS} cameraReact windows.", start = "cameraReact has more than"),
        Legacy("camera-amount", "Use smaller cameraReact amounts (zoom at most ${CameraReactions.amountLimit("zoom")}, shake at most ${CameraReactions.amountLimit("shake")}).", start = "cameraReact amount(s) beyond"),
        Legacy("chart-values", "Give every chart layer a values list of 1 to ${OverlayCharts.MAX_BARS} numbers.", start = "Chart layer(s) without values"),
        Legacy("chart-too-many", "Give a chart at most ${OverlayCharts.MAX_BARS} values; split a longer series over two charts.", start = "Chart(s) with more than"),
        Legacy("chart-bad-values", "Use values of 0 or more in a chart.", start = "Chart value(s) below 0"),
        Legacy("chart-labels", "Give a chart exactly one label per value, or leave labels out.", start = "Chart labels count differs"),
        Legacy("count-duration", "Set duration between ${OverlayCounters.MIN_DURATION} and ${OverlayCounters.MAX_DURATION} seconds on counters and charts.", start = "Chart or counter duration outside"),
        Legacy("count-format", "Use only these formats: ${OverlayCounters.FORMATS.joinToString()}.", start = "Unknown chart or counter format"),
        Legacy("chart-ignored", "Remove anim, physics, behavior and audioReact from chart layers, or use a shape or text layer for that motion.", start = "Chart layer(s) ignore"),
        Legacy("chart-fields-off-type", "Remove values, labels and labelColor from layers that are not charts.", start = "values, labels and labelColor are only used"),
        Legacy("counter-fields-off-type", "Remove from, to and format from layers that are not counters or charts, or set textMode counter.", start = "from, to and format are only used"),
        Legacy("unknown-parent-bone", "Use one of these bone ids for parentBone: ${StickFigureRig.BONE_INDEX.keys.joinToString()}.", start = "Unknown overlay parentBone"),
        Legacy("parent-both", "Set only one of parentBone and parentLayer on each of these layers.", start = "Overlay layer(s) with BOTH parentBone and parentLayer"),
        Legacy("parent-layer-missing", "Set parentLayer to the id of an existing overlay layer, or remove it.", start = "Overlay layer(s) with a parentLayer id"),
        Legacy("parent-cycle", "Break the parentLayer cycle so every chain ends at a layer with no parent.", contains = "has a parentLayer cycle"),
        Legacy("screen-space-parent", "Remove either screenSpace or the parent from each of these layers.", start = "Overlay layer(s) with screenSpace=true"),
        Legacy("anim-opacity-exit", "Set exitStyle to \"none\" on these layers, or end their opacity keyframes at 0.", start = "Overlay layer(s) whose anim keyframes set opacity"),
        Legacy("window-empty", "Make endSec greater than startSec on these layers, or delete them.", start = "Overlay layer(s) with endSec <= startSec"),
        Legacy("overlay-collision", "Give the two layers different slots or positions, or make their start and end times not overlap.", contains = "overlap in both time and position")
    )

    /**
     * @param soundEffectIds ids actually present in the active project's sound
     *   effect library — passed in rather than read from anywhere global,
     *   since the valid set is per-project, not fixed.
     */
    fun validate(script: AnimScript, soundEffectIds: Set<String>): List<String> =
        report(script, soundEffectIds).warnings.map { it.message }

    /**
     * WP3.5: every finding with its rule id, severity and a repair hint, in a stable order: the marker pre-pass warnings (WP3.3),
     * the older rules in the order they always ran (their message text is unchanged; [classify] gives each its rule and hint),
     * then the [ScriptRules]. [validate] is this report's WARNINGs as plain messages; INFO findings only appear here and in
     * [ValidationReport.toRepairPrompt].
     */
    fun report(
        script: AnimScript, soundEffectIds: Set<String>, hasNarration: Boolean? = null, hasMusic: Boolean? = null,
        transcript: String = "",
        media: List<MediaItem>? = null
    ): ValidationReport {
        val findings = ArrayList<Finding>()
        for (m in script.markerWarnings) findings += Finding("marker", Severity.WARNING, m, markerHint(m, script.markers))
        for (m in legacyMessages(script, soundEffectIds)) findings += classify(m)
        if (media != null) findings += MediaRules.findings(script.overlayLayers, media)
        findings += PathRules.findings(script.overlayLayers)
        if (script.events.isNotEmpty() || script.overlayLayers.isNotEmpty()) findings += ScriptRules.findings(script)
        findings += ScriptRules.audioReactNotes(script, hasNarration, hasMusic)
        findings += ScriptRules.transcriptCoverage(script, transcript)
        return ValidationReport(findings)
    }

    private val UNDEFINED_MARKER = Regex("marker \"([^\"]*)\" is not defined")

    private fun secondsText(t: Float): String {
        val s = String.format(java.util.Locale.ROOT, "%.2f", t).trimEnd('0')
        return if (s.endsWith('.')) s + "0" else s
    }

    /**
     * P0.5a: the hint for a reference to an undefined marker names the nearest defined one with its time ("Did you mean
     * @wave, 3.0 s?"), or lists the defined markers when none is close, so a fresh chat can fix it without guessing.
     */
    private fun undefinedMarkerHint(message: String, markers: Map<String, Float>): String {
        val name = UNDEFINED_MARKER.find(message)?.groupValues?.get(1)
        if (name.isNullOrEmpty()) return "Add that marker to \"markers\", or write the time as a number of seconds."
        val add = "add \"$name\" to \"markers\""
        if (markers.isEmpty()) return "Add \"$name\" to \"markers\", or write the time as a number of seconds."
        val near = NearestName.closest(name, markers.keys)
        if (near != null) {
            return "Did you mean @$near, ${secondsText(markers.getValue(near))} s? Write \"@$near\", or $add, or write the time as a number of seconds."
        }
        val defined = markers.entries.sortedWith(compareBy({ it.value }, { it.key })).take(6)
            .joinToString(", ") { "@${it.key} (${secondsText(it.value)} s)" }
        return "The defined markers are $defined. Use one of them, or $add, or write the time as a number of seconds."
    }

    /** P0.5b: where each unknown pose id is used (event index and time) and the nearest built-in id. */
    private fun poseDetails(script: AnimScript, unknown: List<String>, poseIds: Set<String>): String =
        " (" + unknown.joinToString("; ") { id ->
            val at = script.events.withIndex().filter { it.value.pose == id }
                .map { "events[${it.index}] (${String.format(java.util.Locale.ROOT, "%.2f", it.value.timeSec)} s)" }
            val where = at.take(5).joinToString(", ") + if (at.size > 5) " and ${at.size - 5} more" else ""
            val near = NearestName.closest(id, poseIds)
            "\"$id\" at $where, " + (near?.let { "nearest built-in id \"$it\"" } ?: "no close built-in id")
        } + ")"

    private fun markerHint(message: String, markers: Map<String, Float>): String = when {
        message.contains("is not defined") -> undefinedMarkerHint(message, markers)
        message.contains("neither a number nor") -> "Write the time as a number of seconds, or as \"@name\" with an optional + or - offset."
        message.startsWith("Marker ") || message.startsWith("markers ") -> "Give every marker a name of letters, digits and _ and a number of seconds of 0 or more."
        else -> "Write every time as a number of seconds, or as \"@name\" with an optional + or - offset."
    }

    private class Legacy(val rule: String, val hint: String, val start: String? = null, val contains: String? = null)

    private fun classify(message: String): Finding {
        val hit = LEGACY.firstOrNull { (it.start != null && message.startsWith(it.start)) || (it.contains != null && message.contains(it.contains)) }
        return if (hit != null) Finding(hit.rule, Severity.WARNING, message, hit.hint)
        else Finding("other", Severity.WARNING, message, "Fix this problem and return the complete corrected JSON.")
    }

    private fun legacyMessages(script: AnimScript, soundEffectIds: Set<String>): List<String> {
        if (script.events.isEmpty() && script.overlayLayers.isEmpty()) return emptyList()
        val warnings = mutableListOf<String>()
        val poseIds = StickFigureRig.BUILT_IN_POSE_INDEX.keys

        unknownValues(script.events.mapNotNull { it.pose }.filter { it.isNotBlank() }, poseIds)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown pose id(s) — those events keep their other fields but HOLD the current pose: ${it.joinToString()}" + poseDetails(script, it, poseIds) }

        warnings += validateIntentVerbs(script)

        unknownValues(script.events.map { it.ease }, VALID_EASE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown ease value(s), treated as linear: ${it.joinToString()}" }

        unknownValues(script.events.mapNotNull { it.sceneShape }, VALID_SCENE_SHAPE, caseInsensitive = true)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown sceneShape value(s), treated as none: ${it.joinToString()}" }

        unknownValues(script.events.mapNotNull { it.sceneAtmosphere }, VALID_ATMOSPHERE, caseInsensitive = true)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown sceneAtmosphere value(s), treated as none: ${it.joinToString()}" }

        unknownValues(script.events.mapNotNull { it.soundEffect }, soundEffectIds)
            .takeIf { it.isNotEmpty() }
            ?.let {
                warnings += if (soundEffectIds.isEmpty())
                    "Script references sound effect id(s) but this project has no sound effects imported yet: ${it.joinToString()}"
                else
                    "Sound effect id(s) not in this project's library, will not play: ${it.joinToString()}"
            }

        unknownValues(script.events.mapNotNull { it.backgroundStyle }, VALID_BACKGROUND_STYLE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown backgroundStyle value(s), ignored: ${it.joinToString()}" }

        // Off-screen risk — see APPROX_FIGURE_HALF_EXTENT's doc comment for
        // why this is a heuristic, not exact geometry. Only checked on
        // events that actually set figureX/figureY/figureScale, since a
        // script that never touches these can't have introduced the risk.
        for (event in script.events) {
            if (event.figureX == null && event.figureY == null && event.figureScale == null) continue
            val x = event.figureX ?: 0.5f
            val y = event.figureY ?: 0.5f
            val extent = APPROX_FIGURE_HALF_EXTENT * (event.figureScale ?: 1f)
            val margin = OFF_SCREEN_MARGIN
            val offScreenX = x - extent < -margin || x + extent > 1f + margin
            val offScreenY = y - extent < -margin || y + extent > 1f + margin
            if (offScreenX || offScreenY) {
                warnings += "Event at ${event.timeSec}s: figureX/figureY/figureScale combination will likely crop the figure off-screen (approximate check, not exact)."
            }
        }

        // Overlay-vs-figure overlap — approximate, same spirit as the
        // off-screen check above. SHAPES only, deliberately — text
        // overlapping the figure (emphasis text over the subject) is a
        // common, often-intentional composition; a shape doing the same
        // reads more like visual clutter, which is the actual mistake this
        // is meant to catch. Also skips particles (scatter, hard to reason
        // about statically), physics-driven layers (position is dynamic,
        // not a fixed point), and parented layers (attachment to the
        // figure IS the intent, overlap is expected). Resolves the
        // figure's position/scale via a lightweight carry-forward lookup
        // on the raw event list rather than a full TimelineCompiler pass —
        // cheap, and consistent with the off-screen check just above,
        // which makes the same simplification. Falls back to the
        // UNIVERSAL default (0.5/0.5/1.0), not the project's actual
        // AppearanceSettings default, since this validator has no access
        // to per-project appearance settings — same limitation the
        // off-screen check already accepts.
        for (layer in script.overlayLayers) {
            if (layer.type != "shape" || layer.physics != "none" ||
                layer.parentBone != null || !layer.parentLayer.isNullOrBlank()) continue
            if (layer.slot == "upper" || layer.slot == "lower") continue // clearly clear of a centered figure

            val figX = lastCarryForwardValue(script.events, layer.startSec) { it.figureX } ?: 0.5f
            val figY = lastCarryForwardValue(script.events, layer.startSec) { it.figureY } ?: 0.5f
            val figScale = lastCarryForwardValue(script.events, layer.startSec) { it.figureScale } ?: 1f
            val figExtent = APPROX_FIGURE_HALF_EXTENT * figScale

            val layerY = if (layer.slot == "center") 0.5f else layer.y
            val closeX = kotlin.math.abs(layer.x - figX) < figExtent + 0.08f
            val closeY = kotlin.math.abs(layerY - figY) < figExtent + 0.08f
            if (closeX && closeY) {
                val label = layer.id.ifBlank { "@${layer.startSec}s" }
                warnings += "Overlay layer '$label' may overlap the figure during its active window (approximate check) — reposition, or use parentBone if overlap is intended."
            }
        }

        val times = script.events.map { it.timeSec }.sorted()
        for (i in 1 until times.size) {
            if (times[i] - times[i - 1] < 0.01f) {
                warnings += "Two or more events share (or nearly share) the same timeSec — the earlier one's transition may be skipped entirely."
                break
            }
        }

        warnings += validateOverlayLayers(script.overlayLayers)
        validateCameraReact(script.cameraReact, warnings)

        return warnings
    }

    /**
     * Semantic checks for [com.example.data.OverlayLayer] — same
     * graceful-degradation-but-warn philosophy as the checks above.
     *
     * The clash check specifically targets the bug class that motivated
     * requiring bounded start/end on every layer in the first place (see
     * [com.example.data.OverlayLayer]'s doc comment): two layers whose
     * visible windows overlap AND land in the same screen region (same
     * `slot`, or unset `slot` with near-identical x/y) will visually
     * overlap on screen. Structurally requiring an end time prevents the
     * "forgot to fade out" version of this bug, but two DELIBERATELY
     * bounded layers can still be placed in the same spot at the same
     * time by mistake — that's what this catches.
     */
    private fun validateOverlayLayers(layers: List<com.example.data.OverlayLayer>): List<String> {
        if (layers.isEmpty()) return emptyList()
        val warnings = mutableListOf<String>()

        unknownValues(layers.map { it.type }, VALID_OVERLAY_TYPE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay layer type(s), layer will not render: ${it.joinToString()}" }

        unknownValues(layers.filter { it.type == "shape" }.map { it.shape }, VALID_OVERLAY_SHAPE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay shape value(s), treated as rect: ${it.joinToString()}" }

        unknownValues(layers.map { it.enterStyle }, VALID_OVERLAY_STYLE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay enterStyle value(s), treated as fade: ${it.joinToString()}" }

        unknownValues(layers.map { it.exitStyle }, VALID_OVERLAY_STYLE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay exitStyle value(s), treated as fade: ${it.joinToString()}" }

        unknownValues(layers.map { it.enterEase }, VALID_OVERLAY_EASE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay enterEase value(s), treated as linear: ${it.joinToString()}" }

        unknownValues(layers.map { it.exitEase }, VALID_OVERLAY_EASE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay exitEase value(s), treated as linear: ${it.joinToString()}" }

        val animEases = layers.mapNotNull { it.anim }.flatten().map { it.ease }
        unknownValues(animEases, VALID_ANIM_EASE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay keyframe ease value(s), treated as linear: ${it.joinToString()}" }

        unknownValues(layers.mapNotNull { it.slot }, VALID_OVERLAY_SLOT)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay slot value(s), ignored (falls back to explicit x/y): ${it.joinToString()}" }

        unknownValues(layers.filter { it.type == "particles" }.map { it.particleShape }, VALID_PARTICLE_SHAPE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay particleShape value(s), treated as circle: ${it.joinToString()}" }

        // Figure layers only support BUILT-IN poses (see OverlayLayer's doc
        // comment for why) — this check exists specifically because a
        // custom pose id looks identical to a typo from the outside, and
        // the difference matters: a typo is a mistake, a custom-pose id is
        // a reasonable thing to try that just isn't supported here.
        val knownPoseIds = StickFigureRig.BUILT_IN_POSE_INDEX.keys
        layers.filter { it.type == "figure" && it.pose != null && it.pose !in knownPoseIds }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay figure layer(s) with a pose id that isn't a BUILT-IN pose (custom poses aren't supported for figure layers), falls back to stand_straight: ${bad.mapNotNull { it.pose }.distinct().joinToString()}"
            }

        unknownValues(layers.map { it.physics }, VALID_PHYSICS)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay physics value(s), treated as none: ${it.joinToString()}" }

        // Kinetic text (WP3.1): an unknown textMode reads as block, and a unit mode that cannot split the text is
        // drawn as a block too; both are quiet degradations the author would not otherwise notice.
        unknownValues(layers.map { it.textMode }, VALID_TEXT_MODE)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay textMode value(s), treated as block: ${it.joinToString()}" }
        layers.filter { it.type == "text" && it.textMode != KineticText.MODE_BLOCK && it.textMode != KineticText.MODE_COUNTER && KineticText.isKnownMode(it.textMode) }
            .filter { KineticText.unitRanges(it.text ?: "", it.textMode).isEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Text layer(s) with textMode word/char but fewer than 2 words or more than ${KineticText.MAX_UNITS}, drawn as one block: ${bad.joinToString { it.id.ifBlank { "@${it.startSec}s" } }}"
            }
        layers.filter { it.type != "text" && it.textMode != KineticText.MODE_BLOCK }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "textMode is only used by text layers, ignored on: ${bad.joinToString { it.id.ifBlank { "@${it.startSec}s" } }}"
            }

        validateBehaviors(layers, warnings)
        validateAudioReact(layers, warnings)
        validateTransitionsAndEmitters(layers, warnings)
        validateChartsAndCounters(layers, warnings)

        val knownBoneIds = StickFigureRig.BONE_INDEX.keys
        layers.filter { layer ->
            val pb = layer.parentBone
            pb != null && pb !in knownBoneIds
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Unknown overlay parentBone value(s), attachment ignored: ${bad.mapNotNull { it.parentBone }.distinct().joinToString()}"
            }

        layers.filter { it.parentBone != null && it.parentLayer != null }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay layer(s) with BOTH parentBone and parentLayer set — parentBone wins, parentLayer is ignored: ${bad.joinToString { it.id.ifBlank { "@${it.startSec}s" } }}"
            }

        val idToLayer = layers.filter { it.id.isNotBlank() }.associateBy { it.id }
        layers.filter { layer ->
            val pl = layer.parentLayer
            layer.parentBone == null && !pl.isNullOrBlank() && pl !in idToLayer
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay layer(s) with a parentLayer id that doesn't match any layer's id, treated as unparented: ${bad.joinToString { "'${it.parentLayer}'" }}"
            }

        for (layer in layers) {
            if (layer.parentBone != null || layer.parentLayer.isNullOrBlank() || layer.id.isBlank()) continue
            if (hasParentCycle(layer, idToLayer)) {
                warnings += "Overlay layer '${layer.id}' has a parentLayer cycle (directly or through a chain) — treated as unparented to avoid an infinite loop."
            }
        }

        // R7 (WP1.4): parenting wins over screenSpace (see OverlayLayer.screenSpace). Reported only where an explicit
        // screenSpace = true is actually overridden: a VALID parentBone always means world space, and so does a
        // parentLayer whose own flag is false. A child of a screen-space parent that also says true agrees with it,
        // and one that says false (the default) simply inherits the space, so neither is reported.
        layers.filter { layer ->
            val pb = layer.parentBone
            when {
                !layer.screenSpace -> false
                pb != null -> pb in knownBoneIds
                else -> {
                    val parent = layer.parentLayer?.takeIf { it.isNotBlank() }?.let { idToLayer[it] }
                    parent != null && !parent.screenSpace
                }
            }
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay layer(s) with screenSpace=true that also have a parent — parenting wins, so screenSpace is ignored and the layer follows its parent's space (world space for a parentBone): ${bad.joinToString { it.id.ifBlank { "@${it.startSec}s" } }}"
            }

        // R8 (WP1.4): keyframed opacity takes precedence over the exit style (see OverlayLayer.anim). A layer whose
        // keyed opacity is still visible after its last keyframe therefore has no exit fade and cuts out at endSec.
        layers.filter { layer ->
            val keyedEnd = layer.anim?.sortedBy { it.t }?.lastOrNull { it.opacity != null }?.opacity
            keyedEnd != null && keyedEnd > 0.01f && layer.exitStyle != "none"
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay layer(s) whose anim keyframes set opacity and end visible while exitStyle is not \"none\" — keyframed opacity takes precedence over the exit style, so the layer cuts out at endSec instead of fading; key a final opacity of 0 and set exitStyle to \"none\": ${bad.joinToString { it.id.ifBlank { "@${it.startSec}s" } }}"
            }

        layers.filter { it.endSec <= it.startSec }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Overlay layer(s) with endSec <= startSec will never be visible: ${bad.joinToString { it.id.ifBlank { "(unnamed)" } }}"
            }

        // Clash detection: two layers clash when their windows overlap in time AND they share a slot, or both have no slot and sit near
        // the same x/y. Skipped for physics-driven layers on EITHER side: their x/y is only a launch point, not a resting position,
        // so comparing raw x/y between two moving layers doesn't mean anything about whether they'll actually collide on screen.
        // The pairs come from a sweep over the start times (V3, L2.0; it used to compare every pair, 50 million checks for 10,000
        // layers), in the order the nested loops gave: first layer ascending, then second. At most TimePairs.MAX_LISTED pairs are
        // listed; a script with more says how many more in one line.
        if (layers.size > 1) {
            val clashes = TimePairs.find(
                FloatArray(layers.size) { layers[it].startSec }, FloatArray(layers.size) { layers[it].endSec }, TimePairs.MAX_LISTED
            ) { i, j ->
                val a = layers[i]; val b = layers[j]
                a.physics == "none" && b.physics == "none" &&
                    a.type != "transition" && b.type != "transition" && // a transition covers the whole frame by design
                    a.type != "media" && b.type != "media" && // pictures are composed over each other; a sound has no position
                    a.type != "path" && b.type != "path" && // a drawing is where its points are, not at x/y
                    ((a.slot != null && a.slot == b.slot) ||
                        (a.slot == null && b.slot == null && kotlin.math.abs(a.x - b.x) < 0.08f && kotlin.math.abs(a.y - b.y) < 0.08f))
            }
            for (n in 0 until clashes.size) {
                val a = layers[clashes.first[n]]; val b = layers[clashes.second[n]]
                val aLabel = a.id.ifBlank { "@${a.startSec}s" }
                val bLabel = b.id.ifBlank { "@${b.startSec}s" }
                warnings += "Overlay layers '$aLabel' and '$bLabel' overlap in both time and position — they may visually collide on screen."
            }
            if (clashes.total > clashes.size) {
                warnings += "${clashes.total - clashes.size} more overlay layer pairs overlap in both time and position — only the first ${clashes.size} are listed above."
            }
        }

        return warnings
    }

    /** Walks a parentLayer chain looking for a cycle back to [start], capped at depth 8 to match [OverlayResolver]'s own guard. */
    private fun hasParentCycle(start: com.example.data.OverlayLayer, idToLayer: Map<String, com.example.data.OverlayLayer>): Boolean {
        var current: com.example.data.OverlayLayer? = start
        val visited = mutableSetOf<String>()
        for (depth in 0 until 8) {
            val parentId = current?.parentLayer
            if (parentId.isNullOrBlank()) return false
            if (parentId == start.id) return true
            if (parentId in visited) return true
            visited += parentId
            current = idToLayer[parentId] ?: return false
        }
        return false
    }

    /**
     * Finds the value of a nullable [ScriptEvent] field as carried forward
     * to [atOrBefore] — the LATEST event at or before that time whose
     * [selector] returns non-null. Deliberately NOT a full
     * [TimelineCompiler] pass: this is a cheap approximation for editor
     * warnings, consistent with every other heuristic in this file, not a
     * precise runtime resolution.
     */
    private fun <T> lastCarryForwardValue(events: List<com.example.data.ScriptEvent>, atOrBefore: Float, selector: (com.example.data.ScriptEvent) -> T?): T? =
        events.filter { it.timeSec <= atOrBefore && selector(it) != null }
            .maxByOrNull { it.timeSec }
            ?.let(selector)

    /** Events that carry nothing at all to apply: no pose and no other field (WP2.5 made `pose` optional). */
    private fun hasPayload(e: ScriptEvent): Boolean =
        !e.pose.isNullOrBlank() || e.expression != null || e.cameraZoom != null || e.cameraPanX != null || e.cameraPanY != null ||
            e.cameraShake != null || !e.caption.isNullOrBlank() || e.skyColor != null || e.groundColor != null || e.horizonY != null ||
            e.sceneShape != null || e.sceneAtmosphere != null || !e.soundEffect.isNullOrBlank() || e.figureX != null ||
            e.figureY != null || e.figureScale != null || e.headScale != null || e.figureOpacity != null || e.boneColor != null ||
            e.headColor != null || e.jointColor != null || e.bgColor != null || e.backgroundGradientColor != null ||
            e.backgroundStyle != null || e.groundLineColor != null || e.showGroundLine != null || e.groundLineYFraction != null ||
            e.mouthColor != null || e.eyeColor != null || e.eyebrowColor != null || e.act != null || e.emote != null

    /** WP2.5: the rules of `pose` (optional), `act`, `actTarget`, `actIntensity` and `emote`. Nothing here throws. */
    private fun validateIntentVerbs(script: AnimScript): List<String> {
        val out = mutableListOf<String>()
        val events = script.events
        val empty = events.filter { !hasPayload(it) }
        if (empty.isNotEmpty()) {
            out += "Event(s) with no pose and no other field do nothing (at ${empty.joinToString { "%.2fs".format(it.timeSec) }})."
        }
        unknownValues(events.mapNotNull { it.act }, ActVocabulary.VERBS.toSet())
            .takeIf { it.isNotEmpty() }
            ?.let { out += "Unknown act verb(s), ignored: ${it.joinToString()}" }
        unknownValues(events.mapNotNull { it.emote }, ActVocabulary.EMOTES.toSet())
            .takeIf { it.isNotEmpty() }
            ?.let { out += "Unknown emote(s), ignored: ${it.joinToString()}" }
        val layerIds = script.overlayLayers.map { it.id }.filter { it.isNotBlank() }.toSet()
        for (e in events) {
            if (!ActVocabulary.isVerb(e.act)) continue
            if (e.actIntensity.isNaN() || e.actIntensity < 0f || e.actIntensity > 1f) {
                out += "act at ${"%.2f".format(e.timeSec)}s: actIntensity ${e.actIntensity} is outside 0..1, it will be clamped."
            }
            if (!ActVocabulary.needsTarget(e.act)) continue
            val target = ActVocabulary.parseTarget(e.actTarget)
            if (target == null) {
                out += "act ${e.act} at ${"%.2f".format(e.timeSec)}s needs a valid actTarget (left, right, up, down, camera, layer:<id> or x,y), it will be ignored."
            } else if (target.kind == ActVocabulary.T_LAYER && target.layerId !in layerIds) {
                out += "act ${e.act} at ${"%.2f".format(e.timeSec)}s: actTarget layer '${target.layerId}' doesn't match any layer's id, it will be ignored."
            }
        }
        val acts = events.filter { ActVocabulary.isVerb(it.act) }.sortedBy { it.timeSec }
        for (i in 1 until acts.size) {
            if (acts[i].timeSec - acts[i - 1].timeSec < 1.0f) {
                out += "act verbs at ${"%.2f".format(acts[i - 1].timeSec)}s and ${"%.2f".format(acts[i].timeSec)}s are under 1 s apart: they stack (add up); one act per 3 to 4 seconds reads best."
                break
            }
        }
        return out
    }

    /**
     * Behaviors (WP3.2): every way a `behavior` can quietly do nothing or less than written. An unknown type or prop adds
     * no motion, a follow with no usable target adds none, a follow chain longer than [OverlayBehaviors.MAX_FOLLOW_DEPTH]
     * hops (or a cycle) is cut, out-of-range numbers are clamped, and a particles layer ignores its behavior.
     */
    private fun validateBehaviors(layers: List<com.example.data.OverlayLayer>, warnings: MutableList<String>) {
        val withBehavior = layers.filter { it.behavior != null }
        if (withBehavior.isEmpty()) return
        fun label(l: com.example.data.OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }

        unknownValues(withBehavior.map { it.behavior!!.type }, OverlayBehaviors.TYPES)
            .takeIf { it.isNotEmpty() }
            ?.let { warnings += "Unknown overlay behavior type(s), no motion applied: ${it.map { t -> t.ifBlank { "(empty)" } }.joinToString()}" }

        withBehavior.filter { l ->
            val b = l.behavior!!
            (b.type == OverlayBehaviors.OSCILLATE && b.prop != null && b.prop !in OverlayBehaviors.OSCILLATE_PROPS) ||
                (b.type == OverlayBehaviors.PULSE && b.prop != null && b.prop !in OverlayBehaviors.PULSE_PROPS)
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Unknown behavior prop value(s), no motion applied (oscillate: x, y, scale, rotationDeg, opacity; pulse: scale, opacity): ${bad.joinToString { "${label(it)}='${it.behavior!!.prop}'" }}"
            }

        withBehavior.filter { it.type == "particles" }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "behavior is not used by particles layers, ignored on: ${bad.joinToString { label(it) }}" }

        withBehavior.filter { (it.behavior!!.periodSec ?: 1f) < OverlayBehaviors.MIN_PERIOD_SEC && it.behavior!!.type != OverlayBehaviors.FOLLOW }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Behavior periodSec below ${OverlayBehaviors.MIN_PERIOD_SEC} is raised to it, on: ${bad.joinToString { label(it) }}" }

        val follows = withBehavior.filter { it.behavior!!.type == OverlayBehaviors.FOLLOW }
        if (follows.isEmpty()) return
        val byId = layers.filter { it.id.isNotBlank() }.associateBy { it.id }
        follows.filter { l ->
            val t = l.behavior!!.target
            t.isNullOrBlank() || t == l.id || t !in byId
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Follow behavior(s) whose target is missing, is the layer itself or matches no layer id, no motion applied: ${bad.joinToString { "${label(it)}->'${it.behavior!!.target ?: ""}'" }}"
            }
        follows.filter { it.behavior!!.lagSec < 0f || it.behavior!!.lagSec > OverlayBehaviors.MAX_LAG_SEC }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Follow lagSec outside 0..${OverlayBehaviors.MAX_LAG_SEC} is clamped, on: ${bad.joinToString { label(it) }}" }
        follows.filter { l -> l.behavior!!.amount?.let { it < -OverlayBehaviors.MAX_FOLLOW_GAIN || it > OverlayBehaviors.MAX_FOLLOW_GAIN } == true }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Follow amount (gain) outside -${OverlayBehaviors.MAX_FOLLOW_GAIN}..${OverlayBehaviors.MAX_FOLLOW_GAIN} is clamped, on: ${bad.joinToString { label(it) }}" }

        // The number of follow hops from each follower: a chain longer than the guard, or a cycle, is cut at render time.
        fun hops(start: com.example.data.OverlayLayer): Int {
            var cur = start
            var n = 0
            while (n <= OverlayBehaviors.MAX_FOLLOW_DEPTH + 1) {
                val b = cur.behavior
                if (b == null || b.type != OverlayBehaviors.FOLLOW) return n
                val next = b.target?.let { byId[it] }?.takeIf { it !== cur } ?: return n
                cur = next
                n++
            }
            return n
        }
        follows.filter { hops(it) > OverlayBehaviors.MAX_FOLLOW_DEPTH }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Follow chain(s) of more than ${OverlayBehaviors.MAX_FOLLOW_DEPTH} hops or a follow cycle, the chain is cut after ${OverlayBehaviors.MAX_FOLLOW_DEPTH} hops: ${bad.joinToString { label(it) }}"
            }
    }

    /**
     * Audio reactions (WP3.7): every way an `audioReact` entry can quietly do nothing or less than written. An entry with an unknown
     * prop, band, smooth or source does nothing, entries past the third are ignored, a particles layer ignores the field, a
     * glowRadius reaction needs `glow: true`, a width, height or radius reaction needs a shape layer that sets that size itself, and
     * out-of-range gates and amounts are clamped.
     */
    private fun validateAudioReact(layers: List<com.example.data.OverlayLayer>, warnings: MutableList<String>) {
        val withReact = layers.filter { !it.audioReact.isNullOrEmpty() }
        if (withReact.isEmpty()) return
        fun label(l: com.example.data.OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }
        fun used(l: com.example.data.OverlayLayer) = l.audioReact!!.take(AudioReactions.MAX_ENTRIES)
        fun show(v: String) = v.ifBlank { "(empty)" }

        fun unknown(kind: String, allowed: List<String>, pick: (com.example.data.AudioReactEntry) -> String) {
            val bad = withReact.flatMap { l -> used(l).filter { pick(it) !in allowed }.map { "${label(l)}='${show(pick(it))}'" } }
            if (bad.isNotEmpty()) warnings += "Unknown audioReact $kind value(s), entry ignored (${allowed.joinToString()}): ${bad.distinct().joinToString()}"
        }
        unknown("prop", AudioReactions.PROPS) { it.prop }
        unknown("band", BandIds.NAMES) { it.band }
        unknown("smooth", SmoothIds.NAMES) { it.smooth }
        unknown("source", AudioReactSource.SOURCE_NAMES) { it.source }

        withReact.filter { it.audioReact!!.size > AudioReactions.MAX_ENTRIES }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "audioReact has more than ${AudioReactions.MAX_ENTRIES} entries, the extras are ignored, on: ${bad.joinToString { label(it) }}" }

        withReact.filter { it.type == "particles" }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "audioReact is not used by particles layers, ignored on: ${bad.joinToString { label(it) }}" }

        val big = withReact.filter { it.type != "particles" }.flatMap { l ->
            used(l).filter { e ->
                val a = e.amount
                a != null && AudioReactions.isKnown(e) &&
                    (Math.abs(a) > AudioReactions.amountLimit(e.prop) || (e.prop == "scale" && Math.abs(a) > AudioReactions.LARGE_SCALE_AMOUNT))
            }.map { "${label(l)}.${it.prop}=${it.amount}" }
        }
        if (big.isNotEmpty()) warnings += "audioReact amount(s) beyond the useful range (scale above ${AudioReactions.LARGE_SCALE_AMOUNT}; any amount past its property's limit is clamped): ${big.joinToString()}"

        withReact.filter { l -> used(l).any { it.gate.isNaN() || it.gate < 0f || it.gate > AudioReactions.MAX_GATE.toFloat() } }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "audioReact gate outside 0..${AudioReactions.MAX_GATE} is clamped, on: ${bad.joinToString { label(it) }}" }

        withReact.filter { l -> !l.glow && used(l).any { it.prop == "glowRadius" && AudioReactions.isKnown(it) } }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "audioReact glowRadius has no effect without glow: true, on: ${bad.joinToString { label(it) }}" }

        withReact.filter { l ->
            l.type != "particles" && used(l).any { e ->
                AudioReactions.isKnown(e) && ((e.prop == "width" && (l.type != "shape" || l.width == null)) ||
                    (e.prop == "height" && (l.type != "shape" || l.height == null)) || (e.prop == "radius" && (l.type != "shape" || l.radius == null)))
            }
        }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "audioReact width, height and radius only react on a shape layer that sets that size itself, ignored on: ${bad.joinToString { label(it) }}" }
    }

    /**
     * Transitions and emitters (WP3.4): every way the new fields can quietly do nothing or less than written. A transition with an
     * unknown or missing style draws nothing, a duration outside its range is clamped, `style` on another layer type and `emit` on
     * a non-particles layer are ignored, an emitRate outside its range is clamped, and an emitter whose rate times lifetime passes
     * the alive cap only draws its newest particles.
     */
    private fun validateTransitionsAndEmitters(layers: List<com.example.data.OverlayLayer>, warnings: MutableList<String>) {
        fun label(l: com.example.data.OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }
        val transitions = layers.filter { it.type == "transition" }
        transitions.filter { !OverlayTransitions.isKnown(it.style) }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                warnings += "Unknown or missing transition style, nothing is drawn (${OverlayTransitions.STYLES.joinToString()}): " +
                    bad.joinToString { "${label(it)}='${it.style ?: "(none)"}'" }
            }
        transitions.filter { it.duration.isNaN() || it.duration < OverlayTransitions.MIN_DURATION || it.duration > OverlayTransitions.MAX_DURATION }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Transition duration outside ${OverlayTransitions.MIN_DURATION}..${OverlayTransitions.MAX_DURATION} s is clamped, on: ${bad.joinToString { label(it) }}" }
        layers.filter { it.type != "transition" && it.style != null }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "style is only used by transition layers, ignored on: ${bad.joinToString { label(it) }}" }
        layers.filter { it.type != "particles" && it.emit }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "emit is only used by particles layers, ignored on: ${bad.joinToString { label(it) }}" }
        val emitters = layers.filter { OverlayEmitters.isEmitter(it) }
        emitters.filter { it.emitRate.isNaN() || it.emitRate < OverlayEmitters.MIN_RATE || it.emitRate > OverlayEmitters.MAX_RATE }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Emitter emitRate outside ${OverlayEmitters.MIN_RATE}..${OverlayEmitters.MAX_RATE} per second is clamped, on: ${bad.joinToString { label(it) }}" }
        emitters.filter { OverlayEmitters.rate(it) * OverlayEmitters.lifetime(it) > OverlayEmitters.CAP_ALIVE }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Emitter(s) with more than ${OverlayEmitters.CAP_ALIVE} particles alive at once (rate times lifetime), only the newest are drawn: ${bad.joinToString { label(it) }}" }
    }

    /** Charts and counters (WP3.6): every way the data or the numbers of one can quietly do nothing or less than written. */
    private fun validateChartsAndCounters(layers: List<com.example.data.OverlayLayer>, warnings: MutableList<String>) {
        fun label(l: com.example.data.OverlayLayer) = l.id.ifBlank { "@${l.startSec}s" }
        val charts = layers.filter { OverlayCharts.isChart(it) }
        val counted = layers.filter { OverlayCharts.isChart(it) || OverlayCounters.isCounter(it) }
        charts.filter { it.values.isNullOrEmpty() }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart layer(s) without values, nothing is drawn: ${bad.joinToString { label(it) }}" }
        charts.filter { (it.values?.size ?: 0) > OverlayCharts.MAX_BARS }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart(s) with more than ${OverlayCharts.MAX_BARS} values, only the first ${OverlayCharts.MAX_BARS} are drawn: ${bad.joinToString { label(it) }}" }
        charts.filter { c -> c.values.orEmpty().take(OverlayCharts.MAX_BARS).any { it.isNaN() || it.isInfinite() || it < 0f } }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart value(s) below 0 or not a number are drawn as 0, on: ${bad.joinToString { label(it) }}" }
        charts.filter { c -> val names = c.labels; names != null && names.size != (c.values?.size ?: 0) }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart labels count differs from the values count (a missing label is not drawn, an extra one is ignored), on: ${bad.joinToString { label(it) }}" }
        counted.filter { it.duration.isNaN() || it.duration < OverlayCounters.MIN_DURATION || it.duration > OverlayCounters.MAX_DURATION }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart or counter duration outside ${OverlayCounters.MIN_DURATION}..${OverlayCounters.MAX_DURATION} s is clamped, on: ${bad.joinToString { label(it) }}" }
        counted.filter { !OverlayCounters.isKnownFormat(it.format) }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Unknown chart or counter format, read as int (${OverlayCounters.FORMATS.joinToString()}): ${bad.joinToString { "${label(it)}='${it.format}'" }}" }
        charts.filter { it.anim != null || it.physics != "none" || it.behavior != null || !it.audioReact.isNullOrEmpty() }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "Chart layer(s) ignore anim, physics, behavior and audioReact, no effect on: ${bad.joinToString { label(it) }}" }
        layers.filter { !OverlayCharts.isChart(it) && (it.values != null || it.labels != null || it.labelColor != null) }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "values, labels and labelColor are only used by chart layers, ignored on: ${bad.joinToString { label(it) }}" }
        layers.filter { !OverlayCharts.isChart(it) && !OverlayCounters.isCounter(it) && (it.from != 0.0 || it.to != 0.0 || it.format != "int") }.takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "from, to and format are only used by counter text layers and charts, ignored on: ${bad.joinToString { label(it) }}" }
    }

    /**
     * Camera reactions (WP3.7): every way a `cameraReact` window can quietly do nothing or less than written. A window with an
     * unknown prop, band, smooth or source does nothing, one that ends before it starts never reacts, windows past MAX_WINDOWS
     * are ignored, and an amount past its limit is clamped.
     */
    private fun validateCameraReact(windows: List<com.example.data.CameraReactWindow>?, warnings: MutableList<String>) {
        if (windows.isNullOrEmpty()) return
        fun label(w: com.example.data.CameraReactWindow) = "@${w.startSec}s"
        val used = windows.take(CameraReactions.MAX_WINDOWS)
        fun unknown(kind: String, allowed: List<String>, pick: (com.example.data.CameraReactWindow) -> String) {
            val bad = used.filter { pick(it) !in allowed }.map { "${label(it)}='${pick(it).ifBlank { "(empty)" }}'" }
            if (bad.isNotEmpty()) warnings += "Unknown cameraReact $kind value(s), window ignored (${allowed.joinToString()}): ${bad.distinct().joinToString()}"
        }
        unknown("prop", CameraReactions.PROPS) { it.prop }
        unknown("band", BandIds.NAMES) { it.band }
        unknown("smooth", SmoothIds.NAMES) { it.smooth }
        unknown("source", AudioReactSource.SOURCE_NAMES) { it.source }
        used.filter { it.endSec.isNaN() || it.startSec.isNaN() || it.endSec <= it.startSec }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "cameraReact window(s) with endSec <= startSec never react: ${bad.joinToString { label(it) }}" }
        if (windows.size > CameraReactions.MAX_WINDOWS) warnings += "cameraReact has more than ${CameraReactions.MAX_WINDOWS} windows, the extras are ignored"
        used.filter { w -> CameraReactions.isKnown(w) && w.amount != null && Math.abs(w.amount) > CameraReactions.amountLimit(w.prop) }
            .takeIf { it.isNotEmpty() }
            ?.let { bad -> warnings += "cameraReact amount(s) beyond the limit (zoom ${CameraReactions.amountLimit("zoom")}, shake ${CameraReactions.amountLimit("shake")}; clamped): ${bad.joinToString { "${label(it)}.${it.prop}=${it.amount}" }}" }
    }

    private fun unknownValues(values: List<String>, allowed: Set<String>, caseInsensitive: Boolean = false): List<String> {
        val allowedNorm = if (caseInsensitive) allowed.map { it.lowercase() }.toSet() else allowed
        return values.distinct().filter { v -> (if (caseInsensitive) v.lowercase() else v) !in allowedNorm }
    }
}

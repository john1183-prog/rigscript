package com.example.engine.doc

import com.example.data.ProjectDef

enum class SettingType { BOOL, INT, FLOAT, COLOR, TEXT, CHOICE }

/**
 * One setting of the document (V3, C4), metadata only: where it is ([path], section first), what kind of value it holds, its useful
 * range or choices, and how to name it. The in-app controls, the Settings Sheet the AI reads and the parity tests are all made from
 * this list. [read] returns the value from a [DocState], so a renamed field breaks the build here, and the default is read from a
 * fresh state, so there is no second copy of a default to go stale.
 *
 * A range is the useful range of the control, not a hard limit: the engine takes any value the data class can hold. [nullable] marks
 * a value that may be null (null clears it). [aiWritable] is false for values the app sets itself (file paths).
 */
class SettingDef(
    val path: List<String>,
    val type: SettingType,
    val label: String,
    val group: String,
    val min: Double?,
    val max: Double?,
    val step: Double?,
    val unit: String?,
    val choices: List<String>?,
    val nullable: Boolean,
    val aiWritable: Boolean,
    val help: String?,
    private val read: (DocState) -> Any?
) {
    val section: String get() = path[0]

    /** The JSON pointer, like `/appearance/boneColor`. */
    val pointer: String get() = Pointer.format(path)

    /** The value in [state], as JSON (a colour is its ARGB number). */
    fun valueIn(state: DocState): J = when (val v = read(state)) {
        null -> J.Null
        is Boolean -> J.Bool.of(v)
        is Int -> J.num(v)
        is Long -> J.num(v)
        is Float -> J.num(v)
        is Double -> J.num(v)
        is String -> J.Str(v)
        else -> throw IllegalStateException("setting $pointer holds a ${v::class.java.simpleName}")
    }

    /** What a new project has. */
    val default: J by lazy { valueIn(DocState(ProjectDef())) }
}

object SettingsRegistry {
    val all: List<SettingDef> by lazy { Builder().also { it.registerAll() }.out }

    private val byPointer: Map<String, SettingDef> by lazy { all.associateBy { it.pointer } }

    fun find(pointer: String): SettingDef? = byPointer[pointer]

    /** The settings of each group, in the order the groups first appear. */
    fun groups(): List<Pair<String, List<SettingDef>>> {
        val m = LinkedHashMap<String, MutableList<SettingDef>>()
        for (d in all) m.getOrPut(d.group) { ArrayList() } += d
        return m.map { it.key to it.value }
    }

    // ---------------------------------------------------------------------------------------------------------- the list

    private class Builder {
        val out = ArrayList<SettingDef>()
        var group = ""

        private fun add(path: String, type: SettingType, label: String, min: Double? = null, max: Double? = null, step: Double? = null,
                        unit: String? = null, choices: List<String>? = null, nullable: Boolean = false, ai: Boolean = true,
                        help: String? = null, read: (DocState) -> Any?) {
            out += SettingDef(path.split("/"), type, label, group, min, max, step, unit, choices, nullable, ai, help, read)
        }

        fun bool(path: String, label: String, help: String? = null, read: (DocState) -> Boolean) = add(path, SettingType.BOOL, label, help = help, read = read)
        fun color(path: String, label: String, help: String? = null, read: (DocState) -> Long) = add(path, SettingType.COLOR, label, help = help, read = read)
        fun int(path: String, label: String, min: Int, max: Int, unit: String? = null, help: String? = null, choices: List<String>? = null, read: (DocState) -> Int) =
            add(path, SettingType.INT, label, min.toDouble(), max.toDouble(), 1.0, unit, choices, help = help, read = read)
        fun float(path: String, label: String, min: Double, max: Double, step: Double, unit: String? = null, help: String? = null, read: (DocState) -> Float) =
            add(path, SettingType.FLOAT, label, min, max, step, unit, help = help, read = read)
        fun floatOrNull(path: String, label: String, min: Double, max: Double, step: Double, unit: String? = null, help: String? = null, read: (DocState) -> Float?) =
            add(path, SettingType.FLOAT, label, min, max, step, unit, nullable = true, help = help, read = read)
        fun choice(path: String, label: String, choices: List<String>, help: String? = null, read: (DocState) -> String) =
            add(path, SettingType.CHOICE, label, choices = choices, help = help, read = read)
        fun text(path: String, label: String, help: String? = null, ai: Boolean = true, read: (DocState) -> String?) =
            add(path, SettingType.TEXT, label, nullable = true, ai = ai, help = help, read = read)

        fun registerAll() {
            appearance(); export(); music(); reference(); amplitude(); app()
        }

        private fun appearance() {
            group = "Figure colours"
            color("appearance/boneColor", "Bone colour", "limbs and torso") { it.project.appearance.boneColor }
            color("appearance/headColor", "Head colour") { it.project.appearance.headColor }
            color("appearance/jointColor", "Joint dot colour") { it.project.appearance.jointColor }
            group = "Stroke and size"
            float("appearance/boneStrokeNormalized", "Bone thickness", 0.005, 0.3, 0.005, help = "fraction of the frame's short side") { it.project.appearance.boneStrokeNormalized }
            float("appearance/jointRadiusNormalized", "Joint dot radius", 0.005, 0.03, 0.001, help = "fraction of the frame's short side") { it.project.appearance.jointRadiusNormalized }
            bool("appearance/showJoints", "Show joints", "joint dots in the preview") { it.project.appearance.showJoints }
            bool("appearance/showJointsOnExport", "Show joints in the export") { it.project.appearance.showJointsOnExport }
            group = "Scene"
            color("appearance/previewBgColor", "Background colour (preview)", "also the top of a gradient") { it.project.appearance.previewBgColor }
            color("appearance/exportBgColor", "Background colour (export)", "MP4 has no transparency, so keep it opaque") { it.project.appearance.exportBgColor }
            bool("appearance/showGrid", "Show grid", "a spatial reference grid") { it.project.appearance.showGrid }
            color("appearance/gridColor", "Grid colour") { it.project.appearance.gridColor }
            choice("appearance/backgroundStyle", "Background style", listOf("solid", "gradient"), "a gradient runs from the background colour down to the gradient colour") { it.project.appearance.backgroundStyle }
            color("appearance/backgroundGradientColor", "Gradient bottom colour", "used when the style is gradient") { it.project.appearance.backgroundGradientColor }
            bool("appearance/showGroundLine", "Show ground line") { it.project.appearance.showGroundLine }
            color("appearance/groundLineColor", "Ground line colour") { it.project.appearance.groundLineColor }
            float("appearance/groundLineYFraction", "Ground line position", 0.5, 0.95, 0.01, help = "fraction of the frame height, from the top") { it.project.appearance.groundLineYFraction }
            group = "Face"
            bool("appearance/showMouth", "Show mouth", "the audio-driven mouth") { it.project.appearance.showMouth }
            color("appearance/mouthColor", "Mouth colour") { it.project.appearance.mouthColor }
            bool("appearance/showEyes", "Show eyes", "eyes blink and follow the expression") { it.project.appearance.showEyes }
            color("appearance/eyeColor", "Eye colour") { it.project.appearance.eyeColor }
            color("appearance/eyebrowColor", "Eyebrow colour", "eyebrows show for worried and angry expressions") { it.project.appearance.eyebrowColor }
            float("appearance/eyeSpacingNormalized", "Eye spacing", 0.15, 0.6, 0.01, help = "fraction of the head radius") { it.project.appearance.eyeSpacingNormalized }
            float("appearance/eyeVerticalOffsetNormalized", "Eye height", -0.1, 0.3, 0.01, help = "from the head's centre toward the neck; negative moves the eyes toward the top of the head") { it.project.appearance.eyeVerticalOffsetNormalized }
            float("appearance/eyeAspectRatio", "Eye shape", 0.5, 2.0, 0.05, help = "1 is round, above 1 is taller") { it.project.appearance.eyeAspectRatio }
            group = "Figure placement"
            float("appearance/characterScale", "Figure size", 0.5, 2.0, 0.05, help = "1 is the default size") { it.project.appearance.characterScale }
            float("appearance/headScaleMultiplier", "Head size", 0.5, 2.0, 0.05) { it.project.appearance.headScaleMultiplier }
            float("appearance/neckLengthMultiplier", "Neck length", 0.8, 2.5, 0.05, help = "how far the head sits above the torso") { it.project.appearance.neckLengthMultiplier }
            bool("appearance/showHands", "Show hands") { it.project.appearance.showHands }
            bool("appearance/showFeet", "Show feet") { it.project.appearance.showFeet }
            float("appearance/handRadiusNormalized", "Hand size", 0.01, 0.12, 0.005) { it.project.appearance.handRadiusNormalized }
            float("appearance/footLengthNormalized", "Foot length", 0.02, 0.2, 0.005) { it.project.appearance.footLengthNormalized }
            float("appearance/rootAnchorX", "Figure position X", 0.1, 0.9, 0.01, help = "fraction of the frame width") { it.project.appearance.rootAnchorX }
            float("appearance/rootAnchorY", "Figure position Y", 0.1, 0.9, 0.01, help = "fraction of the frame height") { it.project.appearance.rootAnchorY }
            group = "Captions"
            float("appearance/captionTextSizeFraction", "Caption text size", 0.02, 0.1, 0.005, help = "fraction of the frame height") { it.project.appearance.captionTextSizeFraction }
            float("appearance/captionMaxWidthFraction", "Caption width", 0.4, 1.0, 0.02, help = "fraction of the frame width") { it.project.appearance.captionMaxWidthFraction }
            float("appearance/captionBottomMarginFraction", "Caption bottom margin", 0.0, 0.3, 0.01, help = "fraction of the frame height") { it.project.appearance.captionBottomMarginFraction }
            float("appearance/captionPaddingFraction", "Caption padding", 0.0, 0.06, 0.005, help = "fraction of the frame height") { it.project.appearance.captionPaddingFraction }
            color("appearance/captionBgColor", "Caption backdrop colour") { it.project.appearance.captionBgColor }
            color("appearance/captionTextColor", "Caption text colour") { it.project.appearance.captionTextColor }
            int("appearance/captionMaxLines", "Caption lines", 0, 8, help = "0 is no limit") { it.project.appearance.captionMaxLines }
            float("appearance/captionMaxHeightFraction", "Caption max height", 0.1, 1.0, 0.05, help = "fraction of the frame height; 1 removes the cap") { it.project.appearance.captionMaxHeightFraction }
            group = "Acting"
            bool("appearance/walkFeet", "Feet while walking", "a walk's own feet setting overrides it") { it.project.appearance.walkFeet }
            choice("appearance/figureStyle", "Figure style", listOf("NATURAL", "CLASSIC"), "CLASSIC is the earlier poses and drawing") { it.project.appearance.figureStyle }
            choice("appearance/actingIntensity", "Acting intensity", listOf("OFF", "SUBTLE", "NORMAL", "BOLD"), "OFF is the plain motion without acting craft") { it.project.appearance.actingIntensity }
        }

        private fun export() {
            group = "Export"
            choice("export/aspectRatio", "Aspect ratio", listOf("9:16", "16:9", "1:1", "4:5"), "ignored when dual export is on") { it.project.exportSettings.aspectRatio }
            choice("export/resolution", "Resolution", listOf("360p", "720p", "1080p"), "names the short side of the frame") { it.project.exportSettings.resolution }
            int("export/fps", "Frame rate", 24, 60, "fps", "24, 30 or 60", listOf("24", "30", "60")) { it.project.exportSettings.fps }
            int("export/bitrateMbps", "Video bitrate", 2, 20, "Mbps") { it.project.exportSettings.bitrateMbps }
            bool("export/embedAudio", "Include the narration audio") { it.project.exportSettings.embedAudio }
            choice("export/outputFormat", "Output format", listOf("MP4", "WEBM"), "not implemented yet: the export is always MP4") { it.project.exportSettings.outputFormat }
            bool("export/dualAspectExport", "Export 9:16 and 16:9 together") { it.project.exportSettings.dualAspectExport }
            choice("export/renderer", "Renderer", listOf("AUTO", "GLES", "CANVAS"), "AUTO picks the GPU renderer only on a device that passed its check") { it.project.exportSettings.renderer }
        }

        private fun music() {
            group = "Background music"
            text("music/musicFilePath", "Music file", "set by importing in the app", ai = false) { it.project.backgroundMusic.musicFilePath }
            float("music/volume", "Music volume", 0.0, 1.0, 0.01) { it.project.backgroundMusic.volume }
            float("music/narrationVolume", "Narration volume", 0.0, 1.0, 0.01) { it.project.backgroundMusic.narrationVolume }
            bool("music/loop", "Loop the music", "repeat it when shorter than the video") { it.project.backgroundMusic.loop }
        }

        private fun reference() {
            group = "Reference overlay"
            choice("reference/type", "Overlay type", listOf("none", "image", "text"), "a picture or a label placed by hand") { it.project.referenceOverlay.type }
            text("reference/imagePath", "Overlay image", "set by importing in the app", ai = false) { it.project.referenceOverlay.imagePath }
            float("reference/cropLeft", "Crop left", 0.0, 0.9, 0.01) { it.project.referenceOverlay.cropLeft }
            float("reference/cropTop", "Crop top", 0.0, 0.9, 0.01) { it.project.referenceOverlay.cropTop }
            float("reference/cropRight", "Crop right", 0.1, 1.0, 0.01) { it.project.referenceOverlay.cropRight }
            float("reference/cropBottom", "Crop bottom", 0.1, 1.0, 0.01) { it.project.referenceOverlay.cropBottom }
            text("reference/text", "Overlay text") { it.project.referenceOverlay.text }
            color("reference/textColor", "Overlay text colour") { it.project.referenceOverlay.textColor }
            bool("reference/showBackdrop", "Backdrop behind the text") { it.project.referenceOverlay.showBackdrop }
            float("reference/posX", "Overlay position X", 0.0, 1.0, 0.01, help = "fraction of the frame width") { it.project.referenceOverlay.posX }
            float("reference/posY", "Overlay position Y", 0.0, 1.0, 0.01, help = "fraction of the frame height") { it.project.referenceOverlay.posY }
            float("reference/sizeFraction", "Overlay size", 0.05, 0.8, 0.01, help = "fraction of the frame's short side") { it.project.referenceOverlay.sizeFraction }
            bool("reference/inFrontOfFigure", "In front of the figure") { it.project.referenceOverlay.inFrontOfFigure }
            floatOrNull("reference/startSec", "Overlay start", 0.0, 3600.0, 0.1, "s", "null shows it for the whole video") { it.project.referenceOverlay.startSec }
            floatOrNull("reference/durationSec", "Overlay duration", 0.1, 3600.0, 0.1, "s", "null shows it until the end") { it.project.referenceOverlay.durationSec }
        }

        private fun amplitude() {
            group = "Audio-driven motion"
            bool("amplitude/enabled", "Audio-driven motion", "master switch for breathing and talking motion") { it.amplitude.enabled }
            float("amplitude/idleBreathAmplitude", "Breath amplitude", 0.0, 8.0, 0.1, "deg") { it.amplitude.idleBreathAmplitude }
            float("amplitude/breathFreqHz", "Breath frequency", 0.1, 1.0, 0.05, "Hz") { it.amplitude.breathFreqHz }
            float("amplitude/silenceThreshold", "Silence threshold", 0.0, 0.5, 0.01, help = "amplitude below this counts as silence") { it.amplitude.silenceThreshold }
            float("amplitude/smoothingFactor", "Smoothing", 0.0, 0.9, 0.01, help = "0 is jittery; 0.15 to 0.3 feels natural") { it.amplitude.smoothingFactor }
            float("amplitude/talkTorsoAmplitude", "Torso sway while talking", 0.0, 20.0, 0.1, "deg") { it.amplitude.talkTorsoAmplitude }
            float("amplitude/talkHeadNodAmplitude", "Head nod while talking", 0.0, 15.0, 0.1, "deg") { it.amplitude.talkHeadNodAmplitude }
            float("amplitude/talkFreqHz", "Talking frequency", 1.0, 10.0, 0.1, "Hz") { it.amplitude.talkFreqHz }
            bool("amplitude/armSwayEnabled", "Arm sway while talking") { it.amplitude.armSwayEnabled }
            float("amplitude/armSwayAmplitude", "Arm sway", 0.0, 10.0, 0.1, "deg") { it.amplitude.armSwayAmplitude }
            choice("amplitude/motionFeel", "Motion feel", listOf("NATURAL", "CARTOON", "SNAPPY"), "SNAPPY is the earlier instant timing") { it.amplitude.motionFeel }
            bool("amplitude/easeAllWithSpring", "Spring on every move", "every pose change gets a small overshoot") { it.amplitude.easeAllWithSpring }
            group = "Blinking and fidgets"
            bool("amplitude/naturalBlinkEnabled", "Natural blinking") { it.amplitude.naturalBlinkEnabled }
            float("amplitude/blinkMinIntervalSec", "Shortest time between blinks", 0.5, 10.0, 0.1, "s") { it.amplitude.blinkMinIntervalSec }
            float("amplitude/blinkMaxIntervalSec", "Longest time between blinks", 1.0, 15.0, 0.1, "s") { it.amplitude.blinkMaxIntervalSec }
            float("amplitude/blinkDurationSec", "Blink length", 0.05, 0.5, 0.01, "s") { it.amplitude.blinkDurationSec }
            bool("amplitude/idleFidgetEnabled", "Idle fidgets", "small movements during silence") { it.amplitude.idleFidgetEnabled }
            float("amplitude/fidgetMinSilenceSec", "Silence needed for a fidget", 0.5, 10.0, 0.1, "s") { it.amplitude.fidgetMinSilenceSec }
            float("amplitude/fidgetMinIntervalSec", "Shortest time between fidgets", 1.0, 20.0, 0.1, "s") { it.amplitude.fidgetMinIntervalSec }
            float("amplitude/fidgetMaxIntervalSec", "Longest time between fidgets", 1.0, 30.0, 0.1, "s") { it.amplitude.fidgetMaxIntervalSec }
            float("amplitude/fidgetAmplitude", "Fidget size", 0.5, 8.0, 0.1, "deg") { it.amplitude.fidgetAmplitude }
            float("amplitude/fidgetDurationSec", "Fidget length", 0.2, 2.0, 0.05, "s") { it.amplitude.fidgetDurationSec }
        }

        private fun app() {
            group = "App look"
            color("app/theme/accent", "Accent colour", "the app's own highlight colour") { it.app.theme.accent }
            choice("app/theme/mode", "Light or dark", listOf("dark", "light")) { it.app.theme.mode }
            choice("app/theme/density", "Spacing", listOf("compact", "normal", "roomy"), "spacing of the app's own screens") { it.app.theme.density }
        }
    }
}

/**
 * The Settings Sheet (V3, L1.4): the registry as text the AI can read, appended to the prompt on request (L2.5). Generated, never
 * edited by hand; a test fails when the committed copy is out of date. Every setting is one line that starts with its JSON pointer.
 */
object SettingsSheet {
    fun render(): String {
        val sb = StringBuilder()
        sb.append("RIGSCRIPT SETTINGS SHEET\n")
        sb.append("Generated from the app's settings registry. Do not edit by hand.\n\n")
        sb.append("The app's document has the sections ").append(Sections.ORDER.joinToString(", ")).append(". ")
        sb.append("Change any setting below with a JSON patch (RFC 6902) or a merge object (RFC 7386), for example:\n")
        sb.append("  [{\"op\":\"replace\",\"path\":\"/appearance/boneColor\",\"value\":4278190335}]\n")
        sb.append("  {\"appearance\":{\"boneColor\":4278190335},\"export\":{\"fps\":24}}\n")
        sb.append("Colours are ARGB numbers: 0xAARRGGBB written as a decimal (opaque red 4278190335, opaque white 4294967295, 0 is transparent). ")
        sb.append("A range is the useful range of the in-app control; a default is what a new project has. ")
        sb.append("A yes/no setting is the JSON value true or false. A setting marked (or null) may also be null.\n")
        sb.append("Read-only values are shown in the document but a patch cannot change them: ")
        sb.append(ReadOnly.PATTERNS.joinToString(", ") { "/" + it.joinToString("/").replace("*", "N") }).append(".\n")
        for ((group, defs) in SettingsRegistry.groups()) {
            sb.append("\n## ").append(group).append('\n')
            for (d in defs) sb.append(line(d)).append('\n')
        }
        return sb.toString()
    }

    private fun num(v: Double): String = if (v == Math.floor(v) && Math.abs(v) < 1e9) v.toLong().toString() else v.toString()

    private fun line(d: SettingDef): String {
        val kind = when (d.type) {
            SettingType.BOOL -> "yes/no"
            SettingType.COLOR -> "colour"
            SettingType.TEXT -> "text"
            SettingType.INT -> if (d.choices != null) "one of " + d.choices.joinToString("|") else "whole number " + num(d.min!!) + ".." + num(d.max!!)
            SettingType.FLOAT -> "number " + num(d.min!!) + ".." + num(d.max!!)
            SettingType.CHOICE -> "one of " + d.choices!!.joinToString("|")
        }
        val sb = StringBuilder(d.pointer).append("  ").append(kind)
        if (d.unit != null) sb.append(' ').append(d.unit)
        if (d.nullable) sb.append(" (or null)")
        sb.append("  default ").append(DocJson.compact(d.default))
        sb.append("  ").append(d.label)
        if (d.help != null) sb.append(": ").append(d.help)
        if (!d.aiWritable) sb.append("  [read-only]")
        return sb.toString()
    }
}

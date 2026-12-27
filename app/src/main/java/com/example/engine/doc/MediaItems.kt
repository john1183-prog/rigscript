package com.example.engine.doc

import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.media.ColorAdjust
import com.example.engine.media.MediaCues
import com.example.engine.media.SoundShaping
import com.example.engine.media.MediaGeometry
import com.example.engine.media.SoundDrive

/**
 * The item schema of placed media (V3, L4.4): the rows of one `media` overlay layer, addressed under its index in the
 * script, so the registry's controls edit it like any setting; and the list actions of the Media tab, pure functions.
 */
object MediaItems {

    private const val GROUP = "Placement"

    fun rows(i: Int, layer: OverlayLayer, library: List<MediaItem>): List<SettingDef> {
        val out = ArrayList<SettingDef>()
        val item = library.firstOrNull { it.id == layer.media }
        val kind = item?.kind
        fun add(key: String, type: SettingType, label: String, min: Double?, max: Double?, step: Double?, unit: String?,
                choices: List<String>?, help: String?, nullable: Boolean, get: (OverlayLayer) -> Any?) {
            out += SettingDef(listOf("script", "overlayLayers", i.toString(), key), type, label, GROUP, min, max, step,
                unit, choices, nullable, true, help) { s -> get(s.project.script.overlayLayers.getOrNull(i) ?: layer) }
        }
        fun num(key: String, label: String, min: Double, max: Double, step: Double, unit: String? = null, help: String? = null,
                get: (OverlayLayer) -> Float) = add(key, SettingType.FLOAT, label, min, max, step, unit, null, help, false, get)
        fun size(key: String, label: String, help: String, get: (OverlayLayer) -> Float?) =
            add(key, SettingType.FLOAT, label, 0.02, 2.0, 0.01, null, null, help, true, get)
        fun bool(key: String, label: String, get: (OverlayLayer) -> Boolean) =
            add(key, SettingType.BOOL, label, null, null, null, null, null, null, false, get)

        val ids = library.map { it.id }
        add("media", SettingType.CHOICE, "Picture, sound or video", null, null, null, null, ids, null, false) { it.media ?: "" }
        num("startSec", "Starts at", 0.0, 600.0, 0.1, "s") { it.startSec }
        num("endSec", "Ends at", 0.1, 600.0, 0.1, "s") { it.endSec }
        if (kind != MediaItem.AUDIO) {
            num("x", "Position X", 0.0, 1.0, 0.01, help = "fraction of the frame width") { it.x }
            num("y", "Position Y", 0.0, 1.0, 0.01, help = "fraction of the frame height") { it.y }
            size("width", "Width", "fraction of the frame width; empty keeps the picture's shape") { it.width }
            size("height", "Height", "fraction of the frame height; empty keeps the picture's shape") { it.height }
            add("fit", SettingType.CHOICE, "Fit (with both sides set)", null, null, null, null,
                MediaGeometry.FITS.toList(), null, false) { it.fit }
            num("scale", "Scale", 0.05, 5.0, 0.01) { it.scale }
            num("rotationDeg", "Turn", -180.0, 180.0, 1.0, "°") { it.rotationDeg }
            num("opacity", "Opacity", 0.0, 1.0, 0.01) { it.opacity }
            bool("inFrontOfFigure", "In front of the figure") { it.inFrontOfFigure }
            bool("screenSpace", "Stays put when the camera moves") { it.screenSpace }
        }
        if (kind != MediaItem.AUDIO) {
            num("brightness", "Brightness", -1.0, 1.0, 0.01, help = "0 is as it is") { it.brightness }
            num("contrast", "Contrast", 0.0, ColorAdjust.MAX_FACTOR.toDouble(), 0.01, help = "1 is as it is") { it.contrast }
            num("saturation", "Colour", 0.0, ColorAdjust.MAX_FACTOR.toDouble(), 0.01, help = "1 is as it is, 0 is grey") { it.saturation }
        }
        if (kind != MediaItem.IMAGE) {
            num("speed", "Speed", SoundShaping.MIN_SPEED.toDouble(), SoundShaping.MAX_SPEED.toDouble(), 0.05,
                help = "faster also sounds higher") { it.speed }
            if (kind == MediaItem.AUDIO) bool("reverse", "Backwards") { it.reverse }
            num("lowPassHz", "Muffle above", 0.0, SoundShaping.MAX_HZ.toDouble(), 100.0, "Hz", "0 is off") { it.lowPassHz }
            num("highPassHz", "Thin below", 0.0, SoundShaping.MAX_HZ.toDouble(), 100.0, "Hz", "0 is off") { it.highPassHz }
            num("trimSec", "Start in the file at", 0.0, 600.0, 0.1, "s") { it.trimSec }
            num("gain", "Volume", 0.0, MediaCues.MAX_GAIN.toDouble(), 0.01, help = "1 is the file as it is") { it.gain }
            num("fadeIn", "Fade in", 0.0, 30.0, 0.05, "s") { it.fadeIn }
            num("fadeOut", "Fade out", 0.0, 30.0, 0.05, "s") { it.fadeOut }
            if (kind != MediaItem.VIDEO || item.hasSound) add("drives", SettingType.CHOICE, "This sound also moves", null, null,
                null, null, SoundDrive.CHOICES, "narration: mouth, gestures and reactions; music: music reactions", false) { it.drives }
        }
        return out
    }

    // ---------------------------------------------------------------------------------------------------- list actions

    /** An id made from a file name (letters, digits, underscore) that no item of [library] has. */
    fun freshId(library: List<MediaItem>, fileName: String): String {
        val stem = fileName.substringBeforeLast('.').lowercase()
            .replace(Regex("[^a-z0-9_]+"), "_").trim('_').take(32).ifBlank { "media" }
        val used = library.map { it.id }.toSet()
        if (stem !in used) return stem
        var n = 2
        while ("${stem}_$n" in used) n++
        return "${stem}_$n"
    }

    /** A new layer showing or playing [item] from [atSec]: a sound for its own length, a picture for three seconds. */
    fun place(layers: List<OverlayLayer>, item: MediaItem, atSec: Float): OverlayLayer {
        val start = Math.round(atSec.coerceAtLeast(0f) * 100f) / 100f
        val used = layers.mapTo(HashSet()) { it.id }
        var n = 1
        while ("${item.id}$n" in used) n++
        val length = if (item.kind != MediaItem.IMAGE && item.durationSec > 0f) item.durationSec else 3f
        val end = Math.round((start + length) * 100f) / 100f
        return if (item.kind == MediaItem.AUDIO) OverlayLayer(id = "${item.id}$n", type = "media", media = item.id, startSec = start, endSec = end)
        else OverlayLayer(id = "${item.id}$n", type = "media", media = item.id, startSec = start, endSec = end, y = 0.35f, width = 0.6f)
    }
}

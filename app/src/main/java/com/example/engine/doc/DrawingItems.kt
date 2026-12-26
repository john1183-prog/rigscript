package com.example.engine.doc

import com.example.data.OverlayLayer

/** The rows of one `path` overlay layer (V3, L4.6), so a drawing is edited by the same controls as any setting. Pure. */
object DrawingItems {

    private const val GROUP = "Drawing"

    fun rows(i: Int, layer: OverlayLayer): List<SettingDef> {
        val out = ArrayList<SettingDef>()
        fun add(key: String, type: SettingType, label: String, min: Double?, max: Double?, step: Double?, unit: String?,
                help: String?, get: (OverlayLayer) -> Any?) {
            out += SettingDef(listOf("script", "overlayLayers", i.toString(), key), type, label, GROUP, min, max, step,
                unit, null, false, true, help) { s -> get(s.project.script.overlayLayers.getOrNull(i) ?: layer) }
        }
        fun num(key: String, label: String, min: Double, max: Double, step: Double, unit: String? = null, help: String? = null,
                get: (OverlayLayer) -> Float) = add(key, SettingType.FLOAT, label, min, max, step, unit, help, get)
        fun bool(key: String, label: String, get: (OverlayLayer) -> Boolean) = add(key, SettingType.BOOL, label, null, null, null, null, null, get)
        fun colour(key: String, label: String, get: (OverlayLayer) -> Long) = add(key, SettingType.COLOR, label, null, null, null, null, null, get)

        num("startSec", "Starts at", 0.0, 600.0, 0.1, "s") { it.startSec }
        num("endSec", "Ends at", 0.1, 600.0, 0.1, "s") { it.endSec }
        if (layer.fill != null) colour("fill", "Fill colour") { it.fill ?: 0L }
        if (layer.stroke != null) colour("stroke", "Line colour") { it.stroke ?: 0L }
        else if (layer.fill == null) colour("color", "Line colour") { it.color }
        if (layer.stroke != null || layer.fill == null) num("strokeWidth", "Line width", 0.002, 0.2, 0.002) { it.strokeWidth }
        num("x", "Position X", -0.5, 1.5, 0.01, help = "0.5 is where it was drawn") { it.x }
        num("y", "Position Y", -0.5, 1.5, 0.01, help = "0.5 is where it was drawn") { it.y }
        num("scale", "Scale", 0.05, 5.0, 0.01) { it.scale }
        num("rotationDeg", "Turn", -180.0, 180.0, 1.0, "°") { it.rotationDeg }
        num("opacity", "Opacity", 0.0, 1.0, 0.01) { it.opacity }
        bool("inFrontOfFigure", "In front of the figure") { it.inFrontOfFigure }
        bool("screenSpace", "Stays put when the camera moves") { it.screenSpace }
        return out
    }
}

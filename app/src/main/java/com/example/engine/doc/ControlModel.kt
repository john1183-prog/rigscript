package com.example.engine.doc

/**
 * The arithmetic behind a registry-made control (V3, C4, L2.2), pure so it is tested without a screen. A control shows the value
 * that is really in the document, even when it lies outside the useful range (the thumb then rests at that end); what a drag writes
 * is clamped to the range and snapped to the step.
 */
object ControlModel {

    /** Where the thumb of a slider rests for [value] (a null or unreadable value rests at the default, else the low end). */
    fun sliderPosition(def: SettingDef, value: J): Float {
        val number = number(value) ?: number(def.default) ?: def.min!!
        return number.coerceIn(def.min!!, def.max!!).toFloat()
    }

    /** What a drag to [position] writes. */
    fun fromSlider(def: SettingDef, position: Float): J {
        val min = def.min!!
        val step = def.step!!
        val snapped = min + Math.round((position - min) / step) * step
        val clamped = snapped.coerceIn(min, def.max!!)
        return if (def.type == SettingType.INT) J.num(Math.round(clamped).toInt())
        else J.num(java.math.BigDecimal.valueOf(clamped).setScale(decimals(step), java.math.RoundingMode.HALF_UP).toFloat())
    }

    /** The value as the label shows it, with the unit. */
    fun label(def: SettingDef, value: J): String {
        val number = number(value) ?: return "not set"
        val text = if (def.type == SettingType.INT) Math.round(number).toString()
        else String.format(java.util.Locale.ROOT, "%.${decimals(def.step ?: 0.01)}f", number)
        return if (def.unit == null) text else "$text ${def.unit}"
    }

    /** The ARGB number a colour control shows: the document's value, else the default. */
    fun color(def: SettingDef, value: J): Long = ((number(value) ?: number(def.default) ?: 0.0).toLong()) and 0xFFFFFFFFL

    /**
     * Whether a colour control offers opacity: where the default is translucent, and for the export background (0 is transparent).
     * It depends on the setting, not on the current value, so the slider does not vanish in the middle of a drag.
     */
    fun showAlpha(def: SettingDef): Boolean =
        def.pointer == "/appearance/exportBgColor" || color(def, def.default) ushr 24 != 255L

    /** Whether the chip for [choice] is lit. Text choices ignore case, as the engine does when it reads them. */
    fun isSelected(def: SettingDef, value: J, choice: String): Boolean =
        if (def.type == SettingType.INT) number(value) == choice.toDouble()
        else (value as? J.Str)?.value.equals(choice, ignoreCase = true)

    /** How many decimals a step of this size needs (0.005 needs 3). */
    fun decimals(step: Double): Int =
        maxOf(0, java.math.BigDecimal.valueOf(step).stripTrailingZeros().scale())

    private fun number(j: J): Double? = (j as? J.Num)?.raw?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

/**
 * Which registry groups each place in the app shows (V3, L2.2). The groups are the registry's; a test fails when an appearance or
 * amplitude setting is in none of these lists, so a new setting cannot be left without a control.
 */
object ControlScreens {
    val CHARACTER = listOf("Figure colours", "Stroke and size", "Figure placement", "Face", "Acting")
    val SCENE = listOf("Scene", "Captions")
    val MOTION = listOf("Audio-driven motion", "Blinking and fidgets")
}

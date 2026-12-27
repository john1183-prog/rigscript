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

    /** Whether a colour control offers opacity: only where the default is translucent, so it does not vanish during a drag. */
    fun showAlpha(def: SettingDef): Boolean = color(def, def.default) ushr 24 != 255L

    /** Whether the chip for [choice] is lit. Text choices ignore case, as the engine does when it reads them. */
    fun isSelected(def: SettingDef, value: J, choice: String): Boolean =
        if (def.type == SettingType.INT) number(value) == choice.toDouble()
        else (value as? J.Str)?.value.equals(choice, ignoreCase = true)

    /** What a text box shows: the text or the number, empty when not set. */
    fun fieldText(value: J): String = when (value) {
        is J.Str -> value.value
        is J.Num -> value.raw.removeSuffix(".0")
        else -> ""
    }

    /**
     * What typing into a text box writes; null writes nothing (a number half typed). A nullable number, such as a start time, is
     * typed rather than dragged: empty clears it, and a number outside the range is clamped.
     */
    fun fromField(def: SettingDef, text: String): J? {
        if (def.type == SettingType.TEXT) return J.Str(text)
        if (text.isBlank()) return J.Null
        val number = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return J.num(number.coerceIn(def.min!!, def.max!!).toFloat())
    }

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
    const val EXPORT = "Export"
    const val MUSIC = "Background music"
    const val REFERENCE = "Reference overlay"
    const val APP = "App look"

    /** Settings with no control because nothing reads them yet: a control for them would be a lie. */
    val NOT_YET = setOf("/export/outputFormat")

    private val REFERENCE_IMAGE = setOf("cropLeft", "cropTop", "cropRight", "cropBottom")
    private val REFERENCE_TEXT = setOf("text", "textColor", "showBackdrop")

    /** The reference overlay shows only what its current type uses. */
    fun referenceShows(pointer: String, type: String): Boolean {
        val name = pointer.substringAfterLast('/')
        return when {
            name == "type" -> true
            name in REFERENCE_IMAGE -> type == "image"
            name in REFERENCE_TEXT -> type == "text"
            else -> type == "image" || type == "text"
        }
    }
}

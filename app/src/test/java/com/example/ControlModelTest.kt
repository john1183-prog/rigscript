package com.example

import com.example.engine.doc.ControlModel
import com.example.engine.doc.J
import com.example.engine.doc.SettingType
import com.example.engine.doc.SettingsRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V3 L2.2: what the registry-made sliders show and write, for every numeric setting. */
class ControlModelTest {
    private fun def(pointer: String) = SettingsRegistry.find(pointer)!!
    private fun num(j: J) = (j as J.Num).raw.toDouble()

    @Test
    fun everyNumericSettingWritesInsideItsRangeAndKeepsItsDefault() {
        for (d in SettingsRegistry.all.filter { (it.type == SettingType.FLOAT || it.type == SettingType.INT) && !it.nullable }) {
            val low = num(ControlModel.fromSlider(d, (d.min!! - 100).toFloat()))
            val high = num(ControlModel.fromSlider(d, (d.max!! + 100).toFloat()))
            assertTrue("${d.pointer} low $low", Math.abs(low - d.min!!) < 1e-6)
            assertTrue("${d.pointer} high $high", Math.abs(high - d.max!!) < 1e-6)
            val back = num(ControlModel.fromSlider(d, ControlModel.sliderPosition(d, d.default)))
            assertTrue("${d.pointer} default ${num(d.default)} came back as $back", Math.abs(back - num(d.default)) <= d.step!! / 2 + 1e-6)
        }
    }

    @Test
    fun aDragSnapsToTheStepAndTheLabelShowsTheRealValue() {
        val silence = def("/amplitude/silenceThreshold")
        assertEquals("0.07", (ControlModel.fromSlider(silence, 0.0712f) as J.Num).raw)
        // a value set from JSON outside the useful range: the thumb rests at the end, the label says what is there
        assertEquals(0.5f, ControlModel.sliderPosition(silence, J.num(3.0f)), 0f)
        assertEquals("3.00", ControlModel.label(silence, J.num(3.0f)))
        assertEquals("30 fps", ControlModel.label(def("/export/fps"), J.num(30)))
        assertEquals("not set", ControlModel.label(def("/reference/startSec"), J.Null))
        assertEquals(3, ControlModel.decimals(0.005))
        assertEquals(0, ControlModel.decimals(1.0))
    }
}

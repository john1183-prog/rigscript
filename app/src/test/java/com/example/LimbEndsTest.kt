package com.example

import com.example.data.AppearanceSettings
import com.example.engine.LimbEnds
import com.example.engine.StickFigureRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP5.2: the hand and foot geometry, and that the feature is off unless asked for. */
class LimbEndsTest {
    private fun near(a: Float, b: Float) = assertTrue("$a vs $b", Math.abs(a - b) < 1e-4f)

    @Test
    fun offByDefaultSoNothingExistingChanges() {
        val a = AppearanceSettings()
        assertFalse(a.showHands)
        assertFalse(a.showFeet)
        // the renderers only look at the limb kind when a switch is on; the defaults of the sizes are pinned
        near(0.045f, a.handRadiusNormalized)
        near(0.07f, a.footLengthNormalized)
    }

    @Test
    fun exactlyTheFourEndBonesCarryAnEnd() {
        val kinds = StickFigureRig.BONES.associate { it.id to LimbEnds.kindOf(it.id) }
        assertEquals(LimbEnds.HAND, kinds["lower_arm_r"]); assertEquals(LimbEnds.HAND, kinds["lower_arm_l"])
        assertEquals(LimbEnds.FOOT, kinds["lower_leg_r"]); assertEquals(LimbEnds.FOOT, kinds["lower_leg_l"])
        assertEquals(4, kinds.values.count { it != LimbEnds.NONE })
        assertEquals(LimbEnds.NONE, LimbEnds.kindOf("head"))
        assertEquals(1, LimbEnds.sideOf("lower_leg_r")); assertEquals(-1, LimbEnds.sideOf("lower_leg_l"))
    }

    @Test
    fun aHangingShinGivesAHorizontalToeOnTheLegsOwnSide() {
        val r = LimbEnds.toe(100f, 100f, 100f, 200f, 1, 30f)
        near(130f, r[0]); near(200f, r[1])
        val l = LimbEnds.toe(100f, 100f, 100f, 200f, -1, 30f)
        near(70f, l[0]); near(200f, l[1])
    }

    @Test
    fun theToeTurnsWithTheShinAndKeepsItsLength() {
        // shin pointing to the right (a leg kicked sideways): the toe turns a quarter turn with it
        val r = LimbEnds.toe(0f, 0f, 100f, 0f, 1, 20f)
        near(100f, r[0]); near(-20f, r[1])
        for (deg in 0 until 360 step 15) {
            val rad = Math.toRadians(deg.toDouble())
            val ax = (Math.cos(rad) * 80).toFloat(); val ay = (Math.sin(rad) * 80).toFloat()
            for (side in intArrayOf(1, -1)) {
                val t = LimbEnds.toe(0f, 0f, ax, ay, side, 25f)
                val len = Math.hypot((t[0] - ax).toDouble(), (t[1] - ay).toDouble()).toFloat()
                near(25f, len)
                // the toe is perpendicular to the shin
                assertTrue("perpendicular", Math.abs((t[0] - ax) * ax + (t[1] - ay) * ay) < 0.05f)
            }
        }
    }

    @Test
    fun aZeroLengthShinStillGivesAFiniteToe() {
        val t = LimbEnds.toe(5f, 5f, 5f, 5f, 1, 10f)
        assertTrue(t[0].isFinite() && t[1].isFinite())
        near(10f, Math.hypot((t[0] - 5f).toDouble(), (t[1] - 5f).toDouble()).toFloat())
    }

    @Test
    fun handRadiusScalesWithTheFigure() {
        near(45f, LimbEnds.handRadius(0.045f, 1000f))
        near(22.5f, LimbEnds.handRadius(0.045f, 500f))
    }
}

package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppearanceSettings
import com.example.data.ScriptEvent
import com.example.data.WalkOrder
import com.example.engine.FigureStyle
import com.example.engine.NaturalPoses
import com.example.engine.PlaybackEngine
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.walk.FigureDraw
import com.example.engine.walk.FigureFrame
import com.example.engine.walk.FigurePrim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The walking figure: where it stands, what carries over from the posed figure, and the feet switches. */
class FigureDrawTest {

    private val appearance = AppearanceSettings()

    private fun engine(vararg events: ScriptEvent): PlaybackEngine {
        val e = PlaybackEngine()
        e.amplitudeSettings = AmplitudeSettings(enabled = false)
        e.loadTimeline(TimelineCompiler.compile(AnimScript(events = events.toList()),
            NaturalPoses.resolver(FigureStyle.NATURAL) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }))
        return e
    }

    private val stand = ScriptEvent(timeSec = 0f, pose = "stand_straight", duration = 0.1f, figureX = 0.25f)
    private fun walk(feet: Boolean? = null, pose: String = "stand_straight", duration: Float? = null) =
        ScriptEvent(timeSec = 1f, pose = pose, duration = 0.4f, walk = WalkOrder(to = 0.75f, feet = feet, duration = duration))

    private fun draw(e: PlaybackEngine, t: Float, a: AppearanceSettings = appearance, w: Int = 1080, h: Int = 1920): FigureFrame {
        e.seekTo(t)
        val o = e.currentFigureOverrides
        val dim = if (w < h) w.toFloat() else h * (9f / 16f)
        val scale = dim * (o.scale ?: a.characterScale)
        val m = o.walk!!.plan.moment(o.walk!!.time, w / scale, a.rootAnchorX, a.walkFeet)
        return FigureDraw.build(m, e.renderAngles, a, o, w, h, dim, e.currentHipBobOffset, e.currentMouthShape, 0f,
            e.currentExpression, e.currentEyeOpenness, e.renderFace, false, 0xFF1A1A2E.toInt())
    }

    private fun lines(f: FigureFrame) = f.prims.count { it is FigurePrim.Line }

    @Test
    fun aScriptWithoutWalksKeepsThePlainRenderer() {
        val e = engine(stand)
        e.seekTo(0.5f)
        assertNull(e.currentFigureOverrides.walk)
        val walking = engine(stand, walk())
        walking.seekTo(0.5f)
        assertNotNull(walking.currentFigureOverrides.walk)
    }

    @Test
    fun itStartsAtFigureXAndArrivesAtTheTargetOnBothCanvasShapes() {
        for ((w, h) in listOf(1080 to 1920, 1920 to 1080)) {
            val e = engine(stand, walk())
            assertEquals("$w start", 0.25f, draw(e, 0.6f, w = w, h = h).anchors.getValue("torso").first, 0.02f)
            assertEquals("$w end", 0.75f, draw(e, 8f, w = w, h = h).anchors.getValue("torso").first, 0.02f)
        }
    }

    @Test
    fun aWalkGivenADurationTakesIt() {
        val e = engine(stand, walk(duration = 5f))
        val half = draw(e, 3.5f).anchors.getValue("torso").first
        assertTrue("half way, not arrived: $half", half > 0.35f && half < 0.65f)
        assertEquals(0.75f, draw(e, 6.1f).anchors.getValue("torso").first, 0.02f)
    }

    @Test
    fun feetAreOnForAWalkerAndCanBeSwitchedOff() {
        val on = engine(stand, walk())
        assertEquals("ten bones and two feet", 9 + 2, lines(draw(on, 2f)))
        assertEquals("feet while standing too, so they never pop", 9 + 2, lines(draw(on, 0.5f)))
        val projectOff = appearance.copy(walkFeet = false)
        assertEquals(9, lines(draw(on, 2f, projectOff)))
        val walkOff = engine(stand, walk(feet = false))
        assertEquals("this walk has none", 9, lines(draw(walkOff, 2f)))
        assertEquals("the project's setting holds outside it", 9 + 2, lines(draw(walkOff, 0.5f)))
    }

    @Test
    fun aGestureStaysOnTheArmsAndVisibleWhileWalking() {
        val plain = draw(engine(stand, walk()), 2.2f)
        val waving = draw(engine(stand, walk(pose = "wave")), 2.2f)
        val hip = plain.anchors.getValue("upper_leg_r")
        assertEquals("same legs", hip, waving.anchors.getValue("upper_leg_r"))
        val head = waving.anchors.getValue("head")
        val hand = waving.anchors.getValue("lower_arm_r")
        assertTrue("the waving hand is up by the head", hand.second < plain.anchors.getValue("lower_arm_r").second - 0.05f)
        assertTrue("and beside it, not lost in depth", kotlin.math.abs(hand.first - head.first) > 0.06f)
    }

    @Test
    fun aFrameIsTheSameHoweverItIsReached() {
        val e = engine(stand, walk(), ScriptEvent(timeSec = 6f, turn = 360f))
        val first = draw(e, 6.9f).prims
        draw(e, 0.2f); draw(e, 9f)
        assertEquals(first, draw(e, 6.9f).prims)
    }
}

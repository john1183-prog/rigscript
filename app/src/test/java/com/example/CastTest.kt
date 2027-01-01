package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppearanceSettings
import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import com.example.data.WalkOrder
import com.example.engine.MouthShape
import com.example.engine.PlaybackEngine
import com.example.engine.ResolvedOverlay
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import com.example.engine.walk.FigureFrame
import com.example.engine.walk.FigurePrim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Supporting figures with their own timelines. */
class CastTest {

    private val appearance = AppearanceSettings()

    private fun layer(events: List<ScriptEvent>? = null, talk: List<List<Float>>? = null) =
        OverlayLayer(id = "friend", type = "figure", startSec = 0f, endSec = 10f, x = 0.25f, y = 0.6f, events = events, talk = talk)

    private fun engine(vararg layers: OverlayLayer): PlaybackEngine {
        val e = PlaybackEngine()
        e.amplitudeSettings = AmplitudeSettings(enabled = true)
        e.loadTimeline(TimelineCompiler.compile(AnimScript(events = listOf(ScriptEvent(timeSec = 0f, pose = "stand_straight"))),
            { StickFigureRig.BUILT_IN_POSE_INDEX[it] }))
        e.loadOverlayLayers(layers.toList())
        return e
    }

    private fun friend(e: PlaybackEngine, t: Float, amp: Float = 0f): FigureFrame {
        e.seekToWithAmplitude(t, amp, if (amp > 0f) MouthShape.WIDE else MouthShape.CLOSED)
        val actor = e.currentOverlays.single().actor
        assertNotNull(actor)
        return actor!!.frame(0.25f, 0.6f, 1f, 1f, -1, appearance, 1080, 1920)
    }

    private fun meanX(f: FigureFrame) = f.prims.filterIsInstance<FigurePrim.Line>().map { (it.x1 + it.x2) / 2f }.average()

    @Test
    fun aPlainFigureLayerStaysTheStaticOne() {
        val e = engine(layer())
        e.seekTo(1f)
        assertNull(e.currentOverlays.single().actor)
    }

    @Test
    fun anActorWalksAndIsAFunctionOfTime() {
        val e = engine(layer(listOf(ScriptEvent(timeSec = 1f, pose = "stand_straight", walk = WalkOrder(to = 0.75f)))))
        val before = meanX(friend(e, 0.5f))
        val after = meanX(friend(e, 9f))
        assertTrue("$before -> $after", after - before > 300.0)
        assertEquals(before, meanX(friend(e, 0.5f)), 0.001)
    }

    @Test
    fun anActorChangesPose() {
        val e = engine(layer(listOf(ScriptEvent(timeSec = 2f, pose = "wave"))))
        assertTrue(friend(e, 1f).prims != friend(e, 4f).prims)
    }

    @Test
    fun theVoiceBelongsToOneFigureAtATime() {
        val e = engine(layer(talk = listOf(listOf(2f, 4f))))
        friend(e, 1f, 0.8f)
        assertEquals(MouthShape.WIDE, e.currentMouthShape)
        val quiet = friend(e, 1.5f, 0.8f).prims
        val speaking = friend(e, 3f, 0.8f).prims
        assertEquals(MouthShape.CLOSED, e.currentMouthShape)
        assertTrue(quiet != speaking)
    }
}

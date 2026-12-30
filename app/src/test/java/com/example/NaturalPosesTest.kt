package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.ScriptEvent
import com.example.engine.FigureDrawOrder
import com.example.engine.FigureStyle
import com.example.engine.NaturalPoses
import com.example.engine.PlaybackEngine
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** What keeps every natural pose composed: no forearm across the face, feet on the ground, the classic style untouched. */
class NaturalPosesTest {

    private fun engineAt(poseId: String, style: FigureStyle, t: Float = 3f): PlaybackEngine {
        val script = AnimScript(events = listOf(
            ScriptEvent(timeSec = 0f, pose = "stand_straight", duration = 0.1f),
            ScriptEvent(timeSec = 0.5f, pose = poseId, duration = 0.5f)
        ))
        val e = PlaybackEngine()
        e.amplitudeSettings = AmplitudeSettings(enabled = false)
        e.loadTimeline(TimelineCompiler.compile(script, NaturalPoses.resolver(style) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }))
        e.seekTo(t)
        return e
    }

    /** Start and end of every bone in figure-scale units, the hip at the engine's grounded height. */
    private fun bones(e: PlaybackEngine): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val abs = FloatArray(StickFigureRig.BONE_COUNT)
        for ((i, b) in StickFigureRig.BONES.withIndex()) {
            val p = b.parentId?.let { StickFigureRig.BONE_INDEX.getValue(it) }
            abs[i] = (p?.let { abs[it] } ?: 0f) + e.renderAngles[i]
            val sx = p?.let { out[it][2] } ?: 0f
            val sy = p?.let { out[it][3] } ?: e.currentHipBobOffset
            val len = b.normalizedLength * (if (b.id == "head") 1.6f else 1f)
            val a = Math.toRadians(abs[i].toDouble())
            out.add(floatArrayOf(sx, sy, sx + len * cos(a).toFloat(), sy + len * sin(a).toFloat()))
        }
        return out
    }

    private fun distance(px: Float, py: Float, s: FloatArray): Float {
        val dx = s[2] - s[0]
        val dy = s[3] - s[1]
        val u = (((px - s[0]) * dx + (py - s[1]) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
        val x = s[0] + u * dx - px
        val y = s[1] + u * dy - py
        return sqrt(x * x + y * y)
    }

    private val footStanding: Float by lazy {
        val b = bones(engineAt("stand_straight", FigureStyle.CLASSIC))
        maxOf(b[7][3], b[9][3])
    }

    @Test
    fun noForearmCrossesTheFaceInAnyPose() {
        val radius = 0.048f * 1.5f
        for (pose in StickFigureRig.BUILT_IN_POSES) {
            val b = bones(engineAt(pose.id, FigureStyle.NATURAL))
            val head = b[1]
            for (arm in intArrayOf(3, 5)) {
                val d = distance(head[2], head[3], b[arm])
                assertTrue("${pose.id}: forearm $arm is $d from the face centre", d > 0.6f * radius + 0.03f)
            }
        }
    }

    @Test
    fun everyPoseStandsOnTheGroundUnlessItLeavesIt() {
        for (pose in StickFigureRig.BUILT_IN_POSES) {
            val b = bones(engineAt(pose.id, FigureStyle.NATURAL))
            val lowest = maxOf(b[6][3], b[7][3], b[8][3], b[9][3])
            assertEquals(pose.id, footStanding - NaturalPoses.lift(pose.id), lowest, 2e-3f)
        }
    }

    @Test
    fun sittingLowersTheHipAndJumpingLeavesTheGround() {
        assertTrue(engineAt("sit", FigureStyle.NATURAL).currentHipBobOffset > 0.06f)
        assertTrue(engineAt("jump", FigureStyle.NATURAL).currentHipBobOffset < -0.05f)
    }

    @Test
    fun classicIsTheBuiltInPoseWithNoGrounding() {
        val e = engineAt("sit", FigureStyle.CLASSIC)
        assertEquals(0f, e.currentHipBobOffset, 0f)
        val sit = StickFigureRig.BUILT_IN_POSE_INDEX.getValue("sit")
        StickFigureRig.BONES.forEachIndexed { i, bone ->
            assertEquals(bone.id, bone.defaultAngleDegrees + (sit.joints[bone.id] ?: 0f), e.currentAngles[i], 1e-3f)
        }
        assertEquals((0 until StickFigureRig.BONE_COUNT).toList(), FigureDrawOrder.of("CLASSIC").toList())
        assertEquals((0 until StickFigureRig.BONE_COUNT).toList(), FigureDrawOrder.of("natural").sorted())
    }
}

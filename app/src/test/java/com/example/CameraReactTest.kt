package com.example

import com.example.data.AnimScript
import com.example.data.CameraReactWindow
import com.example.engine.AudioReactSource
import com.example.engine.AudioReactions
import com.example.engine.CameraReactions
import com.example.engine.ScriptValidator
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP3.7 camera reactivity (`cameraReact`): the offsets pinned to `tools/acting_proto/camera_react_proto.py`, the presence ramp,
 * hostile numbers, the engine adding the offsets to the camera the events set (and nothing when there is no audio or no window,
 * I1), the combined source lookup and the validator rules. How it LOOKS (and that both renderers draw the same camera) is a
 * device check, see TEST_CHECKLIST.md.
 */
class CameraReactTest {

    private fun near(label: String, expected: Float, actual: Float, tol: Float = 2e-5f) =
        assertTrue("$label: expected $expected got $actual", Math.abs(expected - actual) <= tol)

    private fun constant(level: Float) = object : AudioReactSource {
        override fun level(source: Int, band: Int, preset: Int, timeSec: Double) = level
    }

    private fun win(prop: String = "zoom", start: Float = 2f, end: Float = 8f, amount: Float? = null, gate: Float = 0.05f) =
        CameraReactWindow(startSec = start, endSec = end, prop = prop, amount = amount, gate = gate)

    private fun run(windows: List<CameraReactWindow>, t: Double, level: Float): CameraReactions.Result =
        CameraReactions.Result().also { CameraReactions.accumulate(windows, t, constant(level), it) }

    @Test
    fun theOffsetsMatchThePythonPrototype() {
        assertTrue("reference rows: ${REFERENCE.size}", REFERENCE.size == 9)
        for (row in REFERENCE) {
            val f = row.split(",")
            val w = CameraReactWindow(startSec = f[4].toFloat(), endSec = f[5].toFloat(), prop = f[0], amount = f[1].takeIf { it != "null" }?.toFloat(), gate = f[2].toFloat())
            val r = run(listOf(w), f[6].toDouble(), f[3].toFloat())
            val got = if (f[0] == "zoom") r.dZoom else r.dShake
            near(row, f[7].toFloat(), got.toFloat())
            near("the other prop is untouched: $row", 0f, (if (f[0] == "zoom") r.dShake else r.dZoom).toFloat())
        }
    }

    @Test
    fun aWindowRampsInAndOutAndIsSilentOutside() {
        val w = win()
        assertTrue("before", run(listOf(w), 1.9, 1f).dZoom == 0.0)
        assertTrue("at the start nothing yet", run(listOf(w), 2.0, 1f).dZoom == 0.0)
        near("half way up the ramp", 0.04f, run(listOf(w), 2.125, 1f).dZoom.toFloat())
        near("full in the middle", 0.08f, run(listOf(w), 5.0, 1f).dZoom.toFloat())
        assertTrue("the end is outside", run(listOf(w), 8.0, 1f).dZoom == 0.0)
        near("a short window ramps over half of itself", 0.1f, run(listOf(win(start = 2f, end = 2.25f, amount = 0.1f)), 2.125, 1f).dZoom.toFloat())
    }

    @Test
    fun windowsAddUpAndOnlyTheFirstOnesUpToTheLimitCount() {
        near("two windows add", 0.16f, run(listOf(win(), win()), 5.0, 1f).dZoom.toFloat())
        val full = (0 until CameraReactions.MAX_WINDOWS).map { win(start = 50f + it, end = 50.5f + it) }
        assertTrue("a window past the limit is ignored", run(full + win(), 5.0, 1f).dZoom == 0.0)
    }

    @Test
    fun anUnknownValueDoesNothingAndHostileNumbersNeverBreak() {
        for (bad in listOf(win(prop = "pan"), win().copy(band = "loud"), win().copy(smooth = "x"), win().copy(source = "mic"))) {
            assertTrue("$bad does nothing", run(listOf(bad), 5.0, 1f).let { it.dZoom == 0.0 && it.dShake == 0.0 })
        }
        val nan = run(listOf(win(amount = Float.NaN, gate = Float.NaN)), 5.0, 1f)
        near("a NaN amount reads as the default", 0.08f, nan.dZoom.toFloat())
        assertTrue("a NaN window time reacts to nothing", run(listOf(win(start = Float.NaN)), 5.0, 1f).dZoom == 0.0)
        assertTrue("an empty window reacts to nothing", run(listOf(win(start = 5f, end = 5f)), 5.0, 1f).dZoom == 0.0)
        near("huge amount is clamped to the limit", 0.5f, run(listOf(win(amount = 1e9f)), 5.0, 1f).dZoom.toFloat())
    }

    @Test
    fun theSourcesAreTheOverlayOnesAndTheCameraOnes() {
        val s = AnimScript(cameraReact = listOf(win(), win("shake").copy(source = "music"), win().copy(source = "mic")))
        assertTrue("narration and music (the unknown source is not counted): ${AudioReactions.sourcesUsed(s)}",
            AudioReactions.sourcesUsed(s) == setOf(AudioReactSource.NARRATION, AudioReactSource.MUSIC))
        assertTrue("no windows, no sources", AudioReactions.sourcesUsed(AnimScript()).isEmpty())
    }

    @Test
    fun theEngineAddsTheOffsetsToTheScriptedCameraAndOnlyWhenThereIsAudioAndAWindow() {
        val script = Fixtures.scriptFromText(Fixtures.docSample("v2_showcase"))
        val kfs = EngineHarness.compile(script)
        val envelope = TestEnvelopes.speechLike(EngineHarness.totalSec(kfs, 0f))
        fun engine() = EngineHarness.create(script, envelope, com.example.data.AmplitudeSettings(), kfs)
        val windows = listOf(win("zoom", 10f, 20f, amount = 0.2f), win("shake", 10f, 20f, amount = 0.5f))

        val plain = engine().also { EngineHarness.seekFrame(it, envelope, 15f) }
        val noAudio = engine().also { it.loadCameraReact(windows); EngineHarness.seekFrame(it, envelope, 15f) }
        assertTrue("no audio: the scripted camera", noAudio.currentCameraZoom == plain.currentCameraZoom && noAudio.currentShakeIntensity == plain.currentShakeIntensity)

        val loud = engine().also { it.audioBands = constant(1f); it.loadCameraReact(windows); EngineHarness.seekFrame(it, envelope, 15f) }
        near("zoom", plain.currentCameraZoom + 0.2f, loud.currentCameraZoom)
        near("shake", plain.currentShakeIntensity + 0.5f, loud.currentShakeIntensity)

        val outside = engine().also { it.audioBands = constant(1f); it.loadCameraReact(windows); EngineHarness.seekFrame(it, envelope, 5f) }
        val outsidePlain = engine().also { EngineHarness.seekFrame(it, envelope, 5f) }
        assertTrue("outside the window: the scripted camera", outside.currentCameraZoom == outsidePlain.currentCameraZoom && outside.currentShakeIntensity == outsidePlain.currentShakeIntensity)

        val none = engine().also { it.audioBands = constant(1f); it.loadCameraReact(null); EngineHarness.seekFrame(it, envelope, 15f) }
        assertTrue("no windows: the scripted camera", none.currentCameraZoom == plain.currentCameraZoom)

        val huge = engine().also { it.audioBands = constant(1f); it.loadCameraReact(listOf(win("shake", 10f, 20f, amount = 1f), win("shake", 10f, 20f, amount = 1f))); EngineHarness.seekFrame(it, envelope, 15f) }
        assertTrue("shake is clamped to 1: ${huge.currentShakeIntensity}", huge.currentShakeIntensity <= 1f)
        assertTrue("no fault was recorded", CameraReactions.faultCount == 0)
    }

    private fun script(windows: List<CameraReactWindow>) =
        AnimScript(events = listOf(com.example.data.ScriptEvent(timeSec = 0f, pose = "stand_straight")), cameraReact = windows)

    private fun warnings(vararg w: CameraReactWindow) = ScriptValidator.validate(script(w.toList()), emptySet())

    @Test
    fun validWindowsHaveNothingToSay() {
        assertTrue("${warnings(win(), win("shake", 9f, 12f, amount = 0.4f))}", warnings(win(), win("shake", 9f, 12f, amount = 0.4f)).isEmpty())
    }

    @Test
    fun everyWayAWindowDoesNothingIsReportedAndClassified() {
        val bad = listOf(
            listOf(win(prop = "pan")) to ("Unknown cameraReact prop" to "unknown-camera-prop"),
            listOf(win().copy(band = "loud")) to ("Unknown cameraReact band" to "unknown-camera-band"),
            listOf(win().copy(smooth = "x")) to ("Unknown cameraReact smooth" to "unknown-camera-smooth"),
            listOf(win().copy(source = "mic")) to ("Unknown cameraReact source" to "unknown-camera-source"),
            listOf(win(start = 5f, end = 5f)) to ("cameraReact window(s) with endSec" to "camera-window-empty"),
            (0 until CameraReactions.MAX_WINDOWS + 1).map { win(start = it * 2f, end = it * 2f + 1f) } to ("cameraReact has more than" to "camera-too-many"),
            listOf(win(amount = 2f)) to ("cameraReact amount(s) beyond" to "camera-amount")
        )
        for ((windows, expect) in bad) {
            val (start, rule) = expect
            assertTrue("warns '$start': ${warnings(*windows.toTypedArray())}", warnings(*windows.toTypedArray()).any { it.startsWith(start) })
            val found = ScriptValidator.report(script(windows), emptySet()).warnings.map { it.rule }
            assertTrue("classified as $rule: $found", rule in found && "other" !in found)
        }
    }

    private companion object {
        /** prop,amount,gate,level,start,end,t,offset from `camera_react_proto.py --emit-reference` */
        val REFERENCE = listOf(
        "zoom,null,0.05,1.0,2.0,8.0,5.0,0.080000",
        "zoom,null,0.05,1.0,2.0,8.0,2.125,0.040000",
        "zoom,0.25,0.25,0.625,2.0,8.0,4.0,0.125000",
        "zoom,-0.25,0.05,0.5,2.0,8.0,7.9375,-0.029605",
        "shake,null,0.05,0.75,2.0,8.0,3.0,0.221053",
        "shake,2.0,0.05,1.0,2.0,8.0,5.0,1.000000",
        "zoom,0.1,0.05,1.0,2.0,2.25,2.125,0.100000",
        "zoom,0.1,0.05,0.03125,2.0,8.0,5.0,0.000000",
        "zoom,0.1,0.05,1.0,2.0,8.0,8.0,0.000000"
        )
    }
}

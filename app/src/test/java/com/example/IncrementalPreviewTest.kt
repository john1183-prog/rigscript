package com.example

import com.example.data.AnimScript
import com.example.data.OverlayLayer
import com.example.data.ScriptEvent
import com.example.engine.StickFigureRig
import com.example.engine.TimelineCompiler
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * V3 L2.4: the editor preview rebuilds a derived list only when what it reads changed. This pins what each one reads: the pose
 * timeline, the captions and the sound cues read the events alone; the overlay list reads events (emotes) and layers.
 */
class IncrementalPreviewTest {
    private val events = listOf(
        ScriptEvent(timeSec = 0f, pose = "wave", duration = 1f, caption = "Hello", soundEffect = "pop"),
        ScriptEvent(timeSec = 2f, pose = "explain", duration = 1f, emote = "idea")
    )
    private val base = AnimScript(events = events)
    private val elsewhere = base.copy(
        blinkEvents = listOf(1f, 2f),
        overlayLayers = listOf(OverlayLayer(id = "a", type = "text", text = "Hi", startSec = 0f, endSec = 3f)),
        markers = mapOf("turn" to 1.5f),
        cameraReact = emptyList()
    )

    /** Every field of every item as text, arrays by their contents (compiled keyframes hold arrays, which compare by identity). */
    private fun show(items: List<Any>): String = items.joinToString("\n") { item ->
        item.javaClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.sortedBy { it.name }.joinToString { f ->
            f.isAccessible = true
            val v = f.get(item)
            f.name + "=" + if (v is FloatArray) v.contentToString() else "$v"
        }
    }

    private fun compile(s: AnimScript) = TimelineCompiler.compile(s) { StickFigureRig.BUILT_IN_POSE_INDEX[it] }

    @Test
    fun theTimelineCaptionsAndSoundCuesReadTheEventsAlone() {
        assertEquals(show(compile(base)), show(compile(elsewhere)))
        assertEquals(TimelineCompiler.extractCaptions(base), TimelineCompiler.extractCaptions(elsewhere))
        assertEquals(TimelineCompiler.extractSoundEffectCues(base), TimelineCompiler.extractSoundEffectCues(elsewhere))
    }

    @Test
    fun theOverlayListReadsTheEventsAndTheLayers() {
        val other = elsewhere.copy(blinkEvents = emptyList(), markers = emptyMap(), cameraReact = null)
        assertEquals(TimelineCompiler.extractOverlayLayers(elsewhere), TimelineCompiler.extractOverlayLayers(other))
    }

    @Test
    fun aNewScriptFieldMustBeGivenToThePreview() {
        val fields = AnimScript::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { it.name }.sorted()
        assertEquals(listOf("blinkEvents", "cameraReact", "events", "markerWarnings", "markers", "overlayLayers", "version", "walkStyles"), fields)
    }
}

package com.example

import com.example.data.AppJson
import com.example.data.AnimScript
import com.example.data.OverlayBehavior
import com.example.data.OverlayLayer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP3.2 / I12: the overlay `behavior` through the real JSON the app stores (round trip), and a layer saved before it existed. Runs on CI only (kotlinx.serialization). */
class OverlayBehaviorJsonTest {

    private val json = AppJson.storage

    @Test
    fun aBehaviorSurvivesTheStorageJson() {
        val layer = OverlayLayer(
            id = "o", type = "shape", startSec = 0f, endSec = 4f,
            behavior = OverlayBehavior(type = "oscillate", prop = "rotationDeg", amount = 6f, periodSec = 1.25f, phase = 0.25f)
        )
        val script = AnimScript(overlayLayers = listOf(layer))
        assertEquals(script, json.decodeFromString<AnimScript>(json.encodeToString(script)))
        val follower = layer.copy(id = "f", behavior = OverlayBehavior(type = "follow", target = "o", lagSec = 0.4f, amount = 0.5f))
        assertEquals(follower, json.decodeFromString<OverlayLayer>(json.encodeToString(follower)))
    }

    @Test
    fun aLayerSavedBeforeTheFieldExistedDecodesWithoutOne() {
        val old = """{"id":"t","type":"text","startSec":0.0,"endSec":2.0,"text":"hi","textMode":"word","stagger":0.1}"""
        assertTrue(json.decodeFromString<OverlayLayer>(old).behavior == null)
    }
}

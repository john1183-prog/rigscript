package com.example

import com.example.data.AppJson
import com.example.data.ScriptText
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Known issue (session 21): the editor text of a big script leaves out the fields that equal their default. CI only (the local JVM
 * harness stubs kotlinx.serialization). The shorter text must decode to exactly the script it was made from.
 */
class EditorTextJsonTest {
    @Test
    fun theLeanTextDecodesToTheSameScriptForEveryFixture() {
        for (name in Fixtures.SCRIPT_NAMES) {
            val script = Fixtures.script(name)
            val lean = AppJson.lean.encodeToString(script)
            assertEquals(name, script, ScriptText.decode(AppJson.storage, lean))
        }
    }

    @Test
    fun theLeanTextIsShorterOnTheDenseFixture() {
        val script = Fixtures.script("06_long_dense")
        val full = AppJson.pretty.encodeToString(script)
        val lean = AppJson.lean.encodeToString(script)
        assertTrue("lean ${lean.length} full ${full.length}", lean.length * 4 < full.length * 3)
    }
}

package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V3 L1.4 (gate G1): `tools/rigcheck.py gap` exits 0, which says every settings field can be set from the AI's JSON (the document).
 * It runs the same script John runs. Where python3 is not installed the test says so and passes; CI has python3.
 */
class RigcheckGapTest {
    private fun repoRoot(): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        return roots.first { File(it, "tools/rigcheck.py").isFile }
    }

    @Test
    fun theAiCanSetEverySettingsField() {
        val root = repoRoot()
        val proc = try {
            ProcessBuilder("python3", "tools/rigcheck.py", "gap", "--repo", root.absolutePath).directory(root).redirectErrorStream(true).start()
        } catch (e: java.io.IOException) {
            println("python3 is not available here; the gap gate runs on CI")
            return
        }
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(out, 0, proc.waitFor())
        assertTrue(out, out.contains("PASS: the AI can set every settings field"))
        assertTrue(out, out.contains("93 of 93"))
    }
}

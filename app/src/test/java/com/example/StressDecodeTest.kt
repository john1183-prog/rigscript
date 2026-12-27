package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V3 gate G10 on the JVM: the very files John makes with `tools/rigcheck.py stress` (447, 2,000 and 10,000 layers) go through the
 * app's import path (the script section applied as text), validate, and come back the same from the project's own text. Where
 * python3 is not installed the test says so and passes; CI has python3. The import on a phone is checklist step 82.
 */
class StressDecodeTest {
    private val codec = Fixtures.docCodec()

    private fun repoRoot(): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        return roots.first { File(it, "tools/rigcheck.py").isFile }
    }

    private fun stress(layers: Int, events: Int): String? {
        val root = repoRoot()
        val out = File.createTempFile("stress", ".json")
        try {
            val proc = try {
                ProcessBuilder(
                    "python3", "tools/rigcheck.py", "stress", "--layers", "$layers", "--events", "$events", "--out", out.absolutePath
                ).directory(root).redirectErrorStream(true).start()
            } catch (e: java.io.IOException) {
                println("python3 is not available here; the stress gate runs on CI")
                return null
            }
            val said = proc.inputStream.bufferedReader().readText()
            assertEquals(said, 0, proc.waitFor())
            return out.readText(Charsets.UTF_8)
        } finally {
            out.delete()
        }
    }

    private fun empty() = DocStore(DocState(ProjectDef(id = "p-1", projectName = "Stress", lastModifiedMs = 1L)), codec)

    @Test
    fun theStressFilesImportAtEverySize() {
        for ((layers, events) in listOf(447 to 40, 2_000 to 100, 10_000 to 400)) {
            val text = stress(layers, events) ?: return
            val store = empty()
            val t0 = System.nanoTime()
            val result = store.applySectionText(Sections.SCRIPT, text)
            val importMs = (System.nanoTime() - t0) / 1e6
            assertTrue("$layers layers: $result", result is ApplyResult.Applied)
            assertEquals(layers, store.state.project.script.overlayLayers.size)
            assertEquals(events, store.state.project.script.events.size)
            DocValidation.report(store.state)

            val again = empty()
            val section = com.example.engine.doc.DocJson.compact(ProjectDoc.encodeSection(store.state, Sections.SCRIPT, codec, lean = true))
            assertTrue(again.applySectionText(Sections.SCRIPT, section) is ApplyResult.Applied)
            assertEquals("$layers layers come back the same", store.state.project.script, again.state.project.script)
            println("CAPTURE|stress:$layers|import ${"%.0f".format(importMs)} ms, text ${text.length / 1024} KB")
        }
    }
}

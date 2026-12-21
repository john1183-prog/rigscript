package com.example

import org.junit.Assert.assertEquals
import com.example.engine.doc.EditorPresenter
import com.example.engine.doc.DocTextView
import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import com.example.engine.doc.J
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 gate G9 on the JVM, as a probe (L1.5): how long the document core takes on a script of 10,000 overlay layers. The numbers are
 * printed as `CAPTURE|perf:doc:...` lines, which the CI report shows; the test itself only guards against a catastrophe (a few
 * seconds), because a shared CI machine is too noisy for a tight gate. The budgets to judge them by: one appearance change in at
 * most 1 ms and one script field of 10,000 layers in at most 20 ms. Since L2.0 a field change inside one layer reads only that layer
 * (C2), so `script-field-set` is the steady state; `script-field-first` is the first script change of a session, which also pays the
 * one whole encode that builds the cached tree. The guard on `script-field-set` is loose (a tenth of what the whole read cost) so a
 * slow CI machine does not fail it, but a return to reading all 10,000 layers does.
 */
class DocPerfProbeTest {
    private val codec = Fixtures.docCodec()
    private val layers = 10_000

    private fun bigScript(): String {
        val sb = StringBuilder("""{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain"}],"overlayLayers":[""")
        for (i in 0 until layers) {
            if (i > 0) sb.append(',')
            sb.append("""{"id":"l$i","type":"text","text":"HELLO $i","startSec":${i * 0.1},"endSec":${i * 0.1 + 2},"slot":"upper"}""")
        }
        return sb.append("]}").toString()
    }

    private fun store(): DocStore =
        DocStore(DocState(ProjectDef(id = "p-1", projectName = "Big", script = Fixtures.scriptFromText(bigScript()), lastModifiedMs = 1L)), codec)

    private fun medianMs(runs: Int, block: (Int) -> Unit): Double {
        val times = ArrayList<Double>()
        for (i in 0 until runs) {
            val t0 = System.nanoTime()
            block(i)
            times += (System.nanoTime() - t0) / 1e6
        }
        times.sort()
        return times[times.size / 2]
    }

    private fun note(name: String, ms: Double): Double {
        println("CAPTURE|perf:doc:$name|${"%.2f".format(ms)} ms (median, $layers layers)")
        return ms
    }

    @Test
    fun theDocumentCoreOnTenThousandLayers() {
        val s = store()
        val worst = ArrayList<Double>()
        // the first change builds the cached trees; the cold number is the worst case a user sees once
        val t0 = System.nanoTime()
        s.set("/appearance/boneColor", J.num(1L))
        worst += note("first-change-cold", (System.nanoTime() - t0) / 1e6)
        worst += note("appearance-set", medianMs(5) { s.set("/appearance/boneColor", J.num(10L + it)) })
        worst += note("appearance-typed-update", medianMs(5) { i ->
            s.update { st -> st.copy(project = st.project.copy(appearance = st.project.appearance.copy(boneColor = 100L + i))) }
        })
        val cold = store()
        val c0 = System.nanoTime()
        cold.set("/script/overlayLayers/37/startSec", J.num(3.5f))
        note("script-field-first", (System.nanoTime() - c0) / 1e6)
        val field = note("script-field-set", medianMs(5) { i -> s.set("/script/overlayLayers/37/startSec", J.num(4.0f + i)) })
        worst += field
        worst += note("script-field-undo-redo", medianMs(4) { i -> if (i % 2 == 0) s.undo() else s.redo() })
        val text = DocJson.compact(ProjectDoc.encodeSection(s.state, Sections.SCRIPT, codec, lean = true))
        worst += note("script-text-apply", medianMs(2) { i ->
            val r = s.applySectionText(Sections.SCRIPT, text.replaceFirst("\"HELLO 38\"", "\"HELLO $i\""))
            assertTrue(r.toString(), r is ApplyResult.Applied || r is ApplyResult.Unchanged)
        })
        val validator = note("validator", medianMs(3) { DocValidation.report(s.state) })
        worst += validator
        worst += note("editor-text-render", medianMs(2) { ProjectDoc.encodeSection(s.state, Sections.SCRIPT, codec, lean = true) })
        // L2.1: the JSON editor over the whole document: the first writing with its index, then one control change spliced into it
        val view = DocTextView(codec, null)
        var shown = ""
        note("editor-indexed-render", medianMs(2) { shown = view.render(s.state) })
        assertTrue(shown.length > 100_000)
        val editor = EditorPresenter(s, null, { view.render(it) }, null, view)
        var k = 0
        val splice = note("editor-splice", medianMs(5) { k++; s.set("/script/overlayLayers/37/startSec", J.num(20f + k)) })
        assertTrue("the change was spliced into the editor's text", view.splices >= 5)
        assertEquals(DocTextView(codec, null).render(s.state), editor.view.text)
        assertTrue("one change with the editor open must not write the whole text again: $splice ms", splice < 400.0)

        assertTrue("a catastrophe guard, not the budget: $worst", worst.all { it < 8000.0 })
        assertTrue("one script field must not read all $layers layers again: $field ms (budget 20)", field < 250.0)
        assertTrue("the validator must not compare every pair of $layers layers: $validator ms (about 60 once the pairs come from a sweep)", validator < 600.0)
    }
}

package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.J
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * V3 L2.1 (C2, C5): applying script TEXT reads only the items whose text changed. Every case runs against a second store that can
 * only read whole sections; the two must give the same result, refusal, operations, state and tree.
 */
class DocTextApplyTest {
    private val real = Fixtures.docCodec()

    private class WholeOnly(private val inner: DocCodec) : DocCodec {
        override fun encode(state: DocState, section: String, lean: Boolean): J = inner.encode(state, section, lean)
        override fun decode(state: DocState, section: String, tree: J): DocState = inner.decode(state, section, tree)
    }

    private class Counting(private val inner: DocCodec) : DocCodec {
        var whole = 0
        var items = 0
        override fun encode(state: DocState, section: String, lean: Boolean): J = inner.encode(state, section, lean)
        override fun decode(state: DocState, section: String, tree: J): DocState {
            if (section == Sections.SCRIPT) whole++
            return inner.decode(state, section, tree)
        }
        override fun itemLists(section: String): Set<String> = inner.itemLists(section)
        override fun encodeItem(state: DocState, section: String, list: String, index: Int, lean: Boolean): J? =
            inner.encodeItem(state, section, list, index, lean)
        override fun decodeItems(state: DocState, section: String, list: String, trees: Map<Int, J>): DocState? {
            val r = inner.decodeItems(state, section, list, trees)
            if (r != null) items += trees.size
            return r
        }
    }

    private fun stateOf(layers: Int): DocState {
        val sb = StringBuilder("""{"markers":{"beat":2.0},"blinkEvents":[1.0],"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":2,"pose":"explain"}],"overlayLayers":[""")
        for (i in 0 until layers) {
            if (i > 0) sb.append(',')
            sb.append("""{"id":"t$i","type":"text","text":"HELLO $i","startSec":${i * 0.5},"endSec":${i * 0.5 + 2},"slot":"upper"}""")
        }
        return DocState(ProjectDef(id = "p-1", projectName = "Text", script = Fixtures.scriptFromText(sb.append("]}").toString()), lastModifiedMs = 1L))
    }

    private fun scriptText(s: DocState, lean: Boolean) = DocJson.compact(ProjectDoc.encodeSection(s, Sections.SCRIPT, real, lean))

    private fun describe(r: ApplyResult): String = when (r) {
        is ApplyResult.Applied -> "applied " + DocJson.compact(J.Arr(r.event.forward.map { it.toJ() })) + r.warnings
        is ApplyResult.Unchanged -> "unchanged " + r.warnings
        is ApplyResult.Refused -> "refused " + r.errors
    }

    private fun same(step: String, a: DocStore, b: DocStore, ra: ApplyResult, rb: ApplyResult) {
        assertEquals(step, describe(rb), describe(ra))
        assertTrue("$step: states differ", a.state == b.state)
        assertTrue("$step: trees differ", DocJson.equal(a.tree(Sections.SCRIPT), b.tree(Sections.SCRIPT)))
        assertEquals("$step: size", DocJson.chars(a.tree(Sections.SCRIPT)), a.chars(Sections.SCRIPT))
    }

    @Test
    fun oneChangedLayerIsReadAlone() {
        for (lean in listOf(true, false)) {
            val c = Counting(real)
            val a = DocStore(stateOf(40), c)
            val b = DocStore(stateOf(40), WholeOnly(real))
            val text = scriptText(a.state, lean).replace("HELLO 7\"", "Seven\"")
            same("lean=$lean", a, b, a.applySectionText(Sections.SCRIPT, text), b.applySectionText(Sections.SCRIPT, text))
            assertEquals("lean=$lean whole reads", 0, c.whole)
            // once by the text read, once when the resulting operation is applied
            assertEquals("lean=$lean item reads", 2, c.items)
            assertEquals("Seven", a.state.project.script.overlayLayers[7].text)
        }
    }

    @Test
    fun theWholeDocumentTextReadsOnlyTheChangedLayer() {
        val c = Counting(real)
        val a = DocStore(stateOf(40), c)
        val b = DocStore(stateOf(40), WholeOnly(real))
        val text = ProjectDoc.text(a.state, real, lean = true).replace("HELLO 7\"", "Seven\"")
        same("document", a, b, a.applyText(text), b.applyText(text))
        assertEquals(0, c.whole)
        assertEquals("Seven", a.state.project.script.overlayLayers[7].text)
    }

    @Test
    fun randomTextEditsGiveTheWholeReadsAnswer() {
        val rnd = Random(20261222)
        val c = Counting(real)
        val a = DocStore(stateOf(12), c)
        val b = DocStore(stateOf(12), WholeOnly(real))
        val edits = listOf<Pair<String, String>>(
            "HELLO" to "Bye", "\"upper\"" to "\"lower\"", "\"explain\"" to "\"wave\"", "\"startSec\":1.0" to "\"startSec\":\"@beat\"",
            "\"startSec\":1.5" to "\"startSec\":\"@nope\"", "\"startSec\":2.0" to "\"startSec\":2", "\"text\":" to "\"txet\":",
            "\"id\":\"t3\"" to "\"id\":3", "\"slot\":\"upper\"" to "\"slot\":\"upper\",\"noSuchField\":1", "\"beat\":2.0" to "\"beat\":3.0",
            "\"blinkEvents\":[1.0]" to "\"blinkEvents\":[1.5]", "\"events\":[{" to "\"events\":[{\"timeSec\":9,\"pose\":\"explain\"},{",
            "\"markers\"" to "\"markres\"", "\"endSec\":3.0" to "\"endSec\":\"soon\"", "\"duration\":" to "\"noDuration\":"
        )
        repeat(300) { n ->
            val roll = rnd.nextInt(10)
            if (roll == 0) {
                same("undo $n", a, b, a.undo(), b.undo())
            } else {
                var text = scriptText(a.state, rnd.nextBoolean())
                for (k in 0..rnd.nextInt(2)) {
                    val (from, to) = edits[rnd.nextInt(edits.size)]
                    var at = text.indexOf(from, rnd.nextInt(text.length))
                    if (at < 0) at = text.indexOf(from)
                    if (at >= 0) text = text.substring(0, at) + to + text.substring(at + from.length)
                }
                same("step $n: $text", a, b, a.applySectionText(Sections.SCRIPT, text), b.applySectionText(Sections.SCRIPT, text))
            }
        }
        println("CAPTURE|incremental:text|itemReads=${c.items} wholeReads=${c.whole}")
        assertTrue("both paths ran (${c.items} item reads, ${c.whole} whole reads)", c.items > 40 && c.whole > 20)
    }
}

package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.Change
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocTextView
import com.example.engine.doc.EditorPresenter
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.OpKind
import com.example.engine.doc.Pointer
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import com.example.engine.doc.TextEdit
import com.example.engine.doc.TextEdits
import com.example.engine.doc.TextNode
import com.example.engine.doc.Origin
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 L2.1: the JSON editor's text with its path-to-offset index (C5). The text a spliced editor shows must equal the text written whole
 * after every change, whatever the change was (a control, an undo, an item added or removed, a field going to or from its default);
 * the index must keep describing the text; and a cursor must follow the edits.
 */
class DocTextTest {
    private val codec = Fixtures.docCodec()

    // ------------------------------------------------------------------------------------------------ the recorder

    @Test
    fun theIndexedTextIsThePrettyTextAndEverySpanIsItsValue() {
        val rnd = Random(77)
        var spans = 0
        repeat(300) {
            val tree = DocTestSupport.randomTree(rnd, 5)
            val root = TextNode(0)
            val text = DocJson.prettyIndexed(tree, root, 3)
            assertEquals(DocJson.pretty(tree), text)
            spans += check(text, tree, root)
        }
        assertTrue("the random trees had spans to check", spans > 300)
    }

    private fun check(text: String, tree: J, n: TextNode): Int {
        val inside = text.substring(n.start, n.end)
        assertTrue("span of $tree", DocJson.equal(tree, DocJson.parse(inside)))
        var count = 1
        val kids = n.kids ?: return count
        when (tree) {
            is J.Obj -> {
                val keys = n.keys!!
                assertEquals(tree.members.keys.toList(), keys)
                for ((i, k) in keys.withIndex()) count += check(text, tree.members[k]!!, kids[i])
            }
            is J.Arr -> {
                assertEquals(tree.items.size, kids.size)
                for ((i, x) in tree.items.withIndex()) count += check(text, x, kids[i])
            }
            else -> throw AssertionError("a scalar has no members")
        }
        return count
    }

    // ------------------------------------------------------------------------------------------------ edits and the cursor

    @Test
    fun editsApplyAndMapTheCursor() {
        val old = "0123456789"
        val edits = listOf(TextEdit(2, 4, "abcdef"), TextEdit(7, 8, ""))
        assertEquals("01abcdef45689", TextEdits.apply(old, edits))
        assertEquals(1, TextEdits.map(1, edits))
        assertEquals(2, TextEdits.map(2, edits))
        assertEquals(8, TextEdits.map(3, edits))      // inside a replaced span: after the replacement
        assertEquals(8, TextEdits.map(4, edits))      // right after it: moved by its growth (4)
        assertEquals(9, TextEdits.map(5, edits))
        assertEquals(11, TextEdits.map(8, edits))     // after both: +4 and -1
        assertEquals(old, TextEdits.apply(old, emptyList()))
    }

    // ------------------------------------------------------------------------------------------------ splicing

    private fun bigScript(layers: Int): String {
        val sb = StringBuilder("""{"events":[{"timeSec":0,"pose":"stand_straight"},{"timeSec":3,"pose":"explain"}],"overlayLayers":[""")
        for (i in 0 until layers) {
            if (i > 0) sb.append(',')
            sb.append("""{"id":"l$i","type":"text","text":"HELLO $i","startSec":${i * 0.5},"endSec":${i * 0.5 + 2},"x":0.${i % 9 + 1},"slot":"upper"}""")
        }
        return sb.append("],\"markers\":{\"turn\":6}}").toString()
    }

    private fun base(layers: Int) = DocState(ProjectDef(id = "p-1", projectName = "First", script = Fixtures.scriptFromText(bigScript(layers)), lastModifiedMs = 1_700_000_000_000L))

    private fun whole(state: DocState, section: String?, lean: (DocState) -> Boolean): String = DocTextView(codec, section, lean).render(state)

    private class Rig(val store: DocStore, val view: DocTextView, val presenter: EditorPresenter)

    private fun rig(layers: Int, section: String?, lean: (DocState) -> Boolean): Rig {
        val s = DocStore(base(layers), codec)
        val v = DocTextView(codec, section, lean)
        return Rig(s, v, EditorPresenter(s, section, { v.render(it) }, null, v))
    }

    private fun randomChange(rnd: Random, r: Rig, layers: Int): String {
        val n = r.store.state.project.script.overlayLayers.size
        val i = if (n == 0) 0 else rnd.nextInt(n)
        fun set(path: String, v: J) = Op.set(path, v)
        when (rnd.nextInt(14)) {
            0 -> r.store.set("/script/overlayLayers/$i/startSec", J.num(rnd.nextInt(900) / 10f))
            1 -> r.store.set("/script/overlayLayers/$i/text", J.Str("T${rnd.nextInt(100000)}" + "x".repeat(rnd.nextInt(40))))
            2 -> r.store.set("/script/overlayLayers/$i/x", J.num(0.5f))                       // back to its default: gone from the lean text
            3 -> r.store.set("/script/overlayLayers/$i/rotationDeg", J.num((rnd.nextInt(40) + 1).toFloat()))   // from its default: new in the text
            4 -> r.store.set("/appearance/boneColor", J.num(1000L + rnd.nextInt(1000)))
            5 -> r.store.set("/project/projectName", J.Str("Name ${rnd.nextInt(1000)}"))
            6 -> if (r.store.canUndo) r.store.undo()
            7 -> if (r.store.canRedo) r.store.redo()
            8 -> r.store.apply(Change.Ops(listOf(set("/script/overlayLayers/$i/y", J.num(0.25f)), set("/script/overlayLayers/${(i + 1) % maxOf(n, 1)}/bold", J.Bool.FALSE), set("/appearance/boneColor", J.num(5L)))), Origin.AI_PATCH)
            9 -> r.store.value(listOf("script", "overlayLayers", "$i"))?.let { item ->    // a layer is added
                r.store.apply(Change.Ops(listOf(Op(OpKind.ADD, listOf("script", "overlayLayers", "$i"), item))), Origin.AI_PATCH)
            }
            10 -> if (n > 3) r.store.apply(Change.Ops(listOf(Op(OpKind.REMOVE, listOf("script", "overlayLayers", "$i")))), Origin.AI_PATCH)
            11 -> r.store.set("/script/events/1/pose", J.Str(listOf("wave", "explain", "celebrate")[rnd.nextInt(3)]))
            12 -> r.store.set("/script/markers/turn", J.num(rnd.nextInt(90) / 10f))
            else -> r.store.set("/appearance/boneColor", J.num(7L))   // often nothing at all
        }
        return "op"
    }

    private fun randomRun(section: String?, lean: (DocState) -> Boolean, layers: Int, steps: Int, seed: Long): Rig {
        val rnd = Random(seed)
        val r = rig(layers, section, lean)
        repeat(steps) { step ->
            randomChange(rnd, r, layers)
            assertEquals("step $step (seed $seed)", whole(r.store.state, section, lean), r.presenter.view.text)
        }
        return r
    }

    @Test
    fun theSplicedWholeDocumentEqualsTheTextWrittenWholeAfterEveryChange() {
        var splices = 0
        for (seed in 1L..4L) {
            val r = randomRun(null, { true }, 120, 150, seed)
            splices += r.view.splices
        }
        assertTrue("most changes should have been spliced ($splices)", splices > 150)
    }

    @Test
    fun theSplicedScriptEqualsTheTextWrittenWholeAfterEveryChange() {
        var splices = 0
        for (seed in 11L..14L) {
            val r = randomRun(Sections.SCRIPT, { true }, 120, 150, seed)
            splices += r.view.splices
        }
        assertTrue("most changes should have been spliced ($splices)", splices > 150)
    }

    @Test
    fun aTextThatTurnsLeanAndBackIsWrittenWholeAndStaysRight() {
        // the script editor writes every field for a small script and only the non-default ones for a big one
        val r = randomRun(Sections.SCRIPT, { it.project.script.overlayLayers.size > 118 }, 118, 120, 21L)
        assertTrue(r.view.wholeRenders > 1)
    }

    @Test
    fun theIndexKeepsDescribingTheTextAcrossSplices() {
        val r = randomRun(null, { true }, 120, 100, 5L)
        val text = r.presenter.view.text
        val tree = ProjectDoc.tree(r.store.state, codec, true)
        val layers = (tree["script"] as J.Obj)["overlayLayers"] as J.Arr
        for (i in listOf(0, 1, layers.size / 2, layers.size - 1)) {
            val span = r.view.spanOf(listOf("script", "overlayLayers", "$i"))
            assertNotNull("layer $i is indexed", span)
            assertTrue("layer $i", DocJson.equal(layers[i], DocJson.parse(text.substring(span!!.first, span.last + 1))))
        }
    }

    @Test
    fun aSpliceTellsWhatChangedSoTheCursorCanFollow() {
        val r = rig(120, null) { true }
        val before = r.presenter.view
        r.store.set("/script/overlayLayers/50/text", J.Str("a longer text than before"))
        val v = r.presenter.view
        val edits = v.edits
        assertNotNull(edits)
        assertEquals(1, edits!!.size)
        assertTrue("one value, not the document", edits[0].end - edits[0].start < 400)
        assertEquals(v.text, TextEdits.apply(before.text, edits))
        assertTrue(v.serial > before.serial)
        // a typed draft is never replaced, and the next change from elsewhere does not splice into it
        r.presenter.edit(v.text + " ")
        r.store.set("/script/overlayLayers/51/text", J.Str("x"))
        assertTrue(r.presenter.view.changedElsewhere)
    }
}

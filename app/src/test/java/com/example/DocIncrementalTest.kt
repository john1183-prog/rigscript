package com.example

import com.example.data.ProjectDef
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.Change
import com.example.engine.doc.DocCodec
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.Origin
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * V3 L2.0 (C2, gate G9): a field change inside one event or one overlay layer reads only that item, not the whole script. The cost
 * follows the touched items, and the answer is the one the whole-section read gives: the random run below applies the same changes
 * to a store that can only read whole sections and compares state, trees, sizes, events and refusals after every step.
 */
class DocIncrementalTest {
    private val real = Fixtures.docCodec()

    /** The codec with the item path hidden: every change is read as a whole section, the way the store worked before L2.0. */
    private class WholeOnly(private val inner: DocCodec) : DocCodec {
        override fun encode(state: DocState, section: String, lean: Boolean): J = inner.encode(state, section, lean)
        override fun decode(state: DocState, section: String, tree: J): DocState = inner.decode(state, section, tree)
    }

    /** The real codec, counting what the store asks of it. */
    private class Counting(private val inner: DocCodec) : DocCodec {
        var wholeScriptDecodes = 0
        var itemEncodes = 0
        val itemDecodes = ArrayList<String>()

        override fun encode(state: DocState, section: String, lean: Boolean): J = inner.encode(state, section, lean)

        override fun decode(state: DocState, section: String, tree: J): DocState {
            if (section == Sections.SCRIPT) wholeScriptDecodes++
            return inner.decode(state, section, tree)
        }

        override fun itemLists(section: String): Set<String> = inner.itemLists(section)

        override fun encodeItem(state: DocState, section: String, list: String, index: Int, lean: Boolean): J? {
            itemEncodes++
            return inner.encodeItem(state, section, list, index, lean)
        }

        override fun decodeItems(state: DocState, section: String, list: String, trees: Map<Int, J>): DocState? {
            val r = inner.decodeItems(state, section, list, trees)
            if (r != null) itemDecodes += "$list:" + trees.keys.sorted().joinToString(",")
            return r
        }
    }

    private fun scriptText(layers: Int, events: Int = 8): String {
        val sb = StringBuilder("""{"markers":{"beat":2.0,"turn":6.5},"blinkEvents":[1.0,2.5],"events":[""")
        for (i in 0 until events) {
            if (i > 0) sb.append(',')
            val pose = if (i % 2 == 0) "stand_straight" else "explain"
            sb.append("""{"timeSec":${i * 1.5},"pose":"$pose","duration":0.4,"caption":"line $i"}""")
        }
        sb.append("""],"overlayLayers":[""")
        for (i in 0 until layers) {
            if (i > 0) sb.append(',')
            val t0 = i * 0.5
            when (i % 3) {
                0 -> sb.append("""{"id":"t$i","type":"text","text":"HELLO $i","startSec":$t0,"endSec":${t0 + 2},"slot":"upper","fontSize":0.07}""")
                1 -> sb.append("""{"id":"s$i","type":"shape","shape":"circle","startSec":$t0,"endSec":${t0 + 1.5},"x":0.3,"y":0.6,"radius":0.05,"color":4294901760}""")
                else -> sb.append("""{"id":"p$i","type":"particles","startSec":$t0,"endSec":${t0 + 1},"particleCount":12,"particleSpeed":0.4}""")
            }
        }
        return sb.append("]}").toString()
    }

    private fun stateOf(layers: Int, events: Int = 8) =
        DocState(ProjectDef(id = "p-1", projectName = "Inc", script = Fixtures.scriptFromText(scriptText(layers, events)), lastModifiedMs = 1L))

    private fun fresh(s: DocStore): J = ProjectDoc.encodeSection(s.state, Sections.SCRIPT, real, lean = false)

    private fun ops(vararg o: Op) = Change.Ops(o.toList())

    private fun kind(r: ApplyResult): String = when (r) {
        is ApplyResult.Applied -> "applied"
        is ApplyResult.Unchanged -> "unchanged"
        is ApplyResult.Refused -> "refused"
    }

    private fun text(o: List<Op>): String = DocJson.compact(J.Arr(o.map { it.toJ() }))

    // ------------------------------------------------------------------------------------------------ what is read

    @Test
    fun aFieldChangeReadsOnlyThatItem() {
        val c = Counting(real)
        val s = DocStore(stateOf(60), c)
        s.tree(Sections.SCRIPT) // the one whole encode, as the first change of a session pays it
        val before = s.state.project.script

        val r = s.set("/script/overlayLayers/37/startSec", J.num(4.5f))
        assertTrue(r.toString(), r is ApplyResult.Applied)
        assertEquals("the script is not read as a whole", 0, c.wholeScriptDecodes)
        assertEquals(listOf("overlayLayers:37"), c.itemDecodes)
        assertEquals("one item is encoded again", 1, c.itemEncodes)

        val after = s.state.project.script
        assertEquals(4.5f, after.overlayLayers[37].startSec, 0f)
        for (i in before.overlayLayers.indices) {
            if (i != 37) assertTrue("layer $i is still the very same object", before.overlayLayers[i] === after.overlayLayers[i])
        }
        assertTrue("the events list is untouched", before.events === after.events)
        assertTrue("the cached tree is the canonical encoding", DocJson.equal(s.tree(Sections.SCRIPT), fresh(s)))
        assertEquals(DocJson.chars(s.tree(Sections.SCRIPT)), s.chars(Sections.SCRIPT))

        // undo and redo take the same short road and restore exactly what was there
        assertTrue(s.undo() is ApplyResult.Applied)
        assertEquals(before, s.state.project.script)
        assertTrue(s.redo() is ApplyResult.Applied)
        assertEquals(4.5f, s.state.project.script.overlayLayers[37].startSec, 0f)
        assertEquals(0, c.wholeScriptDecodes)
        assertEquals(listOf("overlayLayers:37", "overlayLayers:37", "overlayLayers:37"), c.itemDecodes)
        assertTrue(DocJson.equal(s.tree(Sections.SCRIPT), fresh(s)))
    }

    @Test
    fun itemsOfTwoListsAreOneChange() {
        val c = Counting(real)
        val s = DocStore(stateOf(30), c)
        val r = s.apply(
            ops(
                Op.set("/script/events/2/pose", J.Str("wave")),
                Op.set("/script/overlayLayers/5/text", J.Str("Hi")),
                Op.set("/script/overlayLayers/9/opacity", J.num(0.5f))
            ),
            Origin.CONTROL
        )
        assertTrue(r.toString(), r is ApplyResult.Applied)
        assertEquals(0, c.wholeScriptDecodes)
        assertEquals(setOf("events:2", "overlayLayers:5,9"), c.itemDecodes.toSet())
        assertEquals(1, s.undoDepth)
        assertEquals("wave", s.state.project.script.events[2].pose)
        assertEquals(0.5f, s.state.project.script.overlayLayers[9].opacity, 0f)
        assertTrue(DocJson.equal(s.tree(Sections.SCRIPT), fresh(s)))
    }

    @Test
    fun aMarkerReferenceIsReadByTheWholeSection() {
        val c = Counting(real)
        val s = DocStore(stateOf(10), c)
        val ref = DocStore(stateOf(10), WholeOnly(real))
        val change = ops(Op.set("/script/overlayLayers/3/startSec", J.Str("@beat+0.5")))
        assertTrue(s.apply(change, Origin.CONTROL) is ApplyResult.Applied)
        assertTrue(ref.apply(change, Origin.CONTROL) is ApplyResult.Applied)
        assertEquals("the pre-pass needs the whole script", 1, c.wholeScriptDecodes)
        assertTrue(c.itemDecodes.isEmpty())
        assertEquals(2.5f, s.state.project.script.overlayLayers[3].startSec, 0f)
        assertEquals(ref.state, s.state)

        // a reference to a marker that is not there drops the layer, with a warning, exactly as before
        val drop = ops(Op.set("/script/overlayLayers/4/startSec", J.Str("@nope")))
        s.apply(drop, Origin.CONTROL)
        ref.apply(drop, Origin.CONTROL)
        assertEquals(9, s.state.project.script.overlayLayers.size)
        assertEquals(ref.state, s.state)
        assertFalse(s.state.project.script.markerWarnings.isEmpty())
    }

    @Test
    fun anItemAddedRemovedOrReplacedAsAWholeIsReadByTheWholeSection() {
        val c = Counting(real)
        val s = DocStore(stateOf(10), c)
        val ref = DocStore(stateOf(10), WholeOnly(real))
        val layer = DocJson.parse("""{"id":"new","type":"text","text":"x","startSec":1,"endSec":2}""")
        val changes = listOf(
            ops(Op.add(listOf("script", "overlayLayers", "10"), layer)),
            ops(Op.replace(listOf("script", "overlayLayers", "2"), layer)),
            ops(Op.remove(listOf("script", "overlayLayers", "0")))
        )
        for ((n, ch) in changes.withIndex()) {
            assertTrue("change $n", s.apply(ch, Origin.CONTROL) is ApplyResult.Applied)
            assertTrue("change $n", ref.apply(ch, Origin.CONTROL) is ApplyResult.Applied)
            assertEquals("whole reads after change $n", n + 1, c.wholeScriptDecodes)
            assertEquals(ref.state, s.state)
            assertTrue(DocJson.equal(s.tree(Sections.SCRIPT), fresh(s)))
        }
        assertTrue(c.itemDecodes.isEmpty())
    }

    @Test
    fun aWrongTypeIsRefusedInTheWordsOfTheWholeRead() {
        val s = DocStore(stateOf(10), real)
        val ref = DocStore(stateOf(10), WholeOnly(real))
        val change = ops(Op.set("/script/overlayLayers/3/fontSize", J.Str("big")))
        val a = s.apply(change, Origin.CONTROL)
        val b = ref.apply(change, Origin.CONTROL)
        assertTrue(a.toString(), a is ApplyResult.Refused)
        assertEquals((b as ApplyResult.Refused).errors, (a as ApplyResult.Refused).errors)
        assertEquals(0L, s.revision)
        assertEquals(0, s.undoDepth)
        assertTrue("nothing was cached from the refused change", DocJson.equal(s.tree(Sections.SCRIPT), fresh(s)))
    }

    @Test
    fun aChangeTheTypedStateDoesNotShowChangesNothing() {
        val s = DocStore(stateOf(10), real)
        s.tree(Sections.SCRIPT)
        val before = s.tree(Sections.SCRIPT)
        val r = s.apply(ops(Op.add(listOf("script", "overlayLayers", "3", "noSuchField"), J.num(1))), Origin.CONTROL)
        assertTrue(r.toString(), r is ApplyResult.Unchanged)
        assertEquals(0L, s.revision)
        assertTrue("the cache is the one it was", s.tree(Sections.SCRIPT) === before)
    }

    @Test
    fun anUnusableMarkerTableIsLeftToTheWholeSection() {
        val base = stateOf(10)
        val dirty = base.copy(project = base.project.copy(script = base.project.script.copy(markers = mapOf("bad name" to 1f, "beat" to 2f))))
        val c = Counting(real)
        val s = DocStore(dirty, c)
        val ref = DocStore(dirty, WholeOnly(real))
        val change = ops(Op.set("/script/overlayLayers/3/opacity", J.num(0.5f)))
        assertTrue(s.apply(change, Origin.CONTROL) is ApplyResult.Applied)
        assertTrue(ref.apply(change, Origin.CONTROL) is ApplyResult.Applied)
        assertEquals(1, c.wholeScriptDecodes)
        assertEquals(ref.state, s.state)
        assertEquals(setOf("beat"), s.state.project.script.markers.keys)
    }

    @Test
    fun theSizeStaysExactAsItemsGrowAndShrink() {
        val s = DocStore(stateOf(20), real)
        s.tree(Sections.SCRIPT)
        val long = "x".repeat(500)
        for (v in listOf(long, "short", "", "é☃\"quote\"\nline", long + long)) {
            assertTrue(s.set("/script/overlayLayers/6/text", J.Str(v)) is ApplyResult.Applied)
            assertEquals("size after ${v.length} characters", DocJson.chars(fresh(s)), s.chars(Sections.SCRIPT))
        }
        assertTrue(s.set("/script/events/1/pose", J.Str("a")) is ApplyResult.Applied)
        assertEquals(DocJson.chars(fresh(s)), s.chars(Sections.SCRIPT))
    }

    @Test
    fun aGuardThatRefusesLeavesTheCacheAlone() {
        val s = DocStore(stateOf(10), real)
        val t0 = s.tree(Sections.SCRIPT)
        val r = s.apply(
            ops(Op.set("/script/overlayLayers/3/opacity", J.num(9.0f))), Origin.AI_PATCH,
            guard = DocStore.Guard { _, after, _ -> if (after.project.script.overlayLayers.any { it.opacity > 1.5f }) listOf("too opaque") else emptyList() }
        )
        assertTrue(r.toString(), r is ApplyResult.Refused)
        assertEquals(0L, s.revision)
        assertTrue(s.tree(Sections.SCRIPT) === t0)
    }

    // ------------------------------------------------------------------------------------------------ the same answer

    private val numbers = listOf("3", "2.5", "-1", "0", "0.25", "1e2", "12.75")
    private val strings = listOf("a", "HELLO", "", "line\nbreak", "é☃", "x\"y")
    private val markerTexts = listOf("@beat", "@beat+0.5", "@turn-1", "@nope", "2.5")

    /** A random item of a random list (events a third of the time); a list the run has emptied is skipped. */
    private fun member(rnd: Random, script: J.Obj): Triple<String, Int, J.Obj> {
        val events = (script.members["events"] as J.Arr).items
        val layers = (script.members["overlayLayers"] as J.Arr).items
        val useEvents = events.isNotEmpty() && (layers.isEmpty() || rnd.nextInt(3) == 0)
        val list = if (useEvents) "events" else "overlayLayers"
        val items = if (useEvents) events else layers
        if (items.isEmpty()) return Triple(list, 0, J.EMPTY_OBJ)
        val i = rnd.nextInt(items.size)
        return Triple(list, i, items[i] as J.Obj)
    }

    private fun fieldOp(rnd: Random, script: J.Obj): Op {
        val (list, i, item) = member(rnd, script)
        val keys = item.members.keys.toList()
        if (keys.isEmpty()) return Op.set("/appearance/boneColor", J.num(3L))
        val key = keys[rnd.nextInt(keys.size)]
        val path = listOf("script", list, i.toString(), key)
        val old = item.members[key]!!
        val timeField = key == "timeSec" || key == "startSec" || key == "endSec"
        return when (val roll = rnd.nextInt(20)) {
            in 0..10 -> when (old) {
                is J.Num -> Op.replace(path, J.Num(numbers[rnd.nextInt(numbers.size)]))
                is J.Str -> Op.replace(path, J.Str(strings[rnd.nextInt(strings.size)]))
                is J.Bool -> Op.replace(path, J.Bool.of(!old.value))
                else -> Op.replace(path, J.Str(strings[rnd.nextInt(strings.size)]))
            }
            in 11..12 -> Op.replace(path, if (old is J.Str) J.Num("7") else J.Str("seven"))
            in 13..14 -> if (timeField) Op.replace(path, J.Str(markerTexts[rnd.nextInt(markerTexts.size)])) else Op.replace(path, J.Null)
            in 15..16 -> Op.remove(path)
            17 -> Op.add(listOf("script", list, i.toString(), "noSuchField"), J.num(roll))
            18 -> Op.add(listOf("script", list, i.toString(), "glow"), J.Bool.TRUE)
            else -> Op.add(listOf("script", list, i.toString(), "anim", "0"), J.EMPTY_OBJ)
        }
    }

    private fun randomChange(rnd: Random, store: DocStore): Change {
        val script = store.tree(Sections.SCRIPT) as J.Obj
        val layers = (script.members["overlayLayers"] as J.Arr).items.size
        val some = maxOf(layers, 1)
        return when (rnd.nextInt(24)) {
            in 0..13 -> Change.Ops(List(1 + rnd.nextInt(3)) { fieldOp(rnd, script) })
            14 -> ops(Op.add(listOf("script", "overlayLayers", rnd.nextInt(layers + 1).toString()),
                DocJson.parse("""{"id":"n$layers","type":"text","text":"new","startSec":1,"endSec":2}""")))
            15 -> if (layers > 5) ops(Op.remove(listOf("script", "overlayLayers", rnd.nextInt(layers).toString()))) else ops(Op.set("/appearance/boneColor", J.num(5L)))
            16 -> {
                val (list, i, item) = member(rnd, script)
                ops(Op.replace(listOf("script", list, i.toString()), item))
            }
            17 -> ops(Op.set("/script/markers/beat", J.num(1.0f + rnd.nextInt(4))))
            18 -> ops(Op.set("/script/blinkEvents/0", J.num(0.5f + rnd.nextInt(3))))
            19 -> ops(Op.set("/appearance/boneColor", J.num(100L + rnd.nextInt(50))))
            20 -> Change.Merge(J.obj("script" to J.obj("markers" to J.obj("turn" to J.num(7.0f + rnd.nextInt(3))))))
            21 -> ops(fieldOp(rnd, script), Op.set("/appearance/boneColor", J.num(200L + rnd.nextInt(50))))
            22 -> ops(Op.set("/script/overlayLayers/${rnd.nextInt(some)}/opacity", J.num(if (rnd.nextBoolean()) 9.0f else 0.5f)))
            else -> ops(Op.set("/script/overlayLayers/${rnd.nextInt(some)}/color", J.num(rnd.nextInt(1000).toLong())))
        }
    }

    private fun same(step: String, a: DocStore, b: DocStore, ra: ApplyResult, rb: ApplyResult) {
        assertEquals("$step: kind", kind(rb), kind(ra))
        if (ra is ApplyResult.Refused) assertEquals("$step: refusal", (rb as ApplyResult.Refused).errors, ra.errors)
        if (ra is ApplyResult.Applied) {
            val eb = (rb as ApplyResult.Applied).event
            assertEquals("$step: forward", text(eb.forward), text(ra.event.forward))
            assertEquals("$step: inverse", text(eb.inverse), text(ra.event.inverse))
            assertEquals("$step: sections", eb.sections, ra.event.sections)
        }
        assertEquals("$step: revision", b.revision, a.revision)
        assertEquals("$step: undo depth", b.undoDepth, a.undoDepth)
        assertEquals("$step: redo depth", b.redoDepth, a.redoDepth)
        assertTrue("$step: the typed states differ", b.state == a.state)
        val tree = a.tree(Sections.SCRIPT)
        assertTrue("$step: tree differs from the whole-section store's", DocJson.equal(b.tree(Sections.SCRIPT), tree))
        assertTrue("$step: tree is not the canonical encoding of the state", DocJson.equal(fresh(a), tree))
        assertEquals("$step: size", DocJson.chars(tree), a.chars(Sections.SCRIPT))
    }

    @Test
    fun theItemReadGivesTheSameAnswerAsTheWholeRead() {
        val rnd = Random(20261220)
        val c = Counting(real)
        val a = DocStore(stateOf(40, 10), c)
        val b = DocStore(stateOf(40, 10), WholeOnly(real))
        val guard = DocStore.Guard { _, after, _ -> if (after.project.script.overlayLayers.any { it.opacity > 1.5f }) listOf("too opaque") else emptyList() }
        var applied = 0
        var refused = 0
        var unchanged = 0
        var steps = 0
        repeat(700) { n ->
            val roll = rnd.nextInt(12)
            val ra: ApplyResult
            val rb: ApplyResult
            if (roll == 0) {
                ra = a.undo(); rb = b.undo()
            } else if (roll == 1) {
                ra = a.redo(); rb = b.redo()
            } else {
                val change = randomChange(rnd, a)
                val origin = if (roll == 2) Origin.AI_PATCH else Origin.CONTROL
                val g = if (roll == 3) guard else null
                ra = a.apply(change, origin, guard = g)
                rb = b.apply(change, origin, guard = g)
            }
            same("step $n", a, b, ra, rb)
            when (ra) {
                is ApplyResult.Applied -> applied++
                is ApplyResult.Refused -> refused++
                is ApplyResult.Unchanged -> unchanged++
            }
            steps++
        }
        println("CAPTURE|incremental:mix|applied=$applied refused=$refused unchanged=$unchanged itemReads=${c.itemDecodes.size} wholeReads=${c.wholeScriptDecodes}")
        assertTrue("the run reaches every outcome (applied $applied, refused $refused, unchanged $unchanged)", applied > 150 && refused > 20 && unchanged > 5)
        assertTrue("the item path did real work (${c.itemDecodes.size} item reads, ${c.wholeScriptDecodes} whole reads)", c.itemDecodes.size > 60 && c.wholeScriptDecodes > 10)

        // everything taken back and done again, step by step
        var guardCount = 0
        while (a.canUndo && guardCount++ < 600) {
            val ra = a.undo()
            val rb = b.undo()
            same("undo ${guardCount}", a, b, ra, rb)
        }
        while (a.canRedo && guardCount++ < 1200) {
            val ra = a.redo()
            val rb = b.redo()
            same("redo ${guardCount}", a, b, ra, rb)
        }
        assertEquals(700, steps)
    }
}

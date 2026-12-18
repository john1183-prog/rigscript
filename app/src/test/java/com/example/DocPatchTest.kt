package com.example

import com.example.engine.doc.ApplyOptions
import com.example.engine.doc.Applied
import com.example.engine.doc.Change
import com.example.engine.doc.DocDiff
import com.example.engine.doc.DocJson
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.OpKind
import com.example.engine.doc.OpText
import com.example.engine.doc.PatchCaps
import com.example.engine.doc.PatchEngine
import com.example.engine.doc.PatchResult
import com.example.engine.doc.PatchText
import com.example.engine.doc.PathPolicy
import com.example.engine.doc.Pointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/**
 * V3 L1.2 (gate G4): the patch engine. The RFC 6902 and RFC 7386 examples, atomic and cheap application, the exact size and the
 * inverse of every change, the structural diff, the sanity caps, and the patch text.
 */
class DocPatchTest {
    private fun j(text: String): J = DocJson.parse(text)
    private val strict = ApplyOptions(strict = true)

    private fun ops(text: String): List<Op> {
        val p = PatchText.parse(text)
        assertNotNull("patch text: ${p.errors}", p.change)
        return (p.change as Change.Ops).ops
    }

    private fun ok(doc: String, patch: String, options: ApplyOptions = strict): Applied {
        val r = PatchEngine.apply(j(doc), ops(patch), options)
        assertTrue("expected Ok but got ${(r as? PatchResult.Refused)?.errors}", r is PatchResult.Ok)
        return (r as PatchResult.Ok).applied
    }

    private fun refused(doc: String, patch: String, options: ApplyOptions = strict): String {
        val r = PatchEngine.apply(j(doc), ops(patch), options)
        assertTrue("expected Refused for $patch", r is PatchResult.Refused)
        return (r as PatchResult.Refused).errors[0]
    }

    private fun same(expected: String, actual: J) = assertTrue("expected $expected but was $actual", DocJson.equal(j(expected), actual))

    // ------------------------------------------------------------------------------------------------ RFC 6902, appendix A

    @Test
    fun rfc6902AppendixAExamples() {
        same("""{"foo":"bar","baz":"qux"}""", ok("""{"foo":"bar"}""", """[{"op":"add","path":"/baz","value":"qux"}]""").root)
        same("""{"foo":["bar","qux","baz"]}""", ok("""{"foo":["bar","baz"]}""", """[{"op":"add","path":"/foo/1","value":"qux"}]""").root)
        same("""{"foo":"bar"}""", ok("""{"baz":"qux","foo":"bar"}""", """[{"op":"remove","path":"/baz"}]""").root)
        same("""{"foo":["bar","baz"]}""", ok("""{"foo":["bar","qux","baz"]}""", """[{"op":"remove","path":"/foo/1"}]""").root)
        same("""{"baz":"boo","foo":"bar"}""", ok("""{"baz":"qux","foo":"bar"}""", """[{"op":"replace","path":"/baz","value":"boo"}]""").root)
        same("""{"foo":{"bar":"baz"},"qux":{"corge":"grault","thud":"fred"}}""",
            ok("""{"foo":{"bar":"baz","waldo":"fred"},"qux":{"corge":"grault"}}""", """[{"op":"move","from":"/foo/waldo","path":"/qux/thud"}]""").root)
        same("""{"foo":["all","cows","eat","grass"]}""",
            ok("""{"foo":["all","grass","cows","eat"]}""", """[{"op":"move","from":"/foo/1","path":"/foo/3"}]""").root)
        val t = ok("""{"baz":"qux","foo":["a",2,"c"]}""", """[{"op":"test","path":"/baz","value":"qux"},{"op":"test","path":"/foo/1","value":2}]""")
        assertFalse("a test changes nothing", t.changed)
        assertTrue(refused("""{"baz":"qux"}""", """[{"op":"test","path":"/baz","value":"bar"}]""").contains("test failed"))
        same("""{"foo":"bar","child":{"grandchild":{}}}""", ok("""{"foo":"bar"}""", """[{"op":"add","path":"/child","value":{"grandchild":{}}}]""").root)
        same("""{"foo":"bar","baz":"qux"}""", ok("""{"foo":"bar"}""", """[{"op":"add","path":"/baz","value":"qux","xyz":123}]""").root)
        assertTrue(refused("""{"foo":"bar"}""", """[{"op":"add","path":"/baz/bat","value":"qux"}]""").contains("nothing at baz"))
        ok("""{"/":9,"~1":10}""", """[{"op":"test","path":"/~01","value":10}]""")
        assertTrue(refused("""{"/":9,"~1":10}""", """[{"op":"test","path":"/~01","value":"10"}]""").contains("test failed"))
        same("""{"foo":["bar",["abc","def"]]}""", ok("""{"foo":["bar"]}""", """[{"op":"add","path":"/foo/-","value":["abc","def"]}]""").root)
    }

    @Test
    fun moveAndCopyEdgeCases() {
        assertTrue(refused("""{"a":{"b":1}}""", """[{"op":"move","from":"/a","path":"/a/c"}]""").contains("into itself"))
        assertFalse(ok("""{"a":1}""", """[{"op":"move","from":"/a","path":"/a"}]""").changed)
        assertTrue(refused("""{"a":1}""", """[{"op":"move","from":"/zz","path":"/a"}]""").contains("nothing at zz"))
        // a copy is its own value: changing the copy leaves the original alone
        val c = ok("""{"a":{"x":1}}""", """[{"op":"copy","from":"/a","path":"/b"},{"op":"replace","path":"/b/x","value":2}]""")
        same("""{"a":{"x":1},"b":{"x":2}}""", c.root)
    }

    @Test
    fun aCopyOfSomethingAlreadyEditedIsNeverTheSameObjectTwice() {
        // the source was changed earlier in the same patch (so it is being edited in place): the copy must still be separate from it
        val inside = ok("""{"a":{"p":1}}""", """[{"op":"replace","path":"/a/p","value":2},{"op":"copy","from":"/a","path":"/a/x"}]""")
        same("""{"a":{"p":2,"x":{"p":2}}}""", inside.root)
        assertEquals("the size is finite and exact", DocJson.compact(inside.root).length.toLong(), DocJson.chars(inside.root))
        val apart = ok("""{"a":{"x":1}}""", """[{"op":"replace","path":"/a/x","value":3},{"op":"copy","from":"/a","path":"/b"},{"op":"replace","path":"/a/x","value":5}]""")
        same("""{"a":{"x":5},"b":{"x":3}}""", apart.root)
        val moved = ok("""{"a":[{"v":1},{"v":2}],"b":{}}""", """[{"op":"replace","path":"/a/0/v","value":9},{"op":"move","from":"/a/0","path":"/b/m"},{"op":"replace","path":"/b/m/v","value":7}]""")
        same("""{"a":[{"v":2}],"b":{"m":{"v":7}}}""", moved.root)
        // and what the recorded operations say about it is what really happened
        same("""{"a":[{"v":2}],"b":{"m":{"v":7}}}""", (PatchEngine.apply(j("""{"a":[{"v":1},{"v":2}],"b":{}}"""), moved.forward, strict) as PatchResult.Ok).applied.root)
        same("""{"a":[{"v":1},{"v":2}],"b":{}}""", (PatchEngine.apply(moved.root, moved.inverse, strict) as PatchResult.Ok).applied.root)
    }

    @Test
    fun anOperationFailingInTheMiddleChangesNothing() {
        val doc = j("""{"a":[1,2,3],"b":{"x":1}}""")
        val before = DocJson.compact(doc)
        val patch = ops("""[{"op":"add","path":"/a/-","value":4},{"op":"replace","path":"/b/x","value":9},{"op":"remove","path":"/a/9"}]""")
        val r = PatchEngine.apply(doc, patch, strict) as PatchResult.Refused
        assertTrue(r.errors[0], r.errors[0].startsWith("op 3 (remove /a/9): index 9 is out of range (a has 4 items)"))
        assertEquals("the original tree is never touched", before, DocJson.compact(doc))
    }

    @Test
    fun theLeniencyForAuthorsWhoCannotSeeDefaultsIsOptional() {
        // replace of a member that is not there sets it, unless strict
        same("""{"a":1,"b":2}""", ok("""{"a":1}""", """[{"op":"replace","path":"/b","value":2}]""", ApplyOptions()).root)
        assertTrue(refused("""{"a":1}""", """[{"op":"replace","path":"/b","value":2}]""").contains("nothing to replace at b"))
        // add into a null list creates it, unless strict
        same("""{"c":[7]}""", ok("""{"c":null}""", """[{"op":"add","path":"/c/-","value":7}]""", ApplyOptions()).root)
        same("""{"c":{"k":7}}""", ok("""{"c":null}""", """[{"op":"add","path":"/c/k","value":7}]""", ApplyOptions()).root)
        assertTrue(refused("""{"c":null}""", """[{"op":"add","path":"/c/-","value":7}]""").contains("not an object or a list"))
        // an absent parent is an error either way (the document always lists its fields)
        assertTrue(refused("""{"a":1}""", """[{"op":"add","path":"/c/-","value":7}]""", ApplyOptions()).contains("nothing at c"))
        // the whole document cannot be addressed
        assertTrue(refused("""{"a":1}""", """[{"op":"replace","path":"","value":{}}]""").contains("whole document"))
        assertTrue(refused("""{"a":1}""", """[{"op":"remove","path":""}]""").contains("whole document"))
    }

    @Test
    fun historyMayRemoveWhatIsAlreadyGone() {
        val h = ApplyOptions(strict = true, history = true)
        assertFalse(ok("""{"a":1}""", """[{"op":"remove","path":"/zz"},{"op":"remove","path":"/q/r/s"}]""", h).changed)
        assertTrue(refused("""{"a":1}""", """[{"op":"remove","path":"/zz"}]""").contains("nothing to remove at zz"))
    }

    @Test
    fun indexErrorsNameTheListAndItsSize() {
        assertTrue(refused("""{"a":[1,2]}""", """[{"op":"add","path":"/a/3","value":0}]""").contains("index 3 is out of range (a has 2 items)"))
        assertTrue(refused("""{"a":[1]}""", """[{"op":"replace","path":"/a/1","value":0}]""").contains("out of range (a has 1 item)"))
        assertTrue(refused("""{"a":[1]}""", """[{"op":"replace","path":"/a/x","value":0}]""").contains("\"x\" is not an index into a"))
        same("""{"a":[1,2,9]}""", ok("""{"a":[1,2]}""", """[{"op":"add","path":"/a/2","value":9}]""").root)
        assertTrue(refused("""{"a":5}""", """[{"op":"add","path":"/a/b","value":1}]""").contains("a is not an object or a list"))
    }

    @Test
    fun aPolicyMayRefuseAnOperationBeforeItRuns() {
        val no = PathPolicy { op -> if (op.path.firstOrNull() == "locked") "locked is read-only" else null }
        val r = PatchEngine.apply(j("""{"locked":1,"free":1}"""), ops("""[{"op":"replace","path":"/free","value":2},{"op":"replace","path":"/locked","value":2}]"""),
            ApplyOptions(policy = no)) as PatchResult.Refused
        assertEquals("op 2 (replace /locked): locked is read-only", r.errors[0])
    }

    // ------------------------------------------------------------------------------------------------ RFC 7386, appendix A

    private fun merge(target: String, patch: String): J {
        val r = PatchEngine.apply(j(target), Change.Merge(j(patch) as J.Obj), strict)
        assertTrue("merge refused: ${(r as? PatchResult.Refused)?.errors}", r is PatchResult.Ok)
        return (r as PatchResult.Ok).applied.root
    }

    @Test
    fun rfc7386AppendixAExamples() {
        same("""{"a":"c"}""", merge("""{"a":"b"}""", """{"a":"c"}"""))
        same("""{"a":"b","b":"c"}""", merge("""{"a":"b"}""", """{"b":"c"}"""))
        same("""{}""", merge("""{"a":"b"}""", """{"a":null}"""))
        same("""{"b":"c"}""", merge("""{"a":"b","b":"c"}""", """{"a":null}"""))
        same("""{"a":"c"}""", merge("""{"a":["b"]}""", """{"a":"c"}"""))
        same("""{"a":["b"]}""", merge("""{"a":"c"}""", """{"a":["b"]}"""))
        same("""{"a":{"b":"d"}}""", merge("""{"a":{"b":"c"}}""", """{"a":{"b":"d","c":null}}"""))
        same("""{"a":[1]}""", merge("""{"a":[{"b":"c"}]}""", """{"a":[1]}"""))
        same("""{"e":null,"a":1}""", merge("""{"e":null}""", """{"a":1}"""))
        same("""{"a":{"bb":{}}}""", merge("""{}""", """{"a":{"bb":{"ccc":null}}}"""))
        same("""{"a":{"y":1}}""", merge("""{"a":"b"}""", """{"a":{"x":null,"y":1}}"""))
    }

    @Test
    fun aMergeThatChangesNothingSaysSo() {
        val r = PatchEngine.apply(j("""{"a":1}"""), Change.Merge(j("""{"zz":null}""") as J.Obj), strict) as PatchResult.Ok
        assertFalse(r.applied.changed)
        assertTrue(r.applied.forward.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------ cheap, exact, reversible

    @Test
    fun anEditCopiesOnlyTheChangedPath() {
        val doc = j("""{"big":[{"x":1},{"x":2},{"x":3}],"other":{"deep":{"k":1}},"s":"str"}""") as J.Obj
        val r = (PatchEngine.apply(doc, ops("""[{"op":"replace","path":"/big/1/x","value":9}]"""), strict) as PatchResult.Ok).applied
        val out = r.root as J.Obj
        assertTrue("untouched sibling subtree is shared", out["other"] === doc["other"])
        assertTrue("untouched list item is shared", (out["big"] as J.Arr)[0] === (doc["big"] as J.Arr)[0])
        assertTrue("the changed path is new", out["big"] !== doc["big"] && (out["big"] as J.Arr)[1] !== (doc["big"] as J.Arr)[1])
        assertEquals("the original still says 2", "2", ((doc["big"] as J.Arr)[1] as J.Obj)["x"].let { (it as J.Num).raw })
    }

    @Test
    fun aValueTakenFromThePatchIsNeverChangedByLaterOps() {
        val patch = ops("""[{"op":"add","path":"/list/-","value":{"n":1}},{"op":"replace","path":"/list/0/n","value":2}]""")
        val before = patch[0].value!!.let { DocJson.compact(it) }
        val r = (PatchEngine.apply(j("""{"list":[]}"""), patch, strict) as PatchResult.Ok).applied
        same("""{"list":[{"n":2}]}""", r.root)
        assertEquals(before, DocJson.compact(patch[0].value!!))
    }

    private class Gen(val rnd: Random) {
        fun nodes(t: J, path: List<String> = emptyList(), out: MutableList<Pair<List<String>, J>> = ArrayList()): MutableList<Pair<List<String>, J>> {
            when (t) {
                is J.Obj -> for ((k, v) in t.members) { out += (path + k) to v; nodes(v, path + k, out) }
                is J.Arr -> t.items.forEachIndexed { i, v -> out += (path + i.toString()) to v; nodes(v, path + i.toString(), out) }
                else -> {}
            }
            return out
        }

        fun containers(t: J): List<Pair<List<String>, J>> = (listOf<Pair<List<String>, J>>(emptyList<String>() to t) + nodes(t)).filter { it.second is J.Obj || it.second is J.Arr }

        fun value(): J = DocTestSupport.randomTree(rnd, 1)

        /** An operation that is valid for [cur]. */
        fun op(cur: J): Op {
            val ns = nodes(cur)
            val cs = containers(cur)
            repeat(20) {
                when (rnd.nextInt(6)) {
                    0 -> if (ns.isNotEmpty()) return Op.replace(ns[rnd.nextInt(ns.size)].first, value())
                    1 -> { val os = cs.filter { it.second is J.Obj }; if (os.isNotEmpty()) return Op.add(os[rnd.nextInt(os.size)].first + "k${rnd.nextInt(6)}", value()) }
                    2 -> {
                        val ar = cs.filter { it.second is J.Arr }
                        if (ar.isNotEmpty()) {
                            val (p, a) = ar[rnd.nextInt(ar.size)]
                            val i = rnd.nextInt((a as J.Arr).size + 1)
                            return Op.add(p + (if (rnd.nextInt(4) == 0) "-" else i.toString()), value())
                        }
                    }
                    3 -> if (ns.isNotEmpty()) return Op.remove(ns[rnd.nextInt(ns.size)].first)
                    4 -> if (ns.isNotEmpty()) {
                        val src = ns[rnd.nextInt(ns.size)].first
                        val dest = destination(cs, src, afterRemoval = true)
                        if (dest != null) return Op.move(src, dest)
                    }
                    5 -> if (ns.isNotEmpty()) {
                        val src = ns[rnd.nextInt(ns.size)].first
                        val dest = destination(cs, src, afterRemoval = false)
                        if (dest != null) return Op.copy(src, dest)
                    }
                }
            }
            return Op.add(listOf("z${rnd.nextInt(1000)}"), value())
        }

        private fun destination(cs: List<Pair<List<String>, J>>, src: List<String>, afterRemoval: Boolean): List<String>? {
            val parent = src.dropLast(1)
            val parentIsArray = cs.firstOrNull { it.first == parent }?.second is J.Arr
            val usable = cs.filter { entry ->
                val p = entry.first
                val insideSource = p.size >= src.size && p.subList(0, src.size) == src
                // removing an array item shifts the indexes after it, so only the array itself is safe to write into
                val underShiftedArray = afterRemoval && parentIsArray && p.size > parent.size && p.subList(0, parent.size) == parent
                val bad = (afterRemoval && insideSource) || underShiftedArray
                !bad
            }
            if (usable.isEmpty()) return null
            val (p, c) = usable[rnd.nextInt(usable.size)]
            return when (c) {
                is J.Obj -> p + "m${rnd.nextInt(6)}"
                is J.Arr -> {
                    val size = c.size - (if (afterRemoval && p == parent) 1 else 0)
                    if (size < 0) null else p + rnd.nextInt(size + 1).toString()
                }
                else -> null
            }
        }
    }

    private fun randomDoc(rnd: Random): J.Obj {
        while (true) { val t = DocTestSupport.randomTree(rnd, 3); if (t is J.Obj && t.members.isNotEmpty()) return t }
    }

    @Test
    fun everyChangeHasAnExactInverseAndAnExactSize() {
        val rnd = Random(60201)
        val gen = Gen(rnd)
        var changedCount = 0
        repeat(400) { trial ->
            val doc0 = randomDoc(rnd)
            val text0 = DocJson.compact(doc0)
            var cur: J = doc0
            val list = ArrayList<Op>()
            repeat(1 + rnd.nextInt(8)) {
                val op = gen.op(cur)
                val step = PatchEngine.apply(cur, listOf(op), strict)
                assertTrue("trial $trial: generated op $op was refused: ${(step as? PatchResult.Refused)?.errors} on $cur", step is PatchResult.Ok)
                cur = (step as PatchResult.Ok).applied.root
                list += op
            }
            val r = (PatchEngine.apply(doc0, list, ApplyOptions(strict = true, startChars = DocJson.chars(doc0))) as PatchResult.Ok).applied
            assertTrue("trial $trial: same result as step by step", DocJson.equal(cur, r.root))
            assertEquals("trial $trial: the original is untouched", text0, DocJson.compact(doc0))
            assertEquals("trial $trial: exact size", DocJson.chars(r.root), DocJson.chars(doc0) + r.charsDelta)
            // the inverse undoes it
            val back = (PatchEngine.apply(r.root, r.inverse, strict) as? PatchResult.Ok)?.applied
            assertNotNull("trial $trial: the inverse applies: $list", back)
            assertTrue("trial $trial: inverse restores the original\n ops=$list\n was=$text0\n got=${DocJson.compact(back!!.root)}", DocJson.equal(doc0, back.root))
            // the recorded forward operations redo it
            val again = (PatchEngine.apply(doc0, r.forward, strict) as? PatchResult.Ok)?.applied
            assertNotNull("trial $trial: the forward ops apply", again)
            assertTrue("trial $trial: forward ops give the same tree", DocJson.equal(r.root, again!!.root))
            if (r.changed) changedCount++
        }
        assertTrue("most random patches change something ($changedCount of 400)", changedCount > 250)
    }

    @Test
    fun theDocumentSizeCapAcceptsTheMaximumAndRefusesOneOver() {
        val caps = PatchCaps(maxDocChars = 100)
        val start = DocJson.chars(j("""{"a":"x"}"""))
        fun grow(n: Int): PatchResult =
            PatchEngine.apply(j("""{"a":"x"}"""), ops("""[{"op":"replace","path":"/a","value":"${"x".repeat(n)}"}]"""), ApplyOptions(caps = caps, startChars = start))
        assertTrue("exactly 100 characters is accepted", grow(92) is PatchResult.Ok)
        val over = grow(93) as PatchResult.Refused
        assertTrue(over.errors[0], over.errors[0].contains("101 characters") && over.errors[0].contains("MAX_DOC_CHARS"))
        assertEquals("the size of the result is what the cap measures", 100L, DocJson.chars((grow(92) as PatchResult.Ok).applied.root))
    }

    @Test
    fun thePatchSizeAndOpCountCapsAcceptTheMaximumAndRefuseOneOver() {
        val caps = PatchCaps(maxOps = 3, maxPatchChars = 80)
        val three = """[{"op":"add","path":"/a","value":1},{"op":"add","path":"/b","value":1},{"op":"add","path":"/c","value":1}]"""
        assertNotNull(PatchText.parse(three, PatchCaps(maxOps = 3)).change)
        val four = three.dropLast(1) + """,{"op":"add","path":"/d","value":1}]"""
        val e = PatchText.parse(four, PatchCaps(maxOps = 3))
        assertNull(e.change)
        assertTrue(e.errors[0], e.errors[0].contains("4 ops") && e.errors[0].contains("MAX_OPS") && e.errors[0].contains("3"))
        // an exact length: pad one value until the trimmed text is 80 characters, then one more
        fun text(len: Int): String {
            val head = """[{"op":"add","path":"/a","value":""""
            val tail = """"}]"""
            return head + "x".repeat(len - head.length - tail.length) + tail
        }
        assertEquals(80, text(80).length)
        assertNotNull("80 characters is accepted", PatchText.parse(text(80), caps).change)
        val big = PatchText.parse(text(81), caps)
        assertNull(big.change)
        assertTrue(big.errors[0], big.errors[0].contains("MAX_PATCH_CHARS") && big.errors[0].contains("80"))
        // the engine enforces the op count too, for callers that never went through text
        val engineOps = ops(three) + ops("""[{"op":"add","path":"/d","value":1}]""")
        val r = PatchEngine.apply(j("""{}"""), engineOps, ApplyOptions(caps = PatchCaps(maxOps = 3))) as PatchResult.Refused
        assertTrue(r.errors[0].contains("MAX_OPS"))
    }

    @Test
    fun theDefaultCapsAreTheSanityCaps() {
        assertEquals(20_000, PatchCaps.DEFAULT.maxOps)
        assertEquals(4 * 1024 * 1024, PatchCaps.DEFAULT.maxPatchChars)
        assertEquals(32L * 1024 * 1024, PatchCaps.DEFAULT.maxDocChars)
    }

    @Test
    fun twentyThousandOpsOnATenThousandItemListAreFast() {
        val doc = J.obj("layers" to J.Arr(List(10_000) { J.obj("x" to J.num(it), "y" to J.num(0)) }))
        val many = List(20_000) { Op.replace(listOf("layers", (it % 10_000).toString(), "y"), J.num(it)) }
        val t0 = System.nanoTime()
        val r = PatchEngine.apply(doc, many, ApplyOptions(strict = true, startChars = DocJson.chars(doc))) as PatchResult.Ok
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("20,000 ops took $ms ms", ms < 4000)
        assertEquals(20_000, r.applied.forward.size)
        val tooMany = List(20_001) { Op.replace(listOf("layers", "0", "y"), J.num(it)) }
        assertTrue(PatchEngine.apply(doc, tooMany) is PatchResult.Refused)
        // one field of a big list: the cost follows the changed path
        val t1 = System.nanoTime()
        repeat(50) { PatchEngine.apply(doc, listOf(Op.replace(listOf("layers", "5000", "x"), J.num(it))), ApplyOptions(strict = true)) }
        val perEdit = (System.nanoTime() - t1) / 1_000_000 / 50.0
        assertTrue("one edit took $perEdit ms", perEdit < 20.0)
    }

    // ------------------------------------------------------------------------------------------------ the diff

    @Test
    fun aDiffTurnsOneTreeIntoTheOther() {
        val rnd = Random(777)
        val gen = Gen(rnd)
        repeat(300) { trial ->
            val a = randomDoc(rnd)
            var b: J = a
            repeat(1 + rnd.nextInt(6)) { b = (PatchEngine.apply(b, listOf(gen.op(b)), strict) as PatchResult.Ok).applied.root }
            val d = DocDiff.diff(a, b)
            val r = PatchEngine.apply(a, d, strict)
            assertTrue("trial $trial: the diff applies: ${(r as? PatchResult.Refused)?.errors} ops=$d", r is PatchResult.Ok)
            assertTrue("trial $trial: the diff gives the target", DocJson.equal(b, (r as PatchResult.Ok).applied.root))
            assertEquals("trial $trial: equal trees have an empty diff", emptyList<Op>().size, DocDiff.diff(b, j(DocJson.compact(b))).size)
        }
    }

    @Test
    fun aDiffOfOneChangeInABigListIsOneOperation() {
        val items = List(1000) { J.obj("id" to J.num(it), "pose" to J.Str("p$it")) }
        val a = J.obj("events" to J.Arr(items))
        fun with(list: List<J>) = J.obj("events" to J.Arr(list))
        fun one(b: J): Op { val d = DocDiff.diff(a, b); assertEquals(d.toString(), 1, d.size); return d[0] }
        val ins = one(with(items.take(400) + J.obj("id" to J.num(-1), "pose" to J.Str("new")) + items.drop(400)))
        assertEquals(OpKind.ADD, ins.kind); assertEquals(listOf("events", "400"), ins.path)
        val del = one(with(items.take(250) + items.drop(251)))
        assertEquals(OpKind.REMOVE, del.kind); assertEquals(listOf("events", "250"), del.path)
        val field = one(with(items.take(37) + J.obj("id" to J.num(37), "pose" to J.Str("changed")) + items.drop(38)))
        assertEquals(OpKind.REPLACE, field.kind); assertEquals(listOf("events", "37", "pose"), field.path)
        val tail = one(with(items + J.obj("id" to J.num(1000), "pose" to J.Str("end"))))
        assertEquals(listOf("events", "1000"), tail.path)
        assertEquals(2, DocDiff.diff(a, with(items.take(10) + items[11] + items[10] + items.drop(12))).size)
    }

    // ------------------------------------------------------------------------------------------------ patch text and pointers

    @Test
    fun pointersEscapeAndRefuseWhatIsNotAPointer() {
        assertEquals(emptyList<String>(), Pointer.parse(""))
        assertEquals(listOf("a", "b"), Pointer.parse("/a/b"))
        assertEquals(listOf("a/b", "c~d"), Pointer.parse("/a~1b/c~0d"))
        assertNull(Pointer.parse("a/b"))
        assertNull(Pointer.parse("/"))
        assertEquals("/a~1b/c~0d", Pointer.format(listOf("a/b", "c~d")))
        assertEquals("", Pointer.format(emptyList()))
        assertEquals("~01 reads as ~1", listOf("~1"), Pointer.parse("/~01"))
    }

    @Test
    fun patchTextInAllItsShapes() {
        val one = """{"op":"add","path":"/a","value":1}"""
        assertEquals(1, ops(one).size)
        assertEquals(1, ops("[$one]").size)
        assertEquals(1, ops("""{"ops":[$one]}""").size)
        assertEquals(1, ops("""{"patch":[$one]}""").size)
        assertEquals(1, ops("```json\n[$one]\n```").size)
        assertTrue(PatchText.parse("""{"appearance":{"boneColor":1},"script":{"markers":{"a":1}}}""").change is Change.Merge)
        assertTrue(PatchText.parse("""{"foo":{"boneColor":1}}""").errors[0].contains("JSON array of ops"))
        assertTrue(PatchText.parse("").errors[0].contains("empty"))
        assertTrue(PatchText.parse("[]").errors[0].contains("no ops"))
        assertTrue(PatchText.parse("[1]").errors[0].contains("op 1 is not an object"))
        assertTrue(PatchText.parse("""[{"op":"move","path":"/a"}]""").errors[0].contains("no \"from\""))
        assertTrue(PatchText.parse("""[{"op":"copy","path":"/a","from":"nope"}]""").errors[0].contains("\"from\" must start with /"))
        assertTrue(PatchText.parse("""[{"op":"remove","path":"a"}]""").errors[0].contains("must start with /"))
        assertTrue(PatchText.parse("""[{"op":"test","path":"/a"}]""").errors[0].contains("no \"value\""))
        val err = PatchText.parse("""[{"op":"add","path":"/a","value":1},{"op":"zap","path":"/b"}]""").errors
        assertEquals(1, err.size)
        assertTrue(err[0], err[0].startsWith("op 2: op \"zap\" is not supported"))
    }

    @Test
    fun operationsSurviveBeingWrittenAndReadAgain() {
        val rnd = Random(5)
        val gen = Gen(rnd)
        var doc: J = J.obj("a" to J.arr(J.num(1), J.num(2)), "b" to J.obj("c" to J.Str("x\ny")))
        val list = ArrayList<Op>()
        repeat(20) { val op = gen.op(doc); list += op; doc = (PatchEngine.apply(doc, listOf(op), strict) as PatchResult.Ok).applied.root }
        val back = OpText.read(OpText.write(list))
        assertNotNull(back)
        assertEquals(list.size, back!!.size)
        assertEquals(OpText.write(list), OpText.write(back))
        assertNull(OpText.read("not json"))
        assertNull(OpText.read("""{"op":"add"}"""))
    }
}

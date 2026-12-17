package com.example

import com.example.engine.doc.DocJson
import com.example.engine.doc.J
import com.example.engine.doc.JsonParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

/** V3 L1.1: the document's JSON tree: reading, both writers, the exact size and value equality. */
class DocJsonTest {

    private fun parseError(text: String): JsonParseException {
        try { DocJson.parse(text) } catch (e: JsonParseException) { return e }
        fail("expected a parse error for: $text")
        throw IllegalStateException()
    }

    @Test
    fun numbersAndEscapesSurviveARoundTrip() {
        val text = """{"a":1.0,"b":[1e3,-2,"x\ny\u00e9\"q"],"c":null,"d":true}"""
        val t = DocJson.compact(DocJson.parse(text))
        assertEquals("{\"a\":1.0,\"b\":[1e3,-2,\"x\\ny\u00e9\\\"q\"],\"c\":null,\"d\":true}", t)
    }

    @Test
    fun aParseErrorNamesTheLineAndColumn() {
        val e = parseError("{\n  \"a\": [1,,2]\n}")
        assertEquals(2, e.line)
        assertEquals(11, e.column)
        assertTrue(e.message!!.contains("line 2, column 11"))
        val s = parseError("{\"a\": \"never closed}")
        assertEquals("an unterminated string points at its opening quote", 7, s.column)
        assertEquals(1, parseError("").line)
        assertTrue(parseError("[1] 2").reason.contains("after the JSON value"))
        assertTrue(parseError("{\"a\" 1}").reason.contains("':'"))
        assertTrue(parseError("[1, tru]").reason.contains("unexpected"))
        assertTrue(parseError("-").reason.contains("bad number"))
    }

    @Test
    fun aByteOrderMarkIsIgnored() {
        assertEquals("{\"a\":1}", DocJson.compact(DocJson.parse("\uFEFF{\"a\": 1}")))
    }

    @Test
    fun nestingIsLimited() {
        fun nested(n: Int) = "[".repeat(n) + "]".repeat(n)
        DocJson.parse(nested(DocJson.MAX_DEPTH + 1))
        assertTrue(parseError(nested(DocJson.MAX_DEPTH + 2)).reason.contains("deeper"))
    }

    @Test
    fun theLastOfTwoEqualKeysWinsAndKeepsItsPlace() {
        val o = DocJson.parse("""{"a":1,"b":2,"a":3}""") as J.Obj
        assertEquals("{\"a\":3,\"b\":2}", DocJson.compact(o))
    }

    @Test
    fun prettyKeepsShortScalarContainersOnOneLine() {
        val t = J.obj("a" to J.arr(J.num(1), J.num(2), J.num(3)), "b" to J.obj("x" to J.num(1)), "c" to J.Str("hi"))
        assertEquals("{\n  \"a\": [1, 2, 3],\n  \"b\": {\"x\": 1},\n  \"c\": \"hi\"\n}", DocJson.pretty(t))
        assertEquals("{\"a\": 1, \"b\": \"x\"}", DocJson.pretty(J.obj("a" to J.num(1), "b" to J.Str("x"))))
        assertEquals("{}", DocJson.pretty(J.EMPTY_OBJ))
        assertEquals("[]", DocJson.pretty(J.EMPTY_ARR))
        // A long run of scalars is not squeezed onto one line.
        val long = J.Arr(List(40) { J.Str("item number $it") })
        assertTrue(DocJson.pretty(long).lines().size > 40)
        // The indent is a parameter.
        assertEquals("{\n    \"a\": [\n        {\"x\": 1}\n    ]\n}", DocJson.pretty(J.obj("a" to J.arr(J.obj("x" to J.num(1)))), indent = 4))
    }

    @Test
    fun prettyAndCompactTextReadBackToTheSameTree() {
        val rnd = Random(20261217)
        repeat(300) { n ->
            val t = DocTestSupport.randomTree(rnd)
            val viaPretty = DocJson.parse(DocJson.pretty(t))
            val viaCompact = DocJson.parse(DocJson.compact(t))
            assertTrue("tree $n pretty: $t", DocJson.equal(t, viaPretty))
            assertTrue("tree $n compact: $t", DocJson.equal(t, viaCompact))
            assertEquals("tree $n: writing twice gives the same text", DocJson.compact(t), DocJson.compact(viaCompact))
            assertEquals("tree $n: pretty is stable", DocJson.pretty(t), DocJson.pretty(viaPretty))
        }
    }

    @Test
    fun charsIsTheExactLengthOfTheCompactText() {
        val rnd = Random(7)
        repeat(300) { n ->
            val t = DocTestSupport.randomTree(rnd)
            assertEquals("tree $n: $t", DocJson.compact(t).length.toLong(), DocJson.chars(t))
        }
        assertEquals("quotes plus a six-character escape", 8, DocJson.quotedLength("\u0001"))
        assertEquals("two quotes, the character, an escaped quote and the character", 6, DocJson.quotedLength("a\"b"))
    }

    @Test
    fun equalityIgnoresMemberOrderAndComparesNumbersAsNumbers() {
        assertTrue(DocJson.equal(DocJson.parse("""{"a":1,"b":[2,3]}"""), DocJson.parse("""{"b":[2.0,3],"a":1.0}""")))
        assertTrue(DocJson.equal(DocJson.parse("1e3"), DocJson.parse("1000")))
        assertTrue(DocJson.equal(DocJson.parse("-0.0"), DocJson.parse("0")))
        assertFalse(DocJson.equal(DocJson.parse("[1,2]"), DocJson.parse("[2,1]")))
        assertFalse(DocJson.equal(DocJson.parse("""{"a":1}"""), DocJson.parse("""{"a":1,"b":null}""")))
        assertFalse(DocJson.equal(J.Str("1"), J.Num("1")))
        assertFalse(DocJson.equal(J.Null, J.Str("null")))
        assertFalse(DocJson.equal(null, J.Null))
        assertTrue("a shared subtree is equal at once", DocJson.equal(J.EMPTY_OBJ, J.EMPTY_OBJ))
        assertFalse("a long integer is not rounded", DocJson.equal(J.Num("9007199254740993"), J.Num("9007199254740992")))
    }

    @Test
    fun aPreviewIsBounded() {
        val big = J.Arr(List(10_000) { J.num(it) })
        val p = DocJson.preview(big, 100)
        assertTrue(p, p.length < 130 && p.endsWith("..."))
        assertEquals("[1,2]", DocJson.preview(J.arr(J.num(1), J.num(2)), 100))
        assertTrue(big.toString().length < 200)
    }

    @Test
    fun numbersMustBeFinite() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            try { J.num(bad); fail("expected a refusal for $bad") } catch (e: IllegalArgumentException) { }
        }
        assertEquals("0.06", J.num(0.06f).raw)
        assertEquals("4294967295", J.num(0xFFFFFFFFL).raw)
    }
}

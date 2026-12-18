package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AppearanceSettings
import com.example.data.BackgroundMusicSettings
import com.example.data.ExportSettings
import com.example.data.ProjectDef
import com.example.data.ReferenceOverlay
import com.example.data.SoundEffectClip
import com.example.data.ThemeSettings
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.Change
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocParse
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.J
import com.example.engine.doc.Op
import com.example.engine.doc.Origin
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.ReadOnly
import com.example.engine.doc.SettingDef
import com.example.engine.doc.SettingType
import com.example.engine.doc.SettingsRegistry
import com.example.engine.doc.SettingsSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.Random

/**
 * V3 L1.4 (gates G2, G3 and G7): the settings registry has an entry for every settings field and nothing else, every entry matches
 * the data classes and the document, every setting can be set through the one patch path, random documents survive text and back, and
 * the Settings Sheet is generated from the registry and is current.
 */
class SettingsRegistryTest {
    private val codec = Fixtures.docCodec()

    private fun repoRoot(): File {
        val roots = listOfNotNull(System.getProperty("repo.root")?.let { File(it) }, File("."), File(".."), File("../.."))
        return roots.first { File(it, "app/src/main/assets/prompt/system_prompt.txt").isFile }
    }

    private val classes: List<Pair<String, Class<*>>> = listOf(
        "appearance" to AppearanceSettings::class.java, "export" to ExportSettings::class.java,
        "music" to BackgroundMusicSettings::class.java, "reference" to ReferenceOverlay::class.java,
        "amplitude" to AmplitudeSettings::class.java, "app/theme" to ThemeSettings::class.java
    )

    private fun fieldNames(c: Class<*>): List<String> = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }

    private fun fresh() = DocState(ProjectDef(id = "p-1", projectName = "First", lastModifiedMs = 1_700_000_000_000L))

    private fun at(tree: J, path: List<String>): J? {
        var cur: J = tree
        for (s in path) cur = (cur as? J.Obj)?.members?.get(s) ?: return null
        return cur
    }

    // ------------------------------------------------------------------------------------------------ G2: parity

    @Test
    fun everySettingsFieldHasAnEntryAndEveryEntryResolves() {
        val expected = classes.flatMap { (prefix, c) -> fieldNames(c).map { "$prefix/$it" } }.toSet()
        val actual = SettingsRegistry.all.map { it.path.joinToString("/") }
        assertEquals("no path twice", actual.size, actual.toSet().size)
        assertEquals("fields without an entry", emptyList<String>(), (expected - actual.toSet()).sorted())
        assertEquals("entries that are no field", emptyList<String>(), (actual.toSet() - expected).sorted())
        assertEquals(93, SettingsRegistry.all.size)
        assertEquals(90, SettingsRegistry.all.count { !it.path[0].equals("app") })
    }

    @Test
    fun everyEntryMatchesTheDocumentAndTheDataClassDefault() {
        val tree = ProjectDoc.tree(fresh(), codec, lean = false)
        for (d in SettingsRegistry.all) {
            val node = at(tree, d.path)
            assertTrue("${d.pointer} does not resolve in the document", node != null)
            assertTrue("${d.pointer}: the default ${d.default} differs from the document's $node", DocJson.equal(d.default, node))
            when (d.type) {
                SettingType.BOOL -> assertTrue(d.pointer, node is J.Bool)
                SettingType.INT -> assertTrue("${d.pointer} $node", node is J.Num && !node.raw.contains('.') && !node.raw.contains('E'))
                SettingType.FLOAT -> assertTrue("${d.pointer} $node", node is J.Num || (d.nullable && node === J.Null))
                SettingType.COLOR -> assertTrue("${d.pointer} $node", node is J.Num && node.raw.toLong() in 0L..0xFFFFFFFFL)
                SettingType.TEXT -> assertTrue("${d.pointer} $node", node is J.Str || (d.nullable && node === J.Null))
                SettingType.CHOICE -> assertTrue("${d.pointer} $node", node is J.Str)
            }
            if (node === J.Null) assertTrue("${d.pointer} is null by default so it must be nullable", d.nullable)
        }
    }

    @Test
    fun rangesChoicesAndLabelsAreSane() {
        for (d in SettingsRegistry.all) {
            assertTrue("${d.pointer}: label", d.label.isNotBlank())
            assertTrue("${d.pointer}: group", d.group.isNotBlank())
            if (d.type == SettingType.FLOAT || d.type == SettingType.INT) {
                assertTrue("${d.pointer}: a number has a range", d.min != null && d.max != null && d.step != null)
                assertTrue("${d.pointer}: min below max", d.min!! < d.max!!)
                assertTrue("${d.pointer}: step", d.step!! > 0 && d.step <= d.max - d.min)
                val v = (d.default as? J.Num)?.raw?.toDouble()
                if (v != null) assertTrue("${d.pointer}: default $v inside ${d.min}..${d.max}", v >= d.min - 1e-9 && v <= d.max + 1e-9)
            } else {
                assertTrue("${d.pointer}: only numbers have a range", d.min == null && d.max == null)
            }
            if (d.type == SettingType.CHOICE) {
                assertTrue("${d.pointer}: choices", !d.choices.isNullOrEmpty())
                assertTrue("${d.pointer}: the default is one of the choices", (d.default as J.Str).value in d.choices!!)
            }
            if (d.choices != null && d.type == SettingType.INT) assertTrue("${d.pointer}: default in choices", (d.default as J.Num).raw in d.choices)
            assertEquals("${d.pointer}: the read-only paths are the ones the AI may not write", ReadOnly.isReadOnly(d.path), !d.aiWritable)
        }
        assertEquals(listOf("music/musicFilePath", "reference/imagePath"), SettingsRegistry.all.filter { !it.aiWritable }.map { it.path.joinToString("/") })
        assertEquals("the groups keep their order", 13, SettingsRegistry.groups().size)
        assertTrue(SettingsRegistry.find("/appearance/boneColor") != null)
        assertTrue(SettingsRegistry.find("/appearance/nope") == null)
    }

    // ------------------------------------------------------------------------------------------------ G1 on the JVM: every setting is settable

    private fun sample(d: SettingDef): J {
        val def = d.default
        return when (d.type) {
            SettingType.BOOL -> J.Bool.of(!(def as J.Bool).value)
            SettingType.INT -> {
                if (d.choices != null) J.Num(d.choices.first { it != (def as J.Num).raw })
                else J.num(if ((def as J.Num).raw.toInt() != d.max!!.toInt()) d.max.toInt() else d.min!!.toInt())
            }
            SettingType.FLOAT -> {
                val atMax = def is J.Num && Math.abs(def.raw.toDouble() - d.max!!) < 1e-9
                J.num((if (atMax) d.min!! else d.max!!).toFloat())
            }
            SettingType.COLOR -> J.num(if ((def as J.Num).raw.toLong() == 0xFF123456L) 0xFF654321L else 0xFF123456L)
            SettingType.TEXT -> J.Str("/data/sample.bin")
            SettingType.CHOICE -> J.Str(d.choices!!.first { it != (def as J.Str).value })
        }
    }

    @Test
    fun everySettingCanBeSetThroughTheOnePatchPathAndReadBack() {
        for (d in SettingsRegistry.all) {
            val v = sample(d)
            assertFalse("${d.pointer}: the sample must differ from the default", DocJson.equal(v, d.default))
            val s = DocStore(fresh(), codec)
            val r = s.set(d.pointer, v)
            assertTrue("${d.pointer}: a control could not set it: ${(r as? ApplyResult.Refused)?.errors}", r is ApplyResult.Applied)
            assertTrue("${d.pointer}: read back ${d.valueIn(s.state)} instead of $v", DocJson.equal(v, d.valueIn(s.state)))
            // the AI too, unless it is a path the app sets itself
            val ai = DocStore(fresh(), codec)
            val r2 = ai.apply(Change.Ops(listOf(Op.set(d.pointer, v))), Origin.AI_PATCH)
            if (d.aiWritable) {
                assertTrue("${d.pointer}: the AI could not set it: ${(r2 as? ApplyResult.Refused)?.errors}", r2 is ApplyResult.Applied)
                assertTrue(d.pointer, DocJson.equal(v, d.valueIn(ai.state)))
            } else {
                assertTrue("${d.pointer} is read-only for the AI", r2 is ApplyResult.Refused && r2.errors[0].contains("read-only"))
            }
            // and one step back puts the default back
            assertTrue(d.pointer, s.undo() is ApplyResult.Applied)
            assertTrue("${d.pointer}: undo restores the default", DocJson.equal(d.default, d.valueIn(s.state)))
        }
    }

    // ------------------------------------------------------------------------------------------------ G3: random documents

    private fun random(d: SettingDef, rnd: Random): J = when (d.type) {
        SettingType.BOOL -> J.Bool.of(rnd.nextBoolean())
        SettingType.INT -> if (d.choices != null) J.Num(d.choices[rnd.nextInt(d.choices.size)]) else J.num(d.min!!.toInt() + rnd.nextInt((d.max!! - d.min!!).toInt() + 1))
        SettingType.FLOAT -> {
            if (d.nullable && rnd.nextInt(4) == 0) J.Null
            else {
                val steps = Math.floor((d.max!! - d.min!!) / d.step!!).toInt()
                J.num((d.min + rnd.nextInt(steps + 1) * d.step).toFloat())
            }
        }
        SettingType.COLOR -> J.num((rnd.nextLong() and 0xFFFFFFFFL))
        SettingType.TEXT -> if (rnd.nextInt(3) == 0) J.Null else J.Str(listOf("x", "line one\nline \"two\"", "caf\u00e9 \u2603", "/data/a b.png", "")[rnd.nextInt(5)])
        SettingType.CHOICE -> J.Str(d.choices!![rnd.nextInt(d.choices.size)])
    }

    private fun norm(s: DocState) = s.copy(project = s.project.copy(script = s.project.script.copy(markerWarnings = emptyList())))

    @Test
    fun twoHundredRandomDocumentsSurviveTextAndBack() {
        val names = Fixtures.SCRIPT_NAMES
        val other = DocState(ProjectDef(id = "other", projectName = "other base"))
        for (seed in 1..200) {
            val rnd = Random(seed.toLong() * 7919)
            val project = ProjectDef(id = "p-$seed", projectName = "Doc $seed", script = Fixtures.script(names[seed % names.size]), lastModifiedMs = 1_700_000_000_000L + seed)
            val store = DocStore(DocState(project), codec)
            val ops = SettingsRegistry.all.filter { rnd.nextInt(2) == 0 }.map { Op.set(it.pointer, random(it, rnd)) }.toMutableList()
            ops += Op.set("/transcript", J.Str(if (rnd.nextBoolean()) "" else "0:00 line $seed\n0:03 \"quoted\" \u00e9"))
            ops += Op.set("/sfx", J.Arr(List(rnd.nextInt(4)) { i -> J.obj("id" to J.Str("fx$i"), "filePath" to J.Str("/data/fx$i.wav"), "volume" to J.num(rnd.nextInt(11) / 10f)) }))
            val r = store.apply(Change.Ops(ops), Origin.CONTROL)
            assertTrue("seed $seed: ${(r as? ApplyResult.Refused)?.errors}", r is ApplyResult.Applied || r is ApplyResult.Unchanged)
            val state = store.state
            val lean = seed % 2 == 0
            val text = ProjectDoc.text(state, codec, lean)
            val parsed = ProjectDoc.parse(text, other, codec)
            assertTrue("seed $seed: ${(parsed as? DocParse.Failed)?.errors}", parsed is DocParse.Ok)
            parsed as DocParse.Ok
            assertEquals("seed $seed lean=$lean", norm(state), norm(parsed.state))
            assertTrue("seed $seed: the trees agree", DocJson.equal(ProjectDoc.tree(state, codec, false), ProjectDoc.tree(parsed.state, codec, false)))
            assertEquals("seed $seed: no warnings", emptyList<String>(), parsed.warnings)
            // the whole thing is one history step that takes back to the start
            if (r is ApplyResult.Applied) {
                assertEquals(1, store.undoDepth)
                store.undo()
                assertEquals("seed $seed: undo", norm(DocState(project)), norm(store.state))
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ G7: the sheet

    @Test
    fun theSettingsSheetIsGeneratedFromTheRegistryAndIsCurrent() {
        val sheet = SettingsSheet.render()
        val file = File(repoRoot(), "app/src/main/assets/prompt/settings_sheet.txt")
        if (System.getProperty("rigscript.updateSheet") == "1") file.writeText(sheet, Charsets.UTF_8)
        assertTrue("the sheet is missing: run  UPDATE_SHEET=1 sh tools/localjvm/run.sh com.example.SettingsRegistryTest", file.isFile)
        assertEquals("the committed sheet is out of date: run  UPDATE_SHEET=1 sh tools/localjvm/run.sh com.example.SettingsRegistryTest",
            sheet, file.readText(Charsets.UTF_8))
        val pointers = sheet.lines().filter { it.startsWith("/") }.map { it.substringBefore("  ") }
        assertEquals("the sheet lists exactly the registry paths, in order", SettingsRegistry.all.map { it.pointer }, pointers)
        assertTrue("the sheet stays small (${sheet.length})", sheet.toByteArray(Charsets.UTF_8).size < 20_000)
        for (d in SettingsRegistry.all.filter { !it.aiWritable }) assertTrue(d.pointer, sheet.lines().first { it.startsWith(d.pointer + "  ") }.endsWith("[read-only]"))
        assertTrue(sheet.contains("/sfx/N/filePath"))
        assertFalse("no unfinished markers", sheet.contains("TODO"))
    }
}

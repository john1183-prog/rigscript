package com.example

import com.example.data.AmplitudeSettings
import com.example.data.AnimScript
import com.example.data.AppSettings
import com.example.data.AppearanceSettings
import com.example.data.BackgroundMusicSettings
import com.example.data.ExportSettings
import com.example.data.ProjectDef
import com.example.data.ReferenceOverlay
import com.example.data.SoundEffectClip
import com.example.data.ThemeSettings
import com.example.engine.doc.DocJson
import com.example.engine.doc.DocKind
import com.example.engine.doc.DocParse
import com.example.engine.doc.DocState
import com.example.engine.doc.J
import com.example.engine.doc.ProjectDoc
import com.example.engine.doc.ReadOnly
import com.example.engine.doc.Sections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 L1.1: the document model. A state becomes a tree and text and comes back the same; a script written on its own is accepted as the
 * script section; text that is not a document changes nothing; the read-only set. Runs with the app's kotlinx codec on CI and with a
 * reflective twin in the local harness (see Fixtures.docCodec).
 */
class ProjectDocTest {
    private val codec = Fixtures.docCodec()

    private fun project(script: AnimScript = AnimScript(), name: String = "First") =
        ProjectDef(id = "p-1", projectName = name, script = script, lastModifiedMs = 1_700_000_000_000L)

    /** A state in which every section differs from its default, so a section that is not carried over shows at once. */
    private fun busy(script: AnimScript = AnimScript()) = DocState(
        project = project(script, "Busy").copy(
            audioFilePath = "/data/a.wav", audioDurationSec = 12.5f, amplitudeEnvelopePath = "/data/a.env", mouthShapeEnvelopePath = "/data/a.mouth",
            appearance = AppearanceSettings(boneColor = 0xFF112233L, characterScale = 1.25f, showHands = true, actingIntensity = "BOLD"),
            exportSettings = ExportSettings(resolution = "720p", fps = 24, renderer = "CANVAS"),
            backgroundMusic = BackgroundMusicSettings(musicFilePath = "/data/music.mp3", volume = 0.5f, loop = false),
            referenceOverlay = ReferenceOverlay(type = "text", text = "hi \"there\"", posY = 0.3f, durationSec = 4f),
            soundEffects = listOf(SoundEffectClip("whoosh", "/data/whoosh.wav", 0.8f), SoundEffectClip("ding", "/data/ding.wav")),
            transcript = "0:00 hello\n0:02 world"
        ),
        amplitude = AmplitudeSettings(talkFreqHz = 5.5f, idleFidgetEnabled = true, fidgetMaxIntervalSec = 9f),
        app = AppSettings(ThemeSettings(accent = 0xFFFF0000L, mode = "light", density = "roomy"))
    )

    /** The marker warnings are not part of the saved state (they are rebuilt by every decode), so they are not compared. */
    private fun norm(s: DocState) = s.copy(project = s.project.copy(script = s.project.script.copy(markerWarnings = emptyList())))

    private fun ok(text: String, base: DocState = busy()): DocParse.Ok {
        val r = ProjectDoc.parse(text, base, codec)
        assertTrue("expected Ok for: ${text.take(120)} but got ${(r as? DocParse.Failed)?.errors}", r is DocParse.Ok)
        return r as DocParse.Ok
    }

    private fun failed(text: String, base: DocState = busy()): DocParse.Failed {
        val r = ProjectDoc.parse(text, base, codec)
        assertTrue("expected Failed for: ${text.take(120)}", r is DocParse.Failed)
        return r as DocParse.Failed
    }

    // ------------------------------------------------------------------------------------------------ writing and reading back

    @Test
    fun everyFixtureScriptSurvivesStateToTextToState() {
        for (name in Fixtures.SCRIPT_NAMES) {
            val st = DocState(project(Fixtures.script(name)))
            for (lean in listOf(true, false)) {
                val parsed = ok(ProjectDoc.text(st, codec, lean), DocState(project(name = "other base")))
                assertEquals(DocKind.DOCUMENT, parsed.kind)
                assertEquals("$name lean=$lean", norm(st), norm(parsed.state))
            }
        }
    }

    @Test
    fun aStateWithEverySectionSetSurvivesLeanAndFullText() {
        val st = busy(Fixtures.script("04_overlays"))
        for (lean in listOf(true, false)) {
            val parsed = ok(ProjectDoc.text(st, codec, lean), DocState(project(name = "other base")))
            assertEquals("lean=$lean", norm(st), norm(parsed.state))
            assertTrue(parsed.warnings.isEmpty())
        }
    }

    @Test
    fun aStoredProjectFromBeforeTheCampaignSurvivesToo() {
        val stored = Fixtures.projectDef(Fixtures.legacyJson("project_def"))
        val st = DocState(stored)
        for (lean in listOf(true, false)) {
            val parsed = ok(ProjectDoc.text(st, codec, lean), DocState(project(name = "other base")))
            assertEquals("lean=$lean", norm(st), norm(parsed.state))
        }
    }

    @Test
    fun theTextIsStableAcrossARoundTrip() {
        val st = busy(Fixtures.script("03_camera_scene_captions"))
        val text = ProjectDoc.text(st, codec, lean = true)
        assertEquals(text, ProjectDoc.text(ok(text).state, codec, lean = true))
        val full = ProjectDoc.text(st, codec, lean = false)
        assertEquals(full, ProjectDoc.text(ok(full).state, codec, lean = false))
    }

    @Test
    fun theLeanTextIsSmallerButSaysTheSame() {
        val st = busy(Fixtures.script("06_long_dense"))
        val lean = ProjectDoc.text(st, codec, lean = true)
        val full = ProjectDoc.text(st, codec, lean = false)
        assertTrue("lean ${lean.length} full ${full.length}", lean.length < full.length)
        assertEquals(norm(ok(lean).state), norm(ok(full).state))
    }

    @Test
    fun theLeanTreeLeavesOutSectionsThatSayNothing() {
        val st = DocState(project(AnimScript()))
        assertEquals(listOf(Sections.PROJECT), ProjectDoc.tree(st, codec, lean = true).members.keys.toList())
        assertEquals(Sections.ORDER, ProjectDoc.tree(st, codec, lean = false).members.keys.toList())
        val withTranscript = DocState(project(AnimScript()).copy(transcript = "x"))
        assertEquals(listOf(Sections.PROJECT, Sections.TRANSCRIPT), ProjectDoc.tree(withTranscript, codec, lean = true).members.keys.toList())
    }

    @Test
    fun theFullTreeListsEveryField() {
        val t = ProjectDoc.tree(busy(), codec, lean = false)
        fun count(section: String) = (t[section] as J.Obj).members.size
        assertEquals(42, count(Sections.APPEARANCE))
        assertEquals(8, count(Sections.EXPORT))
        assertEquals(4, count(Sections.MUSIC))
        assertEquals(15, count(Sections.REFERENCE))
        assertEquals(21, count(Sections.AMPLITUDE))
        assertEquals(1, count(Sections.APP))
        assertEquals(3, ((t[Sections.APP] as J.Obj)["theme"] as J.Obj).members.size)
        assertEquals(7, count(Sections.PROJECT))
        assertEquals(2, (t[Sections.SFX] as J.Arr).items.size)
        assertEquals("a field that is not stored does not appear", null, (t[Sections.SCRIPT] as J.Obj)["markerWarnings"])
    }

    // ------------------------------------------------------------------------------------------------ a script on its own

    @Test
    fun aScriptWrittenOnItsOwnIsTheScriptSectionAndNothingElseChanges() {
        val base = busy()
        for (name in Fixtures.SCRIPT_NAMES) {
            val parsed = ok(Fixtures.scriptText(name), base)
            assertEquals(name, DocKind.LEGACY_SCRIPT, parsed.kind)
            assertEquals(name, Fixtures.script(name).copy(markerWarnings = emptyList()), parsed.state.project.script.copy(markerWarnings = emptyList()))
            assertEquals(name, norm(base.copy(project = base.project.copy(script = parsed.state.project.script))), norm(parsed.state))
        }
    }

    @Test
    fun anEmptyObjectIsAnEmptyScriptNotAReset() {
        val base = busy(Fixtures.script("01_minimal"))
        val parsed = ok("{}", base)
        assertEquals(DocKind.LEGACY_SCRIPT, parsed.kind)
        assertEquals(AnimScript(), parsed.state.project.script)
        assertEquals(base.project.appearance, parsed.state.project.appearance)
        assertEquals(base.project.soundEffects, parsed.state.project.soundEffects)
        assertEquals(base.amplitude, parsed.state.amplitude)
        assertEquals(DocKind.LEGACY_SCRIPT, ok("""{"version":"1.0"}""").kind)
    }

    @Test
    fun aScriptKeepsItsUnknownFieldsOutOfTheWay() {
        val parsed = ok("""{"events":[{"timeSec":0,"pose":"stand_straight"}],"someFutureField":{"x":1}}""")
        assertEquals(DocKind.LEGACY_SCRIPT, parsed.kind)
        assertEquals(1, parsed.state.project.script.events.size)
    }

    @Test
    fun anObjectThatIsNeitherADocumentNorAScriptIsRefused() {
        assertTrue(failed("""{"foo":1}""").errors[0].contains("neither a document nor a script"))
        assertTrue(failed("""{"appearence":{"boneColor":1}}""").errors[0].contains("neither a document nor a script"))
        assertTrue(failed("[1,2]").errors[0].contains("must be a JSON object"))
        assertTrue(failed("\"text\"").errors[0].contains("must be a JSON object"))
    }

    // ------------------------------------------------------------------------------------------------ a whole document

    @Test
    fun aDocumentSetsTheSectionsItNamesAndResetsTheOnesItLeavesOut() {
        val base = busy(Fixtures.script("01_minimal"))
        val parsed = ok("""{"script":{"events":[{"timeSec":1,"pose":"wave"}]},"appearance":{"boneColor":255}}""", base)
        assertEquals(DocKind.DOCUMENT, parsed.kind)
        val p = parsed.state.project
        assertEquals(1, p.script.events.size)
        assertEquals(255L, p.appearance.boneColor)
        assertEquals("other fields of a named section take their default", AppearanceSettings().characterScale, p.appearance.characterScale)
        assertEquals(ExportSettings(), p.exportSettings)
        assertEquals(BackgroundMusicSettings(), p.backgroundMusic)
        assertEquals(ReferenceOverlay(), p.referenceOverlay)
        assertEquals(emptyList<SoundEffectClip>(), p.soundEffects)
        assertEquals("", p.transcript)
        assertEquals(AmplitudeSettings(), parsed.state.amplitude)
        assertEquals(AppSettings(), parsed.state.app)
    }

    @Test
    fun theProjectSectionIsMergedNeverReset() {
        val base = busy()
        val parsed = ok("""{"project":{"name":"Renamed"}}""", base)
        val p = parsed.state.project
        assertEquals("Renamed", p.projectName)
        assertEquals(base.project.id, p.id)
        assertEquals(base.project.audioFilePath, p.audioFilePath)
        assertEquals(base.project.audioDurationSec, p.audioDurationSec, 0f)
        assertEquals(base.project.amplitudeEnvelopePath, p.amplitudeEnvelopePath)
        assertEquals(base.project.lastModifiedMs, p.lastModifiedMs)
        // a document with no project section at all keeps the whole identity
        val bare = ok("""{"script":{}}""", base)
        assertEquals(base.project.id, bare.state.project.id)
        assertEquals(base.project.projectName, bare.state.project.projectName)
        assertEquals(base.project.audioFilePath, bare.state.project.audioFilePath)
    }

    @Test
    fun keysInTheWrongPlaceOrUnknownAreIgnoredWithAWarning() {
        val parsed = ok("""{"script":{}, "events":[], "appearence":{}, "zzzzzzzz":1}""")
        assertEquals(3, parsed.warnings.size)
        assertTrue(parsed.warnings.toString(), parsed.warnings.any { it.contains("\"events\" belongs inside \"script\"") })
        assertTrue(parsed.warnings.toString(), parsed.warnings.any { it.contains("\"appearence\"") && it.contains("did you mean \"appearance\"") })
        assertTrue(parsed.warnings.toString(), parsed.warnings.any { it.contains("\"zzzzzzzz\"") && !it.contains("did you mean") })
    }

    @Test
    fun valuesThatCannotBeReadAreRefusedWithAMessageThatNamesTheSection() {
        assertTrue(failed("""{"appearance":{"boneColor":"red"}}""").errors[0].contains("appearance"))
        assertTrue(failed("""{"export":{"fps":"fast"}}""").errors[0].contains("export"))
        assertTrue(failed("""{"sfx":{"id":"x"}}""").errors[0].contains("sfx"))
        assertTrue(failed("""{"project":{"name":5}}""").errors[0].contains("project.name must be text"))
        assertTrue(failed("""{"project":[1]}""").errors[0].contains("project must be an object"))
        assertTrue(failed("""{"project":{"audioDurationSec":"long"}}""").errors[0].contains("project.audioDurationSec"))
        assertTrue(failed("""{"transcript":5}""").errors[0].contains("transcript must be text"))
        assertTrue(failed("""{"music":[]}""").errors[0].contains("music"))
    }

    @Test
    fun invalidJsonIsRefusedWithItsLineAndColumn() {
        val f = failed("{\n  \"script\": {\n    \"events\": [1,,2]\n  }\n}")
        assertEquals(3, f.line)
        assertTrue(f.errors[0].contains("not valid JSON") && f.errors[0].contains("line 3"))
        assertEquals(1, failed("").line)
    }

    // ------------------------------------------------------------------------------------------------ the read-only set

    @Test
    fun readOnlyPathsAreRecognisedWhereverTheyAreWritten() {
        assertTrue(ReadOnly.isReadOnly(listOf("project", "id")))
        assertTrue(ReadOnly.isReadOnly(listOf("project", "audioFilePath")))
        assertTrue(ReadOnly.isReadOnly(listOf("project", "lastModifiedMs")))
        assertTrue(ReadOnly.isReadOnly(listOf("music", "musicFilePath")))
        assertTrue(ReadOnly.isReadOnly(listOf("reference", "imagePath")))
        assertTrue(ReadOnly.isReadOnly(listOf("sfx", "3", "filePath")))
        assertTrue("inside a read-only value", ReadOnly.isReadOnly(listOf("project", "id", "x")))
        assertFalse(ReadOnly.isReadOnly(listOf("project", "name")))
        assertFalse(ReadOnly.isReadOnly(listOf("project")))
        assertFalse(ReadOnly.isReadOnly(listOf("sfx", "3", "volume")))
        assertFalse(ReadOnly.isReadOnly(listOf("sfx", "3")))
        assertFalse(ReadOnly.isReadOnly(listOf("music", "volume")))
        assertFalse(ReadOnly.isReadOnly(listOf("script", "events", "0", "filePath")))
    }

    private fun sfxTree(vararg clips: SoundEffectClip): J =
        ProjectDoc.encodeSection(busy().let { it.copy(project = it.project.copy(soundEffects = clips.toList())) }, Sections.SFX, codec)

    private val whoosh = SoundEffectClip("whoosh", "/data/whoosh.wav", 0.8f)
    private val ding = SoundEffectClip("ding", "/data/ding.wav")

    @Test
    fun aClipsFilePathCannotBeChangedOrIntroducedButTheClipCanGoOrMove() {
        val before = sfxTree(whoosh, ding)
        fun v(after: J) = ReadOnly.violations(Sections.SFX, before, after)
        assertTrue("same", v(sfxTree(whoosh, ding)).isEmpty())
        assertTrue("volume and id are free", v(sfxTree(whoosh.copy(volume = 0.1f, id = "swoosh"), ding)).isEmpty())
        assertTrue("a clip may be removed", v(sfxTree(ding)).isEmpty())
        assertTrue("and all of them", v(sfxTree()).isEmpty())
        assertTrue("and reordered", v(sfxTree(ding, whoosh)).isEmpty())
        val changed = v(sfxTree(whoosh.copy(filePath = "/data/other.wav"), ding))
        assertEquals(changed.toString(), 1, changed.size)
        assertTrue(changed[0], changed[0].contains("/sfx/0/filePath") && changed[0].contains("read-only"))
        val added = v(sfxTree(whoosh, ding, SoundEffectClip("new", "/data/new.wav")))
        assertEquals(added.toString(), 1, added.size)
        assertTrue(added[0], added[0].contains("/sfx/2/filePath"))
    }

    @Test
    fun theProjectIdentityAndFilePathsCannotBeChangedButTheNameCan() {
        val st = busy()
        val before = ProjectDoc.encodeSection(st, Sections.PROJECT, codec)
        fun after(f: (ProjectDef) -> ProjectDef) = ProjectDoc.encodeSection(st.copy(project = f(st.project)), Sections.PROJECT, codec)
        fun v(t: J) = ReadOnly.violations(Sections.PROJECT, before, t)
        assertTrue(v(before).isEmpty())
        assertTrue(v(after { it.copy(projectName = "New name") }).isEmpty())
        assertTrue(v(after { it.copy(id = "other") })[0].contains("/project/id"))
        assertTrue(v(after { it.copy(audioFilePath = "/x.wav") })[0].contains("/project/audioFilePath"))
        assertTrue(v(after { it.copy(audioDurationSec = 3f) })[0].contains("/project/audioDurationSec"))
        assertTrue(v(after { it.copy(amplitudeEnvelopePath = null) })[0].contains("/project/amplitudeEnvelopePath"))
        assertTrue(v(after { it.copy(lastModifiedMs = 5L) })[0].contains("/project/lastModifiedMs"))
        assertEquals("a section that has no read-only value", emptyList<String>(), ReadOnly.violations(Sections.APPEARANCE, J.EMPTY_OBJ, J.obj("boneColor" to J.num(1))))
    }

    @Test
    fun anAbsentPathEqualsANullOne() {
        val st = busy().let { it.copy(project = it.project.copy(referenceOverlay = ReferenceOverlay())) }
        val full = ProjectDoc.encodeSection(st, Sections.REFERENCE, codec) as J.Obj
        val lean = J.Obj(full.members - "imagePath")
        assertTrue(ReadOnly.violations(Sections.REFERENCE, full, lean).isEmpty())
        assertTrue(ReadOnly.violations(Sections.REFERENCE, lean, full).isEmpty())
        val set = J.Obj(full.members + ("imagePath" to J.Str("/x.png")))
        assertEquals(1, ReadOnly.violations(Sections.REFERENCE, full, set).size)
        val music = ProjectDoc.encodeSection(busy(), Sections.MUSIC, codec) as J.Obj
        val cleared = J.Obj(music.members + ("musicFilePath" to J.Null))
        assertEquals("clearing a set path is a change", 1, ReadOnly.violations(Sections.MUSIC, music, cleared).size)
    }

    @Test
    fun theTextCarriesTheReadOnlyValuesSoTheyStayVisible() {
        val text = ProjectDoc.text(busy(), codec, lean = true)
        for (needle in listOf("\"audioFilePath\": \"/data/a.wav\"", "\"musicFilePath\": \"/data/music.mp3\"", "\"filePath\": \"/data/whoosh.wav\"", "\"id\": \"p-1\"")) {
            assertTrue("missing $needle in\n$text", text.contains(needle))
        }
        assertTrue("the text is plain JSON", DocJson.parse(text) is J.Obj)
    }

    @Test
    fun theAudioSectionRoundTripsAndIsLeftOutWhenEmpty() {
        val text = """{"audio":{"recipes":[{"id":"chime","voices":[{"note":"C5","adsr":[0.01,0.2,0.5,0.3],"filter":{"hz":900.0}}]}],"music":[{"id":"bed","tracks":[{"recipe":"chime","pattern":"C4 . E4"}]}]}}"""
        val parsed = ProjectDoc.parse(text, busy(), codec) as DocParse.Ok
        val bank = parsed.state.project.audio
        assertEquals("C5", bank.recipes[0].voices[0].note)
        assertEquals("C4 . E4", bank.music[0].tracks[0].pattern)
        val again = ProjectDoc.parse(ProjectDoc.text(parsed.state, codec), busy(), codec) as DocParse.Ok
        assertEquals(bank, again.state.project.audio)
        assertFalse(ProjectDoc.tree(busy(), codec, lean = true).members.containsKey(Sections.AUDIO))
    }
}

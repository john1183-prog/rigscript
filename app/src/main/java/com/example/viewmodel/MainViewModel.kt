package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.*
import com.example.db.AppDatabase
import com.example.db.AppRepository
import com.example.db.ProjectSummary
import com.example.engine.*
import com.example.engine.doc.AiPatch
import com.example.engine.doc.HistoryView
import com.example.engine.doc.ApplyResult
import com.example.engine.doc.DocEvent
import com.example.engine.doc.DocState
import com.example.engine.doc.DocStore
import com.example.engine.doc.DocValidation
import com.example.data.KotlinxDocCodec
import com.example.engine.doc.DocTextView
import com.example.engine.doc.EditorPresenter
import com.example.engine.doc.J
import com.example.engine.doc.SettingDef
import com.example.engine.doc.GestureClock
import com.example.engine.doc.Origin
import com.example.engine.doc.Sections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val db    = AppDatabase.getInstance(app)
    val repo          = AppRepository(db)
    private val prefs = app.getSharedPreferences("rigscript_prefs", Context.MODE_PRIVATE)
    // E1: Use shared AppJson — was a private Json instance duplicated here, in AppRepository, and AppDatabase

    // ── Project list ──────────────────────────────────────────────────────────

    /**
     * E4: Lightweight summary flow for the home screen — reads only the pre-extracted
     * name/date columns, never the full projectJson blob (which can be ~200KB per
     * project after audio analysis). Previously, [projects] decoded ALL project JSON
     * just to display project names and dates on the home screen.
     */
    val projectSummaries: StateFlow<List<ProjectSummary>> = repo.observeProjectSummaries()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _navigateToProject = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val navigateToProject: SharedFlow<String> = _navigateToProject.asSharedFlow()

    // ── The live document (V3, L1.5) ──────────────────────────────────────────
    // ONE store owns the typed state: the project, the amplitude settings and the app settings. Every change goes through it
    // (I13): a control, the JSON editor, the AI patch, undo, a file import. The flows below are projections that the store's
    // listener fills (onDocEvent) and nothing else writes; a test fails when something else does.

    private val docStore = DocStore(
        DocState(ProjectDef(id = NO_PROJECT, lastModifiedMs = 0L), loadAmplitudeSettings(), loadAppSettings()),
        KotlinxDocCodec
    )

    /** True once a project is open; before that the store holds a placeholder that is never shown or saved. */
    @Volatile private var hasProject = false

    /** True while the open project has changes that are not saved yet. */
    @Volatile private var dirtyProject = false

    /** Gives the ticks of one control gesture (a slider drag) one undo step. */
    private val gestures = GestureClock()

    private val _activeProject = MutableStateFlow<ProjectDef?>(null)
    val activeProject: StateFlow<ProjectDef?> = _activeProject.asStateFlow()

    /** The JSON editor's text: the draft that the editor presenter keeps (C5). */
    private val _scriptText  = MutableStateFlow("")
    val scriptText: StateFlow<String> = _scriptText.asStateFlow()

    private val _scriptError = MutableStateFlow<String?>(null)
    val scriptError: StateFlow<String?> = _scriptError.asStateFlow()

    /** True while the document changed elsewhere (a control, the AI, undo) and the editor holds typing that was not applied. */
    private val _scriptChangedElsewhere = MutableStateFlow(false)
    val scriptChangedElsewhere: StateFlow<Boolean> = _scriptChangedElsewhere.asStateFlow()

    /** The editor's half of the two-view rule: a local draft, one apply after the pause, no echo (see EditorPresenter). */
    private val scriptTextView = DocTextView(KotlinxDocCodec, Sections.SCRIPT, { st ->
        // every field for a small script, only the non-default fields for a big one (see EditorLimits)
        EditorLimits.useLean(st.project.script.overlayLayers.size, st.project.script.events.size)
    })
    private val editor = EditorPresenter(docStore, Sections.SCRIPT, { scriptTextView.render(it) }, null, scriptTextView)

    /** The whole-document editor (V3 L2.1, C5), alive only while its view is chosen. */
    @Volatile private var documentEditor: EditorPresenter? = null
    private val activeEditor: EditorPresenter get() = documentEditor ?: editor

    /** What the JSON editor screen shows: which text (the script's or the whole document's) and that presenter's view. */
    data class EditorPane(val document: Boolean, val view: EditorPresenter.View)

    private val _editorPane = MutableStateFlow(EditorPane(false, editor.view))
    val editorPane: StateFlow<EditorPane> = _editorPane.asStateFlow()

    /** Semantic (not JSON-syntax) validation warnings — see ScriptValidator's doc comment for why this is separate from _scriptError. */
    private val _scriptWarnings = MutableStateFlow<List<String>>(emptyList())
    val scriptWarnings: StateFlow<List<String>> = _scriptWarnings.asStateFlow()

    /** WP3.5: the paste-ready repair prompt for the AI that wrote the script (warnings plus optional suggestions); empty when there is nothing to report. Read when the Copy repair prompt button is tapped, so it is not a flow. */
    @Volatile private var repairReport: ValidationReport? = null

    /** P0.5c: [includeScript] puts the script text under the prompt (up to 20 KB), so a fresh chat can answer it. */
    fun repairPromptText(includeScript: Boolean = true): String =
        repairReport?.toRepairPrompt(if (includeScript) _scriptText.value else null) ?: ""

    private fun setRepair(report: ValidationReport?) { repairReport = report }

    // ── Pose library ──────────────────────────────────────────────────────────

    val poses: StateFlow<List<PoseDef>> = repo.observePoses()
        .stateIn(viewModelScope, SharingStarted.Lazily, StickFigureRig.BUILT_IN_POSES)

    // ── Appearance presets ───────────────────────────────────────────────────

    val appearancePresets: StateFlow<List<com.example.data.AppearancePreset>> = repo.observeAppearancePresets()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // ── Global amplitude settings ─────────────────────────────────────────────

    /** The whole document state, for the registry-made controls (L2.2). */
    private val _docState = MutableStateFlow(docStore.state)

    /** The value of one setting, told only when it changes, so a control recomposes only for its own value (C4). */
    fun settingFlow(def: SettingDef): Flow<J> = _docState.map { def.valueIn(it) }.distinctUntilChanged { a, b -> com.example.engine.doc.DocJson.equal(a, b) }

    fun settingNow(def: SettingDef): J = def.valueIn(_docState.value)

    /** What a registry-made control writes. [drag] joins the ticks of one slider drag into one undo step. */
    fun setSetting(def: SettingDef, value: J, drag: Boolean = false) {
        val key = if (drag) gestures.key(def.pointer, android.os.SystemClock.elapsedRealtime()) else null
        val r = docStore.set(def.pointer, value, Origin.CONTROL, key)
        if (r is ApplyResult.Refused) android.util.Log.w("MainViewModel", "a setting was refused: ${r.errors.firstOrNull()}")
    }

    private val _amplitudeSettings = MutableStateFlow(docStore.state.amplitude)
    val amplitudeSettings: StateFlow<AmplitudeSettings> = _amplitudeSettings.asStateFlow()
    private var amplitudeSaveJob: Job? = null

    // ── App settings (V3: app-wide choices live in the document's app section) ─

    private val _appSettings = MutableStateFlow(docStore.state.app)
    val appSettings: StateFlow<AppSettings> = _appSettings.asStateFlow()
    private var appSaveJob: Job? = null

    // ── Audio state ───────────────────────────────────────────────────────────

    private val _audioFileName    = MutableStateFlow<String?>(null)
    val audioFileName: StateFlow<String?> = _audioFileName.asStateFlow()

    private val _isAnalysingAudio = MutableStateFlow(false)
    val isAnalysingAudio: StateFlow<Boolean> = _isAnalysingAudio.asStateFlow()

    // ── Export state ──────────────────────────────────────────────────────────

    private val _exportProgress = MutableStateFlow<Float?>(null)
    val exportProgress: StateFlow<Float?> = _exportProgress.asStateFlow()

    /** Estimated seconds remaining — null while progress is null (not exporting) or before enough frames have been measured. See VideoExporter.computeEtaSec. */
    private val _exportEtaSec = MutableStateFlow<Float?>(null)
    val exportEtaSec: StateFlow<Float?> = _exportEtaSec.asStateFlow()

    private val _exportedFile = MutableStateFlow<List<ExportResult>>(emptyList())
    val exportedFile: StateFlow<List<ExportResult>> = _exportedFile.asStateFlow()

    private var exportJob: Job? = null

    // ── GLES export backend (WP1.3) ───────────────────────────────────────────

    private val glesStore = GlesEligibilityStore(app)

    /**
     * What is known about the GLES backend on this device. The start-up rule has already been applied here: a
     * check marker left over from the last run means that run crashed, and GLES is out for this build.
     */
    private val _glesState = MutableStateFlow<GlesState>(glesStore.applyLaunchRule())
    val glesState: StateFlow<GlesState> = _glesState.asStateFlow()

    /** Non-null after a forced-GLES export failed: the message to show with the "Retry with Canvas" button. */
    private val _canvasRetryOffer = MutableStateFlow<String?>(null)
    val canvasRetryOffer: StateFlow<String?> = _canvasRetryOffer.asStateFlow()
    private var pendingCanvasRetry: (() -> Unit)? = null

    /** The result of the last "Re-run GLES check", shown under its button. */
    private val _glesCheckNote = MutableStateFlow<String?>(null)
    val glesCheckNote: StateFlow<String?> = _glesCheckNote.asStateFlow()

    private fun backendLabel(b: Backend): String = if (b == Backend.GLES) "GLES" else "Canvas"

    /** [project] with the renderer replaced for this one export (the stored setting is not touched). */
    private fun withRenderer(project: ProjectDef, renderer: String?): ProjectDef =
        if (renderer == null) project
        else project.copy(exportSettings = project.exportSettings.copy(renderer = renderer))

    private fun offerCanvasRetry(appContext: Context, message: String, preview: Boolean) {
        pendingCanvasRetry = {
            if (preview) exportPreview(appContext, rendererOverride = RendererSetting.CANVAS)
            else exportVideo(appContext, rendererOverride = RendererSetting.CANVAS)
        }
        _canvasRetryOffer.value = message
    }

    /** "Retry with Canvas" after a forced-GLES export failed: the same export once more on Canvas. */
    fun retryExportWithCanvas() {
        val retry = pendingCanvasRetry ?: return
        pendingCanvasRetry = null
        _canvasRetryOffer.value = null
        retry()
    }

    /**
     * "Re-run GLES check". Forgets the stored verdict and any crash marker, runs the capability probe (is there an
     * H.264 encoder for these sizes that takes a surface; a failed probe is stored as the verdict) and then the quick
     * check ([runGlesCheck]), whose result is what `Auto` follows.
     */
    fun rerunGlesCheck() {
        if (exportJob != null || diagnosticsBusy()) {
            viewModelScope.launch { _message.emit("Wait for the running export or test to finish first") }
            return
        }
        val settings = _activeProject.value?.exportSettings ?: ExportSettings()
        viewModelScope.launch {
            glesStore.reset()
            // P0.1b: the size probe is information on its own line and never stored; the verdict always comes from
            // the 360p quick check, so it does not depend on which project is open.
            val probe = withContext(Dispatchers.Default) { GlesExporter.probe(settings) }
            val label = "${settings.resolution} ${if (settings.dualAspectExport) "9:16 and 16:9" else settings.aspectRatio}"
            val sizeLine = ExportBackendPlan.sizeProbeLine(label, probe)
            _glesState.value = glesStore.state()
            _glesCheckNote.value = sizeLine + "\nRunning the GLES check (about half a minute)..."
            runGlesCheck(getApplication<Application>(), sizeLine)
        }
    }

    // ── Diagnostics (WP1.6c) ──────────────────────────────────────────────────

    private val _diagnostics = MutableStateFlow(DiagnosticsUi())
    val diagnostics: StateFlow<DiagnosticsUi> = _diagnostics.asStateFlow()
    private var diagnosticsJob: Job? = null

    /** True while a self-test or smoke test runs: a real export must not start then. */
    private fun diagnosticsBusy(): Boolean = diagnosticsJob != null

    private fun refuseWhileDiagnosing(): Boolean {
        if (!diagnosticsBusy()) return false
        viewModelScope.launch { _message.emit("Wait for the running self-test to finish first") }
        return true
    }

    /**
     * Runs one diagnostics job in the background: refused while an export runs or another diagnostics job holds
     * [DiagnosticsRunner.lock]. [work] gets a callback for the one progress line and returns what to show.
     */
    private fun launchDiagnostics(
        context: Context,
        title: String,
        maxMinutes: Long,
        work: suspend (onLine: (String) -> Unit) -> DiagnosticsRunner.Outcome
    ) {
        if (exportJob != null) {
            viewModelScope.launch { _message.emit("Wait for the running export to finish first") }
            return
        }
        // Built before the lock is taken, and fail-soft: a diagnostics job is never worth a crash (I11, I12).
        val wakeLock = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RigScript:Diagnostics")
        }.getOrNull()
        if (!DiagnosticsRunner.lock.tryLock()) return
        diagnosticsJob = viewModelScope.launch {
            runCatching { wakeLock?.acquire(maxMinutes * 60 * 1000L) }
            _diagnostics.value = DiagnosticsUi(running = true, title = title, line = "Starting")
            try {
                val outcome = work { line -> _diagnostics.value = _diagnostics.value.copy(line = line) }
                _diagnostics.value = DiagnosticsUi(title = title, summary = outcome.summary, directory = outcome.directory)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _diagnostics.value = DiagnosticsUi(title = title, summary = "$title cancelled")
                throw e
            } catch (e: Throwable) {
                _diagnostics.value = DiagnosticsUi(title = title, summary = "$title failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                diagnosticsJob = null
                DiagnosticsRunner.lock.unlock()
                runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
            }
        }
    }

    /** The full self-test (audio matrix, parity frames, report files). Takes a minute or two. */
    fun runSelfTest(context: Context) {
        val before = glesStore.state().toString()
        launchDiagnostics(context, "Self-test", maxMinutes = 15) { onLine ->
            DiagnosticsRunner.runSelfTest(context, before, onLine)
        }
    }

    /** The "GLES smoke test (3 s)": the visual fixture on GLES only. */
    fun runGlesSmoke(context: Context) {
        launchDiagnostics(context, "GLES smoke test", maxMinutes = 5) { onLine ->
            DiagnosticsRunner.runGlesSmoke(context, onLine)
        }
    }

    fun cancelDiagnostics() {
        diagnosticsJob?.cancel()
    }

    /** Set by the editor while the preview plays: the one-time GLES check does not start then (WP1.6d). */
    @Volatile private var playbackActive = false

    fun setPlaybackActive(active: Boolean) {
        playbackActive = active
    }

    /**
     * The quick GLES check (WP1.6d): stores `Eligible` or `Ineligible(reason)` for this build, which is what makes `Auto`
     * choose GLES. Shares the diagnostics lock, so it never runs together with a self-test, and a real export is refused
     * while it runs. Its result also goes to the note under "Re-run GLES check".
     */
    fun runGlesCheck(context: Context, sizeLine: String? = null) {
        val app = getApplication<Application>()
        launchDiagnostics(context, "GLES check", maxMinutes = 5) { onLine ->
            val result = DiagnosticsRunner.runQuickCheck(app, glesStore, onLine)
            _glesState.value = glesStore.state()
            _glesCheckNote.value = if (sizeLine == null) result.summary else sizeLine + "\n" + result.summary
            DiagnosticsRunner.Outcome(result.summary, null)
        }
    }

    /**
     * Runs the quick check once, in the background, shortly after launch, when this build has no verdict yet. Waits
     * until no export, no self-test and no playback is running (it looks again every 20 s for about 10 minutes, then
     * gives up until the next launch). It starts well after the start-up path, so a problem in it cannot stop the app
     * from opening (I12).
     */
    private fun scheduleBackgroundGlesCheck() {
        if (_glesState.value !is GlesState.Unknown) return
        viewModelScope.launch {
            delay(STARTUP_CHECK_DELAY_MS)
            var attempts = 0
            while (attempts < STARTUP_CHECK_ATTEMPTS && _glesState.value is GlesState.Unknown) {
                if (exportJob == null && diagnosticsJob == null && !playbackActive) {
                    // Fail-soft: a problem starting the check must never take the app down (I12).
                    runCatching { runGlesCheck(getApplication<Application>()) }
                    return@launch
                }
                attempts++
                delay(STARTUP_CHECK_RETRY_MS)
            }
        }
    }

    // ── Snackbar ──────────────────────────────────────────────────────────────

    private val _message = MutableSharedFlow<String>()
    val message: SharedFlow<String> = _message.asSharedFlow()

    // ── Debounced persistence ─────────────────────────────────────────────────

    private var saveJob:    Job?   = null
    // B7: Mutex ensures sequential writes — without it, two rapid saveActiveProject()
    // calls could both launch coroutines that write concurrently, and whichever
    // completes last wins (nondeterministic). With the mutex, the second write
    // always captures the most current project state and writes it after the first.
    private val saveMutex: Mutex  = Mutex()
    /** The pause before the editor's draft is applied (E3: the timeline compiles once the typing stops). */
    private var compileJob: Job?  = null

    fun saveActiveProject() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch { persistNow() }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            persistNow()
        }
    }

    /** Saves the document's project, then its undo history beside it (J5). Reads INSIDE the lock so the newest state is saved. */
    private suspend fun persistNow() {
        // a write that has begun completes even when a newer save cancels this job
        withContext(NonCancellable) {
            saveMutex.withLock {
                if (!hasProject) return@withLock
                val project = docStore.state.project
                dirtyProject = false
                val stamp = withContext(Dispatchers.Default) { repo.saveProject(project) }
                withContext(Dispatchers.IO) { writeHistory(project.id, stamp) }
            }
        }
    }

    // The undo history is kept with the project in one small file (no Room change). It carries the stamp of the save it belongs to;
    // a history whose stamp is not the project's is from a save that did not finish, and is not used.
    private fun historyFile(id: String): File =
        File(File(getApplication<Application>().filesDir, "doc_history").also { it.mkdirs() }, "$id.txt")

    private fun writeHistory(id: String, stamp: Long) {
        runCatching { historyFile(id).writeText("$stamp\n" + docStore.exportHistory(50)) }
    }

    private fun restoreHistory(project: ProjectDef) {
        runCatching {
            val f = historyFile(project.id)
            if (f.isFile) {
                val raw = f.readText()
                val nl = raw.indexOf('\n')
                if (nl > 0 && raw.substring(0, nl).toLongOrNull() == project.lastModifiedMs) docStore.importHistory(raw.substring(nl + 1))
            }
        }
    }

    // ── The store's listener (the one place the flows are written) ────────────

    private val projectSections = Sections.ALL - setOf(Sections.AMPLITUDE, Sections.APP)
    private val validatedSections =
        setOf(Sections.SCRIPT, Sections.PROJECT, Sections.MUSIC, Sections.SFX, Sections.AUDIO, Sections.MEDIA, Sections.TRANSCRIPT)
    private var validateJob: Job? = null

    /** The flows are projections of the document, saves follow its changes, and the validator follows what it reads. */
    private fun onDocEvent(e: DocEvent) {
        val s = e.state
        val projectChanged = e.sections.any { it in projectSections }
        _docState.value = s
        if (hasProject && (e.reset || projectChanged)) _activeProject.value = s.project
        if (e.reset || Sections.AMPLITUDE in e.sections) _amplitudeSettings.value = s.amplitude
        if (e.reset || Sections.APP in e.sections) _appSettings.value = s.app
        if (!e.reset) {
            if (hasProject && projectChanged) { dirtyProject = true; scheduleSave() }
            if (Sections.AMPLITUDE in e.sections) scheduleAmplitudeSave()
            if (Sections.APP in e.sections) scheduleAppSave()
        }
        if (hasProject && (e.reset || e.sections.any { it in validatedSections })) scheduleValidation(s)
        publishHistory()
    }

    /** What the editor shows, as the presenter reports it. */
    private fun publishEditor(v: EditorPresenter.View) {
        _scriptText.value = v.text
        _scriptError.value = v.error?.take(120)
        _scriptChangedElsewhere.value = v.changedElsewhere
        if (documentEditor == null) _editorPane.value = EditorPane(false, v)
        if (v.error != null) { _scriptWarnings.value = emptyList(); setRepair(null) }
    }

    /** The validator runs off the main thread, newest state wins (C6). */
    private fun scheduleValidation(state: DocState) {
        validateJob?.cancel()
        validateJob = viewModelScope.launch(Dispatchers.Default) {
            val report = runCatching { DocValidation.report(state) }.getOrNull()
            _scriptWarnings.value = report?.warnings?.map { it.message } ?: emptyList()
            setRepair(report)
        }
    }

    private fun publishHistory() {
        _history.value = docStore.historyView()
    }

    private fun scheduleAmplitudeSave() {
        amplitudeSaveJob?.cancel()
        amplitudeSaveJob = viewModelScope.launch {
            delay(400)
            prefs.edit().putString(PREF_AMPLITUDE, AppJson.storage.encodeToString(docStore.state.amplitude)).apply()
        }
    }

    private fun scheduleAppSave() {
        appSaveJob?.cancel()
        appSaveJob = viewModelScope.launch {
            delay(400)
            prefs.edit().putString(PREF_APP, AppJson.storage.encodeToString(docStore.state.app)).apply()
        }
    }

    // ── Project CRUD ──────────────────────────────────────────────────────────

    fun createProject(name: String = "Untitled") {
        val project = ProjectDef(
            id          = UUID.randomUUID().toString(),
            projectName = name,
            script      = AnimScript.DEMO
        )
        viewModelScope.launch {
            repo.saveProject(project)
            _navigateToProject.emit(project.id)
        }
    }

    fun loadProject(id: String) {
        viewModelScope.launch {
            // the project being left keeps what changed in its last moments (its save was only waiting for the pause)
            if (hasProject && dirtyProject) { saveJob?.cancel(); persistNow() }
            var project = repo.getProject(id) ?: return@launch
            // L4.4: before the project is open (so no import can be running), drop files nothing refers to any more
            withContext(Dispatchers.IO) { sweepMedia(project) }

            // V2: migrate a pre-envelope-file project to disk-backed storage
            // the first time it's opened after upgrading — see EnvelopeStore's
            // doc comment for why this migration exists. Done here rather
            // than in AppRepository to match the existing convention: file
            // I/O lives in the ViewModel layer (see importAudio below),
            // AppRepository stays DB-only with no filesystem/Context dependency.
            @Suppress("DEPRECATION")
            if (project.amplitudeEnvelopePath == null && project.amplitudeEnvelope.isNotEmpty()) {
                val appCtx = getApplication<Application>()
                @Suppress("DEPRECATION")
                val ampPath = withContext(Dispatchers.IO) {
                    EnvelopeStore.writeAmplitude(appCtx, project.id, project.amplitudeEnvelope.toFloatArray())
                }
                @Suppress("DEPRECATION")
                val mouthPath = withContext(Dispatchers.IO) {
                    EnvelopeStore.writeMouthShapes(appCtx, project.id, project.mouthShapeEnvelope.toIntArray())
                }
                project = project.copy(
                    amplitudeEnvelopePath  = ampPath,
                    mouthShapeEnvelopePath = mouthPath,
                    amplitudeEnvelope      = emptyList(),
                    mouthShapeEnvelope     = emptyList()
                )
                repo.saveProject(project)
            }

            compileJob?.cancel()
            if (docStore.state.project.id != project.id) clearConsole()
            hasProject = true
            dirtyProject = false
            // the store tells the flows and the editor (a reset), then the kept history comes back
            docStore.load(DocState(project, docStore.state.amplitude, docStore.state.app))
            restoreHistory(project)
            publishHistory()
            _audioFileName.value = project.audioFilePath?.let { File(it).name }
            _exportedFile.value  = emptyList()
        }
    }

    fun renameProject(newName: String) {
        updateActive { it.copy(projectName = newName) }
        saveActiveProject()
    }

    fun deleteProject(id: String) {
        viewModelScope.launch {
            // B4: Delete the on-device audio copy so storage doesn't grow indefinitely.
            // Previous behaviour silently accumulated files on every re-import.
            // V2: also delete the envelope .bin files for the same reason — these
            // now live outside the JSON blob (see EnvelopeStore), so deleting the
            // DB row alone would leak them silently.
            repo.getProject(id)?.let { proj ->
                withContext(Dispatchers.IO) {
                    proj.audioFilePath?.let { runCatching { File(it).delete() } }
                    EnvelopeStore.deletePaths(proj.amplitudeEnvelopePath, proj.mouthShapeEnvelopePath)
                    BandStore.deleteFor(getApplication<Application>(), proj.id)   // WP3.7: the analysed audio bands live beside the envelopes
                    proj.referenceOverlay.imagePath?.let { runCatching { File(it).delete() } }
                    proj.backgroundMusic.musicFilePath?.let { runCatching { File(it).delete() } }
                    proj.soundEffects.forEach { clip -> runCatching { File(clip.filePath).delete() } }
                    runCatching { mediaDir(proj.id).deleteRecursively() }
                }
            }
            repo.deleteProject(id)
            runCatching { historyFile(id).delete() }
        }
    }

    /** Every typed change to the open project: one atomic update of the store (I13), one history step, saved by the listener. */
    private fun updateActive(label: String? = null, gesture: String? = null, transform: (ProjectDef) -> ProjectDef) {
        if (!hasProject) return
        val key = gesture?.let { gestures.key(it, android.os.SystemClock.elapsedRealtime()) }
        val r = docStore.update(Origin.CONTROL, key, label) { st -> st.copy(project = transform(st.project)) }
        if (r is ApplyResult.Refused) android.util.Log.w("MainViewModel", "a change was refused: ${r.errors.firstOrNull()}")
    }

    /** Applies what the user typed so far, so a button that acts on the script acts on what the editor shows. */
    private fun flushEditor() {
        compileJob?.cancel()
        activeEditor.commit()
    }

    /**
     * Shows the whole document in the JSON editor, or the script alone again. Typing that cannot be applied is never dropped by a
     * switch: the view stays and says why.
     */
    fun setEditingDocument(on: Boolean) {
        if (on == (documentEditor != null)) return
        flushEditor()
        if (activeEditor.view.dirty) {
            notify("Fix or reload the text first: it has not been applied")
            return
        }
        if (on) {
            val text = DocTextView(KotlinxDocCodec, null)
            val presenter = EditorPresenter(docStore, null, { text.render(it) }, null, text)
            documentEditor = presenter
            presenter.setListener { v -> if (documentEditor === presenter) _editorPane.value = EditorPane(true, v) }
            _editorPane.value = EditorPane(true, presenter.view)
        } else {
            documentEditor?.close()
            documentEditor = null
            _editorPane.value = EditorPane(false, editor.view)
        }
    }

    // ── Script editing ────────────────────────────────────────────────────────

    fun onScriptTextChanged(raw: String) {
        // The text is the draft at once (the editor never lags or loses a character). After 400 ms of no typing it is applied to
        // the document as ONE change (E3: no timeline recompile mid-typing) and the validator runs on the result. Text that cannot
        // be applied changes nothing and says where it stopped (I15).
        val target = activeEditor
        target.edit(raw)
        compileJob?.cancel()
        compileJob = viewModelScope.launch {
            delay(400)
            withContext(Dispatchers.Default) { target.commit() }
        }
    }

    /** "Changed elsewhere, tap to reload": the editor takes the document's text and drops the typing that was not applied. */
    fun reloadScriptText() {
        compileJob?.cancel()
        activeEditor.reload()
    }

    /**
     * Clears the currently-displayed warnings without touching the script
     * itself. Not a permanent suppression — the next onScriptTextChanged()
     * call replaces _scriptWarnings wholesale from a fresh validation pass
     * either way, so a warning that's still actually true reappears the
     * next time the script changes. This is purely "stop taking up space
     * right now," matching how scriptWarnings already gets replaced (not
     * appended to) on every validation run.
     */
    fun dismissScriptWarnings() {
        _scriptWarnings.value = emptyList()
        setRepair(null)
    }

    // ── WP4.5: review sheet ───────────────────────────────────────────────────

    /** Renders the review sheet PNG(s) and review_prompt.txt into the cache folder; the files (empty when it could not run). */
    suspend fun buildReviewSheet(context: Context): List<java.io.File> {
        val project = _activeProject.value ?: return emptyList()
        if (exportJob != null) { _message.emit("An export is running; try the review sheet when it has finished"); return emptyList() }
        return try {
            val compiled = compileTimeline(project.script, project.appearance.figureStyle)
            com.example.engine.ReviewSheetExporter.render(context.applicationContext, project, compiled, _amplitudeSettings.value)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _message.emit("Review sheet failed: ${e.message?.take(80)}")
            emptyList()
        }
    }

    /**
     * WP5.1: writes the script's captions as an .srt into the cache folder the FileProvider shares and returns the file
     * (null, with a message, when there are no captions or the write failed). Never throws.
     */
    suspend fun buildSrt(context: Context): java.io.File? {
        val project = _activeProject.value ?: return null
        return try {
            val text = com.example.engine.SrtWriter.write(TimelineCompiler.extractCaptions(project.script))
            if (text.isEmpty()) {
                _message.emit("This script has no captions, so there is nothing to write as subtitles")
                null
            } else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val dir = java.io.File(context.applicationContext.cacheDir, "exports/captions").apply { mkdirs() }
                val safe = project.projectName.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(40).ifEmpty { "captions" }
                java.io.File(dir, "$safe.srt").also { it.writeText(text, Charsets.UTF_8) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _message.emit("Subtitles failed: ${e.message?.take(80)}")
            null
        }
    }

    // ── WP4.6: JSON patch apply with one step of undo ─────────────────────────

    private val _patchReport = MutableStateFlow<List<String>>(emptyList())
    /** Why the last patch was refused (empty when it was applied or none was tried). */
    val patchReport: StateFlow<List<String>> = _patchReport.asStateFlow()
    // ── Live console (V3, L2.3) ───────────────────────────────────────────────
    private val _history = MutableStateFlow(HistoryView.EMPTY)
    /** The steps that can be undone and redone, newest first. */
    val history: StateFlow<HistoryView> = _history.asStateFlow()

    /** What the last patch, undo, redo or jump did, or null. */
    private val _consoleStatus = MutableStateFlow<String?>(null)
    val consoleStatus: StateFlow<String?> = _consoleStatus.asStateFlow()

    private val _patchBusy = MutableStateFlow(false)
    val patchBusy: StateFlow<Boolean> = _patchBusy.asStateFlow()

    private val _patchOnlyWarnings = MutableStateFlow(false)
    /** True when the last patch was refused only because it adds validator warnings. */
    val patchOnlyWarnings: StateFlow<Boolean> = _patchOnlyWarnings.asStateFlow()

    /** The console's typed text and its switch, kept while the tab or dialog is closed. */
    var consoleDraft: String = ""
    var consoleAllowWarnings: Boolean = false

    private fun clearConsole() {
        consoleDraft = ""
        _consoleStatus.value = null
        _patchReport.value = emptyList()
        _patchOnlyWarnings.value = false
    }

    /**
     * Applies a patch (the AI's or typed in the Live console) to the document as ONE change, one undo step, while the preview keeps
     * running. It is checked on a copy first, off the main thread; [onResult] (on the main thread) says whether it was applied.
     */
    fun applyPatch(patchText: String, allowWarnings: Boolean = false, onResult: (Boolean) -> Unit = {}) {
        if (!hasProject || _patchBusy.value) return
        _patchBusy.value = true
        _consoleStatus.value = null
        _patchOnlyWarnings.value = false
        // what the user typed counts: the draft is applied first, and a draft that cannot be read stops the patch
        compileJob?.cancel()
        val target = activeEditor
        viewModelScope.launch {
            val applied = try {
                withContext(Dispatchers.Default) { applyPatchChecked(target, patchText, allowWarnings) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _patchReport.value = listOf("the patch could not be applied: ${e.message?.take(100)}")
                false
            } finally {
                _patchBusy.value = false
            }
            onResult(applied)
        }
    }

    private fun applyPatchChecked(target: EditorPresenter, patchText: String, allowWarnings: Boolean): Boolean {
        val flushed = target.commit()
        if (flushed is ApplyResult.Refused) {
            _patchReport.value = listOf("the script text in the editor cannot be read, so the patch was not applied:") + flushed.errors.take(2)
            return false
        }
        return when (val outcome = AiPatch.apply(docStore, patchText, DocValidation::warnings, strict = !allowWarnings)) {
            is AiPatch.Outcome.Refused -> {
                _patchReport.value = outcome.errors
                _patchOnlyWarnings.value = outcome.onlyWarnings
                false
            }
            is AiPatch.Outcome.Unchanged -> {
                _patchReport.value = emptyList()
                _consoleStatus.value = "The patch changed nothing"
                true
            }
            is AiPatch.Outcome.Applied -> {
                _patchReport.value = emptyList()
                _consoleStatus.value = "Patch applied: ${outcome.opCount} op(s)" +
                    if (allowWarnings && outcome.warningsAfter > 0) ", ${outcome.warningsAfter} warning(s)" else ""
                true
            }
        }
    }

    /** Takes back the last change of the document, whoever made it (one history for controls, the editor and the AI). True when done. */
    fun undoPatch(): Boolean = stepHistory(redo = false)

    /** Does the change that was taken back again. True when done. */
    fun redoPatch(): Boolean = stepHistory(redo = true)

    private fun stepHistory(redo: Boolean): Boolean =
        try {
            if (!hasProject) false else {
                flushEditor()
                val label = if (redo) docStore.redoLabel else docStore.undoLabel
                when (if (redo) docStore.redo() else docStore.undo()) {
                    is ApplyResult.Applied -> {
                        _patchReport.value = emptyList()
                        _consoleStatus.value = (if (redo) "Redone: " else "Undone: ") + (label ?: "change")
                        true
                    }
                    else -> {
                        _consoleStatus.value = if (redo) "Nothing to redo" else "Nothing to undo"
                        false
                    }
                }
            }
        } catch (e: Exception) {
            _patchReport.value = listOf("the ${if (redo) "redo" else "undo"} could not run: ${e.message?.take(100)}")
            false
        }

    /** A tap on a line of the history: undo or redo until [depth] steps are left to undo. */
    fun jumpHistory(depth: Int) {
        if (!hasProject) return
        try {
            flushEditor()
            when (val r = docStore.stepTo(depth)) {
                is ApplyResult.Refused -> _patchReport.value = r.errors
                else -> {
                    _patchReport.value = emptyList()
                    _consoleStatus.value = "${docStore.undoDepth} step(s) to undo, ${docStore.redoDepth} to redo"
                }
            }
        } catch (e: Exception) {
            _patchReport.value = listOf("the history step could not run: ${e.message?.take(100)}")
        }
    }

    // F1: Import a .json animation script from a file URI.
    fun importScript(context: Context, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val content = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText()
                } ?: run { _message.emit("Couldn't read file"); return@launch }

                // the file replaces the script: one change like any other text, and the editor shows it at once
                compileJob?.cancel()
                val result = withContext(Dispatchers.Default) {
                    docStore.applySectionText(Sections.SCRIPT, content, Origin.JSON_EDITOR, label = "import script")
                }
                if (result is ApplyResult.Refused) {
                    _message.emit("Invalid script file: ${result.errors.firstOrNull()?.take(80)}")
                    return@launch
                }
                editor.reload()
                documentEditor?.reload()
                val after = docStore.state
                val warnings = withContext(Dispatchers.Default) { DocValidation.warnings(after) }
                saveActiveProject()
                _message.emit(
                    "Script imported — ${after.project.script.events.size} events" +
                        if (warnings.isNotEmpty()) " (${warnings.size} warning${if (warnings.size > 1) "s" else ""} — see Script tab)" else ""
                )
            }.onFailure {
                _message.emit("Invalid script file: ${it.message?.take(80)}")
            }
        }
    }

    /**
     * Builds the full AI script-generation prompt for the "Copy AI Prompt"
     * button: the bundled base prompt (assets/prompt/system_prompt.txt — see
     * that directory's README.txt for why it's a deliberate duplicate of
     * PROMPT_CONSIDERATIONS.md's fenced code block, not a shared source)
     * plus a live section listing this project's ACTUAL sound-effect ids.
     * The base prompt explicitly tells the AI never to assume a fixed sound
     * effect catalog — this is what fulfills that per-project listing.
     */
    suspend fun buildPromptForClipboard(context: Context): String = withContext(Dispatchers.IO) {
        val basePrompt = runCatching {
            context.assets.open("prompt/system_prompt.txt").bufferedReader().readText()
        }.getOrElse { "" }

        val project = _activeProject.value
        basePrompt + com.example.engine.PromptPack.sfxSection(
            project?.soundEffects?.map { it.id } ?: emptyList(),
            project?.audio?.recipes?.map { it.id } ?: emptyList(),
            project?.audio?.music?.map { it.id } ?: emptyList()
        ) + com.example.engine.PromptPack.mediaSection(project?.media ?: emptyList())
    }

    /** WP4.3: the bundled dialect snippets (the .txt files in assets/prompt/dialects), sorted by file name; empty when the folder is missing. */
    fun loadDialects(context: Context): List<com.example.engine.PromptPack.Dialect> = runCatching {
        (context.assets.list("prompt/dialects") ?: emptyArray()).filter { it.endsWith(".txt") }.sorted().map { name ->
            com.example.engine.PromptPack.Dialect(
                name.removeSuffix(".txt"),
                context.assets.open("prompt/dialects/$name").bufferedReader().use { it.readText() }
            )
        }
    }.getOrElse { emptyList() }

    /** WP4.2: the prompt pack (base prompt, dialect, SFX library, suggested beats, transcript, output rules) as one text; see [com.example.engine.PromptPack]. */
    suspend fun buildPromptPack(
        context: Context,
        dialect: com.example.engine.PromptPack.Dialect?,
        includeMarkers: Boolean,
        includeTranscript: Boolean,
        appControl: Boolean
    ): String = withContext(Dispatchers.IO) {
        val project = _activeProject.value
        val basePrompt = runCatching {
            context.assets.open("prompt/system_prompt.txt").bufferedReader().readText()
        }.getOrElse { "" }
        val onsets = if (includeMarkers && project != null) {
            runCatching {
                com.example.engine.OnsetDetector.detect(
                    EnvelopeStore.readAmplitudeWithFallback(project.amplitudeEnvelopePath, project.amplitudeEnvelope),
                    com.example.engine.acting.ActingParams.MOUTH_ENV_FPS
                )
            }.getOrElse { emptyList() }
        } else emptyList()
        val cues = if (includeTranscript && project != null) com.example.engine.Transcript.parse(project.transcript).cues else emptyList()
        com.example.engine.PromptPack.build(
            basePrompt,
            project?.soundEffects?.map { it.id } ?: emptyList(),
            onsets,
            cues,
            com.example.engine.PromptPack.Options(dialect = dialect, includeMarkers = includeMarkers, includeTranscript = includeTranscript, appControl = appControl),
            if (appControl) runCatching { context.assets.open("prompt/settings_sheet.txt").bufferedReader().use { it.readText() } }.getOrElse { "" } else "",
            project?.audio?.recipes?.map { it.id } ?: emptyList(),
            project?.audio?.music?.map { it.id } ?: emptyList(),
            project?.media ?: emptyList()
        )
    }

    /** WP4.1: stores the raw transcript text with the project (an empty string clears it). */
    fun setTranscript(raw: String) {
        updateActive { it.copy(transcript = raw.take(com.example.engine.Transcript.MAX_CHARS)) }
    }

    /** Generic public entry point for a UI-triggered confirmation message that doesn't originate from a ViewModel action of its own — e.g. a clipboard copy performed by the Composable itself. */
    fun notify(text: String) {
        viewModelScope.launch { _message.emit(text) }
    }

    fun insertScriptEvent(poseId: String, atSec: Float) {
        if (!hasProject) return
        flushEditor()
        updateActive(label = "insert event") { p ->
            p.copy(script = p.script.copy(events = (p.script.events + ScriptEvent(atSec, poseId, 0.5f)).sortedBy { it.timeSec }))
        }
    }

    /**
     * A walk, turn or facing placed by hand at [atSec]: added to the event already there (within a twentieth of a second), else
     * as an event of its own that keeps the current pose.
     */
    fun insertMovement(atSec: Float, walk: WalkOrder? = null, turn: Float? = null, facing: String? = null) {
        if (!hasProject) return
        flushEditor()
        updateActive(label = if (walk != null) "walk" else "turn") { p ->
            val events = p.script.events
            val at = events.indexOfFirst { kotlin.math.abs(it.timeSec - atSec) < 0.05f }
            val next = if (at >= 0) events.mapIndexed { i, e -> if (i == at) e.copy(walk = walk, turn = turn, facing = facing) else e }
            else (events + ScriptEvent(timeSec = atSec, walk = walk, turn = turn, facing = facing)).sortedBy { it.timeSec }
            p.copy(script = p.script.copy(events = next))
        }
    }

    /**
     * Inserts a ready-made [OverlayLayer] (from one of the Script tab's
     * "Overlay" preset buttons) into the active project's script. Same
     * parse-modify-reserialize pattern as [insertScriptEvent] — the JSON
     * script text remains the one source of truth either way, this just
     * saves typing out a whole layer object by hand for the common case.
     */
    fun insertOverlayLayer(layer: com.example.data.OverlayLayer) {
        if (!hasProject) return
        flushEditor()
        updateActive(label = "insert overlay") { p ->
            p.copy(script = p.script.copy(overlayLayers = (p.script.overlayLayers + layer).sortedBy { it.startSec }))
        }
    }

    // ── Appearance / Export ───────────────────────────────────────────────────

    fun updateAppearance(appearance: AppearanceSettings) {
        updateActive(gesture = "appearance") { it.copy(appearance = appearance) }
    }

    // ── Amplitude settings ────────────────────────────────────────────────────

    fun updateAmplitudeSettings(settings: AmplitudeSettings) {
        val key = gestures.key("amplitude", android.os.SystemClock.elapsedRealtime())
        docStore.update(Origin.CONTROL, key, "amplitude") { it.copy(amplitude = settings) }
    }

    private fun loadAmplitudeSettings(): AmplitudeSettings {
        val raw = prefs.getString(PREF_AMPLITUDE, null) ?: return AmplitudeSettings()
        return runCatching { AppJson.storage.decodeFromString<AmplitudeSettings>(raw) }
            .getOrDefault(AmplitudeSettings())
    }

    private fun loadAppSettings(): AppSettings {
        val raw = prefs.getString(PREF_APP, null) ?: return AppSettings()
        return runCatching { AppJson.storage.decodeFromString<AppSettings>(raw) }
            .getOrDefault(AppSettings())
    }

    // ── Audio import ──────────────────────────────────────────────────────────

    fun importAudio(context: Context, uri: Uri) {
        viewModelScope.launch {
            _isAnalysingAudio.value = true
            val project = _activeProject.value ?: run { _isAnalysingAudio.value = false; return@launch }

            val destDir  = File(context.filesDir, "audio").also { it.mkdirs() }
            val fileName = queryFileName(context, uri) ?: "audio_${project.id}.mp3"

            // B4: Delete the previous audio file before writing the new one.
            // Without this, each new import added a 5-50MB file and never removed the old one.
            withContext(Dispatchers.IO) {
                project.audioFilePath?.let { runCatching { File(it).delete() } }
            }

            val destFile = File(destDir, "${project.id}_$fileName")
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }

            val result = AmplitudeAnalyzer.analyze(destFile.absolutePath)

            // V2: envelopes go to disk via EnvelopeStore instead of inlining
            // into the ProjectDef JSON blob — this was the #1 architectural
            // debt item from the V1->V2 handoff (a 7.5-min project was
            // previously ~150-200KB of JSON floats/ints inside one SQLite
            // column, decoded in full on every load). Delete any previous
            // envelope files first for the same reason the audio file above
            // is deleted before re-import — otherwise every re-import leaks
            // the old .bin files.
            withContext(Dispatchers.IO) {
                EnvelopeStore.deletePaths(project.amplitudeEnvelopePath, project.mouthShapeEnvelopePath)
                BandStore.deleteFor(getApplication<Application>(), project.id)   // WP3.7: the narration changed, its bands are stale
            }
            val ampPath = withContext(Dispatchers.IO) {
                EnvelopeStore.writeAmplitude(context, project.id, result.envelope)
            }
            val mouthPath = withContext(Dispatchers.IO) {
                EnvelopeStore.writeMouthShapes(context, project.id, result.mouthShapes)
            }

            updateActive {
                it.copy(
                    audioFilePath          = destFile.absolutePath,
                    audioDurationSec       = result.durationSec,
                    amplitudeEnvelopePath  = ampPath,
                    mouthShapeEnvelopePath = mouthPath
                )
            }
            _audioFileName.value = fileName
            saveActiveProject()
            _isAnalysingAudio.value = false
            _message.emit("Audio imported: $fileName (${"%.1f".format(result.durationSec)}s)")
        }
    }

    // ── Reference overlay (V2) ────────────────────────────────────────────────
    // File I/O lives here, not in AppRepository — same convention as audio
    // import above (see ProjectDef's doc comment on that boundary).

    fun importReferenceImage(context: Context, uri: Uri) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val destDir  = File(context.filesDir, "overlay_images").also { it.mkdirs() }
            val fileName = queryFileName(context, uri) ?: "overlay_${project.id}.jpg"

            // Delete the previous overlay image before writing the new one —
            // same leak-prevention reasoning as importAudio's B4 fix.
            withContext(Dispatchers.IO) {
                project.referenceOverlay.imagePath?.let { runCatching { File(it).delete() } }
            }

            val destFile = File(destDir, "${project.id}_$fileName")
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }

            updateReferenceOverlay {
                it.copy(type = ReferenceOverlay.OverlayType.IMAGE, imagePath = destFile.absolutePath)
            }
            saveActiveProject()
            _message.emit("Reference image imported: $fileName")
        }
    }

    fun removeReferenceImage(context: Context) {
        val project = _activeProject.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                project.referenceOverlay.imagePath?.let { runCatching { File(it).delete() } }
            }
            updateReferenceOverlay {
                it.copy(type = ReferenceOverlay.OverlayType.NONE, imagePath = null)
            }
            saveActiveProject()
        }
    }

    fun updateReferenceOverlay(transform: (ReferenceOverlay) -> ReferenceOverlay) {
        updateActive(gesture = "reference") { it.copy(referenceOverlay = transform(it.referenceOverlay)) }
        scheduleSave()
    }

    // ── Background music (V2) ─────────────────────────────────────────────────
    // Same file-handling boundary as audio/reference-overlay import above —
    // file I/O lives here, AppRepository stays DB-only.

    fun importBackgroundMusic(context: Context, uri: Uri) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val destDir  = File(context.filesDir, "background_music").also { it.mkdirs() }
            val fileName = queryFileName(context, uri) ?: "music_${project.id}"

            withContext(Dispatchers.IO) {
                project.backgroundMusic.musicFilePath?.let { runCatching { File(it).delete() } }
            }

            val destFile = File(destDir, "${project.id}_$fileName")
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }

            updateBackgroundMusic { it.copy(musicFilePath = destFile.absolutePath) }
            saveActiveProject()
            _message.emit("Background music imported: $fileName")
        }
    }

    fun removeBackgroundMusic(context: Context) {
        val project = _activeProject.value ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                project.backgroundMusic.musicFilePath?.let { runCatching { File(it).delete() } }
            }
            updateBackgroundMusic { it.copy(musicFilePath = null) }
            saveActiveProject()
        }
    }

    fun updateBackgroundMusic(transform: (BackgroundMusicSettings) -> BackgroundMusicSettings) {
        updateActive(gesture = "music") { it.copy(backgroundMusic = transform(it.backgroundMusic)) }
        scheduleSave()
    }

    // ── Imported pictures and sounds (V3, L4.4) ───────────────────────────────

    private val SWEEP_AGE_MS = 10 * 60 * 1000L

    private fun mediaDir(projectId: String) = File(File(getApplication<Application>().filesDir, "media"), projectId)

    /**
     * A removed item keeps its file while undo can still bring it back, so files are dropped here, when the project is
     * opened: those that neither the library nor the saved history names.
     */
    private fun sweepMedia(project: ProjectDef) {
        runCatching {
            val files = mediaDir(project.id).listFiles() ?: return
            val history = historyFile(project.id).takeIf { it.isFile }?.readText() ?: ""
            val used = project.media.mapTo(HashSet()) { File(it.filePath).name }
            // a file written a moment ago may belong to an import that has not reached the library yet
            val old = System.currentTimeMillis() - SWEEP_AGE_MS
            for (f in files) if (f.name !in used && f.name !in history && f.lastModified() < old) f.delete()
        }
    }

    /** Copies a picture or a sound into the project's own folder and lists it in the library. The original is only read. */
    fun importMedia(context: Context, uri: Uri) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val name = queryFileName(context, uri) ?: "media"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = mediaDir(project.id).also { it.mkdirs() }
                    val ext = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(5)
                    val copy = File(dir, "${System.currentTimeMillis()}" + if (ext.isEmpty()) "" else ".$ext")
                    try {
                        context.contentResolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
                        com.example.engine.MediaProbe.describe(copy, name)
                    } catch (e: Throwable) {
                        copy.delete()
                        throw e
                    }
                }
            }
            val found = result.getOrElse {
                _message.emit("\"$name\" was not imported: ${it.message ?: "it cannot be read"}")
                return@launch
            }
            if (_activeProject.value?.id != project.id) { File(found.filePath).delete(); return@launch }
            var id = ""
            updateActive(label = "import $name") {
                id = com.example.engine.doc.MediaItems.freshId(it.media, name)
                it.copy(media = it.media + found.copy(id = id))
            }
            scheduleSave()
            _message.emit("Imported as \"$id\"")
        }
    }

    /** Removes the item and every layer that places it, as one undo step. */
    fun removeMedia(id: String) {
        updateActive(label = "remove $id") { p ->
            p.copy(
                media = p.media.filterNot { it.id == id },
                script = p.script.copy(overlayLayers = p.script.overlayLayers.filterNot { it.type == "media" && it.media == id })
            )
        }
        scheduleSave()
    }

    fun placeMedia(id: String, atSec: Float) {
        updateActive(label = "place $id") { p ->
            val item = p.media.firstOrNull { it.id == id } ?: return@updateActive p
            val layer = com.example.engine.doc.MediaItems.place(p.script.overlayLayers, item, atSec)
            p.copy(script = p.script.copy(overlayLayers = p.script.overlayLayers + layer))
        }
        scheduleSave()
    }

    /** A finished drawing (L4.6): its layers, added as one undo step. */
    fun addDrawing(make: (List<com.example.data.OverlayLayer>) -> List<com.example.data.OverlayLayer>) {
        updateActive(label = "draw") { p -> p.copy(script = p.script.copy(overlayLayers = p.script.overlayLayers + make(p.script.overlayLayers))) }
        scheduleSave()
    }

    /** A drawing edit (P2: erase, move points): one change of the overlay layers, one undo step. */
    fun editDrawings(label: String, transform: (List<com.example.data.OverlayLayer>) -> List<com.example.data.OverlayLayer>) {
        updateActive(label = label) { p -> p.copy(script = p.script.copy(overlayLayers = transform(p.script.overlayLayers))) }
        scheduleSave()
    }

    /**
     * The frame the drawing screen draws over, without the layers [hide] picks (those being edited are drawn live), or null
     * when it cannot be rendered (the screen is then plain).
     */
    suspend fun drawingBackdrop(
        context: Context, aspect: String, timeSec: Float, hide: (com.example.data.OverlayLayer) -> Boolean = { false }
    ): android.graphics.Bitmap? {
        val active = _activeProject.value ?: return null
        val project = active.copy(script = active.script.copy(overlayLayers = active.script.overlayLayers.filterNot(hide)))
        return try {
            com.example.engine.ReviewSheetExporter.still(
                context.applicationContext, project, compileTimeline(project.script, project.appearance.figureStyle), _amplitudeSettings.value, aspect, timeSec
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("MainViewModel", "no drawing backdrop", e)
            null
        }
    }

    fun removeLayer(index: Int) {
        updateActive(label = "delete placement") { p ->
            p.copy(script = p.script.copy(overlayLayers = p.script.overlayLayers.filterIndexed { i, _ -> i != index }))
        }
        scheduleSave()
    }

    // ── Synthesized sounds (V3, L4.2c) ────────────────────────────────────────

    private val auditioner = com.example.engine.SynthAudition()

    /** One button of the Sounds tab: one change of the `audio` section, one undo step. */
    fun editAudio(transform: (com.example.engine.audio.SynthBank) -> com.example.engine.audio.SynthBank) {
        updateActive { it.copy(audio = transform(it.audio)) }
    }

    fun audition(id: String, music: Boolean) {
        val bank = _activeProject.value?.audio ?: return
        auditioner.play(bank, id, music)
    }

    fun stopAudition() = auditioner.stop()

    // ── Sound effect library (V2) ─────────────────────────────────────────────
    // A growable per-project list, unlike the single-slot reference overlay/
    // background music above — see SoundEffectClip's doc comment for why
    // clips are user-imported rather than drawn from a bundled catalog.

    fun importSoundEffect(context: Context, uri: Uri) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val destDir  = File(context.filesDir, "sound_effects").also { it.mkdirs() }
            val rawName  = queryFileName(context, uri) ?: "effect"
            val baseId   = rawName.substringBeforeLast('.').lowercase()
                .replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "effect" }
            val existingIds = project.soundEffects.map { it.id }.toSet()
            var id = baseId
            var suffix = 1
            while (id in existingIds) { id = "${baseId}_$suffix"; suffix++ }

            val destFile = File(destDir, "${project.id}_${id}_$rawName")
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }

            updateActive { it.copy(soundEffects = it.soundEffects + SoundEffectClip(id, destFile.absolutePath)) }
            scheduleSave()
            _message.emit("Sound effect imported as \"$id\"")
        }
    }

    fun removeSoundEffect(id: String) {
        val project = _activeProject.value ?: return
        val clip = project.soundEffects.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { File(clip.filePath).delete() } }
            updateActive { it.copy(soundEffects = it.soundEffects.filterNot { c -> c.id == id }) }
            scheduleSave()
        }
    }

    fun updateSoundEffectVolume(id: String, volume: Float) {
        updateActive(gesture = "sfx:$id") { proj ->
            proj.copy(soundEffects = proj.soundEffects.map {
                if (it.id == id) it.copy(volume = volume) else it
            })
        }
        scheduleSave()
    }

    /** Renames a clip's reference id — the id scripts use in [ScriptEvent.soundEffect]. No-ops if [newId] is blank or already taken by another clip. */
    fun renameSoundEffect(oldId: String, newId: String) {
        val sanitized = newId.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
        if (sanitized.isBlank()) return
        val project = _activeProject.value ?: return
        if (sanitized != oldId && project.soundEffects.any { it.id == sanitized }) return
        updateActive { proj ->
            proj.copy(soundEffects = proj.soundEffects.map {
                if (it.id == oldId) it.copy(id = sanitized) else it
            })
        }
        scheduleSave()
    }

    private fun queryFileName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            cursor.moveToFirst()
            if (idx >= 0) cursor.getString(idx) else null
        }
    }

    // ── Pose library ──────────────────────────────────────────────────────────

    fun savePose(pose: PoseDef) {
        viewModelScope.launch { repo.savePose(pose); _message.emit("Pose '${pose.name}' saved") }
    }

    fun deleteCustomPose(id: String) {
        viewModelScope.launch { repo.deleteCustomPose(id); _message.emit("Pose deleted") }
    }

    // ── Appearance presets ───────────────────────────────────────────────────

    /** Saves the ACTIVE project's current appearance as a new named, reusable preset. */
    fun saveCurrentAppearanceAsPreset(name: String) {
        val appearance = _activeProject.value?.appearance ?: return
        val preset = com.example.data.AppearancePreset(
            id = java.util.UUID.randomUUID().toString(),
            name = name.ifBlank { "Untitled preset" },
            createdAtMs = System.currentTimeMillis(),
            appearance = appearance
        )
        viewModelScope.launch { repo.saveAppearancePreset(preset); _message.emit("Preset '${preset.name}' saved") }
    }

    /** Applies a saved preset's appearance to the ACTIVE project — same update path as any other appearance edit. */
    fun applyAppearancePreset(preset: com.example.data.AppearancePreset) {
        // A preset is a look; the acting intensity is a motion setting of the project, so a preset keeps the project's own.
        updateActive { it.copy(appearance = preset.appearance.copy(actingIntensity = it.appearance.actingIntensity, figureStyle = it.appearance.figureStyle)) }
        saveActiveProject()
        viewModelScope.launch { _message.emit("Applied '${preset.name}'") }
    }

    fun deleteAppearancePreset(id: String) {
        viewModelScope.launch { repo.deleteAppearancePreset(id); _message.emit("Preset deleted") }
    }

    // ── Timeline compilation ──────────────────────────────────────────────────

    suspend fun compileTimeline(script: AnimScript, figureStyle: String?): List<BakedKeyframe> =
        withContext(Dispatchers.Default) {
            TimelineCompiler.compile(script, NaturalPoses.resolver(FigureStyle.parse(figureStyle)) { poseId ->
                poses.value.find { it.id == poseId } ?: StickFigureRig.BUILT_IN_POSE_INDEX[poseId]
            })
        }

    // ── Export ────────────────────────────────────────────────────────────────

    /**
     * Warns once via [_message] if the device reaches
     * [PowerManager.THERMAL_STATUS_SEVERE] or worse while the caller's
     * export job is running, re-arming if it cools back down and
     * escalates again later. Deliberately no auto-cancel — the person
     * decides whether to cancel, this just makes sure they know in time to.
     *
     * API 29+; below that this simply returns null and does nothing, same
     * as the rest of the export path has no finer-grained mitigation on
     * older devices.
     *
     * Returns an infinite-loop child [Job] the caller MUST cancel in its
     * own `finally` block (same pattern as the wake lock release right
     * next to it) — it won't stop on its own, and per structured
     * concurrency the enclosing coroutine can't complete until it does.
     */
    private fun CoroutineScope.watchThermalStatus(pm: PowerManager): Job? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return launch {
            var warned = false
            while (isActive) {
                val severe = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
                if (severe && !warned) {
                    _message.emit("Device is heating up — export may slow down or need to be cancelled.")
                    warned = true
                } else if (!severe) {
                    warned = false
                }
                delay(5000)
            }
        }
    }

    /**
     * Exports the active project. The backend (Canvas or GLES) follows the project's renderer setting; see
     * [ExportRouter]. [rendererOverride] replaces the setting for this one export only ("Retry with Canvas").
     */
    fun exportVideo(context: Context, rendererOverride: String? = null) {
        val project = _activeProject.value ?: return
        if (refuseWhileDiagnosing()) return
        val exportProject = withRenderer(project, rendererOverride)
        val pm       = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RigScript:Export")
        exportJob = viewModelScope.launch {
            wakeLock.acquire(3 * 60 * 60 * 1000L)
            val thermalWatcher = watchThermalStatus(pm)
            _exportProgress.value = 0f
            _exportEtaSec.value   = null
            _exportedFile.value   = emptyList()
            _canvasRetryOffer.value = null
            pendingCanvasRetry = null
            try {
                val compiled = compileTimeline(project.script, project.appearance.figureStyle)
                val outcome = ExportRouter.export(
                    context           = context,
                    project           = exportProject,
                    keyframes         = compiled,
                    amplitudeSettings = _amplitudeSettings.value,
                    store             = glesStore,
                    onProgress        = { progress, eta -> _exportProgress.value = progress; _exportEtaSec.value = eta },
                    retryNote         = if (rendererOverride == RendererSetting.CANVAS) "user retry with Canvas after a failed GLES export" else null
                )
                _glesState.value = glesStore.state()
                val results = outcome.results
                _exportedFile.value = results
                val via = backendLabel(outcome.backend)
                _message.emit(
                    if (results.size > 1) "Export complete ($via): ${results.size} files (${results.joinToString { it.aspectLabel }})"
                    else "Export complete ($via): ${results.first().location}"
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                _message.emit("Export cancelled")
                throw e
            } catch (e: ExportRouter.GlesFailure) {
                _glesState.value = glesStore.state()
                _message.emit(e.decision.message)
                if (e.decision.offerRetryWithCanvas) offerCanvasRetry(context.applicationContext, e.decision.message, preview = false)
            } catch (e: Exception) {
                _message.emit("Export failed: ${e.message}")
            } finally {
                thermalWatcher?.cancel()
                _exportProgress.value = null
                _exportEtaSec.value   = null
                exportJob = null
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        exportJob = null
        _exportProgress.value = null
        _exportEtaSec.value   = null
    }

    /**
     * Quick low-res sanity-check render before committing to a full export —
     * the "on the horizon" queue item this implements. Deliberately reuses
     * [exportVideo]'s exact pipeline ([VideoExporter.export] itself, not a
     * parallel simplified path) against a preview-tuned [ProjectDef] copy:
     * 360p, a low bitrate, fps capped at 24, and dual-aspect forced off
     * (a preview only needs to match ONE aspect ratio — whichever is
     * currently selected — not produce both).
     *
     * Sharing [exportJob]/[_exportProgress]/[_exportEtaSec] with [exportVideo]
     * is deliberate, not an oversight: it means a preview and a real export
     * can never run concurrently (starting one while the other is active is
     * simply not possible, since both check/set the same job reference), and
     * [cancelExport] already correctly cancels whichever of the two is
     * actually running without needing its own separate cancel path.
     *
     * Audio (verbatim narration copy, or the background-music/sound-effect
     * mix) is NOT specially fast-pathed for preview — it's the same audio
     * work either way, since [AudioMixer]'s cost is bounded by audio
     * duration, not video resolution/fps. A project with background music
     * configured won't see as dramatic a preview speedup as one without;
     * that's an accepted tradeoff for reusing one correct audio pipeline
     * rather than building a second, faster-but-approximate one.
     */
    fun exportPreview(context: Context, rendererOverride: String? = null) {
        val project = _activeProject.value ?: return
        if (exportJob != null) return   // a preview or a real export is already running
        if (refuseWhileDiagnosing()) return
        val pm       = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RigScript:PreviewExport")
        val previewProject = project.copy(
            projectName = project.projectName + "_PREVIEW",
            exportSettings = project.exportSettings.copy(
                resolution = "360p",
                bitrateMbps = 2,
                fps = minOf(project.exportSettings.fps, 24),
                dualAspectExport = false,
                renderer = rendererOverride ?: project.exportSettings.renderer
            )
        )
        exportJob = viewModelScope.launch {
            wakeLock.acquire(30 * 60 * 1000L)   // 30 min ceiling — a preview should never legitimately take that long
            val thermalWatcher = watchThermalStatus(pm)
            _exportProgress.value = 0f
            _exportEtaSec.value   = null
            _exportedFile.value   = emptyList()
            _canvasRetryOffer.value = null
            pendingCanvasRetry = null
            try {
                val compiled = compileTimeline(project.script, project.appearance.figureStyle)
                val outcome = ExportRouter.export(
                    context           = context,
                    project           = previewProject,
                    keyframes         = compiled,
                    amplitudeSettings = _amplitudeSettings.value,
                    store             = glesStore,
                    onProgress        = { progress, eta -> _exportProgress.value = progress; _exportEtaSec.value = eta },
                    retryNote         = if (rendererOverride == RendererSetting.CANVAS) "user retry with Canvas after a failed GLES export" else null
                )
                _glesState.value = glesStore.state()
                _exportedFile.value = outcome.results.map { it.copy(aspectLabel = "Preview (360p)") }
                _message.emit("Preview render complete (${backendLabel(outcome.backend)})")
            } catch (e: kotlinx.coroutines.CancellationException) {
                _message.emit("Preview cancelled")
                throw e
            } catch (e: ExportRouter.GlesFailure) {
                _glesState.value = glesStore.state()
                _message.emit(e.decision.message)
                if (e.decision.offerRetryWithCanvas) offerCanvasRetry(context.applicationContext, e.decision.message, preview = true)
            } catch (e: Exception) {
                _message.emit("Preview failed: ${e.message}")
            } finally {
                thermalWatcher?.cancel()
                _exportProgress.value = null
                _exportEtaSec.value   = null
                exportJob = null
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    /**
     * GLES export rewrite diagnostic (V2_DECISIONS.md). Renders the GLES
     * path — bones/head/joints, mouth/eyes/eyebrows, background/scene
     * shapes/atmosphere, `type == "shape"` overlays with glow, and camera
     * zoom/pan/shake — sourcing project/keyframes the same way
     * [exportVideo] does so this is testing the real pose-resolution
     * pipeline, not a synthetic stand-in. Still no captions or
     * text/figure overlays (see V2_DECISIONS.md's Deferred section), so
     * it's not yet a full preview of a real export. Not part of the real
     * export pipeline. Remove this and its UI triggers once a later phase
     * makes GLES the real export path.
     *
     * Two modes, both through this one function:
     *  - [stressTest] false (default): the original fast ~3s quick-check,
     *    for iterating on a single new feature without waiting.
     *  - [stressTest] true: renders the ACTIVE project's real full length
     *    (`max(scriptEnd, audioDurationSec) + 1s`, same formula [export]
     *    itself uses), a genuine stress run against real content rather
     *    than a synthetic duration. Confirmed on-device: a 26s
     *    multi-feature clip and a 54s poses+camera-only clip both
     *    rendered at ~1x realtime with no slowdown. Still worth a real
     *    multi-minute (8min-equivalent) run before calling GLES export
     *    thermally/memory proven — this only exercises whatever length
     *    the currently-active project happens to be.
     *
     * Includes the same [watchThermalStatus] [exportVideo]/[exportPreview]
     * use, progress/ETA reporting (bound to the same [_exportProgress]/
     * [_exportEtaSec] UI those functions use), and a wake-lock ceiling
     * that scales with the actual requested duration instead of a flat
     * constant — a flat one made sense back when this only ever ran a
     * few seconds, not once duration can be a real project's length.
     */
    fun exportGlesSmokeTest(context: Context, stressTest: Boolean = false) {
        if (exportJob != null) return   // a preview or a real export is already running
        if (refuseWhileDiagnosing()) return
        val project = _activeProject.value ?: return
        val pm       = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RigScript:GlesSmokeTest")
        exportJob = viewModelScope.launch {
            val compiled = compileTimeline(project.script, project.appearance.figureStyle)
            // Same formula export() itself uses for its own totalSec, so a
            // stress run tests the project's actual real length, not a
            // guess. Plain mode keeps the original 3f quick-check value.
            val durationSec = if (stressTest) {
                val scriptEnd = compiled.lastOrNull()?.let { it.timeSec + it.duration } ?: 0f
                maxOf(scriptEnd, project.audioDurationSec) + 1f
            } else {
                3f
            }

            // Floor matches the original flat 2-min ceiling (so plain mode
            // is unchanged); cap matches exportVideo's own 3hr ceiling;
            // 1.5x leaves slack over a naive 1:1 time estimate without
            // holding the lock needlessly long.
            val wakeLockCeilingMs = (durationSec * 1.5f * 1000L).toLong()
                .coerceIn(2 * 60 * 1000L, 3 * 60 * 60 * 1000L)
            wakeLock.acquire(wakeLockCeilingMs)
            val thermalWatcher = watchThermalStatus(pm)
            _exportProgress.value = 0f
            _exportEtaSec.value   = null
            _exportedFile.value   = emptyList()
            try {
                val result = VideoExporter.exportGlesSmokeTest(
                    context           = context,
                    project           = project,
                    keyframes         = compiled,
                    amplitudeSettings = _amplitudeSettings.value,
                    durationSec       = durationSec,
                    onProgress        = { progress, eta ->
                        _exportProgress.value = progress
                        _exportEtaSec.value   = eta
                    }
                )
                result.onSuccess {
                    _exportedFile.value = listOf(it)
                    _message.emit("GLES figure test complete (${"%.0f".format(durationSec)}s): ${it.location}")
                }.onFailure { e ->
                    _message.emit("GLES figure test failed (this is diagnostic info, not a real export problem): ${e.message}")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _message.emit("GLES figure test cancelled")
                throw e
            } finally {
                thermalWatcher?.cancel()
                _exportProgress.value = null
                _exportEtaSec.value   = null
                exportJob = null
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    init {
        // Last in the class so every property it reads is initialised (WP1.6d).
        docStore.addListener { onDocEvent(it) }
        editor.setListener { publishEditor(it) }
        scheduleBackgroundGlesCheck()
    }

    companion object {
        private const val PREF_AMPLITUDE = "amplitude_settings_json"
        private const val PREF_APP = "app_settings_json"
        private const val NO_PROJECT = "no-project"
        private const val STARTUP_CHECK_DELAY_MS = 10_000L
        private const val STARTUP_CHECK_RETRY_MS = 20_000L
        private const val STARTUP_CHECK_ATTEMPTS = 30
    }
}

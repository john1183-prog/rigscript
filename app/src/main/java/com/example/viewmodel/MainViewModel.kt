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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private val json  get() = AppJson.pretty   // pretty only for the script editor display

    /** The editor text for [script]: every field for a small script, only the non-default fields for a big one (see [EditorLimits]). */
    private fun editorText(script: AnimScript): String =
        if (EditorLimits.useLean(script.overlayLayers.size, script.events.size)) AppJson.lean.encodeToString(script)
        else json.encodeToString(script)

    // ── Project list ──────────────────────────────────────────────────────────

    /**
     * E4: Lightweight summary flow for the home screen — reads only the pre-extracted
     * name/date columns, never the full projectJson blob (which can be ~200KB per
     * project after audio analysis). Previously, [projects] decoded ALL project JSON
     * just to display project names and dates on the home screen.
     */
    val projectSummaries: StateFlow<List<ProjectSummary>> = repo.observeProjectSummaries()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /** Full project list — only needed internally (e.g. initial load). Prefer [projectSummaries] for UI. */
    val projects: StateFlow<List<ProjectDef>> = repo.observeProjects()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _navigateToProject = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val navigateToProject: SharedFlow<String> = _navigateToProject.asSharedFlow()

    // ── Active project ────────────────────────────────────────────────────────

    private val _activeProject = MutableStateFlow<ProjectDef?>(null)
    val activeProject: StateFlow<ProjectDef?> = _activeProject.asStateFlow()

    private val _scriptText  = MutableStateFlow("")
    val scriptText: StateFlow<String> = _scriptText.asStateFlow()

    private val _scriptError = MutableStateFlow<String?>(null)
    val scriptError: StateFlow<String?> = _scriptError.asStateFlow()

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

    private val _amplitudeSettings = MutableStateFlow(loadAmplitudeSettings())
    val amplitudeSettings: StateFlow<AmplitudeSettings> = _amplitudeSettings.asStateFlow()
    private var amplitudeSaveJob: Job? = null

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
    private var compileJob: Job?  = null

    fun saveActiveProject() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            saveMutex.withLock {
                // Read INSIDE the lock so we always save the most current state,
                // not the state captured when this coroutine was launched.
                _activeProject.value?.let { repo.saveProject(it) }
            }
        }
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            saveMutex.withLock { _activeProject.value?.let { repo.saveProject(it) } }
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
            var project = repo.getProject(id) ?: return@launch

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

            _activeProject.value = project
            _scriptText.value    = editorText(project.script)
            _scriptError.value   = null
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
                }
            }
            repo.deleteProject(id)
        }
    }

    private fun updateActive(transform: (ProjectDef) -> ProjectDef) {
        _activeProject.update { it?.let(transform) }
    }

    // ── Script editing ────────────────────────────────────────────────────────

    fun onScriptTextChanged(raw: String) {
        _scriptText.value = raw
        runCatching {
            val parsed = ScriptText.decode(json, raw)
            _scriptError.value = null
            val soundEffectIds = _activeProject.value?.soundEffects?.map { it.id }?.toSet() ?: emptySet()
            val report = ScriptValidator.report(
                parsed, soundEffectIds,
                _activeProject.value?.let { it.audioFilePath != null },
                _activeProject.value?.let { it.backgroundMusic.musicFilePath != null },
                _activeProject.value?.transcript ?: "")
            setRepair(report)
            _scriptWarnings.value = report.warnings.map { it.message }
            // E3: Debounce the updateActive call — previously it fired immediately
            // on every keystroke, triggering a timeline recompile and a playhead
            // reset mid-typing. Now the compile only runs after 400ms of no typing,
            // matching the save debounce cadence.
            compileJob?.cancel()
            compileJob = viewModelScope.launch {
                delay(400)
                updateActive { it.copy(script = parsed) }
            }
        }.onFailure {
            _scriptError.value = it.message?.take(120)
            _scriptWarnings.value = emptyList()
            setRepair(null)
        }
        scheduleSave()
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
            val compiled = compileTimeline(project.script)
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
    private val _canUndoPatch = MutableStateFlow(false)
    val canUndoPatch: StateFlow<Boolean> = _canUndoPatch.asStateFlow()

    private fun patchUndo(context: Context) =
        com.example.engine.PatchUndo(com.example.engine.FilePatchUndoStore(java.io.File(context.filesDir, "patch_undo")))

    fun refreshPatchUndo(context: Context) {
        val id = _activeProject.value?.id
        _canUndoPatch.value = id != null && runCatching { patchUndo(context).has(id) }.getOrDefault(false)
    }

    /** Puts [parsed] in the project at once (the import path without the file read), refreshes the warnings and saves. */
    private fun setScriptNow(parsed: AnimScript) {
        compileJob?.cancel(); saveJob?.cancel()
        updateActive { it.copy(script = parsed) }
        _scriptText.value  = editorText(parsed)
        _scriptError.value = null
        val soundEffectIds = _activeProject.value?.soundEffects?.map { it.id }?.toSet() ?: emptySet()
        val report = ScriptValidator.report(
            parsed, soundEffectIds,
            _activeProject.value?.let { it.audioFilePath != null },
            _activeProject.value?.let { it.backgroundMusic.musicFilePath != null },
            _activeProject.value?.transcript ?: "")
        setRepair(report)
        _scriptWarnings.value = report.warnings.map { it.message }
        saveActiveProject()
    }

    /** Applies the AI's patch to a copy, checks it, and only then to the project (the previous text is kept for [undoPatch]). True when applied. */
    fun applyPatch(context: Context, patchText: String): Boolean =
        try {
            applyPatchChecked(context, patchText)
        } catch (e: Exception) {
            _patchReport.value = listOf("the patch could not be applied: ${e.message?.take(100)}")
            false
        }

    private fun applyPatchChecked(context: Context, patchText: String): Boolean {
        val project = _activeProject.value ?: return false
        val soundEffectIds = project.soundEffects.map { it.id }.toSet()
        val outcome = com.example.engine.ScriptPatch.apply(
            _scriptText.value, patchText,
            decode = { ScriptText.decode(AppJson.storage, it) },
            warnings = { s ->
                ScriptValidator.report(s, soundEffectIds, project.audioFilePath != null, project.backgroundMusic.musicFilePath != null)
                    .warnings.map { it.message }
            })
        return when (outcome) {
            is com.example.engine.ScriptPatch.Outcome.Refused -> {
                _patchReport.value = outcome.errors
                false
            }
            is com.example.engine.ScriptPatch.Outcome.Applied -> {
                val decoded = ScriptText.decode(AppJson.storage, outcome.text)
                val sorted = decoded.copy(
                    events = decoded.events.sortedBy { it.timeSec },
                    overlayLayers = decoded.overlayLayers.sortedBy { it.startSec })
                patchUndo(context).push(project.id, _scriptText.value)
                setScriptNow(sorted)
                _patchReport.value = emptyList()
                _canUndoPatch.value = true
                viewModelScope.launch { _message.emit("Patch applied: ${outcome.opCount} op(s). Undo is in the Patch dialog.") }
                true
            }
        }
    }

    /** Restores the script text from before the last applied patch (one level). True when something was restored. */
    fun undoPatch(context: Context): Boolean =
        try {
            undoPatchChecked(context)
        } catch (e: Exception) {
            _patchReport.value = listOf("the undo could not run: ${e.message?.take(100)}")
            false
        }

    private fun undoPatchChecked(context: Context): Boolean {
        val project = _activeProject.value ?: return false
        val undo = patchUndo(context)
        val previous = undo.pop(project.id) ?: return false
        return runCatching { setScriptNow(ScriptText.decode(AppJson.storage, previous)) }
            .onSuccess {
                _patchReport.value = emptyList()
                _canUndoPatch.value = false
                viewModelScope.launch { _message.emit("Patch undone") }
            }
            .onFailure { viewModelScope.launch { _message.emit("Could not restore the previous script: ${it.message?.take(80)}") } }
            .isSuccess
    }

    // F1: Import a .json animation script from a file URI.
    fun importScript(context: Context, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val content = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText()
                } ?: run { _message.emit("Couldn't read file"); return@launch }

                val parsed = ScriptText.decode(AppJson.storage, content)
                // Cancel any pending compile/save and apply immediately
                compileJob?.cancel(); saveJob?.cancel()
                updateActive { it.copy(script = parsed) }
                _scriptText.value  = editorText(parsed)
                _scriptError.value = null
                val soundEffectIds = _activeProject.value?.soundEffects?.map { it.id }?.toSet() ?: emptySet()
                val report = ScriptValidator.report(
                    parsed, soundEffectIds,
                    _activeProject.value?.let { it.audioFilePath != null },
                    _activeProject.value?.let { it.backgroundMusic.musicFilePath != null },
                    _activeProject.value?.transcript ?: "")
                setRepair(report)
                val warnings = report.warnings.map { it.message }
                _scriptWarnings.value = warnings
                saveActiveProject()
                _message.emit(
                    "Script imported — ${parsed.events.size} events" +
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

        val soundEffects = _activeProject.value?.soundEffects ?: emptyList()
        val sfxSection = if (soundEffects.isEmpty()) {
            "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY: none imported yet — do not use the soundEffect field."
        } else {
            "\n\nTHIS PROJECT'S SOUND EFFECT LIBRARY (only these ids are valid for soundEffect): " +
                soundEffects.joinToString { it.id }
        }

        basePrompt + sfxSection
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
        includeTranscript: Boolean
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
            com.example.engine.PromptPack.Options(dialect = dialect, includeMarkers = includeMarkers, includeTranscript = includeTranscript)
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
        val project = _activeProject.value ?: return
        val newScript = project.script.copy(
            events = (project.script.events + ScriptEvent(atSec, poseId, 0.5f))
                .sortedBy { it.timeSec }
        )
        compileJob?.cancel()
        updateActive { it.copy(script = newScript) }
        _scriptText.value  = editorText(newScript)
        _scriptError.value = null
        saveActiveProject()
    }

    /**
     * Inserts a ready-made [OverlayLayer] (from one of the Script tab's
     * "Overlay" preset buttons) into the active project's script. Same
     * parse-modify-reserialize pattern as [insertScriptEvent] — the JSON
     * script text remains the one source of truth either way, this just
     * saves typing out a whole layer object by hand for the common case.
     */
    fun insertOverlayLayer(layer: com.example.data.OverlayLayer) {
        val project = _activeProject.value ?: return
        val newScript = project.script.copy(
            overlayLayers = (project.script.overlayLayers + layer)
                .sortedBy { it.startSec }
        )
        compileJob?.cancel()
        updateActive { it.copy(script = newScript) }
        _scriptText.value  = editorText(newScript)
        _scriptError.value = null
        saveActiveProject()
    }

    // ── Appearance / Export ───────────────────────────────────────────────────

    fun updateAppearance(appearance: AppearanceSettings) {
        updateActive { it.copy(appearance = appearance) }
        scheduleSave()
    }

    fun updateExportSettings(settings: ExportSettings) {
        updateActive { it.copy(exportSettings = settings) }
        scheduleSave()
    }

    // ── Amplitude settings ────────────────────────────────────────────────────

    fun updateAmplitudeSettings(settings: AmplitudeSettings) {
        _amplitudeSettings.value = settings
        amplitudeSaveJob?.cancel()
        amplitudeSaveJob = viewModelScope.launch {
            delay(400)
            prefs.edit().putString(PREF_AMPLITUDE, AppJson.storage.encodeToString(settings)).apply()
        }
    }

    private fun loadAmplitudeSettings(): AmplitudeSettings {
        val raw = prefs.getString(PREF_AMPLITUDE, null) ?: return AmplitudeSettings()
        return runCatching { AppJson.storage.decodeFromString<AmplitudeSettings>(raw) }
            .getOrDefault(AmplitudeSettings())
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
        updateActive { it.copy(referenceOverlay = transform(it.referenceOverlay)) }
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
        updateActive { it.copy(backgroundMusic = transform(it.backgroundMusic)) }
        scheduleSave()
    }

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

    /**
     * Copies a bundled built-in clip (see [BuiltInSoundEffect]) from APK
     * assets into the active project's own sound-effect directory, then adds
     * it exactly like [importSoundEffect] would — same de-duplication, same
     * resulting [SoundEffectClip]. This is a one-time copy, not a reference
     * back into assets: once added, the clip behaves identically to a
     * user-imported one everywhere else in the app.
     */
    private suspend fun copyBuiltInSoundEffect(
        context: Context, builtIn: BuiltInSoundEffect, existingIds: Set<String>
    ): SoundEffectClip? {
        val project = _activeProject.value ?: return null
        val destDir = File(context.filesDir, "sound_effects").also { it.mkdirs() }
        var id = builtIn.id
        var suffix = 1
        while (id in existingIds) { id = "${builtIn.id}_$suffix"; suffix++ }

        val destFile = File(destDir, "${project.id}_${id}.wav")
        val copyOk = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(builtIn.assetPath).use { input ->
                    destFile.outputStream().use { output -> input.copyTo(output) }
                }
            }.isSuccess
        }
        return if (copyOk) SoundEffectClip(id, destFile.absolutePath) else null
    }

    fun importBuiltInSoundEffect(context: Context, builtIn: BuiltInSoundEffect) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val existingIds = project.soundEffects.map { it.id }.toSet()
            val clip = copyBuiltInSoundEffect(context, builtIn, existingIds)
            if (clip == null) { _message.emit("Couldn't load \"${builtIn.label}\""); return@launch }

            updateActive { it.copy(soundEffects = it.soundEffects + clip) }
            scheduleSave()
            _message.emit("Added \"${builtIn.label}\" as \"${clip.id}\"")
        }
    }

    /**
     * Adds every starter-library sound not already present (matched on the
     * built-in's own id, not a suffixed variant) in one batch — one project
     * update and one summary message, not N of each. Safe to tap more than
     * once: already-added sounds are skipped rather than duplicated, so a
     * second tap after adding a few individually (or after a prior Add All)
     * only adds whatever's still missing.
     */
    fun addAllBuiltInSoundEffects(context: Context) {
        viewModelScope.launch {
            val project = _activeProject.value ?: return@launch
            val existingIds = project.soundEffects.map { it.id }.toMutableSet()
            val toAdd = BuiltInSoundEffects.ALL.filter { it.id !in existingIds }
            if (toAdd.isEmpty()) { _message.emit("All starter sounds are already added"); return@launch }

            val newClips = mutableListOf<SoundEffectClip>()
            for (builtIn in toAdd) {
                val clip = copyBuiltInSoundEffect(context, builtIn, existingIds) ?: continue
                existingIds += clip.id
                newClips += clip
            }
            if (newClips.isEmpty()) { _message.emit("Couldn't load the starter sounds"); return@launch }

            updateActive { it.copy(soundEffects = it.soundEffects + newClips) }
            scheduleSave()
            _message.emit("Added ${newClips.size} starter sound${if (newClips.size == 1) "" else "s"}")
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
        updateActive { proj ->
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
        updateActive { it.copy(appearance = preset.appearance.copy(actingIntensity = it.appearance.actingIntensity)) }
        saveActiveProject()
        viewModelScope.launch { _message.emit("Applied '${preset.name}'") }
    }

    fun deleteAppearancePreset(id: String) {
        viewModelScope.launch { repo.deleteAppearancePreset(id); _message.emit("Preset deleted") }
    }

    // ── Timeline compilation ──────────────────────────────────────────────────

    suspend fun compileTimeline(script: AnimScript): List<BakedKeyframe> =
        withContext(Dispatchers.Default) {
            TimelineCompiler.compile(script) { poseId ->
                poses.value.find { it.id == poseId } ?: StickFigureRig.BUILT_IN_POSE_INDEX[poseId]
            }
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
                val compiled = compileTimeline(project.script)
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
                val compiled = compileTimeline(project.script)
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
            val compiled = compileTimeline(project.script)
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
        scheduleBackgroundGlesCheck()
    }

    companion object {
        private const val PREF_AMPLITUDE = "amplitude_settings_json"
        private const val STARTUP_CHECK_DELAY_MS = 10_000L
        private const val STARTUP_CHECK_RETRY_MS = 20_000L
        private const val STARTUP_CHECK_ATTEMPTS = 30
    }
}

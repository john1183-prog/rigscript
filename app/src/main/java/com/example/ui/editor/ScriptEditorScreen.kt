package com.example.ui.editor

import com.example.ui.AppIcons
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.EditorLimits
import com.example.engine.doc.TextPager
import com.example.engine.Transcript
import com.example.engine.doc.TextEdits
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.launch

/**
 * Dedicated full-screen destination for animation script JSON editing.
 *
 * Sits outside EditorScreen's shared layout column (no preview canvas, audio bar,
 * or transport rows), giving the BasicTextField the entire screen height. When
 * the virtual keyboard opens, imePadding resizes this editor smoothly without
 * competing with fixed chrome.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScriptEditorScreen(
    projectId: String,
    currentTimeSec: Float = 0f,
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenPoseLibrary: () -> Unit
) {
    val context        = LocalContext.current
    val scope          = rememberCoroutineScope()
    val project        by vm.activeProject.collectAsStateWithLifecycle()
    val pane           by vm.editorPane.collectAsStateWithLifecycle()
    val scriptError    = pane.view.error?.take(120)
    val changedElsewhere = pane.view.changedElsewhere
    // the whole-document editor lives only while this screen shows it
    DisposableEffect(Unit) { onDispose { vm.setEditingDocument(false) } }
    val scriptWarnings by vm.scriptWarnings.collectAsStateWithLifecycle()
    val messages       = vm.message

    val snackState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        messages.collect { msg -> snackState.showSnackbar(msg) }
    }

    // F1: Script import launcher
    val scriptPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importScript(context, it) } }

    Scaffold(
        snackbarHost = { SnackbarHost(snackState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = if (pane.document) "Edit Document" else "Edit Script",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp
                        )
                        project?.projectName?.let { name ->
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                    }
                },
                actions = {
                    // Live parse / semantic error indicator in the top bar
                    if (scriptError != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = "Script error",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Invalid JSON",
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    } else if (scriptWarnings.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = "Script warnings",
                                tint = Color(0xFFE0A030),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "${scriptWarnings.size} warning${if (scriptWarnings.size == 1) "" else "s"}",
                                color = Color(0xFFE0A030),
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = "Valid script",
                                tint = Color(0xFF4CAF50),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Valid",
                                color = Color(0xFF4CAF50),
                                fontSize = 12.sp
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            // WP4.2: the prompt pack dialog (style, beats, transcript); the dialog itself is drawn below the Transcript button
            var showPack by remember { mutableStateOf(false) }
            // WP4.6: apply the AI's JSON patch (with one step of undo)
            var showPatch by remember { mutableStateOf(false) }
            val dialects = remember { vm.loadDialects(context) }

            // Action button row: moved from ScriptPanel as-is
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // V2: copies AI script-generation prompt to clipboard
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val text = vm.buildPromptForClipboard(context)
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("RigScript AI Prompt", text))
                            vm.notify("AI prompt copied to clipboard")
                        }
                    },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(AppIcons.ContentCopy, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Prompt", fontSize = 12.sp)
                }

                // WP4.2: prompt pack (base prompt + style + SFX library + beats + transcript + output rules)
                OutlinedButton(
                    onClick = { showPack = true },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(AppIcons.ContentCopy, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pack", fontSize = 12.sp)
                }

                // WP4.6: paste the AI's patch, check it on a copy, apply; Undo goes one step back
                OutlinedButton(
                    onClick = { showPatch = true },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Patch", fontSize = 12.sp)
                }

                // WP4.5: renders a review sheet (frames and motion strips) plus review_prompt.txt and shares them
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            vm.notify("Rendering the review sheet...")
                            val files = vm.buildReviewSheet(context)
                            if (files.isNotEmpty()) {
                                runCatching { context.startActivity(com.example.engine.ReviewSheetExporter.shareIntent(context, files)) }
                                    .onFailure { vm.notify("No app found to share the review sheet") }
                            }
                        }
                    },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(AppIcons.FileOpen, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Review", fontSize = 12.sp)
                }

                // WP5.1: the captions as an .srt subtitle file, shared like the review sheet
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val file = vm.buildSrt(context)
                            if (file != null) {
                                runCatching {
                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "application/x-subrip"
                                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(android.content.Intent.createChooser(send, "Share subtitles"))
                                }.onFailure { vm.notify("No app found to share the subtitles") }
                            }
                        }
                    },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(AppIcons.FileOpen, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("SRT", fontSize = 12.sp)
                }

                // F1: Import a .json script file
                OutlinedButton(
                    onClick = { scriptPicker.launch(arrayOf("application/json", "*/*")) },
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(AppIcons.FileOpen, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import", fontSize = 12.sp)
                }

                // Insert pose: opens pose library
                OutlinedButton(
                    onClick = onOpenPoseLibrary,
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Pose", fontSize = 12.sp)
                }

                // Motion-graphics overlay layers menu
                var showOverlayMenu by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(
                        onClick = { showOverlayMenu = true },
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Overlay", fontSize = 12.sp)
                    }
                    DropdownMenu(
                        expanded = showOverlayMenu,
                        onDismissRequest = { showOverlayMenu = false }
                    ) {
                        val t = currentTimeSec
                        DropdownMenuItem(
                            text = { Text("Text burst") },
                            onClick = {
                                showOverlayMenu = false
                                vm.insertOverlayLayer(
                                    com.example.data.OverlayLayer(
                                        id = "text_%.1f".format(t),
                                        type = "text",
                                        text = "TEXT",
                                        startSec = t,
                                        endSec = t + 2f,
                                        slot = "upper",
                                        enterStyle = "pop",
                                        enterEase = "back"
                                    )
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Shape") },
                            onClick = {
                                showOverlayMenu = false
                                vm.insertOverlayLayer(
                                    com.example.data.OverlayLayer(
                                        id = "shape_%.1f".format(t),
                                        type = "shape",
                                        shape = "rect",
                                        startSec = t,
                                        endSec = t + 2f,
                                        width = 0.3f,
                                        height = 0.05f
                                    )
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Particle burst") },
                            onClick = {
                                showOverlayMenu = false
                                vm.insertOverlayLayer(
                                    com.example.data.OverlayLayer(
                                        id = "burst_%.1f".format(t),
                                        type = "particles",
                                        startSec = t,
                                        endSec = t + 1.2f,
                                        particleCount = 20
                                    )
                                )
                            }
                        )
                    }
                }
            }

            // WP4.1: optional timed transcript stored with the project (the prompt pack of WP4.2 hands it to the AI)
            var showTranscript by remember { mutableStateOf(false) }
            val transcriptLines = remember(project?.transcript) { Transcript.parse(project?.transcript.orEmpty()).cues.size }
            TextButton(onClick = { showTranscript = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(if (transcriptLines > 0) "Transcript ($transcriptLines lines)" else "Transcript (optional)", fontSize = 11.sp)
            }
            if (showPack) {
                PromptPackDialog(
                    dialects = dialects,
                    hasAudio = project?.audioFilePath != null,
                    hasTranscript = transcriptLines > 0,
                    onCopy = { dialect, markers, withTranscript, appControl ->
                        showPack = false
                        scope.launch {
                            val text = vm.buildPromptPack(context, dialect, markers, withTranscript, appControl)
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("RigScript prompt pack", text))
                            vm.notify("Prompt pack copied to clipboard")
                        }
                    },
                    onDismiss = { showPack = false }
                )
            }
            if (showPatch) {
                PatchDialog(
                    vm = vm,
                    onApplied = { vm.consoleStatus.value?.let { vm.notify(it) }; showPatch = false },
                    onDismiss = { showPatch = false }
                )
            }
            if (showTranscript) {
                TranscriptDialog(
                    initial = project?.transcript.orEmpty(),
                    onSave = { vm.setTranscript(it); showTranscript = false },
                    onDismiss = { showTranscript = false }
                )
            }

            Spacer(Modifier.height(8.dp))

            // Parse error notification
            if (scriptError != null) {
                Text(
                    text = "⚠ $scriptError",
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }

            // V3: a control, the AI or undo changed the script while the editor holds typing that was not applied; the typing is kept
            if (changedElsewhere) {
                TextButton(
                    onClick = { vm.reloadScriptText() },
                    modifier = Modifier.padding(bottom = 6.dp)
                ) {
                    Text("Changed elsewhere. Tap to reload (your typing is kept until you do)", fontSize = 11.sp)
                }
            }

            // Semantic warnings block
            if (scriptWarnings.isNotEmpty()) {
                Column(Modifier.padding(bottom = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${scriptWarnings.size} warning${if (scriptWarnings.size == 1) "" else "s"}",
                            color = Color(0xFFE0A030),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        // WP3.5: paste-ready text for the AI that wrote the script (the problems with one fix sentence each)
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("RigScript repair prompt", vm.repairPromptText(includeScript = true)))
                                vm.notify("Repair prompt copied, with the script")
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("Copy repair prompt", fontSize = 11.sp, color = Color(0xFFE0A030))
                        }
                        // P0.5c: the button above carries the script (up to 20 KB); this one is the prompt alone.
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("RigScript repair prompt", vm.repairPromptText(includeScript = false)))
                                vm.notify("Repair prompt copied (without the script)")
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text("no script", fontSize = 10.sp, color = Color(0xFFE0A030))
                        }
                        TextButton(
                            onClick = { vm.dismissScriptWarnings() },
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("Dismiss", fontSize = 11.sp, color = Color(0xFFE0A030))
                        }
                    }
                    Column(
                        Modifier
                            .heightIn(max = 100.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        // Known issue (session 21): one text row per warning (about 1,500 for a 447-layer script) is capped; the header above counts them all.
                        val (shownWarnings, hiddenWarnings) = EditorLimits.shownWarnings(scriptWarnings)
                        shownWarnings.forEach { w ->
                            Text("⚠ $w", color = Color(0xFFE0A030), fontSize = 11.sp)
                        }
                        if (hiddenWarnings > 0) {
                            Text("… and $hiddenWarnings more", color = Color(0xFFE0A030), fontSize = 11.sp)
                        }
                    }
                }
            }

            // V3 L2.1: the script alone, or the whole document (project, settings and script) as one text
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                FilterChip(selected = !pane.document, onClick = { vm.setEditingDocument(false) }, label = { Text("Script", fontSize = 11.sp) })
                FilterChip(selected = pane.document, onClick = { vm.setEditingDocument(true) }, label = { Text("Whole document", fontSize = 11.sp) })
            }

            // Above TextPager.LIMIT characters one part is edited at a time (L3.3): a text field cannot lay out megabytes.
            val pager = remember(pane.document) { TextPager(pane.view.text) }
            // The field keeps its own cursor. When the text is replaced from elsewhere (a control, the AI, undo) the cursor
            // follows the edits; typing never goes through this path.
            var field by remember(pane.document) { mutableStateOf(TextFieldValue(pager.window)) }
            var serial by remember(pane.document) { mutableStateOf(pane.view.serial) }
            var partShown by remember(pane.document) { mutableIntStateOf(0) }
            val textScroll = rememberScrollState()
            if (serial != pane.view.serial) {
                val edits = pane.view.edits?.takeIf { pane.view.serial == serial + 1 }
                val from = pager.start
                val selection = field.selection
                pager.replaced(pane.view.text, edits)
                fun follow(at: Int): Int {
                    val global = if (edits != null) TextEdits.map(from + at, edits) else from + at
                    return (global - pager.start).coerceIn(0, pager.window.length)
                }
                field = TextFieldValue(pager.window, TextRange(follow(selection.start), follow(selection.end)))
                serial = pane.view.serial
            }
            fun showPart() {
                field = TextFieldValue(pager.window)
                partShown++
            }
            LaunchedEffect(partShown) { if (partShown > 0) textScroll.scrollTo(0) }

            if (pager.partial) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { pager.previous(); showPart() }, enabled = pager.start > 0) { Text("◀", fontSize = 14.sp) }
                    Text(
                        "${pager.start / 1000}–${pager.end / 1000}k of ${pager.text.length / 1000}k characters",
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { pager.next(); showPart() }, enabled = pager.end < pager.text.length) { Text("▶", fontSize = 14.sp) }
                    pane.view.line?.let { line ->
                        TextButton(onClick = { pager.show(pager.offsetOfLine(line)); showPart() }) { Text("To error", fontSize = 11.sp) }
                    }
                    TextButton(onClick = {
                        if (pager.text.length > TextPager.CLIPBOARD_MAX) vm.notify("Too long for the clipboard")
                        else {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("RigScript text", pager.text))
                            vm.notify("Whole text copied")
                        }
                    }) { Text("Copy all", fontSize = 11.sp) }
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val pasted = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!pasted.isNullOrBlank()) {
                            pager.replaced(pasted, null)
                            pager.show(0)
                            showPart()
                            vm.onScriptTextChanged(pager.text)
                        }
                    }) { Text("Paste over all", fontSize = 11.sp) }
                }
                Slider(
                    value = pager.start.toFloat(),
                    onValueChange = { pager.show(it.toInt()); showPart() },
                    valueRange = 0f..pager.text.length.toFloat().coerceAtLeast(1f),
                    modifier = Modifier.fillMaxWidth().height(24.dp)
                )
            }

            // Fullscreen JSON text editor filling all remaining space
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF0A0A14), RoundedCornerShape(8.dp))
                    .border(
                        1.dp,
                        if (scriptError != null) MaterialTheme.colorScheme.error
                        else if (scriptWarnings.isNotEmpty()) Color(0xFFE0A030)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        RoundedCornerShape(8.dp)
                    )
            ) {
                BasicTextField(
                    value = field,
                    onValueChange = { v ->
                        val typed = v.text != field.text
                        if (typed) {
                            pager.type(v.text)
                            val cursor = pager.refit(v.selection.end)
                            if (pager.window != v.text) { field = TextFieldValue(pager.window, TextRange(cursor)); partShown++ }
                            else field = v
                            vm.onScriptTextChanged(pager.text)
                        } else field = v
                    },
                    textStyle = TextStyle(
                        color = Color(0xFFB0C4DE),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .verticalScroll(textScroll)
                )
            }
        }
    }
}

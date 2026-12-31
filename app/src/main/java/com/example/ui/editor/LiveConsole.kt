package com.example.ui.editor

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.ScriptPatch
import com.example.engine.doc.HistoryItem
import com.example.engine.doc.Origin
import com.example.viewmodel.MainViewModel

/** A clipboard longer than this is applied without being put into the text field, which would crawl. */
private const val MAX_SHOWN_CHARS = 20_000

/**
 * The Live console (V3, L2.3): type or paste a patch and apply it while the preview plays, undo and redo, and a history whose lines
 * can be tapped to go back or forward to that step. The Live tab and the script editor's Patch dialog are both this one composable.
 */
@Composable
fun LiveConsole(vm: MainViewModel, modifier: Modifier = Modifier, playhead: (() -> Float)? = null, onApplied: () -> Unit = {}) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(vm.consoleDraft) }
    var allowWarnings by remember { mutableStateOf(vm.consoleAllowWarnings) }
    val report by vm.patchReport.collectAsStateWithLifecycle()
    val onlyWarnings by vm.patchOnlyWarnings.collectAsStateWithLifecycle()
    val status by vm.consoleStatus.collectAsStateWithLifecycle()
    val busy by vm.patchBusy.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()

    fun setText(t: String) { text = t; vm.consoleDraft = t }
    fun apply(patch: String) = vm.applyPatch(patch, allowWarnings) { ok -> if (ok) onApplied() }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { setText(it.take(ScriptPatch.MAX_PATCH_CHARS)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp, max = 200.dp),
            textStyle = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
            placeholder = { Text("{\"appearance\":{\"characterScale\":0.5}}\nor [{\"op\":\"replace\",\"path\":\"/events/0/pose\",\"value\":\"wave\"}]", fontSize = 11.sp) }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { apply(text) }, enabled = !busy && text.isNotBlank()) { Text(if (busy) "Applying" else "Apply") }
            OutlinedButton(
                onClick = {
                    val clip = runCatching {
                        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        manager?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    }.getOrNull()
                    if (clip.isNullOrBlank()) vm.notify("The clipboard is empty")
                    else {
                        if (clip.length <= MAX_SHOWN_CHARS) setText(clip)
                        apply(clip)
                    }
                },
                enabled = !busy
            ) { Text("Apply clipboard", fontSize = 12.sp) }
            TextButton(onClick = { setText("") }, enabled = text.isNotEmpty()) { Text("Clear", fontSize = 12.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = allowWarnings, onCheckedChange = { allowWarnings = it; vm.consoleAllowWarnings = it })
            Text("Allow new warnings", fontSize = 12.sp)
        }
        report.forEach { line -> Text(line, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
        if (onlyWarnings && !allowWarnings) Text("Turn on Allow new warnings to apply it anyway.", fontSize = 11.sp)
        status?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }

        playhead?.let { StageMove(vm, it) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("History", fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.undoPatch() }, enabled = !busy && history.undoDepth > 0) { Text("Undo") }
            TextButton(onClick = { vm.redoPatch() }, enabled = !busy && history.redoDepth > 0) { Text("Redo") }
        }
        // redo steps above (the furthest first), then the steps that are in effect, newest first
        for (i in history.undone.indices.reversed()) {
            HistoryLine(history.undone[i], inEffect = false, enabled = !busy) { vm.jumpHistory(history.undoDepth + i + 1) }
        }
        for (i in history.done.indices) {
            HistoryLine(history.done[i], inEffect = true, enabled = !busy) { vm.jumpHistory(history.undoDepth - i) }
        }
    }
}

/** One step: who made it and what it did. A step that was undone is dimmed. A tap makes this the newest step in effect. */
@Composable
private fun HistoryLine(item: HistoryItem, inEffect: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val who = when (item.origin) {
        Origin.AI_PATCH -> "patch"
        Origin.JSON_EDITOR -> "text"
        else -> "control"
    }
    Text(
        "$who · ${item.text}",
        fontSize = 11.sp,
        maxLines = 2,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (inEffect) 1f else 0.45f),
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 7.dp)
    )
}

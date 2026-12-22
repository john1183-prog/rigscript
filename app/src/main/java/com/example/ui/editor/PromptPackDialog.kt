package com.example.ui.editor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.engine.PromptPack

/** WP4.2: picks the style (dialect) and the optional parts of the prompt pack, then copies it. */
@Composable
fun PromptPackDialog(
    dialects: List<PromptPack.Dialect>,
    hasAudio: Boolean,
    hasTranscript: Boolean,
    onCopy: (dialect: PromptPack.Dialect?, markers: Boolean, transcript: Boolean, appControl: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var selected by remember { mutableStateOf<String?>(null) }
    var markers by remember { mutableStateOf(hasAudio) }
    var transcript by remember { mutableStateOf(hasTranscript) }
    var appControl by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy prompt pack") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Style (optional)", fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == null, onClick = { selected = null })
                    Text("None", fontSize = 13.sp)
                }
                dialects.forEach { d ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected == d.id, onClick = { selected = d.id })
                        Text(d.title, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = markers && hasAudio, onCheckedChange = { markers = it }, enabled = hasAudio)
                    Text("Suggested beats from the narration", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = transcript && hasTranscript, onCheckedChange = { transcript = it }, enabled = hasTranscript)
                    Text("Transcript", fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = appControl, onCheckedChange = { appControl = it })
                    Text("App control (the AI may change settings)", fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCopy(dialects.firstOrNull { it.id == selected }, markers && hasAudio, transcript && hasTranscript, appControl) }) { Text("Copy") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

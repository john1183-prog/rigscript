package com.example.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.engine.ScriptPatch

/**
 * WP4.6: paste the JSON patch the AI returned for a review sheet (ops over events, overlayLayers, blinkEvents, markers), Apply it
 * or Undo the last applied one. The patch is checked on a copy first; [report] lists why a patch was refused.
 */
@Composable
fun PatchDialog(report: List<String>, canUndo: Boolean, onApply: (String) -> Unit, onUndo: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Apply a patch") },
        text = {
            Column {
                Text("Paste the JSON patch the AI returned. It is checked on a copy first and applied only if it is clean.", fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(ScriptPatch.MAX_PATCH_CHARS) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 240.dp),
                    textStyle = TextStyle(fontSize = 12.sp)
                )
                if (report.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Column(Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState())) {
                        report.forEach { line -> Text(line, fontSize = 11.sp, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(text) }, enabled = text.isNotBlank()) { Text("Apply") } },
        dismissButton = {
            Row {
                TextButton(onClick = onUndo, enabled = canUndo) { Text("Undo last") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}

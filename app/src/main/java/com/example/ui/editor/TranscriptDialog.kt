package com.example.ui.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.engine.Transcript

/** WP4.1: paste or import the narration with times (mm:ss lines or SRT). Optional; saved with the project, used by the prompt pack. */
@Composable
fun TranscriptDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val parsed = remember(text) { Transcript.parse(text) }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val read = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            if (read != null) text = read.take(Transcript.MAX_CHARS)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Transcript (optional)") },
        text = {
            Column {
                Text("Timed lines like 0:05 text, or an SRT file. The prompt pack gives it to the AI.", fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(Transcript.MAX_CHARS) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                    textStyle = TextStyle(fontSize = 12.sp)
                )
                Text(
                    "${parsed.cues.size} timed lines" + (if (parsed.ignored > 0) ", ${parsed.ignored} untimed lines ignored" else ""),
                    fontSize = 11.sp
                )
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Import file", fontSize = 12.sp) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave("") }) { Text("Clear") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

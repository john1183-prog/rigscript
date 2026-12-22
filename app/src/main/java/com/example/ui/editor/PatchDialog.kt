package com.example.ui.editor

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.viewmodel.MainViewModel

/** The script editor's way into the [LiveConsole] (WP4.6, L2.3): the same patch box and history, in a dialog that closes when a patch applies. */
@Composable
fun PatchDialog(vm: MainViewModel, onApplied: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Apply a patch") },
        text = { LiveConsole(vm, Modifier.fillMaxWidth().heightIn(max = 420.dp), onApplied = onApplied) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

package com.example.ui.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.MediaItem
import com.example.data.OverlayLayer
import com.example.engine.doc.DrawingItems
import com.example.engine.doc.MediaItems
import com.example.ui.common.RegistryControl
import com.example.ui.common.RegistryTypedControl
import com.example.viewmodel.MainViewModel

/** Times are typed: a slider over ten minutes cannot be set to a tenth of a second with a thumb. */
private val TYPED = setOf("startSec", "endSec", "trimSec")

/**
 * The Media tab (V3, L4.4): the project's imported pictures and sounds, and where the script places them. It is another
 * view of the `media` section and of the `media` layers: every row is a registry control, every button one undoable
 * change. One placement is open at a time. NOT DEVICE-TESTED.
 */
@Composable
fun MediaPanel(
    vm: MainViewModel, library: List<MediaItem>, layers: List<OverlayLayer>, playheadSec: () -> Float,
    modifier: Modifier = Modifier, onDraw: () -> Unit = {}
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importMedia(context, it) }
    }
    var open by remember { mutableStateOf<Int?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    val placed = remember(layers) { layers.indices.filter { layers[it].type == "media" || layers[it].type == "path" } }

    LazyColumn(modifier, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Imported", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onDraw) { Text("Draw") }
                TextButton(onClick = { picker.launch(arrayOf("image/*", "audio/*", "video/*")) }) { Text("Import") }
            }
            if (library.isEmpty()) Text("Draw on the video, or import a picture, a sound or a video and place it at the playhead.", style = MaterialTheme.typography.bodySmall)
        }
        items(library) { m ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.id, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when (m.kind) {
                                MediaItem.AUDIO -> "sound, ${"%.1f".format(m.durationSec)} s"
                                MediaItem.VIDEO -> "video, ${m.width}x${m.height}, ${"%.1f".format(m.durationSec)} s" +
                                    if (m.hasSound) "" else ", silent"
                                else -> "picture, ${m.width}x${m.height}"
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    TextButton(onClick = { vm.placeMedia(m.id, playheadSec()) }) { Text("At playhead") }
                    TextButton(onClick = { if (removing == m.id) { vm.removeMedia(m.id); removing = null } else removing = m.id }) {
                        Text(if (removing == m.id) "Sure?" else "Remove")
                    }
                }
            }
        }
        if (placed.isNotEmpty()) item {
            Text("On the timeline", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        items(placed) { i ->
            val layer = layers.getOrNull(i) ?: return@items
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    TextButton(onClick = { open = if (open == i) null else i }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            (if (open == i) "▾ " else "▸ ") +
                                "${if (layer.type == "path") layer.id.ifBlank { "drawing" } else layer.media ?: "(none)"}  ${layer.startSec} to ${layer.endSec} s",
                            Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (open == i) {
                        // keyed on the layer's id too, so a text box never keeps what was typed for another layer
                        val rows = if (layer.type == "path") DrawingItems.rows(i, layer) else MediaItems.rows(i, layer, library)
                        for (def in rows) key(i, layer.id, def.pointer) {
                            val stable = remember(i, layer.id, def.pointer, def.choices) { def }
                            if (def.path.last() in TYPED) RegistryTypedControl(vm, stable) else RegistryControl(vm, stable)
                        }
                        TextButton(onClick = { vm.removeLayer(i); open = null }) { Text("Delete placement") }
                    }
                }
            }
        }
    }
}

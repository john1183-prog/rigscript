package com.example.ui.editor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.engine.audio.SynthBank
import com.example.engine.audio.SynthMusic
import com.example.engine.audio.SynthPresets
import com.example.engine.audio.sounds
import com.example.engine.audio.SynthRecipe
import com.example.engine.doc.SettingDef
import com.example.engine.doc.SoundItems
import com.example.ui.common.RegistryControl
import com.example.viewmodel.MainViewModel

/**
 * The Sounds tab (V3, L4.2c): the project's synthesized sounds, music and cues. It is another view of the `audio`
 * section of the document: every row is a registry control, every button one undoable change. One item is open at a
 * time, so a large bank stays light. NOT DEVICE-TESTED.
 */
@Composable
fun SoundsPanel(vm: MainViewModel, bank: SynthBank, playheadSec: () -> Float, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf<String?>(null) }
    fun flip(key: String) { open = if (open == key) null else key }

    DisposableEffect(Unit) { onDispose { vm.stopAudition() } }

    LazyColumn(modifier, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Header("Sounds", "Add sound") { vm.editAudio(SoundItems::addRecipe) } }
        itemsIndexed(bank.recipes) { i, r ->
            ItemCard(
                title = r.id.ifBlank { "(no id)" }, open = open == "r$i", onToggle = { flip("r$i") },
                onPlay = { vm.audition(r.id, false) },
                onAt = { vm.editAudio { SoundItems.addCue(it, r.id, false, playheadSec()) } }
            ) { RecipeRows(vm, i, r) }
        }
        item {
            ItemCard(title = "Built-in sounds", open = open == "presets", onToggle = { flip("presets") }) {
                for (id in SynthPresets.IDS) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(id, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { vm.audition(id, false) }) { Text("Play") }
                    TextButton(onClick = { vm.editAudio { SoundItems.addCue(it, id, false, playheadSec()) } }) { Text("At playhead") }
                    TextButton(enabled = bank.recipes.none { it.id == id }, onClick = { vm.editAudio { SoundItems.copyPreset(it, id) } }) { Text("Edit") }
                }
            }
        }
        item { Header("Music", "Add music") { vm.editAudio(SoundItems::addMusic) } }
        itemsIndexed(bank.music) { i, m ->
            ItemCard(
                title = m.id.ifBlank { "(no id)" }, open = open == "m$i", onToggle = { flip("m$i") },
                onPlay = { vm.audition(m.id, true) },
                onAt = { vm.editAudio { SoundItems.addCue(it, m.id, true, playheadSec()) } }
            ) { MusicRows(vm, i, m, bank.sounds().keys.toList()) }
        }
        item {
            Text("Cues (when they play)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (bank.cues.isEmpty()) Text("Press At playhead on a sound or a piece of music.", style = MaterialTheme.typography.bodySmall)
        }
        itemsIndexed(bank.cues) { i, c ->
            val name = c.recipe.ifBlank { c.music }.ifBlank { "(nothing)" }
            val at = c.at.ref ?: "${c.at.sec} s"
            ItemCard(title = "$name at $at", open = open == "c$i", onToggle = { flip("c$i") }) {
                Rows(vm, "c$i", SoundItems.cue(i, bank))
                TextButton(onClick = { vm.editAudio { SoundItems.removeCue(it, i) } }) { Text("Delete cue") }
            }
        }
        item { TextButton(onClick = { vm.stopAudition() }) { Text("Stop sound") } }
    }
}

@Composable
private fun Header(title: String, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun ItemCard(
    title: String,
    open: Boolean,
    onToggle: () -> Unit,
    onPlay: (() -> Unit)? = null,
    onAt: (() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onToggle, modifier = Modifier.weight(1f)) {
                    Text((if (open) "▾ " else "▸ ") + title, Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onPlay != null) TextButton(onClick = onPlay) { Text("Play") }
                if (onAt != null) TextButton(onClick = onAt) { Text("At playhead") }
            }
            if (open) body()
        }
    }
}

/** [item] keys the controls, so a text box never keeps what was typed for another item. */
@Composable
private fun Rows(vm: MainViewModel, item: String, defs: List<SettingDef>) {
    for (def in defs) key(item, def.pointer) { RegistryControl(vm, remember(item, def.pointer, def.choices) { def }) }
}

@Composable
private fun ColumnScope.RecipeRows(vm: MainViewModel, i: Int, r: SynthRecipe) {
    Rows(vm, "r$i:${r.id}", SoundItems.recipe(i))
    TextButton(onClick = { vm.editAudio { SoundItems.toggleDelay(it, i) } }) { Text(if (r.delay == null) "Add echo" else "Remove echo") }
    if (r.delay != null) Rows(vm, "r$i:${r.id}", SoundItems.delay(i))
    r.voices.forEachIndexed { j, v ->
        val item = "r$i:${r.id}:$j/${r.voices.size}"
        HorizontalDivider()
        Text("Voice ${j + 1}", style = MaterialTheme.typography.titleSmall)
        Rows(vm, item, SoundItems.voice(i, j))
        Row {
            TextButton(onClick = { vm.editAudio { SoundItems.toggleFilter(it, i, j) } }) { Text(if (v.filter == null) "Add filter" else "No filter") }
            TextButton(onClick = { vm.editAudio { SoundItems.toggleLfo(it, i, j) } }) { Text(if (v.lfo == null) "Add wobble" else "No wobble") }
            TextButton(onClick = { vm.editAudio { SoundItems.removeVoice(it, i, j) } }) { Text("Delete voice") }
        }
        if (v.filter != null) Rows(vm, item, SoundItems.filter(i, j))
        if (v.lfo != null) Rows(vm, item, SoundItems.lfo(i, j))
    }
    HorizontalDivider()
    Row {
        TextButton(onClick = { vm.editAudio { SoundItems.addVoice(it, i) } }) { Text("Add voice") }
        TextButton(onClick = { vm.editAudio { SoundItems.copyRecipe(it, i) } }) { Text("Duplicate") }
        TextButton(onClick = { vm.editAudio { SoundItems.removeRecipe(it, i) } }) { Text("Delete sound") }
    }
}

@Composable
private fun ColumnScope.MusicRows(vm: MainViewModel, i: Int, m: SynthMusic, recipeIds: List<String>) {
    Rows(vm, "m$i:${m.id}", SoundItems.music(i))
    m.tracks.forEachIndexed { j, _ ->
        HorizontalDivider()
        val item = "m$i:${m.id}:$j/${m.tracks.size}"
        val defs = SoundItems.track(i, j, recipeIds)
        Rows(vm, item, defs)
        key(item) { PatternGridView(vm, remember(item) { defs.first { it.pointer.endsWith("/pattern") } }) }
        TextButton(onClick = { vm.editAudio { SoundItems.removeTrack(it, i, j) } }) { Text("Delete track") }
    }
    HorizontalDivider()
    Row {
        TextButton(onClick = { vm.editAudio { SoundItems.addTrack(it, i) } }) { Text("Add track") }
        TextButton(onClick = { vm.editAudio { SoundItems.removeMusic(it, i) } }) { Text("Delete music") }
    }
}

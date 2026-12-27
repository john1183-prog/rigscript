package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.audio.PatternGrid
import com.example.engine.doc.J
import com.example.engine.doc.SettingDef
import com.example.viewmodel.MainViewModel

/**
 * The step grid of one track's pattern (L4.7c): a tap puts a note on a step or takes it off, one undoable change each. It
 * reads and writes [def], the same registry row as the pattern's text box, so the two and the JSON always agree. One bar is
 * on screen at a time, drawn on a single canvas. NOT DEVICE-TESTED.
 */
@Composable
fun PatternGridView(vm: MainViewModel, def: SettingDef) {
    val flow = remember(def) { vm.settingFlow(def) }
    val value by flow.collectAsStateWithLifecycle(initialValue = vm.settingNow(def))
    val pattern = (value as? J.Str)?.value ?: ""
    var octave by remember { mutableIntStateOf(PatternGrid.octaveOf(pattern)) }
    var chosen by remember { mutableIntStateOf(0) }
    val bars = PatternGrid.bars(pattern)
    val bar = chosen.coerceIn(0, bars - 1)
    val rows = remember(pattern, octave) { PatternGrid.rows(pattern, octave) }
    val steps = remember(pattern) { PatternGrid.steps(pattern) }

    fun write(next: String) { if (next != pattern) vm.setSetting(def, J.Str(next)) }
    // the tap handler lives across recompositions, so it reads the newest pattern through this
    val tap by rememberUpdatedState { column: Int, line: Int ->
        rows.getOrNull(line)?.let { write(PatternGrid.toggle(pattern, bar * PatternGrid.BAR + column, it)) }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = bar > 0, onClick = { chosen = bar - 1 }) { Text("‹") }
            Text("Bar ${bar + 1} of $bars", style = MaterialTheme.typography.labelMedium)
            TextButton(enabled = bar < bars - 1, onClick = { chosen = bar + 1 }) { Text("›") }
            TextButton(onClick = { octave = PatternGrid.clampOctave(octave - 1) }) { Text("Lower") }
            TextButton(onClick = { octave = PatternGrid.clampOctave(octave + 1) }) { Text("Higher") }
        }
        val line = 24.dp
        val on = MaterialTheme.colorScheme.primary
        val off = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        val beat = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.width(48.dp)) {
                for (r in rows) Text(r.note, Modifier.height(line), maxLines = 1, style = MaterialTheme.typography.labelSmall)
            }
            Canvas(
                Modifier.weight(1f).height(line * rows.size).pointerInput(rows.size) {
                    detectTapGestures { at ->
                        val column = (at.x / (size.width.toFloat() / PatternGrid.BAR)).toInt().coerceIn(0, PatternGrid.BAR - 1)
                        tap(column, (at.y / (size.height.toFloat() / rows.size)).toInt())
                    }
                }
            ) {
                val w = size.width / PatternGrid.BAR
                val h = size.height / rows.size
                val gap = 1.dp.toPx()
                for (y in rows.indices) for (x in 0 until PatternGrid.BAR) {
                    val step = bar * PatternGrid.BAR + x
                    val color = if (PatternGrid.has(steps, step, rows[y])) on else if (x % 2 == 0) beat else off
                    // steps past the end of the pattern are faint: tapping one makes it longer
                    drawRect(color, Offset(x * w + gap, y * h + gap), Size(w - 2 * gap, h - 2 * gap),
                        alpha = if (step < steps.size) 1f else 0.4f)
                }
            }
        }
        Row {
            TextButton(onClick = { write(PatternGrid.addBar(pattern)); chosen = PatternGrid.bars(PatternGrid.addBar(pattern)) - 1 }) { Text("Add bar") }
            TextButton(enabled = bars > 1, onClick = { write(PatternGrid.removeBar(pattern)) }) { Text("Remove last bar") }
        }
    }
}

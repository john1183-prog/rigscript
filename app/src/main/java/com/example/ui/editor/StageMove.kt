package com.example.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.WalkOrder
import com.example.engine.walk.WalkStyle
import com.example.viewmodel.MainViewModel

/**
 * Moving the figure by hand: tap the stage floor where it should walk, from the playhead. The same events a script or an AI
 * patch would write ("walk", "turn", "facing"), so undo, history and the JSON all show them.
 */
@Composable
fun StageMove(vm: MainViewModel, atSec: () -> Float) {
    var style by remember { mutableStateOf("normal") }
    var feet by remember { mutableStateOf<Boolean?>(null) }
    val floor = MaterialTheme.colorScheme.onSurface
    val mark = MaterialTheme.colorScheme.primary

    fun walkTo(x: Float) = vm.insertMovement(atSec(), walk = WalkOrder(to = x, style = style.takeIf { it != "normal" }, feet = feet))

    Column(Modifier.fillMaxWidth()) {
        Text("Walk: tap the floor", fontSize = 13.sp)
        Canvas(
            Modifier.fillMaxWidth().height(48.dp)
                .semantics {
                    contentDescription = "Stage floor: tap where the figure should walk"
                    customActions = listOf("left" to 0.2f, "middle" to 0.5f, "right" to 0.8f).map { (name, x) ->
                        CustomAccessibilityAction("Walk to the $name") { walkTo(x); true }
                    }
                }
                .pointerInput(style, feet) { detectTapGestures { walkTo((it.x / size.width).coerceIn(0.1f, 0.9f)) } }
        ) {
            val y = size.height * 0.7f
            drawLine(floor, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            for (f in floatArrayOf(0.2f, 0.35f, 0.5f, 0.65f, 0.8f)) {
                drawLine(mark, Offset(size.width * f, y - 10.dp.toPx()), Offset(size.width * f, y), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (name in WalkStyle.NAMES) FilterChip(selected = style == name, onClick = { style = name }, label = { Text(name) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // cycles: the project's feet setting, on, off (for walks added from here)
            FilterChip(selected = feet != null, onClick = { feet = when (feet) { null -> true; true -> false; false -> null } },
                label = { Text(when (feet) { null -> "Feet: project"; true -> "Feet: on"; false -> "Feet: off" }) })
            TextButton(onClick = { vm.insertMovement(atSec(), turn = 360f) }) { Text("Spin") }
            TextButton(onClick = { vm.insertMovement(atSec(), facing = "left") }) { Text("Face left") }
            TextButton(onClick = { vm.insertMovement(atSec(), facing = "front") }) { Text("Front") }
            TextButton(onClick = { vm.insertMovement(atSec(), facing = "right") }) { Text("Right") }
        }
    }
}

package com.example.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.engine.draw.DrawSession
import com.example.engine.draw.DrawStroke
import com.example.viewmodel.MainViewModel

private val INKS = listOf(
    0xFFFFFFFFL, 0xFF000000L, 0xFFE53935L, 0xFFFB8C00L, 0xFFFDD835L, 0xFF43A047L, 0xFF1E88E5L, 0xFF8E24AAL, 0xFF6D4C41L
)
private val PENS = listOf("Fine" to 0.006f, "Pen" to 0.014f, "Marker" to 0.035f, "Broad" to 0.09f)

/**
 * The finger drawing screen (V3, L4.6). It draws over the frame at the playhead and adds what was drawn as ordinary `path`
 * layers, in one undo step. NOT DEVICE-TESTED.
 */
@Composable
fun DrawScreen(vm: MainViewModel, aspect: String, startSec: Float, endSec: Float, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val strokes = remember { mutableStateListOf<DrawStroke>() }
    var current by remember { mutableStateOf(FloatArray(0)) }
    var ink by remember { mutableStateOf(INKS[0]) }
    var pen by remember { mutableStateOf(PENS[1].second) }
    var filled by remember { mutableStateOf(false) }
    var drawsItself by remember { mutableStateOf(true) }
    var behind by remember { mutableStateOf(false) }
    var pinned by remember { mutableStateOf(true) }
    var surface by remember { mutableStateOf(IntSize.Zero) }
    var backdrop by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(aspect, startSec) { backdrop = vm.drawingBackdrop(context, aspect, startSec) }
    val ratio = remember(aspect) {
        val parts = aspect.split(':').mapNotNull { it.toFloatOrNull() }
        if (parts.size == 2 && parts[1] > 0f) parts[0] / parts[1] else 9f / 16f
    }

    fun done() {
        vm.addDrawing { existing ->
            DrawSession.layers(
                strokes.toList(), surface.width.toFloat(), surface.height.toFloat(), existing,
                startSec, endSec, behind, pinned, drawsItself
            )
        }
        onClose()
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1) }, enabled = strokes.isNotEmpty()) {
                        Text("Undo stroke")
                    }
                    Button(onClick = { done() }, enabled = strokes.isNotEmpty()) { Text("Add") }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.aspectRatio(ratio).clipToBounds().background(Color.DarkGray)
                            .onSizeChanged { surface = it }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val points = ArrayList<Float>()
                                    fun add(p: Offset) {
                                        points.add(p.x.coerceIn(0f, size.width.toFloat()))
                                        points.add(p.y.coerceIn(0f, size.height.toFloat()))
                                    }
                                    add(down.position)
                                    current = points.toFloatArray()
                                    down.consume()
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        add(change.position)
                                        change.consume()
                                        current = points.toFloatArray()
                                    }
                                    // the pen and ink as they are when the finger lifts
                                    strokes.add(DrawStroke(points.toFloatArray(), ink, pen, filled))
                                    current = FloatArray(0)
                                }
                            }
                    ) {
                        backdrop?.let {
                            Image(it.asImageBitmap(), "Frame at the playhead", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                        }
                        Canvas(Modifier.fillMaxSize()) {
                            fun paint(p: FloatArray, color: Long, width: Float, fill: Boolean) {
                                if (p.size < 2) return
                                val path = Path()
                                path.moveTo(p[0], p[1])
                                for (i in 1 until p.size / 2) path.lineTo(p[2 * i], p[2 * i + 1])
                                if (p.size == 2) path.lineTo(p[0] + 0.1f, p[1])
                                if (fill) {
                                    path.close()
                                    drawPath(path, Color(color.toInt()))
                                } else {
                                    drawPath(path, Color(color.toInt()), style = Stroke(width * size.minDimension, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                            }
                            for (s in strokes) paint(s.points, s.color, s.width, s.filled)
                            paint(current, ink, pen, filled)
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in INKS) Box(
                        Modifier.size(34.dp).background(Color(c.toInt()), CircleShape)
                            .border(if (ink == c) 3.dp else 1.dp, if (ink == c) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { ink = c }
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((name, width) in PENS) FilterChip(selected = pen == width && !filled, onClick = { pen = width; filled = false }, label = { Text(name) })
                    FilterChip(selected = filled, onClick = { filled = !filled }, label = { Text("Fill shape") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = drawsItself, onClick = { drawsItself = !drawsItself }, label = { Text("Draws itself") })
                    FilterChip(selected = behind, onClick = { behind = !behind }, label = { Text("Behind figure") })
                    FilterChip(selected = pinned, onClick = { pinned = !pinned }, label = { Text("Ignores camera") })
                }
            }
        }
    }
}

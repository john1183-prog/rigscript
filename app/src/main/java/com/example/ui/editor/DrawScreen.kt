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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.OverlayLayer
import com.example.engine.draw.DrawSession
import com.example.engine.draw.DrawStroke
import com.example.engine.draw.PathEdit
import com.example.viewmodel.MainViewModel

private val INKS = listOf(
    0xFFFFFFFFL, 0xFF000000L, 0xFFE53935L, 0xFFFB8C00L, 0xFFFDD835L, 0xFF43A047L, 0xFF1E88E5L, 0xFF8E24AAL, 0xFF6D4C41L
)
private val PENS = listOf("Fine" to 0.006f, "Pen" to 0.014f, "Marker" to 0.035f, "Broad" to 0.09f)
/** Eraser radius and bend length as shares of the smaller side. */
private val ERASERS = listOf("Small" to 0.015f, "Medium" to 0.04f, "Large" to 0.09f)
private val BENDS = listOf("One point" to 0f, "Soft bend" to 0.1f, "Wide bend" to 0.3f)

private enum class DrawMode(val label: String) { PEN("Draw"), ERASE("Erase"), MOVE("Move points") }

/**
 * The finger drawing screen (V3, L4.6; P2 editing). It draws over the frame at the playhead. New strokes become ordinary
 * `path` layers; the eraser and point moving change the drawings shown at the playhead, one undo step per gesture. NOT
 * DEVICE-TESTED.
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
    var mode by remember { mutableStateOf(DrawMode.PEN) }
    var eraser by remember { mutableStateOf(ERASERS[1].second) }
    var bend by remember { mutableStateOf(BENDS[1].second) }
    var trail by remember { mutableStateOf(FloatArray(0)) }
    /** While a point is dragged: the layer as it was and as it is now. */
    var moving by remember { mutableStateOf<Pair<OverlayLayer, OverlayLayer>?>(null) }
    val project by vm.activeProject.collectAsState()
    val history by vm.history.collectAsState()

    fun editable(l: OverlayLayer) = l.type == "path" && l.d != null && l.parentBone == null && l.parentLayer == null &&
        startSec >= l.startSec - 0.001f && startSec <= l.endSec
    val drawings = project?.script?.overlayLayers?.filter(::editable).orEmpty()
    val latest by rememberUpdatedState(drawings)

    LaunchedEffect(aspect, startSec, mode == DrawMode.PEN) {
        val editing = mode != DrawMode.PEN
        backdrop = vm.drawingBackdrop(context, aspect, startSec) { editing && editable(it) }
    }
    val ratio = remember(aspect) {
        val parts = aspect.split(':').mapNotNull { it.toFloatOrNull() }
        if (parts.size == 2 && parts[1] > 0f) parts[0] / parts[1] else 9f / 16f
    }

    /** New strokes join the document (their own undo step). */
    fun addStrokes() {
        if (strokes.isEmpty()) return
        val pending = strokes.toList()
        val w = surface.width.toFloat()
        val h = surface.height.toFloat()
        vm.addDrawing { existing -> DrawSession.layers(pending, w, h, existing, startSec, endSec, behind, pinned, drawsItself) }
        strokes.clear()
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text(if (mode == DrawMode.PEN) "Cancel" else "Close") }
                    Spacer(Modifier.weight(1f))
                    if (mode == DrawMode.PEN) {
                        TextButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1) }, enabled = strokes.isNotEmpty()) {
                            Text("Undo stroke")
                        }
                        Button(onClick = { addStrokes(); onClose() }, enabled = strokes.isNotEmpty()) { Text("Add") }
                    } else {
                        TextButton(onClick = { vm.undoPatch() }, enabled = history.undoDepth > 0) { Text("Undo") }
                        Button(onClick = onClose) { Text("Done") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in DrawMode.values()) FilterChip(selected = mode == m, label = { Text(m.label) }, onClick = {
                        if (m != DrawMode.PEN) addStrokes()
                        mode = m
                    })
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.aspectRatio(ratio).clipToBounds().background(Color.DarkGray)
                            .onSizeChanged { surface = it }
                            .pointerInput(mode) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    down.consume()
                                    val w = size.width.toFloat()
                                    val h = size.height.toFloat()
                                    val points = ArrayList<Float>()
                                    fun add(p: Offset) {
                                        points.add(p.x.coerceIn(0f, w))
                                        points.add(p.y.coerceIn(0f, h))
                                    }
                                    add(down.position)
                                    when (mode) {
                                        DrawMode.PEN -> {
                                            current = points.toFloatArray()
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
                                        DrawMode.ERASE -> {
                                            trail = points.toFloatArray()
                                            while (true) {
                                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                                if (!change.pressed) break
                                                add(change.position)
                                                change.consume()
                                                trail = points.toFloatArray()
                                            }
                                            val path = points.toFloatArray()
                                            val radius = eraser * minOf(w, h)
                                            val targets = latest.toSet()
                                            if (targets.any { PathEdit.erase(it, path, radius, w, h) !== it }) {
                                                vm.editDrawings("erase") { all ->
                                                    all.mapNotNull { if (it in targets) PathEdit.erase(it, path, radius, w, h) else it }
                                                }
                                            }
                                            trail = FloatArray(0)
                                        }
                                        DrawMode.MOVE -> {
                                            val reach = 24.dp.toPx()
                                            val x = down.position.x
                                            val y = down.position.y
                                            // the topmost drawing under the finger
                                            val found = latest.asReversed().firstNotNullOfOrNull { layer ->
                                                PathEdit.grab(layer, x, y, reach, w, h)?.let { layer to it }
                                            } ?: return@awaitEachGesture
                                            val (original, grab) = found
                                            var working = grab.layer
                                            var dragged = false
                                            val length = bend * minOf(w, h)
                                            while (true) {
                                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                                if (!change.pressed) break
                                                change.consume()
                                                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) dragged = true
                                                if (dragged) {
                                                    working = PathEdit.drag(grab.layer, grab.sub, grab.point,
                                                        change.position.x, change.position.y, length, w, h)
                                                    moving = original to working
                                                }
                                            }
                                            if (dragged) vm.editDrawings("move drawing point") { all -> all.map { if (it == original) working else it } }
                                            moving = null
                                        }
                                    }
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
                            if (mode == DrawMode.PEN) {
                                for (s in strokes) paint(s.points, s.color, s.width, s.filled)
                                paint(current, ink, pen, filled)
                                return@Canvas
                            }
                            val radius = eraser * size.minDimension
                            val move = moving
                            val shown = when {
                                trail.isNotEmpty() -> drawings.mapNotNull { PathEdit.erase(it, trail, radius, size.width, size.height) }
                                move != null -> drawings.map { if (it == move.first) move.second else it }
                                else -> drawings
                            }
                            for (layer in shown) paintDrawing(layer)
                            if (mode == DrawMode.MOVE) {
                                for (layer in shown) for (p in PathEdit.handles(layer, size.width, size.height)) {
                                    val centre = Offset(p.x, p.y)
                                    if (p.anchor) drawCircle(Color.White, 4.dp.toPx(), centre)
                                    drawCircle(Color.Black, 4.dp.toPx(), centre, style = Stroke(1.dp.toPx()))
                                }
                            } else if (trail.size >= 2) {
                                val tip = Offset(trail[trail.size - 2], trail[trail.size - 1])
                                drawCircle(Color.White.copy(alpha = 0.35f), radius, tip)
                                drawCircle(Color.White, radius, tip, style = Stroke(1.dp.toPx()))
                            }
                        }
                    }
                }
                when (mode) {
                    DrawMode.PEN -> {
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
                    DrawMode.ERASE -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((name, size) in ERASERS) FilterChip(selected = eraser == size, onClick = { eraser = size }, label = { Text(name) })
                    }
                    DrawMode.MOVE -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((name, length) in BENDS) FilterChip(selected = bend == length, onClick = { bend = length }, label = { Text(name) })
                    }
                }
                if (mode != DrawMode.PEN) Text(
                    if (drawings.isEmpty()) "No drawing is shown at this moment."
                    else if (mode == DrawMode.ERASE) "Lines are cut where you rub. Filled shapes go whole."
                    else "Drag a point, or the middle of a line to add one.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

/** A drawing as the screen shows it while it is edited: every line, at rest, fully drawn. */
private fun DrawScope.paintDrawing(layer: OverlayLayer) {
    val alpha = layer.opacity.coerceIn(0f, 1f)
    val width = layer.strokeWidth * size.minDimension * layer.scale
    val line = layer.stroke ?: if (layer.fill == null) layer.color else null
    for (p in PathEdit.outlines(layer, size.width, size.height)) {
        if (p.size < 2) continue
        val path = Path()
        path.moveTo(p[0], p[1])
        for (i in 1 until p.size / 2) path.lineTo(p[2 * i], p[2 * i + 1])
        layer.fill?.let { fill -> drawPath(path, Color(fill.toInt()).let { it.copy(alpha = it.alpha * alpha) }) }
        line?.let { stroke ->
            drawPath(path, Color(stroke.toInt()).let { it.copy(alpha = it.alpha * alpha) },
                style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

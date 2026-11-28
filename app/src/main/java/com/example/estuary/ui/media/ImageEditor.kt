package com.example.estuary.ui.media

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.estuary.R
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** A freehand line, in picture coordinates (0..1 of width and height). */
private class Line(val color: Color, val points: MutableList<Offset> = mutableStateListOf())

private enum class Tool { Crop, Draw }

private val PALETTE = listOf(Color.White, Color.Black, Color(0xFFE53935), Color(0xFFFFC107), Color(0xFF43A047), Color(0xFF1E88E5))

/** Line width, as a share of the picture's width. */
private const val LINE_WIDTH = 0.012f

/** Rotate, crop and draw on a picture before sending it. */
@Composable
fun ImageEditor(original: Bitmap, onDone: (Bitmap) -> Unit, onCancel: () -> Unit) {
    var bitmap by remember { mutableStateOf(original) }
    var crop by remember { mutableStateOf(Rect(0f, 0f, 1f, 1f)) }
    val lines = remember { mutableStateListOf<Line>() }
    var tool by remember { mutableStateOf(Tool.Crop) }
    var color by remember { mutableStateOf(PALETTE[2]) }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onCancel) { Icon(Icons.Default.Close, stringResource(R.string.action_cancel), tint = Color.White) }
                Text(stringResource(R.string.editor_title), color = Color.White, modifier = Modifier.weight(1f))
                IconButton(onClick = { onDone(render(bitmap, lines, crop)) }) {
                    Icon(Icons.Default.Check, stringResource(R.string.editor_done), tint = Color.White)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(16.dp)) {
                val density = LocalDensity.current
                val box = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
                val scale = min(box.width / bitmap.width, box.height / bitmap.height)
                val shown = Size(bitmap.width * scale, bitmap.height * scale)
                val origin = Offset((box.width - shown.width) / 2, (box.height - shown.height) / 2)
                val toPicture = { p: Offset -> Offset((p.x - origin.x) / shown.width, (p.y - origin.y) / shown.height) }
                val handle = with(density) { 28.dp.toPx() }
                val image = remember(bitmap) { bitmap.asImageBitmap() }
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(tool, bitmap) {
                            if (tool == Tool.Draw) {
                                detectDragGestures(
                                    onDragStart = { start -> lines += Line(color).also { it.points += toPicture(start) } },
                                ) { change, _ ->
                                    change.consume()
                                    lines.lastOrNull()?.points?.add(toPicture(change.position))
                                }
                            } else {
                                var grabbed = 0 // 1..4 corners, 5 the whole box
                                detectDragGestures(
                                    onDragStart = { start ->
                                        val r = crop
                                        val corners = listOf(
                                            Offset(r.left, r.top), Offset(r.right, r.top),
                                            Offset(r.left, r.bottom), Offset(r.right, r.bottom),
                                        ).map { Offset(origin.x + it.x * shown.width, origin.y + it.y * shown.height) }
                                        val near = corners.indexOfFirst { (it - start).getDistance() < handle * 1.5f }
                                        grabbed = when {
                                            near >= 0 -> near + 1
                                            toPicture(start).let { r.contains(it) } -> 5
                                            else -> 0
                                        }
                                    },
                                ) { change, drag ->
                                    change.consume()
                                    val dx = drag.x / shown.width
                                    val dy = drag.y / shown.height
                                    val r = crop
                                    val min = 0.1f
                                    crop = when (grabbed) {
                                        1 -> Rect((r.left + dx).coerceIn(0f, r.right - min), (r.top + dy).coerceIn(0f, r.bottom - min), r.right, r.bottom)
                                        2 -> Rect(r.left, (r.top + dy).coerceIn(0f, r.bottom - min), (r.right + dx).coerceIn(r.left + min, 1f), r.bottom)
                                        3 -> Rect((r.left + dx).coerceIn(0f, r.right - min), r.top, r.right, (r.bottom + dy).coerceIn(r.top + min, 1f))
                                        4 -> Rect(r.left, r.top, (r.right + dx).coerceIn(r.left + min, 1f), (r.bottom + dy).coerceIn(r.top + min, 1f))
                                        5 -> {
                                            val mx = dx.coerceIn(-r.left, 1f - r.right)
                                            val my = dy.coerceIn(-r.top, 1f - r.bottom)
                                            r.translate(mx, my)
                                        }
                                        else -> r
                                    }
                                }
                            }
                        },
                ) {
                    drawImage(
                        image,
                        dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                        dstSize = IntSize(shown.width.roundToInt(), shown.height.roundToInt()),
                    )
                    for (line in lines) {
                        if (line.points.size < 2) continue
                        val path = Path()
                        line.points.forEachIndexed { i, p ->
                            val x = origin.x + p.x * shown.width
                            val y = origin.y + p.y * shown.height
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, line.color, style = DrawStroke(width = LINE_WIDTH * shown.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    // Dim what the crop leaves out; frame and corner handles.
                    val r = Rect(
                        origin.x + crop.left * shown.width, origin.y + crop.top * shown.height,
                        origin.x + crop.right * shown.width, origin.y + crop.bottom * shown.height,
                    )
                    val dim = Color.Black.copy(alpha = 0.55f)
                    drawRect(dim, Offset(origin.x, origin.y), Size(shown.width, r.top - origin.y))
                    drawRect(dim, Offset(origin.x, r.bottom), Size(shown.width, origin.y + shown.height - r.bottom))
                    drawRect(dim, Offset(origin.x, r.top), Size(r.left - origin.x, r.height))
                    drawRect(dim, Offset(r.right, r.top), Size(origin.x + shown.width - r.right, r.height))
                    if (tool == Tool.Crop) {
                        drawRect(Color.White, r.topLeft, r.size, style = DrawStroke(width = 2.dp.toPx()))
                        listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight).forEach {
                            drawCircle(Color.White, radius = 7.dp.toPx(), center = it)
                        }
                    }
                }
            }
            if (tool == Tool.Draw) {
                Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    PALETTE.forEach { c ->
                        Box(
                            Modifier
                                .padding(horizontal = 6.dp)
                                .size(28.dp)
                                .background(c, CircleShape)
                                .border(if (c == color) 3.dp else 1.dp, Color.White, CircleShape)
                                .clickable { color = c },
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            ) {
                FilterChip(selected = tool == Tool.Crop, onClick = { tool = Tool.Crop }, label = { Text(stringResource(R.string.editor_crop)) })
                FilterChip(
                    selected = tool == Tool.Draw,
                    onClick = { tool = Tool.Draw },
                    label = { Text(stringResource(R.string.editor_draw)) },
                    leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(18.dp)) },
                )
                IconButton(onClick = {
                    // Quarter turn clockwise; the crop box and lines turn with the picture.
                    bitmap = rotate(bitmap)
                    val r = crop
                    crop = Rect(1f - r.bottom, r.left, 1f - r.top, r.right)
                    lines.forEach { line ->
                        val turned = line.points.map { Offset(1f - it.y, it.x) }
                        line.points.clear()
                        line.points.addAll(turned)
                    }
                }) { Icon(Icons.Default.Refresh, stringResource(R.string.editor_rotate), tint = Color.White) }
                IconButton(onClick = { if (lines.isNotEmpty()) lines.removeAt(lines.lastIndex) }, enabled = lines.isNotEmpty()) {
                    Text(stringResource(R.string.editor_undo), color = if (lines.isNotEmpty()) Color.White else Color.Gray)
                }
            }
        }
    }
}

private fun rotate(bitmap: Bitmap): Bitmap {
    val matrix = android.graphics.Matrix().apply { postRotate(90f) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/** The picture with the lines drawn in, cropped. */
private fun render(bitmap: Bitmap, lines: List<Line>, crop: Rect): Bitmap {
    val out = bitmap.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = android.graphics.Canvas(out)
    for (line in lines) {
        if (line.points.size < 2) continue
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = line.color.toArgb()
            style = Paint.Style.STROKE
            strokeWidth = LINE_WIDTH * out.width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = android.graphics.Path()
        line.points.forEachIndexed { i, p ->
            if (i == 0) path.moveTo(p.x * out.width, p.y * out.height) else path.lineTo(p.x * out.width, p.y * out.height)
        }
        canvas.drawPath(path, paint)
    }
    val full = abs(crop.left) < 0.001f && abs(crop.top) < 0.001f && abs(crop.right - 1f) < 0.001f && abs(crop.bottom - 1f) < 0.001f
    if (full) return out
    val x = (crop.left * out.width).roundToInt().coerceIn(0, out.width - 1)
    val y = (crop.top * out.height).roundToInt().coerceIn(0, out.height - 1)
    val w = (crop.width * out.width).roundToInt().coerceIn(1, out.width - x)
    val h = (crop.height * out.height).roundToInt().coerceIn(1, out.height - y)
    return Bitmap.createBitmap(out, x, y, w, h)
}

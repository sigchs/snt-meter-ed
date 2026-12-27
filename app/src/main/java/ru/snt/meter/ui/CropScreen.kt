package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as GeomRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import kotlin.math.max
import kotlin.math.min

@Composable
fun CropScreen(bitmap: Bitmap, onDone: (Bitmap) -> Unit, onCancel: () -> Unit) {
    var zone by remember(bitmap) { mutableStateOf<GeomRect?>(null) }
    var searching by remember { mutableStateOf(true) }
    var dragPoints by remember { mutableStateOf(listOf<Offset>()) }
    var manualCrop by remember { mutableStateOf<GeomRect?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var busy by remember { mutableStateOf(false) }

    // нейтральный бледно-фиолетовый цвет рамки и обводки
    val frameColor = Color(0xFFB39DDB)

    androidx.compose.runtime.LaunchedEffect(bitmap) {
        val r = OcrEngine.detectZone(bitmap)
        zone = r?.let { GeomRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
        searching = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Обведите цифры, если рамка не попала", style = MaterialTheme.typography.bodyMedium)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onSizeChanged { boxSize = it }
                .pointerInput(bitmap) {
                    if (!searching) {
                        detectDragGestures(
                            onDragStart = { off ->
                                dragPoints = listOf(off)
                                manualCrop = null
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                dragPoints = dragPoints + change.position
                            },
                            onDragEnd = {
                                if (dragPoints.size > 2) {
                                    manualCrop = boundsOf(dragPoints)
                                }
                            }
                        )
                    }
                }
        ) {
            val scale = fitScale(bitmap, boxSize)
            val dx = (boxSize.width - bitmap.width * scale) / 2f
            val dy = (boxSize.height - bitmap.height * scale) / 2f

            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                fun toScreen(r: GeomRect): GeomRect = GeomRect(
                    left = r.left * scale + dx,
                    top = r.top * scale + dy,
                    right = r.right * scale + dx,
                    bottom = r.bottom * scale + dy
                )
                // авто-рамка скрывается, как только пользователь начал обводить
                val shown = if (dragPoints.size > 2) null else (manualCrop ?: zone)
                if (shown != null) {
                    val sr = toScreen(shown)
                    // мягкая заливка выбранной области
                    drawRect(frameColor.copy(alpha = 0.10f), topLeft = sr.topLeft, size = sr.size)
                    // толстая бледно-фиолетовая рамка
                    drawRect(frameColor, topLeft = sr.topLeft, size = sr.size,
                        style = Stroke(width = 12.dp.toPx()))
                    // тонкая белая сердцевина — рамка видна на любом фоне
                    drawRect(Color.White, topLeft = sr.topLeft, size = sr.size,
                        style = Stroke(width = 3.dp.toPx()))
                }
                if (dragPoints.size > 1) {
                    for (i in 0 until dragPoints.size - 1) {
                        drawLine(frameColor, dragPoints[i], dragPoints[i + 1],
                            strokeWidth = 10.dp.toPx(), cap = StrokeCap.Round)
                    }
                }
            }

            if (searching || busy) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(44.dp)
                )
            }
        }

        Text(
            when {
                searching -> "Ищем зону показаний…"
                zone == null && manualCrop == null -> "Зону найти не удалось — обведите цифры пальцем"
                else -> "Рамка установлена. Можно обвести область заново."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { manualCrop = null; dragPoints = emptyList() },
                enabled = zone != null && !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона") }
            OutlinedButton(
                onClick = { manualCrop = null; dragPoints = emptyList() },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс") }
            Button(
                onClick = {
                    val scale = fitScale(bitmap, boxSize)
                    val dx = (boxSize.width - bitmap.width * scale) / 2f
                    val dy = (boxSize.height - bitmap.height * scale) / 2f
                    fun toImage(r: GeomRect): Rect = Rect(
                        ((r.left - dx) / scale).toInt(),
                        ((r.top - dy) / scale).toInt(),
                        ((r.right - dx) / scale).toInt(),
                        ((r.bottom - dy) / scale).toInt()
                    )
                    val sel = manualCrop ?: zone
                    val cropped = if (sel != null) {
                        ImageUtils.cropBitmap(bitmap, toImage(sel))
                    } else bitmap
                    busy = true
                    onDone(cropped)
                },
                enabled = !searching && !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Распознать") }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Отмена") }
    }
}

private fun fitScale(bitmap: Bitmap, boxSize: IntSize): Float {
    if (boxSize.width <= 0 || boxSize.height <= 0) return 1f
    val sw = boxSize.width.toFloat() / bitmap.width
    val sh = boxSize.height.toFloat() / bitmap.height
    return min(sw, sh)
}

private fun boundsOf(points: List<Offset>): GeomRect {
    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
    var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
    points.forEach {
        l = min(l, it.x); t = min(t, it.y)
        r = max(r, it.x); b = max(b, it.y)
    }
    return GeomRect(l, t, r, b)
}

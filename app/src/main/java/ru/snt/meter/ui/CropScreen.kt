package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as GeomRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CropScreen(bitmap: Bitmap, onDone: (Bitmap) -> Unit, onCancel: () -> Unit) {
    var zone by remember(bitmap) { mutableStateOf<GeomRect?>(null) }
    var searching by remember { mutableStateOf(true) }
    var dragPoints by remember { mutableStateOf(listOf<Offset>()) }
    var manualCrop by remember { mutableStateOf<GeomRect?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var busy by remember { mutableStateOf(false) }
    // счётчик перезапусков автопоиска: кнопка «Автозона» пробует снова
    var zoneAttempt by remember { mutableStateOf(0) }

    // зум и панорамирование: визуальный слой, координаты рамки хранятся в пикселях снимка
    var zoom by remember(bitmap) { mutableStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    val frameColor = Color(0xFFB39DDB)

    LaunchedEffect(bitmap, zoneAttempt) {
        searching = true
        zone = OcrEngine.detectZone(bitmap)?.let {
            GeomRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }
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
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var drawing = false
                        var zooming = false
                        dragPoints = listOf(down.position)
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                // щипок: зум вокруг точки между пальцами + сдвиг
                                zooming = true
                                drawing = false
                                dragPoints = emptyList()
                                val oldScale = zoom
                                val z = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (z != 1f) {
                                    val newScale = (zoom * z).coerceIn(1f, 8f)
                                    val c = event.calculateCentroid(useCurrent = true)
                                    // точка под центром жеста остаётся под ним
                                    offset = c - (c - offset) * (newScale / oldScale)
                                    zoom = newScale
                                }
                                offset += pan
                                offset = clampOffset(offset, boxSize, bitmap, zoom)
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1) {
                                val ch = pressed[0]
                                if (zooming || zoom > 1f) {
                                    // один палец при увеличенном кадре — панорамирование
                                    offset += ch.positionChange()
                                    offset = clampOffset(offset, boxSize, bitmap, zoom)
                                    ch.consume()
                                } else {
                                    // один палец на 1x — рисование рамки
                                    drawing = true
                                    dragPoints = dragPoints + ch.position
                                    ch.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        if (drawing && dragPoints.size > 2) {
                            manualCrop = boundsOf(dragPoints)
                        }
                    }
                }
        ) {
            val fit = fitScale(bitmap, boxSize)
            val dx = (boxSize.width - bitmap.width * fit) / 2f
            val dy = (boxSize.height - bitmap.height * fit) / 2f

            // снимок: размер по вписыванию, зум поверх — точка (0,0) кадра остаётся якорем
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .offset { IntOffset((dx + offset.x).roundToInt(), (dy + offset.y).roundToInt()) }
                    .size(
                        with(LocalDensity.current) { (bitmap.width * fit).toDp() },
                        with(LocalDensity.current) { (bitmap.height * fit).toDp() }
                    )
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                fun toScreen(r: GeomRect): GeomRect = GeomRect(
                    left = r.left * fit * zoom + dx + offset.x,
                    top = r.top * fit * zoom + dy + offset.y,
                    right = r.right * fit * zoom + dx + offset.x,
                    bottom = r.bottom * fit * zoom + dy + offset.y
                )
                val shown = if (dragPoints.size > 2) null else (manualCrop ?: zone)
                if (shown != null) {
                    val sr = toScreen(shown)
                    drawRect(frameColor.copy(alpha = 0.10f), topLeft = sr.topLeft, size = sr.size)
                    drawRect(frameColor, topLeft = sr.topLeft, size = sr.size,
                        style = Stroke(width = 12.dp.toPx()))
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

            // индикатор зума: тап сбрасывает к 1x
            Surface(
                onClick = { zoom = 1f; offset = Offset.Zero },
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
            ) {
                Text(
                    if (zoom == 1f) "1x" else "%.1fx".format(zoom),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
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
        Text(
            "Два пальца — увеличить, один — двигать или обводить",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { manualCrop = null; dragPoints = emptyList(); zoneAttempt++ },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона") }
            OutlinedButton(
                onClick = { zone = null; manualCrop = null; dragPoints = emptyList() },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс") }
            Button(
                onClick = {
                    val fit = fitScale(bitmap, boxSize)
                    val dx = (boxSize.width - bitmap.width * fit) / 2f
                    val dy = (boxSize.height - bitmap.height * fit) / 2f
                    fun toImage(p: Offset): Offset = Offset(
                        (p.x - dx - offset.x) / (fit * zoom),
                        (p.y - dy - offset.y) / (fit * zoom)
                    )
                    val sel = manualCrop ?: zone
                    val cropped = if (sel != null) {
                        val tl = toImage(Offset(sel.left, sel.top))
                        val br = toImage(Offset(sel.right, sel.bottom))
                        val r = Rect(
                            tl.x.roundToInt(), tl.y.roundToInt(),
                            br.x.roundToInt(), br.y.roundToInt()
                        )
                        ImageUtils.cropBitmap(bitmap, r)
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

/** Ограничение сдвига: изображение не должно уходить за края окна. */
private fun clampOffset(cur: Offset, box: IntSize, bmp: Bitmap, zoom: Float): Offset {
    val fit = fitScale(bmp, box)
    val maxX = max(0f, (bmp.width * fit * zoom - box.width) / 2f)
    val maxY = max(0f, (bmp.height * fit * zoom - box.height) / 2f)
    return Offset(cur.x.coerceIn(-maxX, maxX), cur.y.coerceIn(-maxY, maxY))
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

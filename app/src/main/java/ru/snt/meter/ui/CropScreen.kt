package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Экран обрезки: авто-зона из OcrEngine с возможностью обвести рамку пальцем,
 * зум щипком (1x..8x) и панорамирование при увеличенном кадре.
 * Рамка хранится в долях снимка (0..1), поэтому зум на результат не влияет.
 */
@Composable
fun CropScreen(
    photoFile: File,
    autoZone: GeomRect?,
    onConfirm: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    var bmp by remember(photoFile) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(photoFile) { mutableStateOf(false) }
    LaunchedEffect(photoFile) {
        bmp = ImageUtils.decodeDownscaled(photoFile)
        failed = bmp == null
    }

    var zone by remember(photoFile) { mutableStateOf<GeomRect?>(autoZone) }
    var searching by remember { mutableStateOf(true) }
    var dragPoints by remember(photoFile) { mutableStateOf(listOf<Offset>()) }
    var manualCrop by remember(photoFile) { mutableStateOf<GeomRect?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var busy by remember { mutableStateOf(false) }
    var zoneAttempt by remember(photoFile) { mutableStateOf(0) }

    // если зону передали снаружи — она в долях снимка 0..1, принимаем как есть
    LaunchedEffect(autoZone) { if (autoZone != null) zone = autoZone }

    // зум и панорамирование — только визуальный слой
    var zoom by remember(photoFile) { mutableStateOf(1f) }
    var offset by remember(photoFile) { mutableStateOf(Offset.Zero) }

    val TextEnabled = Color(0xFFF1EDFF)
    val TextDisabled = Color(0xFFB9B2CF)
    val manualColor = Color(0xFFFF7A00)
    val autoColor = Color(0xFF2196F3)

    LaunchedEffect(bmp, zoneAttempt) {
        val b = bmp ?: return@LaunchedEffect
        searching = true
        val z = withContext(Dispatchers.IO) { OcrEngine.detectZone(b) }
        zone = z?.let {
            GeomRect(
                it.left.toFloat() / b.width,
                it.top.toFloat() / b.height,
                it.right.toFloat() / b.width,
                it.bottom.toFloat() / b.height
            )
        }
        searching = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Обведите цифры одним пальцем или примите автозону. Щипок — зум, двойной тап — сброс.", style = MaterialTheme.typography.bodyMedium)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onSizeChanged { boxSize = it }
        ) {
            val b = bmp
            when {
                failed -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Не удалось открыть фото", color = MaterialTheme.colorScheme.error)
                }
                b == null -> Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
                else -> CropStage(
                    bitmap = b,
                    boxSize = boxSize,
                    zoom = zoom,
                    offset = offset,
                    manualColor = manualColor,
                    autoColor = autoColor,
                    searching = searching,
                    busy = busy,
                    zone = zone,
                    manualCrop = manualCrop,
                    dragPoints = dragPoints,
                    onZone = { zone = it },
                    onManualCrop = { manualCrop = it },
                    onZoom = { z, off -> zoom = z; offset = off },
                    onDrag = { pts -> dragPoints = pts },
                    onBusy = { busy = it }
                )
            }
        }

        Text(
            when {
                failed -> ""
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

        val canAuto = !busy && bmp != null
        val canRecognize = !searching && !busy && bmp != null && (manualCrop != null || zone != null)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { manualCrop = null; dragPoints = emptyList(); zoneAttempt++ },
                enabled = canAuto,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона", color = if (canAuto) TextEnabled else TextDisabled) }
            OutlinedButton(
                onClick = { zone = null; manualCrop = null; dragPoints = emptyList() },
                enabled = canAuto,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс", color = if (canAuto) TextEnabled else TextDisabled) }
            Button(
                onClick = {
                    val b = bmp ?: return@Button
                    val sel = manualCrop ?: zone
                    val cropped = if (sel != null) {
                        val left = (sel.left * b.width).roundToInt()
                            .coerceIn(0, b.width - 1)
                        val top = (sel.top * b.height).roundToInt()
                            .coerceIn(0, b.height - 1)
                        val right = (sel.right * b.width).roundToInt()
                            .coerceIn(left + 1, b.width)
                        val bottom = (sel.bottom * b.height).roundToInt()
                            .coerceIn(top + 1, b.height)
                        ImageUtils.cropBitmap(b, Rect(left, top, right, bottom))
                    } else b
                    busy = true
                    onConfirm(cropped)
                },
                enabled = canRecognize,
                colors = ButtonDefaults.buttonColors(
                    contentColor = Color(0xFF241C3B)
                ),
                modifier = Modifier.weight(1f)
            ) { Text(if (manualCrop != null) "Распознать (выбранная зона)" else "Распознать", color = if (canRecognize) Color(0xFF241C3B) else TextDisabled) }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text("Отмена", color = TextEnabled)
        }
    }
}

/** Кадр с жестами зума/панорамирования и рамкой зоны. */
@Composable
private fun CropStage(
    bitmap: Bitmap,
    boxSize: IntSize,
    zoom: Float,
    offset: Offset,
    manualColor: Color,
    autoColor: Color,
    searching: Boolean,
    busy: Boolean,
    zone: GeomRect?,
    manualCrop: GeomRect?,
    dragPoints: List<Offset>,
    onZone: (GeomRect?) -> Unit,
    onManualCrop: (GeomRect?) -> Unit,
    onZoom: (Float, Offset) -> Unit,
    onDrag: (List<Offset>) -> Unit,
    onBusy: (Boolean) -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        val fit = fitScale(bitmap, boxSize)
        val dx = (boxSize.width - bitmap.width * fit) / 2f
        val dy = (boxSize.height - bitmap.height * fit) / 2f

        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .offset { IntOffset((dx + offset.x).roundToInt(), (dy + offset.y).roundToInt()) }
                .size(
                    with(LocalDensity.current) { (bitmap.width * fit * zoom).toDp() },
                    with(LocalDensity.current) { (bitmap.height * fit * zoom).toDp() }
                )
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            fun toScreen(p: Offset): Offset = Offset(
                p.x * fit * zoom + dx + offset.x,
                p.y * fit * zoom + dy + offset.y
            )
            val shown = if (dragPoints.size > 2) null else (manualCrop ?: zone)
            if (shown != null) {
                val tl = toScreen(Offset(shown.left, shown.top))
                val br = toScreen(Offset(shown.right, shown.bottom))
                val r = GeomRect(tl.x, tl.y, br.x, br.y)
                val c = if (manualCrop != null) manualColor else autoColor
                drawRect(c.copy(alpha = 0.10f), topLeft = r.topLeft, size = r.size)
                drawRect(c, topLeft = r.topLeft, size = r.size,
                    style = Stroke(width = 12.dp.toPx()))
                drawRect(Color.White, topLeft = r.topLeft, size = r.size,
                    style = Stroke(width = 3.dp.toPx()))
            }
            if (dragPoints.size > 1) {
                // подложка тёмным, поверх — ярко-оранжевая линия
                for (i in 0 until dragPoints.size - 1) {
                    drawLine(Color(0xCC1A1330), dragPoints[i], dragPoints[i + 1],
                        strokeWidth = 14.dp.toPx(), cap = StrokeCap.Round)
                }
                for (i in 0 until dragPoints.size - 1) {
                    drawLine(manualColor, dragPoints[i], dragPoints[i + 1],
                        strokeWidth = 8.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }

        if (searching || busy) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(44.dp)
            )
        }

        // жесты: в отдельном слое поверх снимка, чтобы не мешать кнопкам
        Box(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(bitmap) {
                    detectTapGestures(onDoubleTap = { onZoom(1f, Offset.Zero) })
                }
                .pointerInput(bitmap, boxSize) {
                    val fit0 = fitScale(bitmap, boxSize)
                    val d = Offset(
                        (boxSize.width - bitmap.width * fit0) / 2f,
                        (boxSize.height - bitmap.height * fit0) / 2f
                    )
                    fun toFrac(p: Offset): Offset {
                        val bw = bitmap.width * fit0 * zoom
                        val bh = bitmap.height * fit0 * zoom
                        return Offset(
                            ((p.x - d.x - offset.x) / bw).coerceIn(0f, 1f),
                            ((p.y - d.y - offset.y) / bh).coerceIn(0f, 1f)
                        )
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var drawing = false
                        var zooming = false
                        onDrag(listOf(down.position))
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                zooming = true
                                drawing = false
                                onDrag(emptyList())
                                val z = event.calculateZoom()
                                if (z != 1f) {
                                    val oldScale = zoom
                                    val newScale = (zoom * z).coerceIn(1f, 8f)
                                    val c = event.calculateCentroid(useCurrent = true) - d
                                    onZoom(
                                        newScale,
                                        c - (c - offset) * (newScale / oldScale)
                                    )
                                }
                                onZoom(zoom, clampOffset(
                                    offset + event.calculatePan(), boxSize, bitmap, zoom))
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1) {
                                val ch = pressed[0]
                                if (zooming || zoom > 1.01f) {
                                    onZoom(
                                        zoom,
                                        clampOffset(offset + ch.positionChange(),
                                            boxSize, bitmap, zoom)
                                    )
                                    ch.consume()
                                } else {
                                    drawing = true
                                    onDrag(dragPoints + ch.position)
                                    ch.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        if (drawing && dragPoints.size > 2) {
                            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
                            var r = -Float.MAX_VALUE; var btm = -Float.MAX_VALUE
                            dragPoints.forEach { p ->
                                val f = toFrac(p)
                                l = min(l, f.x); t = min(t, f.y)
                                r = max(r, f.x); btm = max(btm, f.y)
                            }
                            if (r - l > 0.03f && btm - t > 0.03f) {
                                onManualCrop(GeomRect(l, t, r, btm))
                            }
                            onDrag(emptyList())
                        }
                    }
                }
        )

        // плашка зума — поверх жестового слоя, тап по ней сбрасывает масштаб
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    MaterialTheme.shapes.small
                )
                .clickable { onZoom(1f, Offset.Zero) }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                if (zoom <= 1.01f) "1x" else "%.1fx".format(zoom),
                style = MaterialTheme.typography.labelMedium
            )
        }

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

package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Экран обрезки: авто-зона из OcrEngine с возможностью обвести рамку пальцем,
 * зум щипком (1x..8x) и панорамирование при увеличенном кадре.
 * Рамка хранится в долях снимка (0..1), поэтому зум на результат не влияет.
 *
 * Важно: внутри pointerInput все "живые" значения (зум, сдвиг, точки обводки,
 * колбэки) читаются через rememberUpdatedState — иначе они застывают в момент
 * запуска жестового блока и обводка/зум ломаются (классическая ловушка Compose).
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

    var zone by remember(photoFile) { mutableStateOf<GeomRect?>(null) }
    var searching by remember { mutableStateOf(true) }
    var dragPoints by remember(photoFile) { mutableStateOf(listOf<Offset>()) }
    var manualCrop by remember(photoFile) { mutableStateOf<GeomRect?>(autoZone) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var busy by remember { mutableStateOf(false) }
    var zoneAttempt by remember(photoFile) { mutableStateOf(0) }

    // зум и панорамирование — только визуальный слой
    var zoom by rememberSaveable(photoFile) { mutableStateOf(1f) }
    var offset by rememberSaveable(photoFile) { mutableStateOf(Offset.Zero) }

    val frameColor = Color(0xFFB39DDB)

    LaunchedEffect(bmp, zoneAttempt) {
        val b = bmp ?: return@LaunchedEffect
        searching = true
        val z = OcrEngine.detectZone(b)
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
        Text("Обведите цифры, если рамка не попала", style = MaterialTheme.typography.bodyMedium)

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
                    frameColor = frameColor,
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
            "Два пальца — увеличить, один — обводить (на 1x) или двигать кадр",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { manualCrop = null; dragPoints = emptyList(); zoneAttempt++ },
                enabled = !busy && bmp != null,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона") }
            OutlinedButton(
                onClick = { zone = null; manualCrop = null; dragPoints = emptyList() },
                enabled = !busy && bmp != null,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс") }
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
                enabled = !searching && !busy && bmp != null && (manualCrop != null || zone != null),
                modifier = Modifier.weight(1f)
            ) { Text("Распознать") }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Отмена") }
    }
}

/** Кадр с жестами зума/панорамирования и рамкой зоны. */
@Composable
private fun CropStage(
    bitmap: Bitmap,
    boxSize: IntSize,
    zoom: Float,
    offset: Offset,
    frameColor: Color,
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
                drawRect(frameColor.copy(alpha = 0.10f), topLeft = r.topLeft, size = r.size)
                drawRect(frameColor, topLeft = r.topLeft, size = r.size,
                    style = Stroke(width = 12.dp.toPx()))
                drawRect(Color.White, topLeft = r.topLeft, size = r.size,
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

        // ЖЕСТОВЫЙ СЛОЙ: добавлен раньше плашки зума, чтобы тап по плашке доходил
        Box(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(bitmap, boxSize) {
                    val fit0 = fitScale(bitmap, boxSize)
                    val d = Offset(
                        (boxSize.width - bitmap.width * fit0) / 2f,
                        (boxSize.height - bitmap.height * fit0) / 2f
                    )
                    // живые значения и колбэки — через rememberUpdatedState,
                    // иначе они застывают в момент запуска блока
                    val zoomCur = rememberUpdatedState(zoom)
                    val offsetCur = rememberUpdatedState(offset)
                    val onZoomCur = rememberUpdatedState(onZoom)
                    val onDragCur = rememberUpdatedState(onDrag)
                    val onManualCropCur = rememberUpdatedState(onManualCrop)
                    fun toFrac(p: Offset): Offset {
                        val bw = bitmap.width * fit0 * zoomCur.value
                        val bh = bitmap.height * fit0 * zoomCur.value
                        return Offset(
                            ((p.x - d.x - offsetCur.value.x) / bw).coerceIn(0f, 1f),
                            ((p.y - d.y - offsetCur.value.y) / bh).coerceIn(0f, 1f)
                        )
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var drawing = false
                        var zooming = false
                        // точки обводки накапливаем в локальном списке —
                        // чтение состояния внутри жеста ненадёжно
                        val pts = ArrayList<Offset>()
                        pts.add(down.position)
                        onDragCur.value(pts.toList())
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                zooming = true
                                drawing = false
                                pts.clear()
                                onDragCur.value(emptyList())
                                val zc = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (zc != 1f) {
                                    // масштаб вокруг точки между пальцами + сдвиг одним шагом
                                    val oldScale = zoomCur.value
                                    val newScale = (oldScale * zc).coerceIn(1f, 8f)
                                    val c = event.calculateCentroid(useCurrent = true) - d
                                    val newOff = c - (c - offsetCur.value) * (newScale / oldScale) + pan
                                    onZoomCur.value(newScale, clampOffset(newOff, boxSize, bitmap, newScale))
                                } else {
                                    onZoomCur.value(
                                        zoomCur.value,
                                        clampOffset(offsetCur.value + pan, boxSize, bitmap, zoomCur.value)
                                    )
                                }
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1) {
                                val ch = pressed[0]
                                if (zooming || zoomCur.value > 1.01f) {
                                    // при увеличении один палец двигает кадр
                                    onZoomCur.value(
                                        zoomCur.value,
                                        clampOffset(offsetCur.value + ch.positionChange(), boxSize, bitmap, zoomCur.value)
                                    )
                                    ch.consume()
                                } else {
                                    drawing = true
                                    pts.add(ch.position)
                                    onDragCur.value(pts.toList())
                                    ch.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        // конец обводки: рамка из точек + убрать штрих с экрана
                        if (drawing && pts.size > 2) {
                            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
                            var r = -Float.MAX_VALUE; var btm = -Float.MAX_VALUE
                            pts.forEach { p ->
                                val f = toFrac(p)
                                l = min(l, f.x); t = min(t, f.y)
                                r = max(r, f.x); btm = max(btm, f.y)
                            }
                            if (r - l > 0.03f && btm - t > 0.03f) {
                                onManualCropCur.value(GeomRect(l, t, r, btm))
                            }
                        }
                        onDragCur.value(emptyList())
                    }
                }
        )

        // Плашка зума — ПОСЛЕ жестового слоя, чтобы тап по ней доходил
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

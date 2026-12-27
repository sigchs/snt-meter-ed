package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.snt.meter.OcrEngine
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Рамка зоны в долях снимка (0..1). */
private data class FrameF(val l: Float, val t: Float, val r: Float, val b: Float) {
    fun clamped(): FrameF = FrameF(
        l.coerceIn(0f, 1f), t.coerceIn(0f, 1f), r.coerceIn(0f, 1f), b.coerceIn(0f, 1f)
    )
    val w: Float get() = (r - l).coerceAtLeast(0f)
    val h: Float get() = (b - t).coerceAtLeast(0f)
}

private fun decodeDownscaledMax(file: File, maxSide: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            while (max(bounds.outWidth / (sample * 2), bounds.outHeight / (sample * 2)) >= maxSide)
                sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.path, opts)
    } catch (e: Exception) {
        null
    }
}

/**
 * Экран выбора зоны распознавания.
 * Зум — щипком (1x-8x), вокруг точки между пальцами; один палец при увеличении —
 * панорамирование; один палец при 1x — рисование рамки. Двойной тап или тап по
 * плашке — сброс зума. Рамка хранится в долях снимка, зум на кроп не влияет.
 * Кроп строится по ручной рамке в приоритете, иначе по авто-зоне.
 */
@Composable
fun CropScreen(
    photoFile: File,
    autoZone: Rect?,
    onConfirm: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<FrameF?>(null) }
    var autoRect by remember { mutableStateOf<FrameF?>(null) }
    var stroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var zoom by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var zoneTick by remember { mutableStateOf(0) }
    var zoneBusy by remember { mutableStateOf(false) }
    var usedParam by remember { mutableStateOf(autoZone != null) }

    // загрузка снимка
    LaunchedEffect(photoFile) {
        if (bitmap == null) {
            val b = withContext(Dispatchers.IO) { decodeDownscaledMax(photoFile, 1600) }
            bitmap = b
            if (b == null) loadFailed = true
        }
    }

    // авто-зона: первый показ из параметра, далее и по кнопке — поиск заново
    LaunchedEffect(bitmap, zoneTick) {
        val b = bitmap ?: return@LaunchedEffect
        zoneBusy = true
        val rect: Rect? = if (zoneTick == 0 && autoZone != null) autoZone
        else withContext(Dispatchers.IO) { OcrEngine.detectZone(b) }
        autoRect = rect?.let {
            FrameF(
                it.left.toFloat() / b.width,
                it.top.toFloat() / b.height,
                it.right.toFloat() / b.width,
                it.bottom.toFloat() / b.height
            ).clamped()
        }
        zoneBusy = false
    }

    // вписывание снимка в бокс
    val fit = remember(bitmap, boxSize) {
        val b = bitmap
        if (b == null || boxSize.width == 0 || boxSize.height == 0) 1f
        else min(
            boxSize.width.toFloat() / b.width,
            boxSize.height.toFloat() / b.height
        )
    }

    val bmpState = rememberUpdatedState(bitmap)
    val fitState = rememberUpdatedState(fit)
    val boxState = rememberUpdatedState(boxSize)
    val zoomState = rememberUpdatedState(zoom)
    val offsetState = rememberUpdatedState(offset)

    // центрирование при сбросе к 1x
    LaunchedEffect(fit, boxSize, bitmap) {
        val b = bitmap ?: return@LaunchedEffect
        if (zoom <= 1.001f) {
            offset = Offset(
                (boxSize.width - b.width * fit) / 2f,
                (boxSize.height - b.height * fit) / 2f
            )
        }
    }

    val accent = MaterialTheme.colorScheme.primary
    val accentSoft = accent.copy(alpha = 0.55f)

    Column(Modifier.fillMaxSize().padding(16.dp)) {

        // строка подсказки
        Text(
            if (zoneBusy) "Ищу зону..." else
                "Один палец — рамка · щипок — зум · тап по 1x — сброс",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF14121F))
                .onSizeChanged { boxSize = it }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var pz = zoomState.value
                        var pox = offsetState.value.x
                        var poy = offsetState.value.y
                        var prevDist = -1f
                        if (pz <= 1.001f) {
                            // рисование рамки одним пальцем
                            var minX = down.position.x
                            var maxX = down.position.x
                            var minY = down.position.y
                            var maxY = down.position.y
                            stroke = listOf(down.position)
                            while (true) {
                                val e = awaitPointerEvent()
                                val pressed = e.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val ch = pressed[0]
                                val d = ch.positionChange()
                                if (d.getDistance() > 0.4f) {
                                    val x = ch.position.x
                                    val y = ch.position.y
                                    if (x < minX) minX = x
                                    if (x > maxX) maxX = x
                                    if (y < minY) minY = y
                                    if (y > maxY) maxY = y
                                    stroke = listOf(
                                        Offset(minX, minY), Offset(maxX, minY),
                                        Offset(maxX, maxY), Offset(minX, maxY)
                                    )
                                }
                                e.changes.forEach { it.consume() }
                            }
                            stroke = emptyList()
                            val b = bmpState.value
                            if (b != null && maxX - minX > 24 && maxY - minY > 24) {
                                val dw = b.width * fitState.value
                                val dh = b.height * fitState.value
                                frame = FrameF(
                                    ((minX - pox) / dw).coerceIn(0f, 1f),
                                    ((minY - poy) / dh).coerceIn(0f, 1f),
                                    ((maxX - pox) / dw).coerceIn(0f, 1f),
                                    ((maxY - poy) / dh).coerceIn(0f, 1f)
                                )
                            }
                        } else {
                            // зум щипком и панорамирование одним пальцем
                            while (true) {
                                val e = awaitPointerEvent()
                                val pressed = e.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val b = bmpState.value ?: break
                                val base = fitState.value
                                if (pressed.size >= 2) {
                                    val a = pressed[0].position
                                    val c = pressed[1].position
                                    val dist = sqrt(
                                        (a.x - c.x) * (a.x - c.x) + (a.y - c.y) * (a.y - c.y)
                                    )
                                    if (prevDist > 0f && dist > 0f) {
                                        val newZ = (pz * dist / prevDist).coerceIn(1f, 8f)
                                        val focalX = (a.x + c.x) / 2f
                                        val focalY = (a.y + c.y) / 2f
                                        val relX = (focalX - pox) / (b.width * base * pz)
                                        val relY = (focalY - poy) / (b.height * base * pz)
                                        pz = newZ
                                        pox = focalX - relX * b.width * base * pz
                                        poy = focalY - relY * b.height * base * pz
                                    }
                                    prevDist = dist
                                } else {
                                    val d = pressed[0].positionChange()
                                    pox += d.x
                                    poy += d.y
                                }
                                // ограничение: снимок закрывает бокс
                                val dw = b.width * base * pz
                                val dh = b.height * base * pz
                                val bw = boxState.value.width.toFloat()
                                val bh = boxState.value.height.toFloat()
                                if (dw <= bw) pox = (bw - dw) / 2f else pox = pox.coerceIn(bw - dw, 0f)
                                if (dh <= bh) poy = (bh - dh) / 2f else poy = poy.coerceIn(bh - dh, 0f)
                                zoom = pz
                                offset = Offset(pox, poy)
                                e.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
        ) {
            bitmap?.let { b ->
                val density = LocalDensity.current
                val dwDp = with(density) { (b.width * fit * zoom).toDp() }
                val dhDp = with(density) { (b.height * fit * zoom).toDp() }
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .size(dwDp, dhDp)
                        .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                )
            } ?: Box(
                Modifier.matchParentSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (loadFailed) "Не удалось открыть фото"
                    else "Загрузка фото...",
                    color = MaterialTheme.colorScheme.outline
                )
            }

            // оверлей: авто-зона, ручная рамка, штрих
            Canvas(Modifier.matchParentSize()) {
                val b = bmpState.value ?: return@Canvas
                val z = zoomState.value
                val o = offsetState.value
                val dw = b.width * fitState.value * z
                val dh = b.height * fitState.value * z
                fun fx(v: Float) = o.x + v * dw
                fun fy(v: Float) = o.y + v * dh
                // авто-зона — пока нет ручной рамки
                val auto = if (frame == null) autoRect else null
                auto?.let { a ->
                    drawRect(
                        color = accentSoft,
                        topLeft = Offset(fx(a.l), fy(a.t)),
                        size = Size(a.w * dw, a.h * dh),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                // ручная рамка
                frame?.let { f ->
                    drawRect(
                        color = accent,
                        topLeft = Offset(fx(f.l), fy(f.t)),
                        size = Size(f.w * dw, f.h * dh),
                        style = Stroke(width = 3.dp.toPx())
                    )
                }
            }

            // плашка зума — над оверлеем, тап по ней сбрасывает
            if (zoom > 1.01f) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .background(Color(0xB3371A4F), MaterialTheme.shapes.small)
                        .clickable {
                            zoom = 1f
                            val b = bitmap
                            if (b != null) offset = Offset(
                                (boxSize.width - b.width * fit) / 2f,
                                (boxSize.height - b.height * fit) / 2f
                            )
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "%.1fx".format(zoom),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        // КНОПКИ — верхний уровень Column: обычный Compose-контекст
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { zoneTick++; usedParam = false },
                enabled = !zoneBusy && bitmap != null,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона") }
            OutlinedButton(
                onClick = { frame = null },
                enabled = frame != null,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс") }
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f)
            ) { Text("Отмена") }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val f = frame ?: autoRect ?: return@Button
                val b = bitmap ?: return@Button
                val l = (f.l * b.width).roundToInt().coerceIn(0, b.width - 2)
                val t = (f.t * b.height).roundToInt().coerceIn(0, b.height - 2)
                val r = (f.r * b.width).roundToInt().coerceIn(l + 2, b.width)
                val bt = (f.b * b.height).roundToInt().coerceIn(t + 2, b.height)
                val crop = Bitmap.createBitmap(b, l, t, r - l, bt - t)
                onConfirm(crop)
            },
            enabled = (frame != null || autoRect != null) && bitmap != null && !loadFailed,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Распознать") }
    }
}

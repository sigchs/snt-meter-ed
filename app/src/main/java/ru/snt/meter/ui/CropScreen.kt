package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Переводит прямоугольник из пикселей снимка в доли 0..1 (независимо от зума). */
private fun normalizeZone(r: Rect?, bmp: Bitmap): Rect? {
    if (r == null || bmp.width == 0 || bmp.height == 0) return null
    return Rect(
        (r.left / bmp.width).coerceIn(0f, 1f),
        (r.top / bmp.height).coerceIn(0f, 1f),
        (r.right / bmp.width).coerceIn(0f, 1f),
        (r.bottom / bmp.height).coerceIn(0f, 1f)
    )
}

/** Экран обрезки: фото, зум, ручная обводка зоны, распознавание. */
@Composable
fun CropScreen(
    photoFile: File,
    autoZone: Rect?,
    onConfirm: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    var bitmap by remember(photoFile) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(photoFile) { mutableStateOf(false) }

    LaunchedEffect(photoFile) {
        val bmp = withContext(Dispatchers.IO) {
            try {
                BitmapFactory.decodeFile(photoFile.absolutePath)
            } catch (e: Exception) {
                null
            }
        }
        if (bmp == null) failed = true else bitmap = bmp
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var zone by remember { mutableStateOf<Rect?>(null) }
    var manualCrop by remember { mutableStateOf<Rect?>(null) }
    var stroke by remember { mutableStateOf<List<Offset>>(emptyList()) }

    LaunchedEffect(bitmap, autoZone) {
        val bmp = bitmap
        if (bmp != null) zone = normalizeZone(autoZone, bmp)
    }

    LaunchedEffect(bitmap, boxSize) {
        val bmp = bitmap
        if (bmp != null && boxSize.width > 0 && boxSize.height > 0) {
            offset = centeredOffset(bmp, zoom, boxSize)
        }
    }

    if (failed) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Не удалось открыть фото")
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCancel) { Text("Отмена") }
            }
        }
        return
    }

    val bmpShown = bitmap
    val density = LocalDensity.current
    val dW = bmpShown?.let { (it.width * fitOf(it, boxSize) * zoom).roundToInt() } ?: 0
    val dH = bmpShown?.let { (it.height * fitOf(it, boxSize) * zoom).roundToInt() } ?: 0

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Обведите цифры одним пальцем или примите автозону. Щипок — зум, двойной тап — сброс.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .onSizeChanged { boxSize = it }
        ) {
            bmpShown?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Фото счётчика",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                        .size(
                            with(density) { dW.toDp() },
                            with(density) { dH.toDp() }
                        )
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = {
                            zoom = 1f
                            bitmap?.let { offset = centeredOffset(it, 1f, boxSize) }
                        })
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val bmpG = bitmap ?: return@awaitEachGesture
                            var prevSpan = 0f
                            val pts = ArrayList<Offset>()
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.size >= 2) {
                                    val a = pressed[0].position
                                    val b = pressed[1].position
                                    val span = hypot(b.x - a.x, b.y - a.y)
                                    val centroid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                                    if (prevSpan > 0f) {
                                        val newZoom = (zoom * span / prevSpan).coerceIn(1f, 8f)
                                        val k = newZoom / zoom
                                        val cur = offset
                                        val anchored = Offset(
                                            centroid.x - (centroid.x - cur.x) * k,
                                            centroid.y - (centroid.y - cur.y) * k
                                        )
                                        zoom = newZoom
                                        offset = clampOffset(bmpG, anchored, newZoom, boxSize)
                                    }
                                    prevSpan = span
                                    if (pts.isNotEmpty()) {
                                        pts.clear()
                                        stroke = emptyList()
                                    }
                                } else if (pressed.size == 1) {
                                    val change = pressed[0]
                                    val delta = change.positionChange()
                                    if (zoom > 1.001f) {
                                        if (delta != Offset.Zero) {
                                            offset = clampOffset(bmpG, offset + delta, zoom, boxSize)
                                        }
                                    } else {
                                        pts.add(toFraction(bmpG, change.position, offset, boxSize))
                                        stroke = pts.toList()
                                    }
                                } else {
                                    break
                                }
                            }
                            if (pts.size >= 3) {
                                val left = pts.minOf { it.x }
                                val right = pts.maxOf { it.x }
                                val top = pts.minOf { it.y }
                                val bottom = pts.maxOf { it.y }
                                if (right - left > 0.02f && bottom - top > 0.02f) {
                                    manualCrop = Rect(left, top, right, bottom)
                                }
                            }
                            stroke = emptyList()
                        }
                    }
            ) {
                val bmpO = bitmap ?: return@Canvas
                val fit = fitOf(bmpO, boxSize)
                val dWf = bmpO.width * fit * zoom
                val dHf = bmpO.height * fit * zoom
                fun toDisp(f: Offset) = Offset(offset.x + f.x * dWf, offset.y + f.y * dHf)

                zone?.let { r ->
                    val tl = toDisp(Offset(r.left, r.top))
                    val sz = Size((r.right - r.left) * dWf, (r.bottom - r.top) * dHf)
                    drawRect(Color(0x331A73E8), topLeft = tl, size = sz)
                    drawRect(Color(0xFF1A73E8), topLeft = tl, size = sz, style = Stroke(width = 2.dp.toPx()))
                }
                manualCrop?.let { r ->
                    val tl = toDisp(Offset(r.left, r.top))
                    val sz = Size((r.right - r.left) * dWf, (r.bottom - r.top) * dHf)
                    drawRect(Color(0x33FF6D00), topLeft = tl, size = sz)
                    drawRect(Color(0xFFFF6D00), topLeft = tl, size = sz, style = Stroke(width = 2.dp.toPx()))
                }
                if (stroke.size >= 2) {
                    for (i in 1 until stroke.size) {
                        drawLine(
                            color = Color(0xFFFF6D00),
                            start = toDisp(stroke[i - 1]),
                            end = toDisp(stroke[i]),
                            strokeWidth = 3.dp.toPx()
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                    .clickable {
                        zoom = 1f
                        bitmap?.let { offset = centeredOffset(it, 1f, boxSize) }
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    "${(zoom * 10).roundToInt() / 10.0}x",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    bitmap?.let { zone = normalizeZone(autoZone, it) }
                    manualCrop = null
                    stroke = emptyList()
                },
                enabled = autoZone != null && bitmap != null,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона") }
            OutlinedButton(
                onClick = {
                    manualCrop = null
                    stroke = emptyList()
                },
                enabled = manualCrop != null || stroke.isNotEmpty(),
                modifier = Modifier.weight(1f)
            ) { Text("Сброс") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Отмена") }
        }
        Button(
            onClick = {
                val bmpC = bitmap ?: return@Button
                val sel = manualCrop ?: zone ?: return@Button
                val left = (sel.left * bmpC.width).roundToInt().coerceIn(0, bmpC.width - 1)
                val top = (sel.top * bmpC.height).roundToInt().coerceIn(0, bmpC.height - 1)
                val right = (sel.right * bmpC.width).roundToInt().coerceIn(left + 1, bmpC.width)
                val bottom = (sel.bottom * bmpC.height).roundToInt().coerceIn(top + 1, bmpC.height)
                onConfirm(Bitmap.createBitmap(bmpC, left, top, right - left, bottom - top))
            },
            enabled = (manualCrop != null || zone != null) && bitmap != null,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)
        ) {
            Text(if (manualCrop != null) "Распознать (выбранная зона)" else "Распознать")
        }
    }
}

private fun fitOf(bmp: Bitmap, box: IntSize): Float {
    if (bmp.width == 0 || bmp.height == 0 || box.width == 0 || box.height == 0) return 1f
    return min(box.width.toFloat() / bmp.width, box.height.toFloat() / bmp.height)
}

private fun centeredOffset(bmp: Bitmap, z: Float, box: IntSize): Offset {
    val fit = fitOf(bmp, box)
    return Offset((box.width - bmp.width * fit * z) / 2f, (box.height - bmp.height * fit * z) / 2f)
}

private fun clampOffset(bmp: Bitmap, off: Offset, z: Float, box: IntSize): Offset {
    val fit = fitOf(bmp, box)
    val dW = bmp.width * fit * z
    val dH = bmp.height * fit * z
    val cx = if (dW <= box.width) (box.width - dW) / 2f else off.x.coerceIn(box.width - dW, 0f)
    val cy = if (dH <= box.height) (box.height - dH) / 2f else off.y.coerceIn(box.height - dH, 0f)
    return Offset(cx, cy)
}

private fun toFraction(bmp: Bitmap, p: Offset, off: Offset, box: IntSize): Offset {
    val fit = fitOf(bmp, box)
    val dW = bmp.width * fit
    val dH = bmp.height * fit
    if (dW <= 0f || dH <= 0f) return Offset(0f, 0f)
    return Offset(
        ((p.x - off.x) / dW).coerceIn(0f, 1f),
        ((p.y - off.y) / dH).coerceIn(0f, 1f)
    )
}

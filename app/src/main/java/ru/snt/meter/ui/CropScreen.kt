package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as UiRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun clampOffset(
    o: Offset, z: Float, fit: Float,
    bw: Int, bh: Int, boxW: Float, boxH: Float
): Offset {
    if (fit <= 0f || bw <= 0 || bh <= 0) return Offset.Zero
    val maxX = max(0f, (bw * fit * z - boxW) / 2f)
    val maxY = max(0f, (bh * fit * z - boxH) / 2f)
    return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
}

/**
 * Экран обрезки: авто-зона при открытии, ручная обводка одним пальцем (на 1x),
 * зум щипком 1x..8x, панорамирование одним пальцем при увеличении,
 * двойной тап — сброс зума. Ручная рамка всегда в приоритете над авто.
 */
@Composable
fun CropScreen(
    photoFile: File,
    autoZone: Rect?,
    onConfirm: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(photoFile) {
        bitmap = withContext(Dispatchers.IO) { ImageUtils.decodeDownscaled(photoFile) }
        if (bitmap == null) failed = true
    }

    var boxSize by remember { mutableStateOf(Size.Zero) }
    var zoom by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var manualFrame by remember { mutableStateOf<UiRect?>(null) }
    var autoFrame by remember { mutableStateOf<UiRect?>(null) }
    var detecting by remember { mutableStateOf(false) }
    var stroke by remember { mutableStateOf(emptyList<Offset>()) }

    val zoomState by rememberUpdatedState(zoom)
    val boxState by rememberUpdatedState(boxSize)
    val bmpState by rememberUpdatedState(bitmap)

    val bmp = bitmap
    val fit = if (bmp != null && boxSize.width > 0f && boxSize.height > 0f)
        min(boxSize.width / bmp.width, boxSize.height / bmp.height) else 0f
    val fitState by rememberUpdatedState(fit)
    val contentW = (bmp?.width ?: 0) * fit * zoom
    val contentH = (bmp?.height ?: 0) * fit * zoom
    val ox = (boxSize.width - contentW) / 2f + offset.x
    val oy = (boxSize.height - contentH) / 2f + offset.y
    val oxState by rememberUpdatedState(ox)
    val oyState by rememberUpdatedState(oy)

    fun startDetect() {
        val b = bmpState ?: return
        detecting = true
        scope.launch(Dispatchers.IO) {
            val r = OcrEngine.detectZone(b)
            autoFrame = r?.let {
                UiRect(
                    (it.left.toFloat() / b.width).coerceIn(0f, 1f),
                    (it.top.toFloat() / b.height).coerceIn(0f, 1f),
                    (it.right.toFloat() / b.width).coerceIn(0f, 1f),
                    (it.bottom.toFloat() / b.height).coerceIn(0f, 1f)
                )
            }
            detecting = false
        }
    }

    LaunchedEffect(bmp, autoZone) {
        val b = bmp ?: return@LaunchedEffect
        if (autoZone != null) {
            autoFrame = UiRect(
                autoZone.left.toFloat() / b.width,
                autoZone.top.toFloat() / b.height,
                autoZone.right.toFloat() / b.width,
                autoZone.bottom.toFloat() / b.height
            )
        } else {
            startDetect()
        }
    }

    fun finishStroke(pts: List<Offset>) {
        val b = bmpState ?: return
        if (fitState <= 0f || pts.size < 2) return
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r2 = -Float.MAX_VALUE; var bo = -Float.MAX_VALUE
        pts.forEach { p ->
            if (p.x < l) l = p.x
            if (p.y < t) t = p.y
            if (p.x > r2) r2 = p.x
            if (p.y > bo) bo = p.y
        }
        val k = fitState * zoomState
        val fl = (((l - oxState) / k) / b.width).coerceIn(0f, 1f)
        val ft = (((t - oyState) / k) / b.height).coerceIn(0f, 1f)
        val fr = (((r2 - oxState) / k) / b.width).coerceIn(0f, 1f)
        val fb = (((bo - oyState) / k) / b.height).coerceIn(0f, 1f)
        if (fr - fl > 0.01f && fb - ft > 0.01f) {
            manualFrame = UiRect(fl, ft, fr, fb)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            "Обведите зону одним пальцем (при 1x) или щипком увеличьте кадр",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().weight(1f)
                .onSizeChanged { boxSize = Size(it.width.toFloat(), it.height.toFloat()) }
        ) {
            when {
                failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Не удалось открыть фото", color = MaterialTheme.colorScheme.error)
                }
                bmp == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                else -> {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .offset { IntOffset(ox.roundToInt(), oy.roundToInt()) }
                            .size(
                                with(LocalDensity.current) { contentW.toDp() },
                                with(LocalDensity.current) { contentH.toDp() }
                            )
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = {
                                    zoom = 1f; offset = Offset.Zero
                                })
                            }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val startZoom = zoomState
                                    val startOffset = offsetState
                                    val pts = mutableListOf(down.position)
                                    stroke = pts.toList()
                                    var pinching = false
                                    var startSpan = 0f
                                    var startCentroid = Offset.Zero
                                    var curZoom = startZoom
                                    var curOffset = startOffset
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.filter { it.pressed }
                                        if (pressed.isEmpty()) break
                                        if (!pinching && pressed.size >= 2) {
                                            pinching = true
                                            startSpan = (pressed[0].position - pressed[1].position).getDistance()
                                            startCentroid = (pressed[0].position + pressed[1].position) / 2f
                                            curZoom = startZoom
                                            curOffset = startOffset
                                        }
                                        if (pinching) {
                                            val a = pressed[0]
                                            val c = if (pressed.size >= 2) pressed[1] else a
                                            val span = (a.position - c.position).getDistance()
                                            val centroid = (a.position + c.position) / 2f
                                            if (startSpan > 40f) {
                                                val z = (startZoom * span / startSpan).coerceIn(1f, 8f)
                                                val base = bmpState
                                                curOffset = if (base != null && fitState > 0f)
                                                    clampOffset(
                                                        centroid - (centroid - startOffset) * (z / startZoom),
                                                        z, fitState, base.width, base.height,
                                                        boxState.width, boxState.height
                                                    ) else Offset.Zero
                                                curZoom = z
                                                zoom = z
                                                offset = curOffset
                                            }
                                        } else {
                                            val change = pressed[0]
                                            if (curZoom > 1.01f) {
                                                curOffset = clampOffset(
                                                    curOffset + change.positionChange(),
                                                    curZoom, fitState,
                                                    bmpState?.width ?: 0, bmpState?.height ?: 0,
                                                    boxState.width, boxState.height
                                                )
                                                offset = curOffset
                                            } else {
                                                pts.add(change.position)
                                                stroke = pts.toList()
                                            }
                                        }
                                        pressed.forEach { it.consume() }
                                    }
                                    if (!pinching) finishStroke(pts)
                                    stroke = emptyList()
                                }
                            }
                    )
                    Canvas(Modifier.fillMaxSize()) {
                        fun rectOf(f: UiRect): UiRect {
                            val k = fit * zoom
                            return UiRect(
                                ox + f.left * bmp.width * k,
                                oy + f.top * bmp.height * k,
                                ox + f.right * bmp.width * k,
                                oy + f.bottom * bmp.height * k
                            )
                        }
                        autoFrame?.let {
                            val rr = rectOf(it)
                            drawRect(
                                Color(0x802196F3), topLeft = rr.topLeft, size = rr.size,
                                style = Stroke(width = 3f)
                            )
                        }
                        manualFrame?.let {
                            val rr = rectOf(it)
                            drawRect(
                                Color(0xFFFFC107), topLeft = rr.topLeft, size = rr.size,
                                style = Stroke(width = 4f)
                            )
                        }
                        if (stroke.size > 1) {
                            val path = Path()
                            path.moveTo(stroke[0].x, stroke[0].y)
                            for (i in 1 until stroke.size) path.lineTo(stroke[i].x, stroke[i].y)
                            drawPath(path, Color(0xFFFFC107), style = Stroke(width = 4f))
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                            .background(Color(0x66000000), RoundedCornerShape(8.dp))
                            .clickable { zoom = 1f; offset = Offset.Zero }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            String.format(Locale.US, "%.1fx", zoom),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { startDetect() }, enabled = bmp != null && !detecting) {
                Text(if (detecting) "Ищу..." else "Автозона")
            }
            TextButton(onClick = { manualFrame = null }) { Text("Сброс") }
            TextButton(onClick = { onCancel() }) { Text("Отмена") }
        }
        Button(
            onClick = {
                val b = bmp ?: return@Button
                val f = manualFrame ?: autoFrame ?: return@Button
                val padX = (b.width * 0.01f).roundToInt()
                val padY = (b.height * 0.01f).roundToInt()
                val l = (f.left * b.width).roundToInt() - padX
                val t = (f.top * b.height).roundToInt() - padY
                val r = (f.right * b.width).roundToInt() + padX
                val bo = (f.bottom * b.height).roundToInt() + padY
                val cl = l.coerceIn(0, b.width - 4)
                val ct = t.coerceIn(0, b.height - 4)
                val cr = r.coerceIn(cl + 4, b.width)
                val cb = bo.coerceIn(ct + 4, b.height)
                onConfirm(Bitmap.createBitmap(b, cl, ct, cr - cl, cb - ct))
            },
            enabled = (manualFrame != null || autoFrame != null) && bmp != null,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(56.dp)
        ) {
            Text(if (manualFrame != null) "Распознать (ручная зона)" else "Распознать")
        }
    }
}

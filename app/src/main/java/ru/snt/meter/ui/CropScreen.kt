package ru.snt.meter.ui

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import ru.snt.meter.ImageUtils
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Экран обрезки: снимок с рамкой зоны показаний.
 * Рамка приходит авто-зоной (detectZone), пользователь может её поправить пальцем.
 * Зум: щипок двумя пальцами (1x..8x) вокруг точки между пальцами; одним пальцем
 * при увеличении — панорамирование; одним пальцем при 1x — рисование рамки.
 * Двойной тап или тап по плашке зума — сброс к 1x.
 * Рамка хранится в долях снимка, поэтому при зуме остаётся на своих цифрах,
 * а на результат распознавания зум не влияет.
 */
@Composable
fun CropScreen(
    photoFile: File,
    autoZone: android.graphics.Rect?,
    onConfirm: (android.graphics.Rect) -> Unit,
    onCancel: () -> Unit,
    title: String = "Обведите зону показаний"
) {
    var bitmap by remember(photoFile) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(photoFile) {
        bitmap = withContext(Dispatchers.IO) { ImageUtils.decodeDownscaled(photoFile) }
    }

    // рамка в долях кадра (0..1) — не зависит от размеров экрана
    var fl by remember(photoFile) { mutableStateOf(0.06f) }
    var ft by remember(photoFile) { mutableStateOf(0.18f) }
    var fr by remember(photoFile) { mutableStateOf(0.94f) }
    var fb by remember(photoFile) { mutableStateOf(0.82f) }
    var zoneInit by remember(photoFile) { mutableStateOf(false) }

    var zoom by remember(photoFile) { mutableStateOf(1f) }
    var offX by remember(photoFile) { mutableStateOf(0f) }
    var offY by remember(photoFile) { mutableStateOf(0f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val bmp = bitmap

    // стартовая рамка — авто-зона в долях снимка (один раз, до правки пользователем)
    LaunchedEffect(bmp, autoZone) {
        if (bmp != null && autoZone != null && !zoneInit) {
            fl = (autoZone.left.toFloat() / bmp.width).coerceIn(0f, 1f)
            ft = (autoZone.top.toFloat() / bmp.height).coerceIn(0f, 1f)
            fr = (autoZone.right.toFloat() / bmp.width).coerceIn(0f, 1f)
            fb = (autoZone.bottom.toFloat() / bmp.height).coerceIn(0f, 1f)
            if (fr - fl < 0.05f || fb - ft < 0.05f) { fl = 0.06f; ft = 0.18f; fr = 0.94f; fb = 0.82f }
            zoneInit = true
        }
    }

    // масштаб вписывания снимка в доступный бокс
    fun fitOf(b: android.graphics.Bitmap): Float =
        if (boxSize.width > 0 && boxSize.height > 0) {
            min(
                boxSize.width.toFloat() / b.width,
                boxSize.height.toFloat() / b.height
            )
        } else 1f

    // панорамирование ограничено: изображение всегда закрывает экран
    fun clamped(ox: Float, oy: Float, b: android.graphics.Bitmap, z: Float): Pair<Float, Float> {
        val s = fitOf(b) * z
        val slackX = (b.width * s - boxSize.width) / 2f
        val slackY = (b.height * s - boxSize.height) / 2f
        val nx = if (slackX > 0f) ox.coerceIn(-slackX, slackX) else 0f
        val ny = if (slackY > 0f) oy.coerceIn(-slackY, slackY) else 0f
        return nx to ny
    }

    fun resetView() {
        zoom = 1f; offX = 0f; offY = 0f
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { boxSize = it }
        ) {
            if (bmp == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Загрузка фото…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                val fit = fitOf(bmp)
                val density = LocalDensity.current
                val wDp = with(density) { (bmp.width * fit * zoom).toDp() }
                val hDp = with(density) { (bmp.height * fit * zoom).toDp() }

                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(wDp, hDp)
                            .offset { IntOffset(offX.roundToInt(), offY.roundToInt()) }
                            .pointerInput(bmp, fit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    var isZoom = false
                                    var drawing = false
                                    var ax = 0f; var ay = 0f // якорь рамки
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.filter { it.pressed }
                                        if (pressed.isEmpty()) break
                                        if (pressed.size >= 2) {
                                            isZoom = true
                                            val a = pressed[0].position
                                            val b = pressed[1].position
                                            val pa = pressed[0].previousPosition
                                            val pb = pressed[1].previousPosition
                                            val spanNow = (a - b).getDistance()
                                            val spanPrev = max(1f, (pa - pb).getDistance())
                                            val cNow = (a + b) / 2f
                                            val cPrev = (pa + pb) / 2f
                                            val newZoom = (zoom * spanNow / spanPrev).coerceIn(1f, 8f)
                                            val sOld = fitOf(bmp) * zoom
                                            val sNew = fitOf(bmp) * newZoom
                                            // левый верхний угол снимка на экране сейчас
                                            val tlOldX = size.width / 2f - bmp.width * sOld / 2f + offX
                                            val tlOldY = size.height / 2f - bmp.height * sOld / 2f + offY
                                            // точка снимка под центром пальцев должна остаться на месте
                                            val tlNewX = cNow.x - (cPrev.x - tlOldX) * (sNew / sOld)
                                            val tlNewY = cNow.y - (cPrev.y - tlOldY) * (sNew / sOld)
                                            offX = tlNewX - (size.width / 2f - bmp.width * sNew / 2f)
                                            offY = tlNewY - (size.height / 2f - bmp.height * sNew / 2f)
                                            zoom = newZoom
                                            val cl = clamped(offX, offY, bmp, zoom)
                                            offX = cl.first; offY = cl.second
                                            pressed.forEach { it.consume() }
                                        } else {
                                            val ch = pressed[0].positionChange()
                                            if (ch != Offset.Zero) {
                                                if (zoom > 1.01f) {
                                                    offX += ch.x; offY += ch.y
                                                    val cl = clamped(offX, offY, bmp, zoom)
                                                    offX = cl.first; offY = cl.second
                                                    pressed.forEach { it.consume() }
                                                } else {
                                                    // рисование рамки одним пальцем при 1x
                                                    val s = fitOf(bmp)
                                                    val tlX = size.width / 2f - bmp.width * s / 2f + offX
                                                    val tlY = size.height / 2f - bmp.height * s / 2f + offY
                                                    val fx = ((pressed[0].position.x - tlX) / s / bmp.width)
                                                        .coerceIn(0f, 1f)
                                                    val fy = ((pressed[0].position.y - tlY) / s / bmp.height)
                                                        .coerceIn(0f, 1f)
                                                    if (!drawing) { ax = fx; ay = fy; drawing = true }
                                                    fl = min(ax, fx); ft = min(ay, fy)
                                                    fr = max(ax, fx); fb = max(ay, fy)
                                                    pressed.forEach { it.consume() }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Снимок счётчика",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.FillBounds
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawRect(Color.Black.copy(alpha = 0.45f))
                            val l = fl * size.width
                            val t = ft * size.height
                            val r = fr * size.width
                            val b = fb * size.height
                            drawRect(
                                Color.White,
                                topLeft = Offset(l, t),
                                size = Size(r - l, b - t),
                                style = Stroke(width = 3.dp.toPx())
                            )
                        }
                    }
                }

                // плашка зума: показывает масштаб, тап — сброс
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                        .clickable { resetView() }
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (zoom <= 1.01f) "1x" else "%.1fx".format(zoom),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            // двойной тап в любом месте — сброс зума
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(bmp) {
                        detectTapGestures(onDoubleTap = { resetView() })
                    }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f).height(52.dp)
            ) { Text("Назад") }
            Button(
                onClick = {
                    val b = bmp ?: return@Button
                    onConfirm(
                        android.graphics.Rect(
                            (fl * b.width).roundToInt().coerceIn(0, b.width - 1),
                            (ft * b.height).roundToInt().coerceIn(0, b.height - 1),
                            (fr * b.width).roundToInt().coerceIn(1, b.width),
                            (fb * b.height).roundToInt().coerceIn(1, b.height)
                        )
                    )
                },
                enabled = bmp != null,
                modifier = Modifier.weight(2f).height(52.dp)
            ) { Text("Распознать") }
        }
    }
}

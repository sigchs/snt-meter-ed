package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Контрастные цвета управления: светлый текст на тёмном фоне, читается в обоих состояниях.
private val TextEnabled = Color(0xFFF1EDFF)
private val TextDisabled = Color(0xFF9A93B0)
private val HintColor = Color(0xFFB9B2CF)
private val BtnBg = Color(0xFF2E2946)
private val BtnBgDisabled = Color(0xFF252040)
private val BtnBgAccent = Color(0xFF3B3354)
private val AccentOrange = Color(0xFFFF7A00)
private val HaloDark = Color(0x99000000)
private val ZoneBlue = Color(0xFF2196F3)

@Composable
private fun darkOutlined() = ButtonDefaults.outlinedButtonColors(
    containerColor = BtnBg,
    contentColor = TextEnabled,
    disabledContainerColor = BtnBgDisabled,
    disabledContentColor = TextDisabled
)

@Composable
private fun darkFilled() = ButtonDefaults.buttonColors(
    containerColor = BtnBgAccent,
    contentColor = TextEnabled,
    disabledContainerColor = BtnBgDisabled,
    disabledContentColor = TextDisabled
)

/** Экран обводки зоны: фото целиком, обводка одним пальцем, автозона, укрупнённый вид выбранной зоны. */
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
    // автозона в долях снимка (0..1): единый источник — OcrEngine.detectZone внутри экрана
    var autoFrac by remember(photoFile) { mutableStateOf<Rect?>(null) }
    // ручная зона в долях снимка — всегда в приоритете над автозоной
    var manualCrop by remember(photoFile) { mutableStateOf<Rect?>(null) }
    // текущий жест: прямоугольник, растянутый между началом и текущей точкой штриха
    var dragStartF by remember { mutableStateOf<Offset?>(null) }
    var dragCurF by remember { mutableStateOf<Offset?>(null) }
    // "full" — обводка на полном кадре, "zoom" — укрупнённый вид выбранной зоны
    var mode by remember(photoFile) { mutableStateOf("full") }

    LaunchedEffect(bitmap) {
        val bmp = bitmap ?: return@LaunchedEffect
        val r = runCatching {
            withContext(Dispatchers.IO) { OcrEngine.detectZone(bmp) }
        }.getOrNull()
        if (r != null && bmp.width > 0 && bmp.height > 0) {
            autoFrac = Rect(
                (r.left.toFloat() / bmp.width).coerceIn(0f, 1f),
                (r.top.toFloat() / bmp.height).coerceIn(0f, 1f),
                (r.right.toFloat() / bmp.width).coerceIn(0f, 1f),
                (r.bottom.toFloat() / bmp.height).coerceIn(0f, 1f)
            )
        } else {
            autoFrac = normalizeZone(autoZone, bmp)
        }
        // приехавшая автозона сразу открывается укрупнённо, но не мешает идущей обводке
        if (autoFrac != null && manualCrop == null && dragStartF == null) mode = "zoom"
    }

    if (failed) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Не удалось открыть фото", color = TextEnabled)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCancel, colors = darkOutlined()) { Text("Отмена") }
            }
        }
        return
    }

    val bmpShown = bitmap
    val sel = manualCrop ?: autoFrac
    val selIsManual = manualCrop != null
    val density = LocalDensity.current

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            if (mode == "full") "Обведите цифры одним пальцем или примите автозону. После отпускания зона откроется укрупнённо."
            else "Увеличенный вид зоны. Проверьте цифры: «Распознать» — принять, «Заново» — обвести по-другому.",
            style = MaterialTheme.typography.bodySmall,
            color = HintColor
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clipToBounds()
                .onSizeChanged { boxSize = it }
        ) {
            if (bmpShown != null) {
                if (mode == "zoom" && sel != null) {
                    // укрупнённый вид: вся выбранная зона вписана в кадр
                    val zw = (sel.right - sel.left) * bmpShown.width
                    val zh = (sel.bottom - sel.top) * bmpShown.height
                    val scale = if (zw > 0f && zh > 0f && boxSize.width > 0 && boxSize.height > 0)
                        min(boxSize.width / zw, boxSize.height / zh)
                    else 1f
                    val dWe = bmpShown.width * scale
                    val dHe = bmpShown.height * scale
                    val offE = Offset(
                        (boxSize.width - zw * scale) / 2f - sel.left * dWe,
                        (boxSize.height - zh * scale) / 2f - sel.top * dHe
                    )
                    Image(
                        bitmap = bmpShown.asImageBitmap(),
                        contentDescription = "Укрупнённая зона",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .offset { IntOffset(offE.x.roundToInt(), offE.y.roundToInt()) }
                            .size(
                                with(density) { dWe.roundToInt().toDp() },
                                with(density) { dHe.roundToInt().toDp() }
                            )
                    )
                } else {
                    val fit = fitOf(bmpShown, boxSize)
                    val dW = (bmpShown.width * fit).roundToInt()
                    val dH = (bmpShown.height * fit).roundToInt()
                    val off = centeredOffset(bmpShown, boxSize)
                    Image(
                        bitmap = bmpShown.asImageBitmap(),
                        contentDescription = "Фото счётчика",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .offset { IntOffset(off.x.roundToInt(), off.y.roundToInt()) }
                            .size(with(density) { dW.toDp() }, with(density) { dH.toDp() })
                    )
                }
            }
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // единственный жест: обводка одним пальцем. Зума на экране нет.
                        detectDragGestures(
                            onDragStart = { off ->
                                val bmpG = bitmap
                                if (mode == "full" && bmpG != null) {
                                    val f = toFraction(bmpG, off, boxSize)
                                    dragStartF = f
                                    dragCurF = f
                                }
                            },
                            onDrag = { change, _ ->
                                val bmpG = bitmap
                                if (mode == "full" && dragStartF != null && bmpG != null) {
                                    dragCurF = toFraction(bmpG, change.position, boxSize)
                                }
                            },
                            onDragEnd = {
                                val s = dragStartF
                                val c = dragCurF
                                dragStartF = null
                                dragCurF = null
                                if (s != null && c != null) {
                                    val r = Rect(min(s.x, c.x), min(s.y, c.y), max(s.x, c.x), max(s.y, c.y))
                                    // слишком мелкий штрих игнорируем — случайные касания не создают рамок
                                    if (r.width >= 0.03f && r.height >= 0.03f) {
                                        manualCrop = r
                                        mode = "zoom"
                                    }
                                }
                            },
                            onDragCancel = {
                                dragStartF = null
                                dragCurF = null
                            }
                        )
                    }
            ) {
                val bmpO = bitmap ?: return@Canvas
                if (mode == "full") {
                    val fit = fitOf(bmpO, boxSize)
                    val dWf = bmpO.width * fit
                    val dHf = bmpO.height * fit
                    val off = centeredOffset(bmpO, boxSize)
                    fun toDisp(f: Offset) = Offset(off.x + f.x * dWf, off.y + f.y * dHf)
                    // автозона — синяя, видна пока нет ручной рамки
                    if (manualCrop == null) {
                        autoFrac?.let { r ->
                            drawZoneRect(
                                toDisp(Offset(r.left, r.top)),
                                (r.right - r.left) * dWf,
                                (r.bottom - r.top) * dHf,
                                ZoneBlue
                            )
                        }
                    }
                    // ручная рамка — оранжевая
                    manualCrop?.let { r ->
                        drawZoneRect(
                            toDisp(Offset(r.left, r.top)),
                            (r.right - r.left) * dWf,
                            (r.bottom - r.top) * dHf,
                            AccentOrange
                        )
                    }
                    // штрих тянется за пальцем
                    val s = dragStartF
                    val c = dragCurF
                    if (s != null && c != null) {
                        drawZoneRect(
                            toDisp(Offset(min(s.x, c.x), min(s.y, c.y))),
                            abs(c.x - s.x) * dWf,
                            abs(c.y - s.y) * dHf,
                            AccentOrange,
                            live = true
                        )
                    }
                } else {
                    // укрупнённый вид: рамка выбранной зоны поверх увеличенного кадра
                    sel?.let { r ->
                        val zw = (r.right - r.left) * bmpO.width
                        val zh = (r.bottom - r.top) * bmpO.height
                        val scale = if (zw > 0f && zh > 0f && boxSize.width > 0 && boxSize.height > 0)
                            min(boxSize.width / zw, boxSize.height / zh)
                        else 1f
                        val dWe = bmpO.width * scale
                        val dHe = bmpO.height * scale
                        val offE = Offset(
                            (boxSize.width - zw * scale) / 2f - r.left * dWe,
                            (boxSize.height - zh * scale) / 2f - r.top * dHe
                        )
                        drawZoneRect(
                            Offset(offE.x + r.left * dWe, offE.y + r.top * dHe),
                            zw * scale,
                            zh * scale,
                            if (selIsManual) AccentOrange else ZoneBlue
                        )
                    }
                }
            }
            if (mode == "zoom") {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(8.dp)
                        .background(Color(0xCC1E1830), MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        "Увеличенный вид зоны",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextEnabled
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (mode == "full") {
                OutlinedButton(
                    onClick = { manualCrop = null; mode = "zoom" },
                    enabled = autoFrac != null && bitmap != null,
                    colors = darkOutlined(),
                    modifier = Modifier.weight(1f)
                ) { Text("Автозона") }
                OutlinedButton(
                    onClick = { manualCrop = null },
                    enabled = manualCrop != null,
                    colors = darkOutlined(),
                    modifier = Modifier.weight(1f)
                ) { Text("Сброс") }
                OutlinedButton(
                    onClick = onCancel,
                    colors = darkOutlined(),
                    modifier = Modifier.weight(1f)
                ) { Text("Отмена") }
            } else {
                OutlinedButton(
                    onClick = { manualCrop = null; mode = "full" },
                    colors = darkOutlined(),
                    modifier = Modifier.weight(1f)
                ) { Text("Заново") }
                OutlinedButton(
                    onClick = onCancel,
                    colors = darkOutlined(),
                    modifier = Modifier.weight(1f)
                ) { Text("Отмена") }
            }
        }
        Button(
            onClick = {
                val bmpC = bitmap ?: return@Button
                val r = manualCrop ?: autoFrac ?: return@Button
                val left = (r.left * bmpC.width).roundToInt().coerceIn(0, bmpC.width - 1)
                val top = (r.top * bmpC.height).roundToInt().coerceIn(0, bmpC.height - 1)
                val right = (r.right * bmpC.width).roundToInt().coerceIn(left + 1, bmpC.width)
                val bottom = (r.bottom * bmpC.height).roundToInt().coerceIn(top + 1, bmpC.height)
                onConfirm(Bitmap.createBitmap(bmpC, left, top, right - left, bottom - top))
            },
            enabled = sel != null && bitmap != null,
            colors = darkFilled(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(52.dp)
        ) {
            Text(
                if (selIsManual) "Распознать (выбранная зона)"
                else if (autoFrac != null) "Распознать (автозона)"
                else "Распознать"
            )
        }
    }
}

private fun fitOf(bmp: Bitmap, box: IntSize): Float {
    if (bmp.width == 0 || bmp.height == 0 || box.width == 0 || box.height == 0) return 1f
    return min(box.width.toFloat() / bmp.width, box.height.toFloat() / bmp.height)
}

private fun centeredOffset(bmp: Bitmap, box: IntSize): Offset {
    val fit = fitOf(bmp, box)
    return Offset((box.width - bmp.width * fit) / 2f, (box.height - bmp.height * fit) / 2f)
}

private fun toFraction(bmp: Bitmap, p: Offset, box: IntSize): Offset {
    val fit = fitOf(bmp, box)
    val dW = bmp.width * fit
    val dH = bmp.height * fit
    if (dW <= 0f || dH <= 0f || box.width == 0 || box.height == 0) return Offset(0f, 0f)
    val off = centeredOffset(bmp, box)
    return Offset(
        ((p.x - off.x) / dW).coerceIn(0f, 1f),
        ((p.y - off.y) / dH).coerceIn(0f, 1f)
    )
}

private fun normalizeZone(r: Rect?, bmp: Bitmap): Rect? {
    if (r == null || bmp.width == 0 || bmp.height == 0) return null
    return Rect(
        (r.left / bmp.width).coerceIn(0f, 1f),
        (r.top / bmp.height).coerceIn(0f, 1f),
        (r.right / bmp.width).coerceIn(0f, 1f),
        (r.bottom / bmp.height).coerceIn(0f, 1f)
    )
}

// рамка зоны: подложка-гало + яркий цвет; live — штрих, который тянется за пальцем
private fun DrawScope.drawZoneRect(tl: Offset, w: Float, h: Float, color: Color, live: Boolean = false) {
    if (w <= 0f || h <= 0f) return
    val sz = Size(w, h)
    drawRect(if (live) Color(0x40FF7A00) else Color(0x332196F3), topLeft = tl, size = sz)
    drawRect(HaloDark, topLeft = tl, size = sz, style = Stroke(width = (if (live) 7f else 6f).dp.toPx()))
    drawRect(color, topLeft = tl, size = sz, style = Stroke(width = 3.5f.dp.toPx()))
}

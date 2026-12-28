package ru.snt.meter.ui

import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val StrokeColor = Color(0xFFB08CFF)
private val StrokeHalo = Color(0xFF14101F)
private val AutoColor = Color(0xFF2196F3)
private val BgDark = Color(0xFF1B1630)
private val BtnEnabled = Color(0xFF2E2946)
private val BtnDisabled = Color(0xFF252040)
private val TextEnabled = Color(0xFFF1EDFF)
private val TextDisabled = Color(0xFF9A93B0)
private val HintColor = Color(0xFFB9B2CF)

@Composable
fun CropScreen(
    photoFile: File,
    autoZone: Rect?,
    onConfirm: (Bitmap) -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()

    var bmp by remember(photoFile) { mutableStateOf<Bitmap?>(null) }
    var stroke by remember(photoFile) { mutableStateOf<List<Offset>>(emptyList()) }
    var drawing by remember(photoFile) { mutableStateOf(false) }
    // ПАТЧ 6 (этап 1): последняя автозона хранится отдельно от «сброшенности»,
    // кнопка «Автозона» больше не мёртвая после первого касания
    var autoFound by remember(photoFile) { mutableStateOf<Rect?>(null) }
    var lastAuto by remember(photoFile) { mutableStateOf<Rect?>(null) }
    // ПАТЧ 6: короткий штрих больше не сбрасывается молча — показываем подсказку
    var strokeRejected by remember(photoFile) { mutableStateOf(false) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(photoFile) {
        bmp = withContext(Dispatchers.IO) { ImageUtils.decodeDownscaled(photoFile) }
    }

    // Автозона: detectZone возвращает пиксели декодированного снимка,
    // нормализуем в доли 0..1 — это единственный источник авто-зоны здесь.
    LaunchedEffect(bmp) {
        val b = bmp ?: return@LaunchedEffect
        val px: AndroidRect? = withContext(Dispatchers.IO) {
            runCatching { OcrEngine.detectZone(b) }.getOrNull()
        }
        autoFound = px?.let {
            Rect(
                it.left.toFloat() / b.width,
                it.top.toFloat() / b.height,
                it.right.toFloat() / b.width,
                it.bottom.toFloat() / b.height
            )
        }
        lastAuto = autoFound
    }

    // Область снимка внутри контейнера (ContentScale.Fit).
    // Жест и отрисовка используют один и тот же fit-прямоугольник.
    val fitRect: Rect = run {
        val b = bmp
        val c = containerSize
        if (b == null || c.width <= 0 || c.height <= 0) Rect.Zero
        else {
            val s = min(c.width.toFloat() / b.width, c.height.toFloat() / b.height)
            val w = b.width * s
            val h = b.height * s
            Rect(Offset((c.width - w) / 2f, (c.height - h) / 2f), Size(w, h))
        }
    }

    fun fitFraction(p: Offset): Offset {
        if (fitRect.width <= 0f || fitRect.height <= 0f) return Offset(0f, 0f)
        val fx = ((p.x - fitRect.left) / fitRect.width).coerceIn(0f, 1f)
        val fy = ((p.y - fitRect.top) / fitRect.height).coerceIn(0f, 1f)
        return Offset(fx, fy)
    }

    fun toAbsolute(f: Offset): Offset =
        Offset(fitRect.left + f.x * fitRect.width, fitRect.top + f.y * fitRect.height)

    // Приоритет ручной зоны: любое касание стирает автозону (lastAuto сохраняется).
    val gestureModifier = if (fitRect.width > 0f && fitRect.height > 0f) {
        Modifier.pointerInput(fitRect) {
            detectDragGestures(
                onDragStart = { start ->
                    autoFound = null
                    drawing = true
                    strokeRejected = false
                    stroke = listOf(fitFraction(start))
                },
                onDragEnd = {
                    drawing = false
                    val pts = stroke
                    if (pts.size >= 2) {
                        val minX = pts.minOf { it.x }
                        val maxX = pts.maxOf { it.x }
                        val minY = pts.minOf { it.y }
                        val maxY = pts.maxOf { it.y }
                        strokeRejected = (maxX - minX < 0.03f || maxY - minY < 0.03f)
                        if (strokeRejected) stroke = emptyList()
                    } else {
                        // одиночный тап без штриха — тоже просим обвести крупнее
                        stroke = emptyList()
                        strokeRejected = pts.isNotEmpty()
                    }
                },
                onDragCancel = {
                    drawing = false
                    val pts = stroke
                    if (pts.size >= 2) {
                        val minX = pts.minOf { it.x }
                        val maxX = pts.maxOf { it.x }
                        val minY = pts.minOf { it.y }
                        val maxY = pts.maxOf { it.y }
                        strokeRejected = (maxX - minX < 0.03f || maxY - minY < 0.03f)
                        if (strokeRejected) stroke = emptyList()
                    } else {
                        stroke = emptyList()
                        strokeRejected = pts.isNotEmpty()
                    }
                },
                onDrag = { change, _ ->
                    if (drawing) stroke = stroke + fitFraction(change.position)
                }
            )
        }
    } else {
        Modifier
    }

    // Рамка штриха в долях снимка (для кропа) — это и есть зона распознавания.
    val strokeBox: Rect? = run {
        val pts = stroke
        if (pts.size < 2) null
        else Rect(
            pts.minOf { it.x },
            pts.minOf { it.y },
            pts.maxOf { it.x },
            pts.maxOf { it.y }
        )
    }

    val zoneForCrop: Rect? = strokeBox ?: autoFound ?: autoZone

    val btnColors = ButtonDefaults.buttonColors(
        containerColor = BtnEnabled,
        contentColor = TextEnabled,
        disabledContainerColor = BtnDisabled,
        disabledContentColor = TextDisabled
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Обведите цифры показаний одним пальцем",
            color = HintColor,
            fontSize = 15.sp
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val b = bmp
            if (b != null) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { containerSize = it }
                )
            }
            Canvas(modifier = Modifier.fillMaxSize().then(gestureModifier)) {
                // Автозона видна, только пока нет ручного штриха
                if (stroke.isEmpty()) {
                    val az = autoFound ?: autoZone
                    if (az != null && az.width > 0f && az.height > 0f) {
                        drawRect(
                            color = AutoColor,
                            topLeft = toAbsolute(Offset(az.left, az.top)),
                            size = Size(az.width * fitRect.width, az.height * fitRect.height),
                            style = Stroke(width = 4.dp.toPx())
                        )
                    }
                }
                // Свободный штрих: фиолетовая линия с тёмной подложкой
                if (stroke.size >= 2) {
                    val path = Path().apply {
                        val first = toAbsolute(stroke.first())
                        moveTo(first.x, first.y)
                        stroke.drop(1).forEach { p ->
                            val a = toAbsolute(p)
                            lineTo(a.x, a.y)
                        }
                    }
                    drawPath(path, color = StrokeHalo, style = Stroke(width = 14.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    drawPath(path, color = StrokeColor, style = Stroke(width = 6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
            }
        }

        // ПАТЧ 6: подсказка вместо молчаливого сброса короткого штриха
        if (strokeRejected) {
            Text(
                text = "Обведите цифры крупнее — линия слишком короткая",
                color = HintColor,
                fontSize = 14.sp
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    autoFound = lastAuto
                    stroke = emptyList()
                    drawing = false
                    strokeRejected = false
                },
                enabled = lastAuto != null,
                colors = btnColors,
                modifier = Modifier.weight(1f)
            ) { Text("Автозона", fontSize = 15.sp) }

            Button(
                onClick = { stroke = emptyList(); drawing = false; strokeRejected = false },
                enabled = stroke.isNotEmpty(),
                colors = btnColors,
                modifier = Modifier.weight(1f)
            ) { Text("Сброс", fontSize = 15.sp) }

            Button(
                onClick = onCancel,
                colors = btnColors,
                modifier = Modifier.weight(1f)
            ) { Text("Отмена", fontSize = 15.sp) }
        }

        Button(
            onClick = {
                val b = bmp
                val z = zoneForCrop
                if (b != null && z != null) {
                    scope.launch {
                        val cropped = withContext(Dispatchers.IO) {
                            val l = (z.left * b.width).toInt().coerceIn(0, b.width - 2)
                            val t = (z.top * b.height).toInt().coerceIn(0, b.height - 2)
                            val r = (z.right * b.width).toInt().coerceIn(l + 1, b.width)
                            val bt = (z.bottom * b.height).toInt().coerceIn(t + 1, b.height)
                            Bitmap.createBitmap(b, l, t, r - l, bt - t)
                        }
                        onConfirm(cropped)
                    }
                }
            },
            enabled = bmp != null && zoneForCrop != null,
            colors = btnColors,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (strokeBox != null) "Распознать (выбранная зона)" else "Распознать (автозона)",
                fontSize = 16.sp
            )
        }
    }
}

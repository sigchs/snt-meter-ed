package ru.snt.meter.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.snt.meter.ImageUtils
import ru.snt.meter.OcrEngine
import ru.snt.meter.PhotoSaver
import ru.snt.meter.Repo
import ru.snt.meter.Session
import java.io.File

/**
 * Составное фото для двухтарифного счётчика (ветка 2 — галерея):
 * пользователь выбирает 2–3 фото (Т1/Т2/Сумма), распределяет по полям,
 * приложение распознаёт каждое, показывает кандидатов, и одной кнопкой
 * сохраняет запись Reading (участок, тариф 2, Т1/Т2/Сумма, фото+кропы).
 */
@Composable
fun BatchScreen(
    files: List<File>,
    onSaved: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val labels = listOf("Т1", "Т2", "Сумма")
    val two = Session.tariff == 2

    // распределение файлов по полям: индекс поля -> File?
    val assigned = remember(files) {
        mutableStateMapOf<Int, File?>().apply {
            // по умолчанию: по порядку (1-е → Т1, 2-е → Т2, 3-е → Сумма)
            files.forEachIndexed { i, f -> if (i < labels.size) put(i, f) }
        }
    }
    val bitmaps = remember(files) { mutableStateMapOf<File, Bitmap?>() }
    val candidates = remember(files) { mutableStateMapOf<Int, List<String>>() }
    val scores = remember(files) { mutableStateMapOf<Int, List<Double>>() }
    val displayType = remember(files) { mutableStateMapOf<Int, String>() }
    val values = remember(files) { mutableStateMapOf<Int, String>() }
    val busy = remember { mutableStateOf(false) }
    val error = remember { mutableStateOf<String?>(null) }

    // Загрузка превью + автозона + распознавание
    LaunchedEffect(files) {
        busy.value = true
        withContext(Dispatchers.IO) {
            files.forEachIndexed { i, f ->
                val bmp = runCatching { ImageUtils.decodeDownscaled(f) }.getOrNull()
                if (bmp != null) {
                    val zone = runCatching { OcrEngine.detectZone(bmp) }.getOrNull()
                    val crop = if (zone != null) ImageUtils.cropBitmap(bmp, zone) else bmp
                    val res = runCatching { OcrEngine.recognize(crop) }.getOrNull()
                    val dt = runCatching { OcrEngine.displayTypeOf(crop) }.getOrDefault("UNKNOWN")
                    withContext(Dispatchers.Main) {
                        bitmaps[f] = crop
                        if (res != null) {
                            candidates[i] = res.candidates
                            scores[i] = res.scores
                            values[i] = res.best ?: ""
                        }
                        displayType[i] = dt
                    }
                }
            }
        }
        busy.value = false
    }

    fun assign(step: Int, f: File?) {
        assigned[step] = f
        // убрать файл из других полей
        if (f != null) {
            for (k in labels.indices) {
                if (k != step && assigned[k] == f) assigned[k] = null
            }
        }
    }

    fun save() {
        if (busy.value) return
        val t1 = values[0]?.filter { it.isDigit() }?.ifEmpty { null }
        val t2 = values[1]?.filter { it.isDigit() }?.ifEmpty { null }
        val sum = values[2]?.filter { it.isDigit() }?.ifEmpty { null }
        if (t1 == null || t2 == null || sum == null) {
            error.value = "Заполните Т1, Т2 и Сумму"
            return
        }
        scope.launch {
            busy.value = true
            withContext(Dispatchers.IO) {
                val photos = mutableListOf<File>()
                val crops = mutableListOf<Bitmap?>()
                labels.forEachIndexed { i, lbl ->
                    val f = assigned[i]
                    if (f != null) {
                        val base = "уч " + Session.plot + "_" + lbl
                        runCatching { PhotoSaver.saveToAlbum(context, f, baseName = base) }
                        photos.add(f)
                        crops.add(bitmaps[f])
                    }
                }
                Repo.add(context, Session.plot, Session.tariff, t1, t2, sum, photos, crops)
            }
            busy.value = false
            onSaved()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Участок No " + Session.plot, style = MaterialTheme.typography.headlineSmall)
        Text("Составное фото (двухтарифный)", style = MaterialTheme.typography.titleMedium)

        if (files.isEmpty()) {
            Text("Фото не выбраны", color = MaterialTheme.colorScheme.error)
        }

        // Превью выбранных фото
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            files.take(3).forEach { f ->
                val bmp = bitmaps[f]
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().height(90.dp),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(90.dp),
                            contentAlignment = Alignment.Center
                        ) { Text("…", style = MaterialTheme.typography.bodySmall) }
                    }
                    Text(f.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }

        // Поля Т1/Т2/Сумма с распределением
        labels.forEachIndexed { i, lbl ->
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(lbl, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        if (!assigned[i].let { it == null }) {
                            Text("фото: " + assigned[i]?.name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    OutlinedTextField(
                        value = values[i] ?: "",
                        onValueChange = { values[i] = it.filter { c -> c.isDigit() }.take(6) },
                        label = { Text(lbl) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    val cands = candidates[i]?.take(4) ?: emptyList()
                    if (cands.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            cands.forEach { c ->
                                TextButton(onClick = { values[i] = c }) { Text(c) }
                            }
                        }
                    }
                }
            }
        }

        if (error.value != null) {
            Text(error.value!!, color = MaterialTheme.colorScheme.error)
        }
        if (busy.value) {
            Text("Распознаю…", style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.weight(1f))

        Button(
            onClick = { save() },
            enabled = !busy.value && values[0]?.isNotEmpty() == true &&
                    values[1]?.isNotEmpty() == true && values[2]?.isNotEmpty() == true,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Сохранить") }

        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Назад") }
    }
}

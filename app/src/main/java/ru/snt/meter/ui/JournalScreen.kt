package ru.snt.meter.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.snt.meter.ImageUtils
import ru.snt.meter.Learner
import ru.snt.meter.Months
import ru.snt.meter.Repo
import ru.snt.meter.Reading
import java.io.File

/** Журнал месяца: список записей с миниатюрами кропов, навигацией по месяцам и экспортом. */
@Composable
fun JournalScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var monthOffset by rememberSaveable { mutableStateOf(0) }
    var refresh by remember { mutableStateOf(0) }
    var editReading by remember { mutableStateOf<Reading?>(null) }
    var exportMsg by remember { mutableStateOf<String?>(null) }
    var exportBusy by remember { mutableStateOf(false) }

    val month = Months.minus(monthOffset)
    val readings = remember(month, refresh) { Repo.readingsForMonth(context, month) }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(Months.title(month), style = MaterialTheme.typography.headlineSmall)
                if (monthOffset > 0) {
                    Text("Коррекция", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(onClick = { if (monthOffset < 2) monthOffset++ },
                enabled = monthOffset < 2) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Предыдущий месяц")
            }
            IconButton(onClick = { if (monthOffset > 0) monthOffset-- },
                enabled = monthOffset > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Следующий месяц")
            }
        }

        if (readings.isEmpty()) {
            Text(
                "Записей за этот месяц нет",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 24.dp)
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(readings, key = { it.id }) { r ->
                    JournalRow(r, onOpen = { editReading = r })
                    HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                }
            }
        }

        OutlinedButton(
            onClick = { exportBusy = true; scope.launch(Dispatchers.IO) {
                val res = ru.snt.meter.Exporter.export(context, Months.current())
                exportMsg = res?.displayPath ?: "Нет данных для экспорта"
                exportBusy = false
            } },
            enabled = !exportBusy,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).height(56.dp)
        ) { Text("Экспорт в Excel (месяц)") }
    }

    editReading?.let { r ->
        EditReadingDialog(
            reading = r,
            onDismiss = { editReading = null },
            onSave = { upd ->
                // обучение на правках: исправленное значение закрепляется,
                // прежнее (ошибочное) больше не поднимается в вариантах
                fun cor(label: String, old: String?, new: String?) {
                    if (new != null && new.isNotEmpty() && old != new)
                        Learner.correct(context, r.plot, label, old, new)
                }
                if (r.tariff == 2) {
                    cor("Т1", r.t1, upd.t1)
                    cor("Т2", r.t2, upd.t2)
                    cor("Сумма", r.sum, upd.sum)
                } else {
                    cor("Т1", r.t1, upd.t1)
                }
                Repo.update(context, upd)
                editReading = null
                refresh++
            },
            onDelete = {
                Repo.delete(context, r)
                editReading = null
                refresh++
            }
        )
    }

    exportMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { exportMsg = null },
            title = { Text("Экспорт") },
            text = { Text(if (msg.startsWith("Нет")) msg else "Файл сохранён: " + msg) },
            confirmButton = { TextButton(onClick = { exportMsg = null }) { Text("Ок") } }
        )
    }
}

@Composable
private fun JournalRow(r: Reading, onOpen: () -> Unit) {
    val context = LocalContext.current
    val cropFile = remember(r.id) {
        r.photos.firstOrNull { it.contains("crop") }?.let { name ->
            File(File(File(context.filesDir, "months"), r.month), name)
        }?.takeIf { it.exists() }
    }
    var thumb by remember(r.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(cropFile) {
        cropFile?.let { thumb = ImageUtils.decodeDownscaled(it) }
    }

    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable { onOpen() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        thumb?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Кроп показания",
                modifier = Modifier.size(56.dp),
                contentScale = ContentScale.Crop
            )
        } ?: Box(
            modifier = Modifier.size(56.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "нет\nфото",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text("Участок No " + r.plot, style = MaterialTheme.typography.titleMedium)
            val body = if (r.tariff == 2) {
                "T1: " + (r.t1 ?: "-") + " · T2: " + (r.t2 ?: "-") + " · Сумма: " + (r.sum ?: "-")
            } else {
                "Показание: " + (r.t1 ?: "-")
            }
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun EditReadingDialog(
    reading: Reading,
    onDismiss: () -> Unit,
    onSave: (Reading) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val t1 = remember(reading) { mutableStateOf(reading.t1 ?: "") }
    val t2 = remember(reading) { mutableStateOf(reading.t2 ?: "") }
    val sum = remember(reading) { mutableStateOf(reading.sum ?: "") }
    var delAsk by remember { mutableStateOf(false) }

    // кропы записи для предпросмотра
    val cropFiles = remember(reading) {
        val dir = File(File(context.filesDir, "months"), reading.month)
        reading.photos.filter { it.contains("crop") }.map { File(dir, it) }.filter { it.exists() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Участок No " + reading.plot) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                cropFiles.firstOrNull()?.let { f ->
                    CropPreview(f)
                }
                OutlinedTextField(value = if (reading.tariff == 2) t1.value else sum.value,
                    onValueChange = {
                        if (reading.tariff == 2) t1.value = it.filter { c -> c.isDigit() }
                        else sum.value = it.filter { c -> c.isDigit() }
                    },
                    label = { Text(if (reading.tariff == 2) "T1" else "Показание") },
                    singleLine = true)
                if (reading.tariff == 2) {
                    OutlinedTextField(value = t2.value,
                        onValueChange = { t2.value = it.filter { c -> c.isDigit() } },
                        label = { Text("T2") }, singleLine = true)
                    OutlinedTextField(value = sum.value,
                        onValueChange = { sum.value = it.filter { c -> c.isDigit() } },
                        label = { Text("Сумма") }, singleLine = true)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { delAsk = true }) { Text("Удалить") }
                Button(onClick = {
                    if (reading.tariff == 2) {
                        onSave(reading.copy(t1 = t1.value.ifBlank { null },
                            t2 = t2.value.ifBlank { null },
                            sum = sum.value.ifBlank { null }))
                    } else {
                        onSave(reading.copy(t1 = sum.value.ifBlank { null }, t2 = null, sum = null))
                    }
                }) { Text("Сохранить") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )

    if (delAsk) {
        AlertDialog(
            onDismissRequest = { delAsk = false },
            title = { Text("Удалить запись?") },
            text = { Text("Показания участка No " + reading.plot + " будут удалены.") },
            confirmButton = { TextButton(onClick = { delAsk = false; onDelete() }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { delAsk = false }) { Text("Отмена") } }
        )
    }
}

/** Миниатюра-предпросмотр кропа в диалоге редактирования. */
@Composable
private fun CropPreview(file: File) {
    var bmp by remember(file) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(file) { bmp = ImageUtils.decodeDownscaled(file) }
    bmp?.let { b ->
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = "Кроп показания",
            modifier = Modifier.fillMaxWidth().height(160.dp),
            contentScale = ContentScale.FillWidth
        )
    }
}

package ru.snt.meter.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import ru.snt.meter.ImageUtils
import ru.snt.meter.Session

@Composable
fun CaptureScreen(
    step: Int,
    onPhoto: (Int, File, Boolean) -> Unit,
    onBatch: (List<File>) -> Unit,
    onStartCamera: (Int) -> Unit,
    onJump: (Int) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val manual = Session.manual
    val two = Session.tariff == 2
    val labels = Session.labels
    val total = labels.size
    val idx = step.coerceIn(0, total - 1)

    var askAssign by remember { mutableStateOf(false) }
    var assignFile by remember { mutableStateOf<File?>(null) }

    fun anyPhoto(): Boolean = Session.results.any { it.photoFile != null }

    // Одно фото (однотарифный / ручной режим)
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val f = ImageUtils.copyUriToCache(context, uri)
        if (f == null) {
            Toast.makeText(context, "Не удалось открыть фото", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        if (manual && two) {
            assignFile = f
            askAssign = true
        } else {
            onPhoto(idx, f, true)
        }
    }

    // Мультивыбор (двухтарифный, не ручной): 2–3 фото → BatchScreen
    val multiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(3)
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val files = uris.mapNotNull { ImageUtils.copyUriToCache(context, it) }
        if (files.isEmpty()) {
            Toast.makeText(context, "Не удалось открыть фото", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        onBatch(files)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Участок № ${Session.plot}", style = MaterialTheme.typography.headlineSmall)
        Text("Шаг ${idx + 1} из $total: ${labels[idx]}", style = MaterialTheme.typography.titleMedium)

        if (manual) {
            Session.results.forEachIndexed { i, s ->
                val photoTxt = if (s.photoFile != null) "фото ✓" else "фото не приложено"
                Text(
                    "${s.label}: ${s.value ?: "—"} · $photoTxt",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (s.photoFile != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                    modifier = Modifier.clickable { onJump(i) }
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Button(onClick = { onStartCamera(idx) }, modifier = Modifier.fillMaxWidth()) {
            Text("Сделать фото камерой")
        }
        OutlinedButton(
            onClick = {
                if (two && !manual) {
                    // двухтарифный, галерея — мультивыбор (составное фото)
                    multiLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                } else {
                    galleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (two && !manual) "Выбрать фото из галереи (2–3 шт.)" else "Выбрать из галереи") }

        if (manual) {
            if (idx < total - 1) {
                OutlinedButton(
                    onClick = { onJump(idx + 1) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Пропустить фото") }
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onSave,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (anyPhoto()) "Сохранить" else "Сохранить без фото") }
        }

        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Отмена") }
    }

    if (askAssign) {
        AlertDialog(
            onDismissRequest = { askAssign = false; assignFile = null },
            title = { Text("Что на этом фото?") },
            text = { Text("Выберите, к какому полю отнести снимок.") },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    labels.forEachIndexed { i, label ->
                        OutlinedButton(onClick = {
                            askAssign = false
                            val f = assignFile
                            assignFile = null
                            if (f != null) onPhoto(i, f, true)
                        }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { askAssign = false; assignFile = null }) { Text("Отмена") } }
        )
    }
}

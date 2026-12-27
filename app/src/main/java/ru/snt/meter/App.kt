package ru.snt.meter

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List as ListIcon
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.snt.meter.ui.*

sealed class Screen {
    data class Home(val tab: Int) : Screen()
    object ManualEntry : Screen()
    data class Capture(val step: Int) : Screen()
    data class Camera(val step: Int) : Screen()
    data class Crop(val step: Int) : Screen()
    data class Confirm(val step: Int) : Screen()
    object Saved : Screen()
}

// Приглушённая тёмная палитра: без белого и без ярких цветов
private val AppColors = androidx.compose.material3.darkColorScheme(
    primary = Color(0xFFB3A5DE),
    onPrimary = Color(0xFF221E2E),
    primaryContainer = Color(0xFF3B3455),
    onPrimaryContainer = Color(0xFFEAE5F6),
    secondary = Color(0xFF9BA3B8),
    background = Color(0xFF211E2A),
    onBackground = Color(0xFFE7E3F0),
    surface = Color(0xFF2A2636),
    onSurface = Color(0xFFE7E3F0),
    surfaceVariant = Color(0xFF37324A),
    onSurfaceVariant = Color(0xFFC8C2DA),
    outline = Color(0xFF8B84A6),
    error = Color(0xFFCF9AA2),
    onError = Color(0xFF2A1A1E)
)


/** Цифровое значение строки для сверки суммы (буквы и разделители игнорируются). */
private fun digitsToLong(s: String?): Long? {
    if (s == null) return null
    val d = s.filter { it.isDigit() }
    return d.ifEmpty { return null }.toLongOrNull()
}

@Composable
fun App() {
    MaterialTheme(colorScheme = AppColors) {
        AppBody()
    }
}

@Composable
private fun AppBody() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var backStack by remember { mutableStateOf(listOf<Screen>(Screen.Home(0))) }

    fun push(s: Screen) { backStack = backStack + s }
    fun pop() { if (backStack.size > 1) backStack = backStack.dropLast(1) }
    fun goHome() { backStack = listOf(Screen.Home(0)) }
    fun setTab(tab: Int) {
        backStack = if (backStack.size > 1) backStack.dropLast(1) + Screen.Home(tab)
        else listOf(Screen.Home(tab))
    }

    val current = backStack.last()

    // расхождение суммы: (Т1, Т2, записанная сумма)
    var sumMismatch by remember { mutableStateOf<Triple<Long, Long, Long>?>(null) }

    // автоочистка записей старше трёх месяцев при запуске
    LaunchedEffect(Unit) { Repo.cleanup(context) }

    /**
     * Строит кроп снимка по автозоне показаний. Suspend: detectZone требует корутины.
     * Любая ошибка -> null без падения.
     */
    suspend fun autoCropOf(file: java.io.File): android.graphics.Bitmap? {
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching {
                val bmp = ImageUtils.decodeDownscaled(file) ?: return@runCatching null
                val rect = OcrEngine.detectZone(bmp) ?: return@runCatching null
                ImageUtils.cropBitmap(bmp, rect)
            }.getOrNull()
        }
    }

    fun saveReading(ctx: Context) {
        val steps = Session.results
        val t1 = steps.getOrNull(0)?.value
        val t2 = if (Session.tariff == 2) steps.getOrNull(1)?.value else null
        val sum = if (Session.tariff == 2) steps.getOrNull(2)?.value else t1
        // имена фото в альбоме: "уч 5, Т1.jpg" / "уч 5, Т2.jpg" / "уч 5, Сумма.jpg"
        val photos = mutableListOf<java.io.File>()
        val crops = mutableListOf<android.graphics.Bitmap?>()
        steps.forEachIndexed { i, s ->
            s.photoFile?.let { f ->
                var crop = s.crop
                // страховка: кроп не успел построиться в фоне — досоздаём здесь
                if (crop == null) {
                    crop = kotlinx.coroutines.runBlocking { autoCropOf(f) }
                    val cur = Session.results.getOrNull(i)
                    if (cur != null && cur.photoFile == f) {
                        Session.results[i] = cur.copy(crop = crop)
                    }
                }
                val lbl = if (Session.tariff == 2) s.label else "Сумма"
                runCatching {
                    PhotoSaver.saveToAlbum(ctx, f, baseName = "уч " + Session.plot + ", " + lbl)
                }
                photos.add(f)
                crops.add(crop)
            }
        }
        val rec = Repo.add(ctx, Session.plot, Session.tariff, t1, t2, sum, photos, crops)
        Session.lastSaved = rec
        Session.reset()
    }

    /**
     * Проверка «Сумма = Т1 + Т2» перед сохранением. При расхождении показывает
     * диалог с выбором: подставить вычисленную сумму, оставить как есть
     * (дробная часть дисплея даёт законные расхождения на единицу) или перевести.
     */
    fun checkSumAndSave(ctx: Context) {
        if (Session.tariff == 2) {
            val a = digitsToLong(Session.results.getOrNull(0)?.value)
            val b = digitsToLong(Session.results.getOrNull(1)?.value)
            val s = digitsToLong(Session.results.getOrNull(2)?.value)
            if (a != null && b != null && s != null && s != a + b) {
                sumMismatch = Triple(a, b, s)
                return
            }
        }
        saveReading(ctx)
        goHome()
        push(Screen.Saved)
    }

    fun photoTaken(step: Int, file: java.io.File, fromGallery: Boolean) {
        if (Session.manual) {
            val i = step.coerceIn(0, Session.results.size - 1)
            val s = Session.results[i]
            Session.results[i] = s.copy(photoFile = file, fromGallery = fromGallery)
            // кроп в ручном режиме строим в фоне по автозоне — экран обрезки не открываем
            scope.launch {
                val crop = autoCropOf(file)
                if (crop != null) {
                    val cur = Session.results.getOrNull(i)
                    // применяем только если это ещё тот же шаг и то же фото
                    if (cur != null && cur.photoFile == file && cur.crop == null) {
                        Session.results[i] = cur.copy(crop = crop)
                    }
                }
            }
            // после снимка с камеры возвращаемся к списку шагов
            if (backStack.lastOrNull() is Screen.Camera) pop()
        } else {
            Session.pendingSourceFile = file
            push(Screen.Crop(step))
        }
    }

    fun finishStep(step: Int, value: String) {
        val i = step.coerceIn(0, Session.results.size - 1)
        val s = Session.results[i]
        // кроп переезжает в шаг до очистки pending-полей
        Session.results[i] = s.copy(
            value = value,
            photoFile = Session.pendingSourceFile ?: s.photoFile,
            crop = Session.pendingCropBitmap ?: s.crop
        )
        Session.pendingSourceFile = null
        Session.pendingCropBitmap = null
        Session.pendingCandidates = emptyList()
        Session.pendingBest = null
        if (i == Session.results.size - 1) {
            checkSumAndSave(context)
        } else {
            goHome()
            push(Screen.Capture(i + 1))
        }
    }

    // системная кнопка "Назад"
    var exitAsk by remember { mutableStateOf(false) }
    BackHandler(enabled = true) {
        val home = current as? Screen.Home
        when {
            home != null && backStack.size == 1 && home.tab > 0 -> setTab(0)
            home != null && backStack.size == 1 -> exitAsk = true
            else -> pop()
        }
    }
    if (exitAsk) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { exitAsk = false },
            title = { Text("Выйти?") },
            text = { Text("Закрыть приложение?") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { exitAsk = false
                    (context as? android.app.Activity)?.finish() }) { Text("Выйти") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { exitAsk = false }) { Text("Остаться") } }
        )
    }

    if (sumMismatch != null) {
        val (a, b, saved) = sumMismatch!!
        val expected = a + b
        AlertDialog(
            onDismissRequest = { sumMismatch = null },
            title = { Text("Сумма не сходится") },
            text = { Text("Т1 + Т2 = " + expected + ", а в поле «Сумма» записано " + saved + ".") },
            confirmButton = {
                TextButton(onClick = {
                    // подставить вычисленную сумму и сохранить
                    val i = if (Session.results.size > 2) 2 else Session.results.lastIndex
                    val cur = Session.results.getOrNull(i)
                    if (cur != null) Session.results[i] = cur.copy(value = expected.toString())
                    sumMismatch = null
                    saveReading(context)
                    goHome()
                    push(Screen.Saved)
                }) { Text("Подставить " + expected) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        sumMismatch = null
                        saveReading(context)
                        goHome()
                        push(Screen.Saved)
                    }) { Text("Оставить") }
                    TextButton(onClick = {
                        sumMismatch = null
                        goHome()
                        push(Screen.Confirm(2))
                    }) { Text("Переввести") }
                }
            }
        )
    }

    when (val scr = current) {
        is Screen.Home -> {
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        NavigationBarItem(
                            selected = scr.tab == 0,
                            onClick = { if (scr.tab != 0) setTab(0) },
                            icon = { Icon(Icons.Filled.Home, contentDescription = "Главная") },
                            label = { Text("Главная") }
                        )
                        NavigationBarItem(
                            selected = scr.tab == 1,
                            onClick = { if (scr.tab != 1) setTab(1) },
                            icon = { Icon(Icons.AutoMirrored.Filled.ListIcon, contentDescription = "Журнал") },
                            label = { Text("Журнал") }
                        )
                    }
                }
            ) { pad ->
                if (scr.tab == 0) {
                    MainScreen(
                        onStart = { plot, manual ->
                            Session.plot = plot
                            Session.tariff = Repo.tariffOf(context, plot) ?: 1
                            Session.manual = manual
                            Session.initSteps()
                            if (manual) push(Screen.ManualEntry) else push(Screen.Capture(0))
                        },
                        onOpenJournal = { setTab(1) },
                        modifier = Modifier.padding(pad)
                    )
                } else {
                    JournalScreen(modifier = Modifier.padding(pad))
                }
            }
        }

        is Screen.ManualEntry -> ManualEntryScreen(
            onNext = { push(Screen.Capture(0)) },
            onCancel = { Session.reset(); goHome() }
        )

        is Screen.Capture -> CaptureScreen(
            step = scr.step,
            onPhoto = { st, file, fromGallery -> photoTaken(st, file, fromGallery) },
            onStartCamera = { st -> push(Screen.Camera(st)) },
            onJump = { st ->
                // переход к другому шагу фото в ручном режиме
                if (backStack.lastOrNull() is Screen.Capture) {
                    backStack = backStack.dropLast(1) + Screen.Capture(st)
                }
            },
            onSave = { checkSumAndSave(context) },
            onCancel = { Session.reset(); goHome() }
        )

        is Screen.Camera -> CameraScreen(
            onCaptured = { file -> photoTaken(scr.step, file, fromGallery = false) },
            onCancel = { pop() }
        )

        is Screen.Crop -> {
            val srcFile = Session.pendingSourceFile
            if (srcFile == null) {
                LaunchedEffect(Unit) {
                    Toast.makeText(context, "Не удалось открыть фото", Toast.LENGTH_SHORT).show()
                    pop()
                }
            } else {
                CropScreen(
                    photoFile = srcFile,
                    autoZone = null,
                    onConfirm = { cropped ->
                        scope.launch {
                            val res = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                OcrEngine.recognize(cropped)
                            }
                            Session.pendingCropBitmap = cropped
                            Session.pendingCandidates = res.candidates
                            Session.pendingBest = res.best
                            push(Screen.Confirm(scr.step))
                        }
                    },
                    onCancel = { pop() }
                )
            }
        }

        is Screen.Confirm -> ConfirmScreen(
            step = scr.step,
            onDone = { value -> finishStep(scr.step, value) },
            onCancel = { pop() }
        )

        is Screen.Saved -> ResultScreen(
            onNext = { Session.autoPick = true; goHome() },
            onDone = { goHome() }
        )
    }
}

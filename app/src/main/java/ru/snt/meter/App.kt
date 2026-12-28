package ru.snt.meter

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.snt.meter.ui.*

/** Число из строки без нецифровых символов — как в Excel-экспорте. */
private fun digitsLong(s: String?): Long? = s?.filter { it.isDigit() }?.toLongOrNull()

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

    // сверка "Сумма = Т1 + Т2" для двухтарифного счётчика: (вычислено, введено)
    var sumDiff by remember { mutableStateOf<Pair<Long, Long>?>(null) }

    // автоочистка записей старше трёх месяцев при запуске
    LaunchedEffect(Unit) { Repo.cleanup(context) }

    /** Кроп по автозоне для снимка без экрана обрезки (ручной режим, страховка при сохранении). */
    suspend fun autoCropOf(file: java.io.File): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                ImageUtils.decodeDownscaled(file)?.let { bmp ->
                    OcrEngine.detectZone(bmp)?.let { z -> ImageUtils.cropBitmap(bmp, z) } ?: bmp
                }
            }.getOrNull()
        }

    suspend fun saveReading(ctx: Context) {
        val steps = Session.results
        val t1 = steps.getOrNull(0)?.value
        val t2 = if (Session.tariff == 2) steps.getOrNull(1)?.value else null
        val sum = if (Session.tariff == 2) steps.getOrNull(2)?.value else t1
        // страховка: фото шага есть, а кроп ещё не построен — досоздаём перед сохранением
        steps.forEachIndexed { i, s ->
            if (s.crop == null && s.photoFile != null) {
                val crop = autoCropOf(s.photoFile!!)
                if (crop != null) Session.results[i] = Session.results[i].copy(crop = crop)
            }
        }
        // имена фото в альбоме: "уч 5, Т1.jpg" / "уч 5, Т2.jpg" / "уч 5, Сумма.jpg"
        val photos = mutableListOf<java.io.File>()
        val crops = mutableListOf<android.graphics.Bitmap?>()
        steps.forEachIndexed { i, s ->
            s.photoFile?.let { f ->
                val lbl = if (Session.tariff == 2) s.label else "Сумма"
                runCatching { PhotoSaver.saveToAlbum(ctx, f, baseName = "уч " + Session.plot + ", " + lbl) }
                photos.add(f)
                crops.add(s.crop)
            }
        }
        val rec = Repo.add(ctx, Session.plot, Session.tariff, t1, t2, sum, photos, crops)
        Session.lastSaved = rec
        Session.reset()
    }

    fun photoTaken(step: Int, file: java.io.File, fromGallery: Boolean) {
        if (Session.manual) {
            val i = step.coerceIn(0, Session.results.size - 1)
            val s = Session.results[i]
            Session.results[i] = s.copy(photoFile = file, fromGallery = fromGallery)
            // в ручном режиме экран кропа не открывается: кроп строим по автозоне в фоне
            scope.launch {
                val crop = withContext(Dispatchers.IO) { autoCropOf(file) }
                if (crop != null) {
                    val cur = Session.results.getOrNull(i)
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

    fun finishStep(step: Int, value: String, origin: String) {
        val i = step.coerceIn(0, Session.results.size - 1)
        val s = Session.results[i]
        // лог этапа 0: ДО очистки pending-полей
        OcrLog.append(
            context, Session.plot, s.label, Session.pendingCropBitmap,
            Session.pendingCandidates, Session.pendingScores, value, origin
        )
        // обучение: подтверждение пополняет частоты с учётом источника значения
        Learner.record(context, Session.plot, s.label, value, origin)
        Session.results[i] = s.copy(
            value = value,
            photoFile = Session.pendingSourceFile ?: s.photoFile,
            crop = Session.pendingCropBitmap ?: s.crop
        )
        Session.pendingSourceFile = null
        Session.pendingCropBitmap = null
        Session.pendingCandidates = emptyList()
        Session.pendingScores = emptyList()
        Session.pendingBest = null
        if (i == Session.results.size - 1) {
            // сверка "Сумма = Т1 + Т2" для двухтарифного счётчика
            if (Session.tariff == 2) {
                val calc = digitsLong(Session.results.getOrNull(0)?.value)
                    ?.let { a -> digitsLong(Session.results.getOrNull(1)?.value)?.let { a + it } }
                val got = digitsLong(value)
                if (calc != null && got != null && calc != got) {
                    sumDiff = calc to got
                    return
                }
            }
            // сохранение без блокировки UI-потока
            scope.launch {
                saveReading(context)
                goHome()
                push(Screen.Saved)
            }
        } else {
            goHome()
            push(Screen.Capture(i + 1))
        }
    }

    /** Сохранение с проверкой суммы: и из finishStep, и с кнопки "Сохранить". */
    fun trySave() {
        val steps = Session.results
        if (Session.tariff == 2) {
            val calc = digitsLong(steps.getOrNull(0)?.value)
                ?.let { a -> digitsLong(steps.getOrNull(1)?.value)?.let { a + it } }
            val got = digitsLong(steps.getOrNull(2)?.value)
            if (calc != null && got != null && calc != got) {
                sumDiff = calc to got
                return
            }
        }
        scope.launch {
            saveReading(context)
            goHome()
            push(Screen.Saved)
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
        AlertDialog(
            onDismissRequest = { exitAsk = false },
            title = { Text("Выйти?") },
            text = { Text("Закрыть приложение?") },
            confirmButton = {
                TextButton(onClick = { exitAsk = false
                    (context as? android.app.Activity)?.finish() }) { Text("Выйти") }
            },
            dismissButton = { TextButton(onClick = { exitAsk = false }) { Text("Остаться") } }
        )
    }

    sumDiff?.let { d ->
        val lastIdx = Session.results.size - 1
        AlertDialog(
            onDismissRequest = { sumDiff = null },
            title = { Text("Проверка суммы") },
            text = { Text("Т1 + Т2 = " + d.first + ", а в поле «Сумма» указано " + d.second +
                    ". Что сохранить? (расхождение на единицу бывает из-за дробной части на дисплее)") },
            confirmButton = {
                TextButton(onClick = {
                    sumDiff = null
                    Session.results[lastIdx] = Session.results[lastIdx].copy(value = d.first.toString())
                    scope.launch {
                        saveReading(context); goHome(); push(Screen.Saved)
                    }
                }) { Text("Подставить " + d.first) }
            },
            dismissButton = {
                Column {
                    TextButton(onClick = {
                        sumDiff = null
                        scope.launch {
                            saveReading(context); goHome(); push(Screen.Saved)
                        }
                    }) { Text("Оставить как есть") }
                    TextButton(onClick = {
                        sumDiff = null
                        goHome(); push(Screen.Capture(lastIdx))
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
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(pad)
                ) {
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
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        JournalScreen(modifier = Modifier.fillMaxSize())
                    }
                    // экспорт журнала распознавания: на обеих вкладках, над панелью навигации
                    OcrExportButton(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 16.dp)
                    )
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
            onSave = { trySave() },
            onCancel = { Session.reset(); goHome() }
        )

        is Screen.Camera -> CameraScreen(
            onCaptured = { file -> photoTaken(scr.step, file, fromGallery = false) },
            onCancel = { pop() }
        )

        is Screen.Crop -> {
            val src = Session.pendingSourceFile
            if (src == null) {
                LaunchedEffect(Unit) {
                    Toast.makeText(context, "Не удалось открыть фото", Toast.LENGTH_SHORT).show()
                    pop()
                }
            } else {
                // зона считается внутри CropScreen (Dispatchers.IO) и приходит уже в долях снимка
                CropScreen(
                    photoFile = src,
                    autoZone = null,
                    onConfirm = { cropped ->
                        scope.launch {
                            val res = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                OcrEngine.recognize(cropped)
                            }
                            Session.pendingCropBitmap = cropped
                            Session.pendingCandidates = res.candidates
                            Session.pendingScores = res.scores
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
            onDone = { value, origin -> finishStep(scr.step, value, origin) },
            onCancel = { pop() }
        )

        is Screen.Saved -> ResultScreen(
            onNext = { Session.autoPick = true; goHome() },
            onDone = { goHome() }
        )
    }
}

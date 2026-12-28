package ru.snt.meter

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Плавающая кнопка «Экспорт лога»: собирает files/ocr_dataset (log.jsonl и
 * кропы) в zip и сохраняет в «Загрузки». Ставится поверх любого экрана,
 * сейчас — в правом нижнем углу главной вкладки и журнала (App.kt).
 */
@Composable
fun OcrExportButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    ExtendedFloatingActionButton(
        onClick = {
            if (!busy) {
                busy = true
                scope.launch {
                    val res = withContext(Dispatchers.IO) { OcrLog.export(context) }
                    busy = false
                    Toast.makeText(
                        context,
                        if (res == null) "Лог пуст — пока нечего экспортировать"
                        else "Сохранено: " + res,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        },
        modifier = modifier
    ) {
        Icon(Icons.Filled.Share, contentDescription = "Экспорт лога")
        Text(if (busy) "Сохраняю…" else "Экспорт лога")
    }
}

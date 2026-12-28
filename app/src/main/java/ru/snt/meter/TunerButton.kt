package ru.snt.meter

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TunerButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    ExtendedFloatingActionButton(
        onClick = {
            if (!busy) {
                busy = true
                scope.launch {
                    val path = withContext(Dispatchers.IO) { Tuner.run(context) }
                    busy = false
                    Toast.makeText(
                        context,
                        if (path == null) "Нет данных для автотюнинга"
                        else "Отчёт: $path — нажмите «Экспорт лога»",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        },
        modifier = modifier
    ) {
        Icon(Icons.Filled.Build, contentDescription = "Автотюнинг")
        Text(if (busy) "Тюнинг…" else "Автотюнинг")
    }
}

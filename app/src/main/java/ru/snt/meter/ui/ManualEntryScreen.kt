package ru.snt.meter.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import ru.snt.meter.Session

@Composable
fun ManualEntryScreen(onNext: () -> Unit, onCancel: () -> Unit) {
    val tariff = Session.tariff
    val two = tariff == 2

    var t1 by remember { mutableStateOf("") }
    var t2 by remember { mutableStateOf("") }
    var sum by remember { mutableStateOf("") }
    var sumEdited by remember { mutableStateOf(false) }

    fun okReading(s: String): Boolean =
        s.isNotEmpty() && (s.toLongOrNull() ?: 0L) in 1L..ru.snt.meter.OcrEngine.MAX_READING

    // сумма считается сама, пока пользователь её не правил
    LaunchedEffect(t1, t2, sumEdited) {
        if (!sumEdited && two) {
            val a = t1.filter { it.isDigit() }
            val b = t2.filter { it.isDigit() }
            sum = if (a.isEmpty() && b.isEmpty()) ""
            else try { (a.ifEmpty { "0" }.toLong() + b.ifEmpty { "0" }.toLong()).toString() } catch (e: Exception) { "" }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Участок № ${Session.plot}", style = MaterialTheme.typography.headlineSmall)
        Text("Ручной ввод показаний", style = MaterialTheme.typography.bodyMedium)

        OutlinedTextField(
            value = t1,
            onValueChange = { t1 = it.filter { c -> c.isDigit() }.take(6) },
            label = { Text(if (two) "Т1" else "Показание") },
            supportingText = { Text("Число от 1 до 999999") },
            isError = t1.isNotEmpty() && !okReading(t1),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        if (two) {
            OutlinedTextField(
                value = t2,
                onValueChange = { t2 = it.filter { c -> c.isDigit() }.take(6) },
                label = { Text("Т2") },
                supportingText = { Text("Число от 1 до 999999") },
                isError = t2.isNotEmpty() && !okReading(t2),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = sum,
                onValueChange = { sum = it.filter { c -> c.isDigit() }.take(6); sumEdited = true },
                label = { Text("Сумма (считается сама)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.weight(1f))

        Button(
            onClick = {
                val a = t1.filter { it.isDigit() }
                val b = if (two) t2.filter { it.isDigit() } else null
                val s = if (two) sum.filter { it.isDigit() } else a
                if (a.isNotEmpty() && (b == null || b.isNotEmpty()) && s.isNotEmpty()) {
                    val vals = if (two) listOf(a, b, s) else listOf(a)
                    Session.initSteps(vals)
                    onNext()
                }
            },
            enabled = okReading(t1.filter { it.isDigit() }) &&
                    (!two || okReading(t2.filter { it.isDigit() })) &&
                    (!two || okReading(sum.filter { it.isDigit() })),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Далее — приложить фото") }

        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Отмена") }
    }
}

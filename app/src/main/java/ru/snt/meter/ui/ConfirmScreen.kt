package ru.snt.meter.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.snt.meter.Session

@Composable
fun ConfirmScreen(step: Int, onDone: (String, String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val two = Session.tariff == 2
    val label = Session.labels.getOrNull(step) ?: "Показание"

    // для "Сумма": ожидание = Т1 + Т2
    val expected: String? = if (two && label == "Сумма") {
        val a = Session.results.getOrNull(0)?.value?.filter { it.isDigit() } ?: ""
        val b = Session.results.getOrNull(1)?.value?.filter { it.isDigit() } ?: ""
        if (a.isEmpty()) null else try {
            (a.toLong() + b.ifEmpty { "0" }.toLong()).toString()
        } catch (e: Exception) { null }
    } else null

    // соседнее поле для контекстного ранжирования: Т2 подбирается по разрядности Т1
    val sibling: String? = if (two && label == "Т2") {
        Session.results.getOrNull(0)?.value?.filter { it.isDigit() }?.ifEmpty { null }
    } else null

    // контекстное ранжирование (сумма Т1+Т2, разрядность соседа)...
    val baseRanked = ru.snt.meter.OcrEngine.rankedFor(Session.pendingCandidates, expected, sibling)
    // ...поверх него — обучение: частые подтверждённые значения вверх,
    // значения ниже последнего показания участка — вниз
    val ranked = ru.snt.meter.Learner.rankFor(
        context, Session.plot, label, baseRanked, expected, sibling
    )

    // ПАТЧ 4 (этап 1): пин ожидания поверх Learner. Раньше Learner пересортировывал
    // список после rankedFor и частое подтверждённое значение могло перепрыгнуть
    // ожидание «Сумма = Т1 + Т2» — правило «ожидание первым» молча ломалось.
    // Теперь точное ожидание гарантированно возвращается на первое место.
    val exp = expected?.toLongOrNull()
    val finalRanked = if (exp != null) {
        val exact = ranked.firstOrNull { it.toLongOrNull() == exp }
        if (exact != null) listOf(exact) + ranked.filterNot { it == exact } else ranked
    } else ranked

    var value by remember(finalRanked) {
        mutableStateOf(finalRanked.firstOrNull() ?: Session.pendingBest ?: "")
    }

    // ПАТЧ 5 (этап 1): происхождение значения — выбран из вариантов или набран вручную.
    // Вручную набранное надёжнее: Learner учитывает источник (вес 2 против 1),
    // и только ручной ввод сдвигает порог «последнего показания».
    var selectedFromList by remember { mutableStateOf(false) }

    // допустимы только целые числа от 1 до 999999
    val validReading = value.isNotEmpty() &&
            (value.toLongOrNull() ?: 0L) in 1L..ru.snt.meter.OcrEngine.MAX_READING

    // ==== Палитра поля ввода ====
    // Фон поля — глубокий тёмно-фиолетовый, темнее карточек вариантов
    // (primaryContainer), чтобы поле не сливалось с ними.
    val fieldBg = Color(0xFF1E1930)
    val fieldText = Color(0xFFF5F2FB)
    val fieldAccent = Color(0xFFB39DDB)
    val fieldBorderIdle = Color(0xFF6B6280)
    val hintColor = Color(0xFF9A91AC)
    val supportColor = Color(0xFF5F566E)

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Участок No " + Session.plot, style = MaterialTheme.typography.headlineSmall)
        Text("Подтверждение: " + label, style = MaterialTheme.typography.titleMedium)

        Session.pendingCropBitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().height(140.dp)
            )
        }

        val cands = finalRanked.take(4)
        if (cands.isNotEmpty()) {
            Text("Варианты распознавания — нажмите, чтобы подставить:",
                style = MaterialTheme.typography.bodySmall)
            var cardIndex = 0
            cands.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { c ->
                        val isBest = cardIndex == 0
                        Card(
                            onClick = {
                                selectedFromList = true
                                value = c
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isBest) MaterialTheme.colorScheme.primaryContainer
                                                 else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Text(
                                    if (isBest) "Лучший вариант" else "Вариант " + (cardIndex + 1),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isBest) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    c,
                                    style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        cardIndex++
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            val more = Session.pendingCandidates.size - cands.size
            if (more > 0) {
                Text("...и ещё " + more + " — обведите зону точнее, чтобы сузить выбор",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline)
            }
        } else {
            Text("Распознать не удалось — введите цифры вручную.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }

        OutlinedTextField(
            value = value,
            onValueChange = {
                selectedFromList = false
                value = it.filter { c -> c.isDigit() }.take(6)
            },
            label = { Text(label) },
            singleLine = true,
            textStyle = TextStyle(
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = fieldText
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = fieldBg,
                unfocusedContainerColor = fieldBg,
                focusedTextColor = fieldText,
                unfocusedTextColor = fieldText,
                cursorColor = fieldAccent,
                focusedBorderColor = fieldAccent,
                unfocusedBorderColor = fieldBorderIdle,
                focusedLabelColor = fieldAccent,
                unfocusedLabelColor = hintColor,
                focusedSupportingTextColor = supportColor,
                unfocusedSupportingTextColor = supportColor,
                errorTextColor = fieldText,
                errorCursorColor = fieldAccent,
                errorBorderColor = MaterialTheme.colorScheme.error,
                errorSupportingTextColor = MaterialTheme.colorScheme.error
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            supportingText = {
                Text(
                    "Целое число от 1 до 999999, без цифр после запятой",
                    color = if (value.isNotEmpty() && !validReading)
                        MaterialTheme.colorScheme.error else supportColor
                )
            },
            isError = value.isNotEmpty() && !validReading,
            modifier = Modifier.fillMaxWidth()
        )

        val expVal = expected?.toLongOrNull()
        val entered = value.toLongOrNull()
        // ПАТЧ 7 (этап 1): расхождение на единицы — почти всегда отброшенные дробные
        // части Т1/Т2, максимум пара единиц. Раньше допуск exp/1000 при 5-значных
        // суммах разрешал расхождение в сотни единиц — слишком щедро. Фиксируем 10.
        val mismatchTol = 10L
        if (expVal != null && entered != null &&
            kotlin.math.abs(entered - expVal) > mismatchTol
        ) {
            Text("Не сходится: Т1 + Т2 = " + expected,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.weight(1f))

        Button(
            onClick = {
                if (validReading) {
                    onDone(value, if (selectedFromList) "SELECTED" else "TYPED")
                }
            },
            enabled = validReading,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (step == Session.results.size - 1) "Сохранить" else "Далее") }

        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Назад") }
    }
}

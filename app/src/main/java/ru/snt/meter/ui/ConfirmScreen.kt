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
import androidx.compose.ui.text.font.FontFamily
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

    val expected: String? = if (two && label == "Сумма") {
        val a = Session.results.getOrNull(0)?.value?.filter { it.isDigit() } ?: ""
        val b = Session.results.getOrNull(1)?.value?.filter { it.isDigit() } ?: ""
        if (a.isEmpty()) null else try {
            (a.toLong() + b.ifEmpty { "0" }.toLong()).toString()
        } catch (e: Exception) { null }
    } else null

    val sibling: String? = if (two && label == "Т2") {
        Session.results.getOrNull(0)?.value?.filter { it.isDigit() }?.ifEmpty { null }
    } else null

    LaunchedEffect(step, expected, sibling) {
        Session.pendingExpected = expected
        Session.pendingSibling = sibling
    }

    val baseRanked = ru.snt.meter.OcrEngine.rankedFor(Session.pendingCandidates, expected, sibling)
    val ranked = ru.snt.meter.Learner.rankFor(
        context, Session.plot, label, baseRanked, expected, sibling
    )

    val exp = expected?.toLongOrNull()
    val finalRanked = if (exp != null) {
        val exact = ranked.firstOrNull { v ->
            v.toLongOrNull()?.let { kotlin.math.abs(it - exp) <= 10 } == true
        }
        if (exact != null) listOf(exact) + ranked.filterNot { it == exact } else ranked
    } else ranked

    val autoFill = finalRanked.firstOrNull()?.takeIf { v ->
        v.toLongOrNull()?.let { it in 1..ru.snt.meter.OcrEngine.MAX_READING } == true &&
            !ru.snt.meter.OcrEngine.isPhantomValue(v)
    }
    var value by remember(finalRanked) {
        mutableStateOf(
            autoFill
                ?: Session.pendingBest?.takeIf { !ru.snt.meter.OcrEngine.isPhantomValue(it) }
                ?: ""
        )
    }

    var selectedFromList by remember { mutableStateOf(false) }

    val validReading = value.isNotEmpty() &&
            (value.toLongOrNull() ?: 0L) in 1L..ru.snt.meter.OcrEngine.MAX_READING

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
                        val phantom = ru.snt.meter.OcrEngine.isPhantomValue(c)
                        Card(
                            onClick = {
                                selectedFromList = true
                                value = c
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    isBest && !phantom -> MaterialTheme.colorScheme.primaryContainer
                                    phantom -> MaterialTheme.colorScheme.surfaceVariant
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Text(
                                    when {
                                        isBest && !phantom -> "Лучший вариант"
                                        phantom -> "Похоже на шильдик"
                                        else -> "Вариант " + (cardIndex + 1)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isBest && !phantom) MaterialTheme.colorScheme.primary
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

        val segDbg = Session.pendingSegDebug
        if (Session.pendingDisplayType == "UNKNOWN" && !segDbg.isNullOrEmpty()) {
            Text(
                text = "segDebug: " + segDbg,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFD8B4FE),
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val expVal = expected?.toLongOrNull()
        val entered = value.toLongOrNull()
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

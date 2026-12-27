package ru.snt.meter.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ru.snt.meter.Months
import ru.snt.meter.Repo
import ru.snt.meter.Session

/** Главный экран: крупные кнопки основных действий. */
@Composable
fun MainScreen(
    onStart: (Int, Boolean) -> Unit,
    onOpenJournal: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    var showPlotPicker by remember { mutableStateOf(false) }
    var pendingPlot by remember { mutableStateOf(0) }
    var pendingManual by remember { mutableStateOf(false) }
    var showTariffPicker by remember { mutableStateOf(false) }
    var tariffOnly by remember { mutableStateOf(false) }

    // после сохранения записи предлагаем сразу ввести следующие данные
    LaunchedEffect(Unit) {
        if (Session.autoPick) {
            Session.autoPick = false
            pendingManual = false
            showPlotPicker = true
        }
    }

    fun startFlow() {
        val t = Repo.tariffOf(context, pendingPlot) ?: 1
        Repo.setTariff(context, pendingPlot, t)
        Session.plot = pendingPlot
        onStart(pendingPlot, pendingManual)
    }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(16.dp))
        Text("Показания счётчиков", style = MaterialTheme.typography.headlineMedium)
        Text(
            "СНТ · текущий месяц: " + Months.title(Months.current()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(10.dp))

        Button(
            onClick = { pendingManual = false; showPlotPicker = true },
            modifier = Modifier.fillMaxWidth().height(72.dp),
            shape = RoundedCornerShape(24.dp)
        ) {
            Text("Снять показания", style = MaterialTheme.typography.titleLarge)
        }
        OutlinedButton(
            onClick = { pendingManual = true; showPlotPicker = true },
            modifier = Modifier.fillMaxWidth().height(72.dp),
            shape = RoundedCornerShape(24.dp)
        ) {
            Text("Ввести вручную", style = MaterialTheme.typography.titleLarge)
        }
        FilledTonalButton(
            onClick = onOpenJournal,
            modifier = Modifier.fillMaxWidth().height(72.dp),
            shape = RoundedCornerShape(24.dp)
        ) {
            Text("Журнал месяца", style = MaterialTheme.typography.titleLarge)
        }

        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { tariffOnly = true; showPlotPicker = true },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text("Тарифность участка")
        }
        Spacer(Modifier.height(4.dp))
    }

    if (showPlotPicker) {
        PlotPickerDialog(
            current = Session.plot,
            onSelect = { p ->
                showPlotPicker = false
                pendingPlot = p
                Session.plot = p
                if (tariffOnly || Repo.tariffOf(context, p) == null) {
                    showTariffPicker = true
                } else {
                    startFlow()
                }
            },
            onDismiss = { showPlotPicker = false }
        )
    }

    if (showTariffPicker) {
        TariffPickerDialog(
            onSelect = { t ->
                showTariffPicker = false
                Repo.setTariff(context, pendingPlot, t)
                if (!tariffOnly) startFlow()
                tariffOnly = false
            },
            onDismiss = { showTariffPicker = false; tariffOnly = false }
        )
    }
}

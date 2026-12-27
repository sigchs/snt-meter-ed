package ru.snt.meter.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Диалог выбора участка 0..220 с поиском по номеру. */
@Composable
fun PlotPickerDialog(current: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val plots = remember(query) {
        (0..220).filter { it.toString().contains(query.trim()) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выбор участка") },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Поиск по номеру") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth().height(320.dp)) {
                    items(plots) { p ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(p) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (p == current) "Участок № $p  (текущий)" else "Участок № $p",
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

/** Диалог выбора тарифности. */
@Composable
fun TariffPickerDialog(onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Тарифность счётчика") },
        text = {
            Column {
                TextButton(onClick = { onSelect(1) }, modifier = Modifier.fillMaxWidth()) {
                    Text("1 тариф", modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = { onSelect(2) }, modifier = Modifier.fillMaxWidth()) {
                    Text("2 тарифа", modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}

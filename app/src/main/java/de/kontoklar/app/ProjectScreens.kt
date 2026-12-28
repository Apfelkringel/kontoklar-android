package de.kontoklar.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ProjectManagerDialog(
    projects: List<Project>,
    customers: List<Customer>,
    invoices: List<Invoice>,
    expenses: List<Expense>,
    timeEntries: List<TimeEntry>,
    onSaveTimeEntry: (TimeEntry) -> Unit,
    onDeleteTimeEntry: (TimeEntry) -> Unit,
    onDismiss: () -> Unit,
    onSave: (Project) -> Unit,
    onDelete: (Project) -> Unit
) {
    var editor by remember { mutableStateOf<Project?>(null) }
    var timeEditor by remember { mutableStateOf<Project?>(null) }
    ListDialog(
        title = "Projekte",
        intro = "Rechnungen, Ausgaben und später auch Arbeitszeiten lassen sich einem Projekt zuordnen.",
        addLabel = "Projekt anlegen",
        onAdd = { editor = Project(name = "") },
        onDismiss = onDismiss,
        emptyText = if (projects.isEmpty()) "Noch keine Projekte angelegt." else null
    ) {
        items(projects, key = { it.id }) { project ->
            val revenue = invoices.filter { it.projectId == project.id && it.status != "Entwurf" }.sumOf { it.amountCents }
            val costs = expenses.filter { it.projectId == project.id }.sumOf { it.amountCents }
            val entries = timeEntries.filter { it.projectId == project.id }.sortedByDescending { it.date }
            val minutes = entries.sumOf { it.minutes }
            ListEntry {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Near)) {
                    Icon(Icons.Default.Folder, null, tint = Forest)
                    Text(project.name, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold)
                    Text(if (project.active) "Aktiv" else "Archiviert", color = Muted, fontSize = 13.sp)
                }
                if (project.description.isNotBlank()) Text(project.description, color = Muted, fontSize = 13.sp)
                Text("Umsatz ${formatEuro(revenue)} · Kosten ${formatEuro(costs)} · Ergebnis ${formatEuro(revenue - costs)}", color = Forest, fontSize = 13.sp)
                Text("Arbeitszeit ${minutes / 60} h ${minutes % 60} min", color = Muted, fontSize = 13.sp)
                entries.take(3).forEach { entry ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${formatDate(entry.date)} · ${entry.minutes} min${entry.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}", color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { onDeleteTimeEntry(entry) }) { Icon(Icons.Default.DeleteOutline, "Arbeitszeit löschen", tint = Muted, modifier = Modifier.size(16.dp)) }
                    }
                }
                EntryActions(icons = {
                    IconButton(onClick = { editor = project }) { Icon(Icons.Default.Edit, "Bearbeiten", tint = Forest) }
                    IconButton(onClick = { onDelete(project) }) { Icon(Icons.Default.DeleteOutline, "Löschen", tint = MaterialTheme.colorScheme.error) }
                }) {
                    TextButton(onClick = { timeEditor = project }) { ButtonLabel(Icons.Default.Schedule, "Zeit") }
                }
            }
        }
    }
    editor?.let { project ->
        ProjectEditorDialog(project, customers, onDismiss = { editor = null }, onSave = { onSave(it); editor = null })
    }
    timeEditor?.let { project ->
        TimeEntryEditorDialog(project, onDismiss = { timeEditor = null }, onSave = { onSaveTimeEntry(it); timeEditor = null })
    }
}

@Composable
private fun ProjectEditorDialog(project: Project, customers: List<Customer>, onDismiss: () -> Unit, onSave: (Project) -> Unit) {
    var name by remember(project.id) { mutableStateOf(project.name) }
    var description by remember(project.id) { mutableStateOf(project.description) }
    var active by remember(project.id) { mutableStateOf(project.active) }
    var customerId by remember(project.id) { mutableStateOf(project.customerId) }
    var error by remember(project.id) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (project.name.isBlank()) "Projekt anlegen" else "Projekt bearbeiten") },
        text = {
            FormColumn {
                OutlinedTextField(name, { name = it; error = null }, modifier = Modifier.fillMaxWidth(), label = { Text("Projektname") }, singleLine = true)
                OutlinedTextField(description, { description = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Beschreibung (optional)") }, minLines = 2)
                if (customers.isNotEmpty()) {
                    Text("Kunde (optional)", color = Muted, fontSize = 13.sp)
                    customers.forEach { customer ->
                        Row(Modifier.fillMaxWidth().clickable { customerId = if (customerId == customer.id) null else customer.id }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = customerId == customer.id, onClick = { customerId = if (customerId == customer.id) null else customer.id })
                            Text(customer.name, color = Ink)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(active, { active = it }); Text("Aktiv", color = Ink) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            }
        },
        confirmButton = { TextButton(onClick = {
            when {
                name.isBlank() -> error = "Bitte gib einen Projektnamen ein."
                name.length > 200 || description.length > 2000 -> error = "Projektname max. 200, Beschreibung max. 2.000 Zeichen."
                else -> onSave(project.copy(name = name.trim(), description = description.trim(), customerId = customerId, active = active))
            }
        }) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
private fun TimeEntryEditorDialog(project: Project, onDismiss: () -> Unit, onSave: (TimeEntry) -> Unit) {
    var date by remember { mutableStateOf(java.time.LocalDate.now().toString()) }
    var minutes by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Arbeitszeit · ${project.name}") }, text = {
        FormColumn {
            DateField(date, { date = it }, "Datum", Modifier.fillMaxWidth())
            OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(), label = { Text("Minuten") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(rate, { rate = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Stundensatz (€), optional") }, singleLine = true, keyboardOptions = MoneyKeyboard)
            OutlinedTextField(note, { note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Notiz (optional)") }, singleLine = true)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        }
    }, confirmButton = { TextButton(onClick = {
        val parsedMinutes = minutes.toIntOrNull()
        val parsedRate = if (rate.isBlank()) null else parseEuroCents(rate)
        when {
            runCatching { java.time.LocalDate.parse(date) }.isFailure -> error = "Bitte ein gültiges Datum eingeben."
            parsedMinutes !in 1..1440 -> error = "Bitte 1 bis 1.440 Minuten eingeben."
            rate.isNotBlank() && parsedRate == null -> error = "Bitte einen gültigen Stundensatz eingeben."
            note.length > 2000 -> error = "Die Notiz darf höchstens 2.000 Zeichen enthalten."
            else -> onSave(TimeEntry(projectId = project.id, date = date, minutes = parsedMinutes!!, note = note.trim(), hourlyRateCents = parsedRate))
        }
    }) { Text("Speichern") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } })
}

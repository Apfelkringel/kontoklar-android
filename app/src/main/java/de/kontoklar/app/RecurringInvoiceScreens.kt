package de.kontoklar.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.time.LocalDate


@Composable
fun RecurringInvoiceManagerDialog(
    plans: List<RecurringInvoicePlan>,
    invoices: List<Invoice>,
    paymentTermsDays: Int,
    today: LocalDate = LocalDate.now(),
    onDismiss: () -> Unit,
    onAdd: (RecurringInvoicePlan) -> Unit,
    onGenerate: (RecurringInvoicePlan) -> Unit,
    onToggle: (RecurringInvoicePlan) -> Unit,
    onDelete: (RecurringInvoicePlan) -> Unit
) {
    var editorOpen by remember { mutableStateOf(false) }
    ListDialog(
        title = "Wiederkehrende Rechnungen",
        intro = "Vorlagen erzeugen zum Fälligkeitstermin nach deiner Bestätigung einen neuen Rechnungsentwurf. Es werden keine Rechnungen automatisch versendet.",
        addLabel = "Vorlage aus Rechnung erstellen",
        onAdd = { editorOpen = true },
        onDismiss = onDismiss,
        emptyText = if (plans.isEmpty()) "Noch keine wiederkehrenden Rechnungen" else null
    ) {
        items(plans, key = RecurringInvoicePlan::id) { plan ->
            val nextDate = runCatching { LocalDate.parse(plan.nextRunDate) }.getOrNull()
            val due = plan.active && nextDate != null && !nextDate.isAfter(today)
            ListEntry {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.Block)) {
                    Column(Modifier.weight(1f)) {
                        Text(plan.customer, color = Ink, fontWeight = FontWeight.Bold)
                        Text("${when (plan.intervalMonths) { 1 -> "Monatlich"; 3 -> "Vierteljährlich"; 12 -> "Jährlich"; else -> "Ungültiger Rhythmus" }} · nächster Termin ${formatDate(plan.nextRunDate)}", color = Muted, fontSize = 12.sp)
                    }
                    Text(if (plan.active) "Aktiv" else "Pausiert", color = if (plan.active) Forest else Muted, fontSize = 12.sp)
                }
                Text(plan.description, color = Ink, maxLines = 2, fontSize = 12.sp)
                Text(formatEuro(plan.amountCents), color = Ink, fontWeight = FontWeight.Bold)
                EntryActions(icons = {
                    IconButton(onClick = { onToggle(plan) }) { Icon(if (plan.active) Icons.Default.PauseCircle else Icons.Default.PlayCircle, if (plan.active) "Pausieren" else "Fortsetzen", tint = Forest) }
                    IconButton(onClick = { onDelete(plan) }) { Icon(Icons.Default.DeleteOutline, "Vorlage löschen", tint = MaterialTheme.colorScheme.error) }
                }) {
                    Button(onClick = { onGenerate(plan) }, enabled = due) { ButtonLabel(Icons.Default.CheckCircle, if (!plan.active) "Pausiert" else if (due) "Entwurf erzeugen" else "Noch nicht fällig") }
                }
            }
        }
    }
    if (editorOpen) RecurringInvoiceEditorDialog(
        invoices = invoices,
        paymentTermsDays = paymentTermsDays,
        onDismiss = { editorOpen = false },
        onSave = { onAdd(it); editorOpen = false }
    )
}

@Composable
private fun RecurringInvoiceEditorDialog(
    invoices: List<Invoice>,
    paymentTermsDays: Int,
    onDismiss: () -> Unit,
    onSave: (RecurringInvoicePlan) -> Unit
) {
    var invoiceId by remember { mutableStateOf(invoices.firstOrNull()?.id.orEmpty()) }
    var intervalMonths by remember { mutableIntStateOf(1) }
    var nextRunDate by remember { mutableStateOf(LocalDate.now().toString()) }
    var menuExpanded by remember { mutableStateOf(false) }
    var intervalExpanded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val selected = invoices.firstOrNull { it.id == invoiceId }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wiederholung einrichten", color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            FormColumn {
                if (invoices.isEmpty()) Text("Lege zuerst einen Rechnungsentwurf an.", color = Muted)
                else {
                    Box {
                        OutlinedButton(onClick = { menuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(selected?.let { "${it.customer} · ${it.number.ifBlank { formatEuro(it.amountCents) }}" } ?: "Rechnung auswählen", modifier = Modifier.weight(1f))
                        }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            MenuEntries(invoices.filter { it.amountCents > 0 && it.customer.isNotBlank() }) { invoice ->
                                DropdownMenuItem(text = { Text("${invoice.customer} · ${formatEuro(invoice.amountCents)}") }, onClick = { invoiceId = invoice.id; menuExpanded = false })
                            }
                        }
                    }
                    Box {
                        OutlinedButton(onClick = { intervalExpanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Intervall: ${if (intervalMonths == 1) "monatlich" else if (intervalMonths == 3) "vierteljährlich" else "jährlich"}") }
                        DropdownMenu(expanded = intervalExpanded, onDismissRequest = { intervalExpanded = false }) {
                            listOf(1 to "Monatlich", 3 to "Vierteljährlich", 12 to "Jährlich").forEach { (months, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { intervalMonths = months; intervalExpanded = false })
                            }
                        }
                    }
                    DateField(nextRunDate, { nextRunDate = it; error = null }, "Nächster Rechnungszeitpunkt", Modifier.fillMaxWidth())
                    selected?.let { Text("Vorlage: ${it.description} · ${formatEuro(it.amountCents)}. Zahlungsziel und Steuersatz werden übernommen.", color = Muted, fontSize = 12.sp) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = invoices.isNotEmpty(), onClick = {
                val date = runCatching { LocalDate.parse(nextRunDate) }.getOrNull()
                if (selected == null) error = "Bitte wähle eine Rechnungsvorlage aus."
                else if (date == null) error = "Bitte prüfe das Datum."
                else runCatching { recurringPlanFromInvoice(selected, intervalMonths, date, paymentTermsDays) }
                    .onSuccess(onSave)
                    .onFailure { error = it.message ?: "Die Vorlage ist ungültig." }
            }) { Text("Vorlage speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

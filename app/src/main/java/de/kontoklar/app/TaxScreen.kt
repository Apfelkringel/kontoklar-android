package de.kontoklar.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

internal fun taxSentence(report: TaxYearReport): List<Words> =
    if (report.issuedInvoiceCount == 0 && report.expenseCents == 0L) listOf(Words("Für ${report.year} ist noch nichts erfasst."))
    else listOf(
        Words("${report.year} hast du "), Words(formatEuro(report.issuedInvoiceCents), Tone.Good), Words(" in Rechnung gestellt und "),
        Words(formatEuro(report.expenseCents), Tone.Late), Words(" ausgegeben.")
    )

@Composable
internal fun TaxScreen(data: AppState, onSaveDeadlines: (List<TaxDeadline>) -> Unit, onOpenProfile: () -> Unit, onShare: () -> Unit) {
    val thisYear = LocalDate.now().year
    var year by rememberSaveable { mutableIntStateOf(thisYear) }
    var newDeadline by rememberSaveable { mutableStateOf(false) }
    val report = remember(year, data.invoices, data.expenses) { taxYearReport(year, data.invoices, data.expenses) }
    val cash = remember(year, data.invoicePayments, data.expensePayments) { recordedCashYearTotals(year, data.invoicePayments, data.expensePayments) }
    val cashByCategory = remember(year, data.expenses, data.expensePayments) { cashExpenseYearByCategory(year, data.expenses, data.expensePayments) }
    val undatedReceiptsCents = remember(data.invoices, data.invoicePayments) { undatedInvoicePaymentsCents(data.invoices, data.invoicePayments) }
    val expensesWithoutPayment = remember(year, data.expenses, data.expensePayments) { expensesWithoutPaymentCount(year, data.expenses, data.expensePayments) }

    if (newDeadline) DeadlineDialog(onDismiss = { newDeadline = false }, onSave = { newDeadline = false; onSaveDeadlines(data.taxDeadlines + it) })
    LazyColumn(contentPadding = PagePadding) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Sentence(taxSentence(report)) }
                IconButton(onClick = { year-- }) { Icon(Icons.Default.ChevronLeft, "Vorjahr", tint = Forest) }
                IconButton(onClick = { year++ }, enabled = year < thisYear) { Icon(Icons.Default.ChevronRight, "Folgejahr", tint = if (year < thisYear) Forest else Hairline) }
            }
        }
        item {
            Button(onClick = onShare, Modifier.fillMaxWidth()) { Text("Mit Steuerberater teilen") }
            Note("Die Übersicht zeigt, was du erfasst hast. Sie ist keine Steuerberechnung und keine Umsatzsteuer-Voranmeldung.")
        }
        item {
            Heading("Deine Termine")
            if (data.taxDeadlines.isEmpty()) Note("Trage eine Frist ein, dann erinnert dich KontoKlar am selben Tag um 9 Uhr.")
        }
        items(data.taxDeadlines.sortedWith(compareBy<TaxDeadline> { it.completed }.thenBy { it.dueDate }), key = TaxDeadline::id) { deadline ->
            val status = taxDeadlineStatus(deadline)
            HorizontalDivider(color = Hairline)
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(deadline.title, color = Ink, fontSize = 15.sp)
                    Text("${formatDate(deadline.dueDate)} · $status", color = if (status == "Überfällig") Late else Muted, fontSize = 13.sp)
                    if (deadline.note.isNotBlank()) Text(deadline.note, color = Muted, fontSize = 13.sp)
                }
                if (!deadline.completed) IconButton(onClick = { onSaveDeadlines(data.taxDeadlines.map { if (it.id == deadline.id) it.copy(completed = true) else it }) }) {
                    Icon(Icons.Default.CheckCircleOutline, "Als erledigt markieren", tint = Forest)
                }
                IconButton(onClick = { onSaveDeadlines(data.taxDeadlines.filterNot { it.id == deadline.id }) }) { Icon(Icons.Default.DeleteOutline, "Termin löschen", tint = Muted) }
            }
        }
        item { OutlinedButton(onClick = { newDeadline = true }) { Text("Termin eintragen") } }
        item {
            Heading("Umsatzsteuer $year")
            Line("Auf deinen Rechnungen", formatEuro(report.documentedOutputVatCents), "Netto ${formatEuro(report.netInvoiceCentsWithVatSnapshot)}")
            Line("Auf deinen Belegen", formatEuro(report.documentedInputVatCents), "Netto ${formatEuro(report.netExpenseCentsWithVatBreakdown)}")
            if (report.invoicesWithoutVatRateCount > 0) Line("Rechnungen ohne Steuersatz", "${report.invoicesWithoutVatRateCount}")
            if (report.expensesWithoutVatBreakdownCount > 0) Line("Belege ohne Steuerbetrag", "${report.expensesWithoutVatBreakdownCount}")
        }
        item {
            Heading("Tatsächlich gezahlt $year")
            Line("Eingegangen", formatEuro(cash.paymentReceiptsCents), count(cash.receiptCount, "Zahlung", "Zahlungen"), Tone.Good)
            Line("Bezahlt", formatEuro(cash.expensePaymentsCents), count(cash.expensePaymentCount, "Zahlung", "Zahlungen"))
            if (undatedReceiptsCents > 0) Line("Eingänge ohne Zahlungsdatum, alle Jahre", formatEuro(undatedReceiptsCents))
            if (expensesWithoutPayment > 0) Line("Ausgaben ohne erfasste Zahlung", "$expensesWithoutPayment")
        }
        if (report.expenseByCategory.isNotEmpty()) item {
            Heading("Ausgaben nach Kategorie")
            report.expenseByCategory.forEach { total ->
                val paid = cashByCategory.firstOrNull { it.category == total.category }
                Line(total.category, formatEuro(total.amountCents), count(total.count, "Beleg", "Belege") + paid?.let { ", ${formatEuro(it.paidCents)} bezahlt" }.orEmpty())
            }
            cashByCategory.filter { paid -> report.expenseByCategory.none { it.category == paid.category } }
                .forEach { Line(it.category, formatEuro(it.paidCents), "nur Zahlungen in $year") }
        }
        item {
            Heading("Noch zu prüfen")
            Line("Offene Rechnungen aus $year", formatEuro(report.openInvoiceCents))
            Line("Davon überfällig", "${report.overdueInvoiceCount}", amountTone = if (report.overdueInvoiceCount > 0) Tone.Late else Tone.Plain)
            Line("Ausgaben ohne Beleg", "${report.missingReceiptCount}", amountTone = if (report.missingReceiptCount > 0) Tone.Late else Tone.Plain)
            Line("Absender- und Steuerdaten", "", "Adresse, Steuernummer und Umsatzsteuer", onClick = onOpenProfile)
            Note("Anlagen, Abschreibungen, private Anteile und durchlaufende Posten fehlen in dieser Übersicht.")
        }
    }
}

private fun count(number: Int, one: String, many: String) = "$number ${if (number == 1) one else many}"

@Composable
private fun DeadlineDialog(onDismiss: () -> Unit, onSave: (TaxDeadline) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(LocalDate.now().plusMonths(1).toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Termin eintragen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(120) }, label = { Text("Bezeichnung") }, singleLine = true)
                DateField(date, { date = it }, "Fälligkeit", Modifier.fillMaxWidth())
                OutlinedTextField(note, { note = it.take(500) }, label = { Text("Notiz (optional)") }, minLines = 2)
                Text("Prüfe Frist und Datum selbst. KontoKlar leitet keine gesetzlichen Termine ab.", color = Muted, fontSize = 13.sp)
            }
        },
        confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { onSave(TaxDeadline(title = title.trim(), dueDate = date, note = note.trim())) }) { Text("Speichern") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

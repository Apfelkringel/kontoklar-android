package de.kontoklar.app

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import java.time.LocalDate

internal enum class InvoiceGroup(val title: String) { Late("Überfällig"), Open("Offen"), Draft("Entwürfe"), Paid("Bezahlt") }

internal fun invoiceGroup(invoice: Invoice, today: LocalDate): InvoiceGroup = when {
    invoice.status == "Entwurf" -> InvoiceGroup.Draft
    invoiceOutstandingCents(invoice) == 0L -> InvoiceGroup.Paid
    isoDate(invoice.dueDate)?.isBefore(today) == true -> InvoiceGroup.Late
    else -> InvoiceGroup.Open
}

@Composable
internal fun InvoicesScreen(invoices: List<Invoice>, onSelect: (Invoice) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val today = LocalDate.now()
    val searchable = remember(invoices) {
        invoices.map { it to listOf(it.number, it.customer, it.description, it.status, formatDate(it.date), formatDate(it.dueDate), it.date, it.dueDate, formatEuro(it.amountCents)).joinToString("\n").lowercase() }
    }
    val groups = remember(searchable, query, today) {
        val wanted = query.trim().lowercase()
        searchable.filter { wanted in it.second }.map { it.first }.groupBy { invoiceGroup(it, today) }.toSortedMap()
    }
    LazyColumn(contentPadding = PagePadding) {
        if (invoices.isEmpty()) item { Sentence(listOf(Words("Noch keine Rechnungen. Tippe auf das Plus, um die erste zu schreiben."))) }
        else item { SearchField(query, { query = it }, "Rechnungen durchsuchen") }
        if (invoices.isNotEmpty() && groups.isEmpty()) item { Note("Keine Rechnung passt zu „${query.trim()}“.") }
        groups.forEach { (group, members) ->
            item(key = group) { Heading(group.title, formatEuro(members.sumOf { if (group == InvoiceGroup.Late || group == InvoiceGroup.Open) invoiceOutstandingCents(it) else it.amountCents })) }
            items(members, key = Invoice::id) { invoice ->
                Line(
                    title = invoice.customer,
                    amount = formatEuro(if (group == InvoiceGroup.Late || group == InvoiceGroup.Open) invoiceOutstandingCents(invoice) else invoice.amountCents),
                    subtitle = listOf(invoice.number, if (group == InvoiceGroup.Paid) "vom ${formatDate(invoice.date)}" else "fällig ${formatDate(invoice.dueDate)}", if (invoice.status == "Teilbezahlt") "Rest von ${formatEuro(invoice.amountCents)}" else "").filter(String::isNotBlank).joinToString(" · "),
                    amountTone = if (group == InvoiceGroup.Late) Tone.Late else Tone.Plain,
                    onClick = { onSelect(invoice) }
                )
            }
        }
    }
}

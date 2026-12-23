package de.kontoklar.app

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** "2026-12-23" becomes "Dezember 2026". */
internal fun monthTitle(isoDate: String): String = isoDate(isoDate)?.let { "${MonthNames[it.monthValue - 1]} ${it.year}" } ?: "Ohne gültiges Datum"

@Composable
internal fun ExpensesScreen(expenses: List<Expense>, onScan: () -> Unit, onImportInvoice: () -> Unit, onSelect: (Expense) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val searchable = remember(expenses) {
        expenses.sortedByDescending(Expense::date).map { it to listOf(it.merchant, it.category, it.note, it.date, formatDate(it.date), formatEuro(it.amountCents), if (it.receiptUri.isNullOrBlank()) "Beleg fehlt" else "").joinToString("\n").lowercase() }
    }
    val months = remember(searchable, query) {
        val wanted = query.trim().lowercase()
        searchable.filter { wanted in it.second }.map { it.first }.groupBy { monthTitle(it.date) }
    }
    LazyColumn(contentPadding = PagePadding) {
        item {
            Button(onClick = onScan, Modifier.fillMaxWidth().padding(top = 8.dp)) { Icon(Icons.Default.DocumentScanner, null); Spacer(Modifier.width(8.dp)); Text("Beleg scannen") }
            OutlinedButton(onClick = onImportInvoice, Modifier.fillMaxWidth().padding(top = 4.dp)) { Text("E-Rechnung importieren") }
        }
        if (expenses.isEmpty()) item { Sentence(listOf(Words("Noch keine Ausgaben. Scanne einen Beleg oder tippe auf das Plus."))) }
        else item { SearchField(query, { query = it }, "Ausgaben durchsuchen") }
        if (expenses.isNotEmpty() && months.isEmpty()) item { Note("Keine Ausgabe passt zu „${query.trim()}“.") }
        months.forEach { (month, members) ->
            item(key = month) { Heading(month, formatEuro(members.sumOf(Expense::amountCents))) }
            items(members, key = Expense::id) { expense ->
                val receiptMissing = expense.receiptUri.isNullOrBlank()
                Line(
                    title = expense.merchant,
                    amount = "−${formatEuro(expense.amountCents)}",
                    subtitle = "${expense.category} · ${formatDate(expense.date)}${if (receiptMissing) " · Beleg fehlt" else ""}",
                    onClick = { onSelect(expense) }
                )
            }
        }
    }
}

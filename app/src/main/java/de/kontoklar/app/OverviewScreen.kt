package de.kontoklar.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

internal val MonthNames = listOf("Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember")

@Composable
internal fun OverviewScreen(
    data: AppState,
    matches: BankMatches,
    twoColumns: Boolean,
    update: AppUpdate,
    onWriteInvoice: () -> Unit,
    onOpen: (TodoTarget) -> Unit,
    onSelectInvoice: (Invoice) -> Unit,
    onSelectExpense: (Expense) -> Unit
) {
    val today = LocalDate.now()
    val headline = remember(data.invoices, today) { headline(data.invoices, today) }
    val todos = remember(data.invoices, data.expenses, matches, data.taxDeadlines, data.recurringPlans, data.recurringExpensePlans, today) {
        todos(data.invoices, data.expenses, matches, data.taxDeadlines, data.recurringPlans, data.recurringExpensePlans, today)
    }
    val recent = remember(data.invoices, data.expenses) {
        (data.invoices.map { it.date to it } + data.expenses.map { it.date to it }).sortedByDescending { it.first }.take(5).map { it.second }
    }
    val now: LazyListScope.() -> Unit = {
        item {
            Sentence(headline.words)
            Button(onClick = { headline.invoice?.let(onSelectInvoice) ?: onWriteInvoice() }) { Text(headline.actionLabel) }
        }
        val release = update.available
        if (todos.isNotEmpty() || release != null) item { Heading("Wartet auf dich") }
        items(todos) { todo -> Line(todo.text, todo.amount, amountTone = if (todo.amount == "überfällig") Tone.Late else Tone.Good, onClick = { onOpen(todo.target) }) }
        if (release != null) item {
            Line("KontoKlar ${release.version} ist da", update.activity ?: "Installieren", update.error.orEmpty(), Tone.Good, Late, onClick = update::install)
        }
    }
    val past: LazyListScope.() -> Unit = {
        if (data.invoices.isNotEmpty() || data.expenses.isNotEmpty()) item { YearInReview(data.invoices, data.expenses, today) }
        if (data.bankAccounts.isNotEmpty() || data.bankSecurities.isNotEmpty()) item {
            val totals = euroBankTotals(data.bankAccounts, data.bankSecurities)
            Heading("Vermögen", "Stand des letzten Abrufs")
            Line("Konten", formatEuro(totals.accountBalanceMinor), onClick = { onOpen(TodoTarget.Banking) })
            Line("Depot", formatEuro(totals.portfolioValueMinor), onClick = { onOpen(TodoTarget.Banking) })
            if (hasForeignCurrency(data.bankAccounts, data.bankSecurities)) Note("Werte in anderen Währungen sind hier nicht enthalten.")
        }
        if (recent.isNotEmpty()) item { Heading("Letzte Aktivitäten") }
        items(recent) { entry ->
            when (entry) {
                is Invoice -> Line(entry.customer, formatEuro(entry.amountCents), "Rechnung · ${entry.status} · ${formatDate(entry.date)}", onClick = { onSelectInvoice(entry) })
                is Expense -> Line(entry.merchant, "−${formatEuro(entry.amountCents)}", "${entry.category} · ${formatDate(entry.date)}", onClick = { onSelectExpense(entry) })
            }
        }
    }
    if (twoColumns) Row {
        LazyColumn(Modifier.weight(1f), contentPadding = PagePadding, content = now)
        LazyColumn(Modifier.weight(1f), contentPadding = PagePadding, content = past)
    } else LazyColumn(contentPadding = PagePadding) { now(); past() }
}

@Composable
private fun YearInReview(invoices: List<Invoice>, expenses: List<Expense>, today: LocalDate) {
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    val months = remember(year, invoices, expenses) { financialYearTrend(year, invoices, expenses) }
    var month by rememberSaveable(year) { mutableIntStateOf((months.lastOrNull { it.issuedInvoiceCents > 0 || it.expenseCents > 0 }?.month ?: 1)) }
    val peak = months.maxOf { maxOf(it.issuedInvoiceCents, it.expenseCents) }
    YearHeading("Dein Jahr $year", year) { year = it }
    Line("In Rechnung gestellt", formatEuro(months.sumOf(FinancialMonthTotal::issuedInvoiceCents)), amountTone = Tone.Good)
    Line("Ausgegeben", formatEuro(months.sumOf(FinancialMonthTotal::expenseCents)))
    if (peak == 0L) return
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(104.dp)) {
        months.forEach { total ->
            val name = MonthNames[total.month - 1]
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .background(if (total.month == month) Mint else Canvas, RoundedCornerShape(6.dp))
                    .selectable(selected = total.month == month, onClick = { month = total.month })
                    .semantics(mergeDescendants = true) { contentDescription = name }
                    .padding(horizontal = 3.dp, vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    Bar(total.issuedInvoiceCents, peak, Forest, Modifier.weight(1f))
                    Bar(total.expenseCents, peak, Spent, Modifier.weight(1f))
                }
                Text(name.take(1), color = Muted, fontSize = 12.sp)
            }
        }
    }
    val selected = months[month - 1]
    Note("${MonthNames[month - 1]}: ${formatEuro(selected.issuedInvoiceCents)} gestellt, ${formatEuro(selected.expenseCents)} ausgegeben. Bruttobeträge nach Rechnungs- und Belegdatum, ohne Entwürfe.")
}

@Composable
private fun Bar(cents: Long, peak: Long, color: Color, modifier: Modifier) {
    if (cents > 0) Box(modifier.fillMaxHeight((cents.toFloat() / peak).coerceIn(.03f, 1f)).background(color, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
    else Box(modifier)
}

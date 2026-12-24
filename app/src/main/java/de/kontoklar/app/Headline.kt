package de.kontoklar.app

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal enum class Tone { Plain, Good, Late }

internal data class Words(val text: String, val tone: Tone = Tone.Plain)

/** What the overview says about the money still to come, and the invoice its button opens. */
internal data class Headline(val words: List<Words>, val actionLabel: String, val invoice: Invoice?) {
    val text: String get() = words.joinToString("") { it.text }
}

private val dayAndMonth = DateTimeFormatter.ofPattern("d. MMMM", Locale.GERMANY)

internal fun headline(invoices: List<Invoice>, today: LocalDate): Headline {
    val drafts = invoices.filter { it.status == "Entwurf" }
    val open = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
    if (invoices.isEmpty()) return Headline(listOf(Words("Schreib deine erste Rechnung. Danach steht hier, was dir noch zusteht.")), "Rechnung schreiben", null)
    if (open.isEmpty()) {
        val start = if (drafts.size == invoices.size) Words("Noch ist nichts verschickt.") else Words("Alles ist bezahlt.", Tone.Good)
        if (drafts.isEmpty()) return Headline(listOf(start), "Rechnung schreiben", null)
        val total = Words(formatEuro(drafts.sumOf(Invoice::amountCents)), Tone.Good)
        return if (drafts.size == 1) Headline(listOf(start, Words(" Ein Entwurf über "), total, Words(" wartet.")), "Entwurf öffnen", drafts.single())
        else Headline(listOf(start, Words(" ${drafts.size} Entwürfe über "), total, Words(" warten.")), "Neuesten Entwurf öffnen", drafts.maxBy(Invoice::date))
    }

    val due = open.mapNotNull { invoice -> isoDate(invoice.dueDate)?.let { invoice to it } }.sortedBy { it.second }
    val late = due.filter { it.second < today }
    val claim = listOf(Words("Dir stehen noch "), Words(formatEuro(open.sumOf(::invoiceOutstandingCents)), Tone.Good), Words(" zu."))
    if (late.isNotEmpty()) {
        val (oldest, dueDate) = late.first()
        val days = ChronoUnit.DAYS.between(dueDate, today)
        val since = Words(if (days == 1L) "gestern" else "$days\u00A0Tagen", Tone.Late)
        return if (late.size == 1) Headline(claim + Words(" Die Rechnung an ${oldest.customer} ist seit ") + since + Words(" überfällig."), "Rechnung öffnen", oldest)
        else Headline(
            claim + Words(" Davon sind ") + Words(formatEuro(late.sumOf { invoiceOutstandingCents(it.first) }), Tone.Late) + Words(" überfällig, am längsten bei ${oldest.customer} seit ") + since + Words("."),
            "Älteste Rechnung öffnen", oldest
        )
    }
    val (next, dueDate) = due.firstOrNull() ?: return Headline(claim, "Rechnung öffnen", open.first())
    val whenDue = when (dueDate) {
        today -> "heute"
        today.plusDays(1) -> "morgen"
        else -> "am ${dueDate.format(dayAndMonth)}"
    }
    return Headline(claim + Words(" Die Rechnung an ${next.customer} ist $whenDue fällig."), "Rechnung öffnen", next)
}

internal fun isoDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

internal enum class TodoTarget { Banking, Invoices, Expenses, Taxes, RecurringInvoices, RecurringExpenses }

internal data class Todo(val text: String, val amount: String, val target: TodoTarget)

/** Everything that waits for a decision, most pressing first. An empty list means there is nothing to do. */
internal fun todos(
    invoices: List<Invoice>, expenses: List<Expense>, matches: BankMatches, deadlines: List<TaxDeadline>,
    invoicePlans: List<RecurringInvoicePlan>, expensePlans: List<RecurringExpensePlan>, today: LocalDate
): List<Todo> = buildList {
    deadlines.filterNot(TaxDeadline::completed).mapNotNull { deadline -> isoDate(deadline.dueDate)?.let { deadline to it } }
        .filter { it.second <= today.plusDays(14) }.sortedBy { it.second }
        .forEach { (deadline, date) -> add(Todo(deadline.title, if (date < today) "überfällig" else if (date == today) "heute" else formatDate(deadline.dueDate), TodoTarget.Taxes)) }
    if (matches.size > 0) add(Todo(if (matches.size == 1) "1 Buchung passt zu einem Eintrag" else "${matches.size} Buchungen passen zu Einträgen", "Zuordnen", TodoTarget.Banking))
    invoicePlans.filter { it.active && isDue(it.nextRunDate, today) }
        .forEach { add(Todo("Neue Rechnung für ${it.customer}", formatEuro(it.amountCents), TodoTarget.RecurringInvoices)) }
    expensePlans.filter { it.active && isDue(it.nextRunDate, today) }
        .forEach { add(Todo("${it.merchant} ist wieder fällig", formatEuro(it.amountCents), TodoTarget.RecurringExpenses)) }
    val drafts = invoices.filter { it.status == "Entwurf" }
    if (drafts.isNotEmpty() && drafts.size < invoices.size) add(Todo(if (drafts.size == 1) "1 Entwurf ist nicht verschickt" else "${drafts.size} Entwürfe sind nicht verschickt", formatEuro(drafts.sumOf(Invoice::amountCents)), TodoTarget.Invoices))
    val withoutReceipt = expenses.filter { it.receiptUri.isNullOrBlank() && isoDate(it.date)?.year == today.year }
    if (withoutReceipt.isNotEmpty()) add(Todo(if (withoutReceipt.size == 1) "1 Ausgabe ohne Beleg" else "${withoutReceipt.size} Ausgaben ohne Beleg", formatEuro(withoutReceipt.sumOf(Expense::amountCents)), TodoTarget.Expenses))
}

private fun isDue(date: String, today: LocalDate) = isoDate(date)?.let { it <= today } ?: false

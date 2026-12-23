package de.kontoklar.app

/** Bookings that fit an open invoice or a recorded expense, keyed by booking id. */
internal class BankMatches(private val invoices: Map<String, Invoice>, private val expenses: Map<String, Expense>) {
    val size get() = invoices.size + expenses.size
    fun invoiceFor(transaction: BankTransaction) = invoices[transaction.id]
    fun expenseFor(transaction: BankTransaction) = expenses[transaction.id]
    operator fun contains(transaction: BankTransaction) = transaction.id in invoices || transaction.id in expenses

    companion object {
        val None = BankMatches(emptyMap(), emptyMap())

        fun find(transactions: List<BankTransaction>, invoices: List<Invoice>, expenses: List<Expense>, expensePayments: List<ExpensePayment>): BankMatches {
            val undecided = transactions.filter { it.userClassification.isBlank() && it.matchedInvoiceId == null && it.matchedExpenseId == null }
            val payable = InvoiceMatcher(invoices)
            val unpaid = ExpenseMatcher(expenses, transactions, expensePayments)
            return BankMatches(
                undecided.mapNotNull { transaction -> payable.match(transaction)?.let { transaction.id to it } }.toMap(),
                undecided.mapNotNull { transaction -> unpaid.match(transaction)?.let { transaction.id to it } }.toMap()
            )
        }
    }
}

/** Suggests an invoice only on evidence: its number, its customer or exactly the outstanding amount. */
internal class InvoiceMatcher(invoices: List<Invoice>) {
    private class Candidate(val invoice: Invoice, val outstandingCents: Long, val number: Regex?, val customer: Regex?)

    private val candidates = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
        .map { Candidate(it, invoiceOutstandingCents(it), wholeWord(it.number), wholeWord(it.customer)) }

    fun match(transaction: BankTransaction): Invoice? {
        if (transaction.amountCents <= 0 || transaction.matchedInvoiceId != null) return null
        val evidence = listOf(transaction.counterparty, transaction.description, transaction.reference)
        fun mentions(word: Regex?) = word != null && evidence.any(word::containsMatchIn)
        return candidates.filter { transaction.amountCents <= it.outstandingCents }.bestBy { candidate ->
            (if (mentions(candidate.number)) 10 else 0) +
                (if (mentions(candidate.customer)) 5 else 0) +
                (if (transaction.amountCents == candidate.outstandingCents) 1 else 0)
        }?.invoice
    }

    private fun wholeWord(value: String): Regex? = value.trim().takeIf(String::isNotEmpty)
        ?.let { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
}

/** Suggests an expense of exactly the debited amount that no booking and no recorded payment covers yet. */
internal class ExpenseMatcher(expenses: List<Expense>, transactions: List<BankTransaction> = emptyList(), payments: List<ExpensePayment> = emptyList()) {
    private val claimed = transactions.mapNotNullTo(hashSetOf(), BankTransaction::matchedExpenseId).apply { payments.mapTo(this, ExpensePayment::expenseId) }
    private val byAmount = expenses.filterNot { it.id in claimed }.groupBy(Expense::amountCents)

    fun match(transaction: BankTransaction): Expense? {
        if (transaction.amountCents >= 0 || transaction.amountCents == Long.MIN_VALUE || transaction.matchedExpenseId != null) return null
        val evidence = listOf(transaction.counterparty, transaction.description, transaction.reference).map(::letters).filter(String::isNotEmpty)
        return byAmount[-transaction.amountCents].orEmpty().bestBy { expense ->
            val merchant = letters(expense.merchant)
            if (merchant.isNotEmpty() && evidence.any { it.contains(merchant) || merchant.contains(it) && it.length >= 4 }) 6 else 1
        }
    }

    private fun letters(value: String) = value.lowercase().filter(Char::isLetterOrDigit)
}

/** The item with the highest positive score, or null when two items share it. */
private fun <T> List<T>.bestBy(score: (T) -> Int): T? {
    var best: T? = null
    var bestScore = 0
    var tied = false
    forEach { item ->
        val value = score(item)
        if (value > bestScore) { best = item; bestScore = value; tied = false } else if (value == bestScore) tied = true
    }
    return best.takeUnless { tied }
}

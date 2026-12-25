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
    private class Candidate(val invoice: Invoice, val outstandingCents: Long, val number: Word?, val customer: Word?)

    /** Invoices to one customer share its word. */
    private val words = hashMapOf<String, Word>()
    private val candidates = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
        .map { Candidate(it, invoiceOutstandingCents(it), wholeWord(it.number), wholeWord(it.customer)) }

    fun match(transaction: BankTransaction): Invoice? {
        if (transaction.amountCents <= 0 || transaction.matchedInvoiceId != null) return null
        val evidence = listOf(transaction.counterparty, transaction.description, transaction.reference).map(::FoldedText)
        val tokens = evidence.flatMapTo(hashSetOf(), FoldedText::tokens)
        val searched = hashMapOf<Word, Boolean>()
        // Most bookings lack a part of the name, which is quicker to see than to search for the name.
        fun mentions(word: Word?) = word != null && (word.text.german == null || tokens.containsAll(word.text.tokens)) &&
            searched.getOrPut(word) { evidence.any(word::isIn) }
        return candidates.filter { transaction.amountCents <= it.outstandingCents }.bestBy { candidate ->
            (if (mentions(candidate.number)) 10 else 0) +
                (if (mentions(candidate.customer)) 5 else 0) +
                (if (transaction.amountCents == candidate.outstandingCents) 1 else 0)
        }?.invoice
    }

    private fun wholeWord(value: String): Word? = value.trim().takeIf(String::isNotEmpty)?.let { words.getOrPut(it) { Word(FoldedText(it)) } }
}

/** A text in one case. ß, ẞ and ss become equal: upper case turns ß into SS, and the first lower case turns ẞ into ß for that. */
private class FoldedText(val original: String) {
    private val folded = original.lowercase().uppercase().lowercase()

    /** Null with other letters than German ones, whose case rules differ between Android's regex and String. */
    val german: String? = folded.takeIf { original.all { it.code < 128 || it in "ÄÖÜäöüß" } }

    /** Runs of letters and digits. */
    val tokens: List<String> = buildList {
        var start = 0
        for (index in 0..folded.length) {
            if (index < folded.length && folded[index].let { it in 'a'..'z' || it in '0'..'9' || it in "äöü" }) continue
            if (index > start) add(folded.substring(start, index))
            start = index + 1
        }
    }
}

/** A name or number that counts only when no letter or digit touches it. The regex can tell for every text, but is slow to build and to run. */
private class Word(val text: FoldedText) {
    private val regex by lazy { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(text.original)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }

    fun isIn(other: FoldedText): Boolean {
        val word = text.german ?: return regex.containsMatchIn(other.original)
        val value = other.german ?: return regex.containsMatchIn(other.original)
        var start = value.indexOf(word)
        while (start >= 0) {
            val end = start + word.length
            if (value.getOrNull(start - 1)?.isLetterOrDigit() != true && value.getOrNull(end)?.isLetterOrDigit() != true) return true
            start = value.indexOf(word, start + 1)
        }
        return false
    }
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

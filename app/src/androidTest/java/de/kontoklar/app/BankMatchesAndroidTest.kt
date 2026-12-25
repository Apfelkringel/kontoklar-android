package de.kontoklar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/** Verifies BankMatches against the original regex matcher on Android's ICU regex engine. */
@RunWith(AndroidJUnit4::class)
class BankMatchesAndroidTest {
    private val defaultDate = "2026-09-14"

    private fun invoice(
        id: String,
        number: String,
        customer: String,
        amountCents: Long,
        paidCents: Long = 0L,
        status: String = "Versendet"
    ) = Invoice(
        id = id,
        number = number,
        customer = customer,
        description = "Leistung",
        amountCents = amountCents,
        date = defaultDate,
        serviceDate = defaultDate,
        dueDate = "2026-09-28",
        status = status,
        paidCents = paidCents
    )

    private fun expense(id: String, merchant: String, amountCents: Long) = Expense(
        id = id,
        merchant = merchant,
        category = "Büro",
        amountCents = amountCents,
        date = defaultDate
    )

    private fun booking(
        id: String,
        amountCents: Long,
        counterparty: String = "",
        description: String = "",
        reference: String = "",
        matchedInvoiceId: String? = null,
        matchedExpenseId: String? = null,
        userClassification: String = ""
    ) = BankTransaction(
        id = id,
        accountIban = "DE00000000000000000000",
        date = defaultDate,
        counterparty = counterparty,
        description = description,
        amountCents = amountCents,
        reference = reference,
        matchedInvoiceId = matchedInvoiceId,
        matchedExpenseId = matchedExpenseId,
        userClassification = userClassification
    )

    private fun assertEquivalent(
        transactions: List<BankTransaction>,
        invoices: List<Invoice>,
        expenses: List<Expense> = emptyList(),
        payments: List<ExpensePayment> = emptyList(),
        label: String = ""
    ) {
        val expected = LegacyBankMatches.find(transactions, invoices, expenses, payments)
        val actual = BankMatches.find(transactions, invoices, expenses, payments)
        assertEquals("$label size", expected.size, actual.size)
        for (tx in transactions) {
            assertEquals("$label invoice ${tx.id}", expected.invoiceFor(tx), actual.invoiceFor(tx))
            assertEquals("$label expense ${tx.id}", expected.expenseFor(tx), actual.expenseFor(tx))
        }
    }

    @Test fun matchesAndroidIcuRegexOnUnicodeAndGeneratedAccounts() {
        val unicodeInvoices = listOf(
            invoice("1", "RE-Ü1", "Bäckerei Müller", 10_000),
            invoice("2", "RE-SS", "Großhandel Weiß", 11_000),
            invoice("3", "RE-CAPSS", "GROẞHANDEL", 12_000),
            invoice("4", "RE-TR1", "İstanbul", 13_000),
            invoice("5", "RE-TR2", "I\u0307stanbul", 14_000),
            invoice("6", "RE-TR3", "Işık", 15_000),
            invoice("7", "RE-SP", "de\u017Fk \u212Aelvin", 16_000),
            invoice("8", "RE-LIG", "\uFB01rma", 17_000),
            invoice("9", "RE-GR1", "ΟΔΟΣ", 18_000),
            invoice("10", "RE-GR2", "a\u03B9b", 19_000),
            invoice("11", "RE-GR3", "a\u0345b", 20_000),
            invoice("12", "RE-CB", "Cafe\u0301", 21_000),
            invoice("13", "RE-CF", "Cafe", 22_000),
            invoice("14", "RE-SG", "\uD801\uDC00\uD801\uDC01", 23_000),
            invoice("15", "RE-EM", "Shop\uD83D\uDE00Berlin", 24_000),
            invoice("16", "RE-1", "Alpha", 25_000),
            invoice("17", "RE-10", "Alpha GmbH", 26_000),
            invoice("18", "---", "(AG)", 27_000),
            invoice("19", "RE-BR", "\uD800broken", 28_000)
        )
        val unicodeBookings = listOf(
            booking("b1", 1_000, counterparty = "BÄCKEREI MÜLLER"),
            booking("b2", 1_000, counterparty = "GROSSHANDEL WEISS"),
            booking("b3", 1_000, counterparty = "grosshandel"),
            booking("b4", 1_000, counterparty = "großhandel"),
            booking("b5", 1_000, counterparty = "i\u0307stanbul"),
            booking("b6", 1_000, counterparty = "İstanbul"),
            booking("b7", 1_000, counterparty = "IŞIK"),
            booking("b8", 1_000, counterparty = "DESK KELVIN"),
            booking("b9", 1_000, counterparty = "FIRMA"),
            booking("b10", 1_000, counterparty = "οδος"),
            booking("b11", 1_000, counterparty = "οδοσ"),
            booking("b12", 1_000, counterparty = "a\u0345b"),
            booking("b13", 1_000, counterparty = "a\u03B9b"),
            booking("b14", 1_000, counterparty = "Cafe\u0301"),
            booking("b15", 1_000, counterparty = "Cafe"),
            booking("b16", 1_000, counterparty = "\uD801\uDC28\uD801\uDC29"),
            booking("b17", 1_000, counterparty = "SHOP\uD83D\uDE00BERLIN"),
            booking("b18", 1_000, description = "RE-1² RE-1Ⅻ RE-10"),
            booking("b19", 1_000, description = "((AG)) ---"),
            booking("b20", 1_000, counterparty = "\uD800BROKEN"),
            booking("b21", 1_000, counterparty = "Alpha GmbH", description = "RE-1."),
            booking("b22", 1_000, description = "Überweisung RE-1 €"),
            booking("b23", 1_000, description = "RE-1ä äRE-1 RE-1ß"),
            booking("b24", 1_000, description = "€RE-1€")
        )
        assertEquivalent(unicodeBookings, unicodeInvoices, label = "android-icu-unicode")

        val rng = Random(20261226L)
        val words = listOf(
            "", "   ", "---", "(AG)", "RE-1", "RE-10", "Alpha", "Alpha GmbH",
            "Bäckerei", "BÄCKEREI", "Großhandel", "GROSSHANDEL", "GROẞHANDEL",
            "İstanbul", "I\u0307stanbul", "de\u017Fk", "\u212Aelvin", "\uFB01rma",
            "ΟΔΟΣ", "οδος", "a\u03B9b", "a\u0345b", "Cafe\u0301", "Cafe",
            "\uD801\uDC00\uD801\uDC01", "\uD801\uDC28\uD801\uDC29", "RE-1²", "RE-1Ⅻ"
        )
        val amounts = listOf(0L, 1L, 1_000L, 5_000L, Long.MAX_VALUE, Long.MIN_VALUE)
        val statuses = listOf("Versendet", "Teilbezahlt", "Entwurf", "Bezahlt")

        repeat(80) { run ->
            val invoices = List(rng.nextInt(1, 20)) { i ->
                val amount = amounts[rng.nextInt(amounts.size)]
                invoice(
                    id = "inv-$i",
                    number = words[rng.nextInt(words.size)],
                    customer = words[rng.nextInt(words.size)],
                    amountCents = amount,
                    paidCents = if (rng.nextInt(4) == 0) 500L else 0L,
                    status = statuses[rng.nextInt(statuses.size)]
                )
            }
            val expenses = List(rng.nextInt(0, 15)) { i ->
                expense("exp-$i", words[rng.nextInt(words.size)], amounts[rng.nextInt(amounts.size)])
            }
            val payments = expenses.filter { rng.nextInt(5) == 0 }.map {
                ExpensePayment(expenseId = it.id, amountCents = it.amountCents, date = defaultDate)
            }
            val txs = List(rng.nextInt(1, 25)) { i ->
                val raw = amounts[rng.nextInt(amounts.size)]
                val signed = if (rng.nextBoolean()) raw else if (raw == Long.MIN_VALUE) Long.MIN_VALUE else -raw
                booking(
                    id = "tx-$i",
                    amountCents = signed,
                    counterparty = words[rng.nextInt(words.size)],
                    description = "${words[rng.nextInt(words.size)]} ${words[rng.nextInt(words.size)]}",
                    reference = words[rng.nextInt(words.size)],
                    matchedInvoiceId = if (rng.nextInt(10) == 0) invoices[0].id else null,
                    matchedExpenseId = if (rng.nextInt(10) == 0 && expenses.isNotEmpty()) expenses[0].id else null,
                    userClassification = if (rng.nextInt(8) == 0) "Privat" else ""
                )
            }
            assertEquivalent(txs, invoices, expenses, payments, label = "android-seed-$run")
        }
    }

    @Test fun everyCharacterAloneAndBesideAWordMatchesAsBefore() {
        val words = (('a'..'z') + ('0'..'9') + "äöü".toList()).map(Char::toString) + listOf("ss", "ß", "ff", "fi", "fl", "ffi", "ffl", "st", "Straße")
        // Alone and as the middle part of a longer name.
        val matchers = (words + words.map { "b $it b" }).map { word -> listOf(invoice(word, word, "", 10_000)).let { LegacyInvoiceMatcher(it) to InvoiceMatcher(it) } }
        val anyWord = Regex("(?<![\\p{L}\\p{N}])(?:${words.joinToString("|")})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        val (oldB, newB) = matchers[words.indexOf("b")]
        var found = 0
        // Chinese, Korean and private characters have no upper and lower case. All of them passed once and take several minutes.
        for (code in (0..0x33FF) + (0xA000..0xABFF) + (0xD800..0xDFFF) + (0xF900..0xFFFF)) {
            // Older Android does not notice the native memory of the many regex searches.
            if (code % 1024 == 0) Runtime.getRuntime().gc()
            val char = code.toChar()
            for (text in listOf("b$char", "${char}b", "b$char b")) {
                val transaction = booking("t", 1_000, description = text)
                assertEquals("U+${code.toString(16)} beside a word", oldB.match(transaction), newB.match(transaction))
            }
            for (part in listOf("$char", "$char$char", "Stra${char}e", "f${char}")) {
                if (!anyWord.containsMatchIn(part)) continue
                found++
                Runtime.getRuntime().gc()
                for (text in listOf(part, "b $part b", "b-$part b")) {
                    val transaction = booking("t", 1_000, description = text)
                    matchers.forEach { (old, new) -> assertEquals("U+${code.toString(16)} in $text", old.match(transaction), new.match(transaction)) }
                }
            }
        }
        assertTrue("$found texts contained a word", found > 80)
    }

    @Test fun sharpSInEveryPositionMatchesAsBefore() {
        fun texts(letters: String, length: Int): List<String> = if (length == 0) listOf("") else texts(letters, length - 1).flatMap { text -> letters.map { text + it } }
        val words = (1..3).flatMap { texts("sSßẞ-", it) }.filter { it.isNotBlank() }
        val matchers = words.map { word -> listOf(invoice(word, word, "", 10_000)).let { LegacyInvoiceMatcher(it) to InvoiceMatcher(it) } }
        for (text in (1..3).flatMap { texts("sSßẞ-", it) }) {
            Runtime.getRuntime().gc()
            val transaction = booking("t", 1_000, description = text)
            matchers.forEachIndexed { index, (old, new) -> assertEquals("${words[index]} in $text", old.match(transaction), new.match(transaction)) }
        }
    }

    private class LegacyBankMatches(private val invoices: Map<String, Invoice>, private val expenses: Map<String, Expense>) {
        val size get() = invoices.size + expenses.size
        fun invoiceFor(transaction: BankTransaction) = invoices[transaction.id]
        fun expenseFor(transaction: BankTransaction) = expenses[transaction.id]

        companion object {
            fun find(transactions: List<BankTransaction>, invoices: List<Invoice>, expenses: List<Expense>, expensePayments: List<ExpensePayment>): LegacyBankMatches {
                val undecided = transactions.filter { it.userClassification.isBlank() && it.matchedInvoiceId == null && it.matchedExpenseId == null }
                val payable = LegacyInvoiceMatcher(invoices)
                val unpaid = LegacyExpenseMatcher(expenses, transactions, expensePayments)
                return LegacyBankMatches(
                    undecided.mapNotNull { transaction -> payable.match(transaction)?.let { transaction.id to it } }.toMap(),
                    undecided.mapNotNull { transaction -> unpaid.match(transaction)?.let { transaction.id to it } }.toMap()
                )
            }
        }
    }

    private class LegacyInvoiceMatcher(invoices: List<Invoice>) {
        private class Candidate(val invoice: Invoice, val outstandingCents: Long, val number: Regex?, val customer: Regex?)

        private val candidates = invoices.filter { it.status != "Entwurf" && invoiceOutstandingCents(it) > 0 }
            .map { Candidate(it, invoiceOutstandingCents(it), wholeWord(it.number), wholeWord(it.customer)) }

        fun match(transaction: BankTransaction): Invoice? {
            if (transaction.amountCents <= 0 || transaction.matchedInvoiceId != null) return null
            val evidence = listOf(transaction.counterparty, transaction.description, transaction.reference)
            fun mentions(word: Regex?) = word != null && evidence.any(word::containsMatchIn)
            return candidates.filter { transaction.amountCents <= it.outstandingCents }.legacyBestBy { candidate ->
                (if (mentions(candidate.number)) 10 else 0) +
                    (if (mentions(candidate.customer)) 5 else 0) +
                    (if (transaction.amountCents == candidate.outstandingCents) 1 else 0)
            }?.invoice
        }

        private fun wholeWord(value: String): Regex? = value.trim().takeIf(String::isNotEmpty)
            ?.let { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
    }

    private class LegacyExpenseMatcher(expenses: List<Expense>, transactions: List<BankTransaction> = emptyList(), payments: List<ExpensePayment> = emptyList()) {
        private val claimed = transactions.mapNotNullTo(hashSetOf(), BankTransaction::matchedExpenseId).apply { payments.mapTo(this, ExpensePayment::expenseId) }
        private val byAmount = expenses.filterNot { it.id in claimed }.groupBy(Expense::amountCents)

        fun match(transaction: BankTransaction): Expense? {
            if (transaction.amountCents >= 0 || transaction.amountCents == Long.MIN_VALUE || transaction.matchedExpenseId != null) return null
            val evidence = listOf(transaction.counterparty, transaction.description, transaction.reference).map(::letters).filter(String::isNotEmpty)
            return byAmount[-transaction.amountCents].orEmpty().legacyBestBy { expense ->
                val merchant = letters(expense.merchant)
                if (merchant.isNotEmpty() && evidence.any { it.contains(merchant) || merchant.contains(it) && it.length >= 4 }) 6 else 1
            }
        }

        private fun letters(value: String) = value.lowercase().filter(Char::isLetterOrDigit)
    }
}

private fun <T> List<T>.legacyBestBy(score: (T) -> Int): T? {
    var best: T? = null
    var bestScore = 0
    var tied = false
    forEach { item ->
        val value = score(item)
        if (value > bestScore) { best = item; bestScore = value; tied = false } else if (value == bestScore) tied = true
    }
    return best.takeUnless { tied }
}

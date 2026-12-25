package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate
import java.util.Random

class ExpensePaymentsTest {
    private val expense = Expense(id = "expense-1", merchant = "Office", category = "Büro", amountCents = 10_000)

    @Test fun recordsPartialPaymentsUsingActualPaymentDates() {
        val first = recordExpensePayment(expense, emptyList(), 4_000, LocalDate.parse("2026-12-31"))
        val second = recordExpensePayment(expense, listOf(first), 6_000, LocalDate.parse("2027-01-02"))

        assertEquals(4_000L, expensePaidCents(expense, listOf(first)))
        assertEquals(10_000L, expensePaidCents(expense, listOf(first, second)))
        assertEquals("2027-01-02", second.date)
    }

    @Test fun rejectsOverpaymentAndBankSourceWithoutTransactionReference() {
        val partial = recordExpensePayment(expense, emptyList(), 4_000, LocalDate.parse("2026-01-01"))

        assertFalse(runCatching { recordExpensePayment(expense, listOf(partial), 6_001, LocalDate.parse("2026-01-02")) }.isSuccess)
        assertFalse(runCatching { recordExpensePayment(expense, emptyList(), 1_000, LocalDate.parse("2026-01-02"), "Kontoauszug") }.isSuccess)
    }

    @Test fun recoversLegacyExactBankExpenseMatchesOnlyOnce() {
        val transaction = BankTransaction("a".repeat(64), "", "2026-04-03", "Office", "", -10_000, "ref", matchedExpenseId = expense.id)
        val recovered = recoverMatchedBankExpensePayments(listOf(expense), emptyList(), listOf(transaction, transaction))

        assertEquals(1, recovered.size)
        assertEquals("Kontoauszug", recovered.single().source)
        assertEquals(10_000L, recovered.single().amountCents)
        assertEquals(emptyList<ExpensePayment>(), recoverMatchedBankExpensePayments(listOf(expense), recovered, listOf(transaction)))
    }

    @Test fun cashOverviewUsesRecordedPaymentDatesInsteadOfDocumentDates() {
        val income = listOf(InvoicePayment(invoiceId = "invoice-1", amountCents = 8_000, date = "2027-01-02"))
        val outgoing = listOf(
            ExpensePayment(expenseId = expense.id, amountCents = 4_000, date = "2026-12-31"),
            ExpensePayment(expenseId = expense.id, amountCents = 6_000, date = "2027-01-02")
        )

        val totals = recordedCashYearTotals(2027, income, outgoing)

        assertEquals(8_000L, totals.paymentReceiptsCents)
        assertEquals(6_000L, totals.expensePaymentsCents)
        assertEquals(1, totals.receiptCount)
        assertEquals(1, totals.expensePaymentCount)
    }

    @Test fun overflowingPaymentsForExistingExpenseThrowEvenWithoutTransactions() {
        val overflowing = listOf(
            ExpensePayment(expenseId = expense.id, amountCents = Long.MAX_VALUE, date = "2026-01-01"),
            ExpensePayment(expenseId = expense.id, amountCents = 1L, date = "2026-01-02"),
            ExpensePayment(expenseId = expense.id, amountCents = -10L, date = "2026-01-03")
        )
        val underflowing = listOf(
            ExpensePayment(expenseId = expense.id, amountCents = Long.MIN_VALUE, date = "2026-01-01"),
            ExpensePayment(expenseId = expense.id, amountCents = -1L, date = "2026-01-02")
        )

        assertThrows(ArithmeticException::class.java) {
            recoverMatchedBankExpensePayments(listOf(expense), overflowing, emptyList())
        }
        assertThrows(ArithmeticException::class.java) {
            recoverMatchedBankExpensePayments(listOf(expense), underflowing, emptyList())
        }
    }

    @Test fun overflowingOrphanedExpensePaymentsAreIgnoredAndStillBlockKnownTransactions() {
        val orphanPayments = listOf(
            ExpensePayment(expenseId = "orphan", amountCents = Long.MAX_VALUE, date = "2026-01-01", bankTransactionId = "tx-blocked"),
            ExpensePayment(expenseId = "orphan", amountCents = 1L, date = "2026-01-02")
        )
        val txs = listOf(
            BankTransaction("tx-blocked", "", "2026-04-03", "Office", "", -10_000, "", matchedExpenseId = expense.id),
            BankTransaction("tx-ok", "", "2026-04-04", "Office", "", -10_000, "", matchedExpenseId = expense.id)
        )

        val actual = recoverMatchedBankExpensePayments(listOf(expense), orphanPayments, txs).withoutGeneratedIds()
        val expected = legacyRecoverMatchedBankExpensePayments(listOf(expense), orphanPayments, txs).withoutGeneratedIds()

        assertEquals(expected, actual)
        assertEquals(listOf("tx-ok"), actual.mapNotNull(ExpensePayment::bankTransactionId))
        assertEquals(emptyList<ExpensePayment>(), recoverMatchedBankExpensePayments(emptyList(), orphanPayments, txs))
    }

    @Test fun duplicateExpenseIdsCancellingPaymentsAndMinValueMatchLegacyBehaviour() {
        val older = Expense(id = "dup", merchant = "A", category = "Büro", amountCents = 1_000)
        val newer = Expense(id = "dup", merchant = "B", category = "Büro", amountCents = 2_500)
        val cancelling = listOf(
            ExpensePayment(expenseId = "dup", amountCents = 500, date = "2026-01-01"),
            ExpensePayment(expenseId = "dup", amountCents = -500, date = "2026-01-02")
        )
        val txs = listOf(
            BankTransaction("tx-min", "", "2026-02-01", "B", "", Long.MIN_VALUE, "", matchedExpenseId = "dup"),
            BankTransaction("tx-bad-date", "", "invalid", "B", "", -2_500, "", matchedExpenseId = "dup"),
            BankTransaction("tx-wrong", "", "2026-02-02", "B", "", -1_000, "", matchedExpenseId = "dup"),
            BankTransaction("tx-first", "", "2026-02-03", "B", "", -2_500, "", matchedExpenseId = "dup"),
            BankTransaction("tx-second", "", "2026-02-04", "B", "", -2_500, "", matchedExpenseId = "dup")
        )

        val actual = recoverMatchedBankExpensePayments(listOf(older, newer), cancelling, txs).withoutGeneratedIds()
        val expected = legacyRecoverMatchedBankExpensePayments(listOf(older, newer), cancelling, txs).withoutGeneratedIds()

        assertEquals(expected, actual)
        assertEquals(listOf("tx-first"), actual.mapNotNull(ExpensePayment::bankTransactionId))
    }

    @Test fun recoveryMatchesLegacyImplementationAcrossRandomAndEdgeCases() {
        val random = Random(20261226L)
        val dates = listOf("2026-01-05", "2026-06-15", "2026-12-31", "not-a-date", "", "2026-02-30")
        val weirdAmounts = listOf(0L, 1L, -1L, 100L, -100L, 500L, -500L, 2_500L, -2_500L, Long.MAX_VALUE, Long.MIN_VALUE)

        repeat(200) { caseIndex ->
            val expensePool = maxOf(1, random.nextInt(8))
            val expenses = List(random.nextInt(14)) {
                val id = "exp-${random.nextInt(expensePool)}"
                val amount = if (random.nextInt(8) == 0) weirdAmounts[random.nextInt(weirdAmounts.size)] else (random.nextInt(5) + 1) * 500L
                Expense(id = id, merchant = "Laden $caseIndex", category = "Büro", amountCents = amount)
            }
            val payments = List(random.nextInt(16)) { idx ->
                val expId = if (random.nextInt(4) == 0) "orphan-${random.nextInt(3)}" else "exp-${random.nextInt(expensePool)}"
                val amount = when (random.nextInt(12)) {
                    0 -> Long.MAX_VALUE
                    1 -> Long.MIN_VALUE
                    2 -> 1L
                    3 -> -500L
                    else -> random.nextInt(3) * 500L
                }
                val txId = when (random.nextInt(3)) {
                    0 -> null
                    1 -> "tx-${random.nextInt(12)}"
                    else -> "tx-known-$idx"
                }
                ExpensePayment(expenseId = expId, amountCents = amount, date = "2026-01-01",
                    source = if (txId == null) "Manuell" else "Kontoauszug", bankTransactionId = txId)
            }
            val transactions = List(random.nextInt(24)) {
                val txId = "tx-${random.nextInt(12)}"
                val matchedId = when (random.nextInt(4)) {
                    0 -> null
                    1 -> "orphan-${random.nextInt(3)}"
                    else -> "exp-${random.nextInt(expensePool)}"
                }
                val amount = if (random.nextInt(6) == 0) weirdAmounts[random.nextInt(weirdAmounts.size)] else -((random.nextInt(5) + 1) * 500L)
                BankTransaction(txId, "", dates[random.nextInt(dates.size)], "Laden", "", amount, "", matchedExpenseId = matchedId)
            }

            val expected = runCatching { legacyRecoverMatchedBankExpensePayments(expenses, payments, transactions).withoutGeneratedIds() }
            val actual = runCatching { recoverMatchedBankExpensePayments(expenses, payments, transactions).withoutGeneratedIds() }
            assertEquals("Exception parity mismatch in case $caseIndex", expected.exceptionOrNull()?.javaClass, actual.exceptionOrNull()?.javaClass)
            if (expected.isSuccess) {
                assertEquals("Result mismatch in generated case $caseIndex", expected.getOrThrow(), actual.getOrThrow())
            }
        }
    }

    private fun List<ExpensePayment>.withoutGeneratedIds() = map { it.copy(id = "") }

    private fun legacyRecoverMatchedBankExpensePayments(
        expenses: List<Expense>,
        payments: List<ExpensePayment>,
        transactions: List<BankTransaction>
    ): List<ExpensePayment> {
        val knownTransactionIds = payments.mapNotNullTo(mutableSetOf(), ExpensePayment::bankTransactionId)
        val expensesById = expenses.associateBy(Expense::id)
        val remainingByExpense = expenses.associate { exp ->
            val paid = payments.asSequence().filter { it.expenseId == exp.id }.fold(0L) { total, p -> Math.addExact(total, p.amountCents) }
            exp.id to (exp.amountCents - paid)
        }.toMutableMap()
        return transactions.asSequence()
            .filter { transaction -> transaction.matchedExpenseId != null && transaction.id !in knownTransactionIds && transaction.amountCents < 0 && transaction.amountCents != Long.MIN_VALUE && runCatching { LocalDate.parse(transaction.date) }.isSuccess }
            .mapNotNull { transaction ->
                val exp = expensesById[transaction.matchedExpenseId] ?: return@mapNotNull null
                val amount = -transaction.amountCents
                if (amount != exp.amountCents || remainingByExpense[exp.id] != exp.amountCents) return@mapNotNull null
                remainingByExpense[exp.id] = 0L
                ExpensePayment(expenseId = exp.id, amountCents = amount, date = transaction.date, source = "Kontoauszug", bankTransactionId = transaction.id)
            }.toList()
    }
}

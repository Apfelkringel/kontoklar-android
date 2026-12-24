package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextsTest {
    @Test fun taxYearWithOnlyPaymentsIsNotCalledEmpty() {
        val report = taxYearReport(2026, emptyList(), emptyList())
        fun text(payments: List<ExpensePayment>) = taxSentence(report, recordedCashYearTotals(2026, emptyList(), payments)).joinToString("") { it.text }

        assertEquals("Für 2026 ist noch nichts erfasst.", text(emptyList()))
        assertEquals("Für 2026 sind bisher nur Zahlungen erfasst, noch keine Rechnungen oder Belege.", text(listOf(ExpensePayment(expenseId = "e", amountCents = 10_000, date = "2026-01-03"))))
    }

    @Test fun monthShowsBalanceAndOwnLabels() {
        fun booking(cents: Long, label: String = "") = BankTransaction("$cents", "", "2026-12-01", "Laden", "", cents, "", userClassification = label)

        assertEquals("Saldo +60,00 €\nPrivat: 2", monthNote(listOf(booking(10_000), booking(-3_000, "Privat"), booking(-1_000, "Privat"))))
        assertEquals("Saldo −30,00 €", monthNote(listOf(booking(-3_000))))
    }

    @Test fun otherCurrenciesAreMentioned() {
        fun account(currency: String, balance: Long?) = BankAccountSummary("1", "", "Konto", "CHECKING", currency, balance, "")

        assertTrue(hasForeignCurrency(listOf(account("USD", 5_000)), emptyList()))
        assertFalse(hasForeignCurrency(listOf(account("eur", 5_000), account("USD", null)), emptyList()))
    }
}

package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate
import java.util.Random

class InvoicePaymentsTest {
    @Test fun partialPaymentsKeepTheirIndividualDatesAndUpdateTheInvoiceBalance() {
        val invoice = Invoice(id = "invoice-1", number = "RE-1", customer = "Kunde", description = "Service", amountCents = 10_000, status = "Versendet")
        val first = recordInvoicePayment(invoice, 3_000, LocalDate.parse("2026-03-05"))
        val second = recordInvoicePayment(first.invoice, 2_000, LocalDate.parse("2026-03-18"))

        assertEquals(3_000L, first.payment.amountCents)
        assertEquals("2026-03-05", first.payment.date)
        assertEquals(2_000L, second.payment.amountCents)
        assertEquals("2026-03-18", second.payment.date)
        assertEquals(5_000L, second.invoice.paidCents)
        assertEquals(5_000L, invoiceOutstandingCents(second.invoice))
        assertEquals("Teilbezahlt", second.invoice.status)
    }

    @Test fun bankPaymentRetainsTransactionIdAndSourceForReconciliation() {
        val invoice = Invoice(id = "invoice-2", number = "RE-2", customer = "Kunde", description = "Service", amountCents = 5_000, status = "Versendet")
        val result = recordInvoicePayment(invoice, 5_000, LocalDate.parse("2026-04-02"), "Kontoauszug", "tx-1")

        assertEquals("Kontoauszug", result.payment.source)
        assertEquals("tx-1", result.payment.bankTransactionId)
        assertEquals("Bezahlt", result.invoice.status)
    }

    @Test fun draftsOverpaymentsAndIncompleteBankSourcesAreRejected() {
        val draft = Invoice(id = "draft", customer = "Kunde", description = "Service", amountCents = 1_000)
        assertThrows(IllegalArgumentException::class.java) { recordInvoicePayment(draft, 100, LocalDate.parse("2026-01-01")) }
        val issued = draft.copy(id = "sent", status = "Versendet")
        assertThrows(IllegalArgumentException::class.java) { recordInvoicePayment(issued, 1_001, LocalDate.parse("2026-01-01")) }
        assertThrows(IllegalArgumentException::class.java) { recordInvoicePayment(issued, 100, LocalDate.parse("2026-01-01"), "Kontoauszug") }
        assertThrows(IllegalArgumentException::class.java) { recordInvoicePayment(issued, 100, LocalDate.parse("2026-01-01"), "Manuell", "tx-1") }
    }

    @Test fun existingPaidTotalsAreNotGivenInventedHistoricalDates() {
        val legacy = Invoice(id = "legacy", customer = "Kunde", description = "Service", amountCents = 10_000, status = "Teilbezahlt", paidCents = 6_000)
        val newReceipt = recordInvoicePayment(legacy, 1_000, LocalDate.parse("2026-05-01"))

        assertEquals("2026-05-01", newReceipt.payment.date)
        assertEquals(1_000L, newReceipt.payment.amountCents)
        assertEquals(7_000L, newReceipt.invoice.paidCents)
    }

    @Test fun matchedBankPaymentsRecoverTheirOriginalDateAndDoNotDuplicate() {
        val invoice = Invoice(id = "recovered", customer = "Kunde", description = "Service", amountCents = 5_000,
            status = "Bezahlt", paidCents = 5_000)
        val first = BankTransaction("bank-1", "DE00", "2026-02-03", "Kunde", "Abschlag", 2_000, "R-1", invoice.id)
        val second = BankTransaction("bank-2", "DE00", "2026-02-11", "Kunde", "Rest", 3_000, "R-2", invoice.id)

        val recovered = recoverMatchedBankPayments(listOf(invoice), emptyList(), listOf(first, second))

        assertEquals(listOf("2026-02-03", "2026-02-11"), recovered.map(InvoicePayment::date))
        assertEquals(listOf(2_000L, 3_000L), recovered.map(InvoicePayment::amountCents))
        assertEquals(emptyList<InvoicePayment>(), recoverMatchedBankPayments(listOf(invoice), recovered, listOf(first, second)))
    }

    @Test fun recoveryIgnoresUnmatchedInvalidAndAmountsBeyondRecordedPaidTotal() {
        val invoice = Invoice(id = "recovered", customer = "Kunde", description = "Service", amountCents = 5_000,
            status = "Teilbezahlt", paidCents = 2_000)
        val valid = BankTransaction("bank-1", "DE00", "2026-02-03", "Kunde", "Zahlung", 2_000, "R-1", invoice.id)
        val unmatched = valid.copy(id = "bank-2", matchedInvoiceId = null)
        val invalidDate = valid.copy(id = "bank-3", date = "03.02.2026")

        assertEquals(listOf("bank-1"), recoverMatchedBankPayments(listOf(invoice), emptyList(), listOf(valid, unmatched, invalidDate)).mapNotNull(InvoicePayment::bankTransactionId))
        assertEquals(emptyList<InvoicePayment>(), recoverMatchedBankPayments(listOf(invoice), emptyList(), listOf(valid.copy(amountCents = 2_001))))
    }

    @Test fun duplicateInvoiceIdsUseLastEntryAndPreserveFirstComeTransactionOrder() {
        val earlier = Invoice(id = "dup", customer = "Kunde A", description = "Alt", amountCents = 1_000, status = "Bezahlt", paidCents = 1_000)
        val later = Invoice(id = "dup", customer = "Kunde B", description = "Neu", amountCents = 5_000, status = "Bezahlt", paidCents = 4_500)
        val existing = listOf(InvoicePayment(invoiceId = "dup", amountCents = 500, date = "2026-01-10"))
        val txs = listOf(
            BankTransaction("tx-1", "", "2026-01-11", "Kunde", "", 2_500, "", matchedInvoiceId = "dup"),
            BankTransaction("tx-2", "", "2026-01-12", "Kunde", "", 2_000, "", matchedInvoiceId = "dup"),
            BankTransaction("tx-3", "", "2026-01-13", "Kunde", "", 1_500, "", matchedInvoiceId = "dup")
        )

        val actual = recoverMatchedBankPayments(listOf(earlier, later), existing, txs).withoutGeneratedIds()
        val expected = legacyRecoverMatchedBankPayments(listOf(earlier, later), existing, txs).withoutGeneratedIds()

        assertEquals(expected, actual)
        assertEquals(listOf("tx-1", "tx-3"), actual.mapNotNull(InvoicePayment::bankTransactionId))
    }

    @Test fun invoicePaymentSumsWrapWithoutThrowingAndClampRemainingToZero() {
        val overpaid = Invoice(id = "overpaid", customer = "Kunde", description = "Service", amountCents = 1_000, status = "Bezahlt", paidCents = 500)
        val wrapping = Invoice(id = "wrap", customer = "Kunde", description = "Service", amountCents = 1_000, status = "Bezahlt", paidCents = 1_000)
        val negativePaid = Invoice(id = "neg", customer = "Kunde", description = "Service", amountCents = 1_000, status = "Bezahlt", paidCents = -100)
        val payments = listOf(
            InvoicePayment(invoiceId = "overpaid", amountCents = 900, date = "2026-01-01"),
            InvoicePayment(invoiceId = "wrap", amountCents = Long.MAX_VALUE, date = "2026-01-01"),
            InvoicePayment(invoiceId = "wrap", amountCents = Long.MAX_VALUE, date = "2026-01-02"),
            InvoicePayment(invoiceId = "orphan", amountCents = Long.MAX_VALUE, date = "2026-01-01", bankTransactionId = "tx-blocked"),
            InvoicePayment(invoiceId = "orphan", amountCents = Long.MAX_VALUE, date = "2026-01-02")
        )
        val txs = listOf(
            BankTransaction("tx-1", "", "2026-02-01", "Kunde", "", 100, "", matchedInvoiceId = "overpaid"),
            BankTransaction("tx-2", "", "2026-02-01", "Kunde", "", 1_000, "", matchedInvoiceId = "wrap"),
            BankTransaction("tx-3", "", "2026-02-01", "Kunde", "", 50, "", matchedInvoiceId = "neg"),
            BankTransaction("tx-blocked", "", "2026-02-01", "Kunde", "", 50, "", matchedInvoiceId = "wrap"),
            BankTransaction("tx-dup", "", "2026-02-02", "Kunde", "", 1, "", matchedInvoiceId = "wrap"),
            BankTransaction("tx-dup", "", "2026-02-03", "Kunde", "", 1, "", matchedInvoiceId = "wrap")
        )

        val actual = recoverMatchedBankPayments(listOf(overpaid, wrapping, negativePaid), payments, txs).withoutGeneratedIds()
        val expected = legacyRecoverMatchedBankPayments(listOf(overpaid, wrapping, negativePaid), payments, txs).withoutGeneratedIds()

        assertEquals(expected, actual)
        assertEquals(emptyList<InvoicePayment>(), recoverMatchedBankPayments(emptyList(), payments, txs))
        assertEquals(emptyList<InvoicePayment>(), recoverMatchedBankPayments(listOf(wrapping), payments, emptyList()))
    }

    @Test fun recoveryMatchesLegacyImplementationAcrossRandomAndEdgeCases() {
        val random = Random(20261225L)
        val dates = listOf("2026-01-05", "2026-06-15", "2026-12-31", "not-a-date", "", "2026-02-30")
        val weirdAmounts = listOf(0L, 1L, -1L, 100L, 500L, 1_000L, 2_500L, -500L, Long.MAX_VALUE, Long.MIN_VALUE)

        repeat(200) { caseIndex ->
            val invoicePool = maxOf(1, random.nextInt(8))
            val invoices = List(random.nextInt(14)) {
                val id = "inv-${random.nextInt(invoicePool)}"
                val paid = if (random.nextInt(10) == 0) weirdAmounts[random.nextInt(weirdAmounts.size)] else random.nextInt(6_000).toLong()
                Invoice(id = id, customer = "Kunde $caseIndex", description = "Posten", amountCents = 10_000L, status = "Bezahlt", paidCents = paid)
            }
            val payments = List(random.nextInt(16)) { idx ->
                val invoiceId = if (random.nextInt(5) == 0) "orphan-${random.nextInt(3)}" else "inv-${random.nextInt(invoicePool)}"
                val amount = if (random.nextInt(10) == 0) weirdAmounts[random.nextInt(weirdAmounts.size)] else random.nextInt(3_000).toLong()
                val txId = when (random.nextInt(3)) {
                    0 -> null
                    1 -> "tx-${random.nextInt(12)}"
                    else -> "tx-known-$idx"
                }
                InvoicePayment(invoiceId = invoiceId, amountCents = amount, date = "2026-01-01",
                    source = if (txId == null) "Manuell" else "Kontoauszug", bankTransactionId = txId)
            }
            val transactions = List(random.nextInt(24)) {
                val txId = "tx-${random.nextInt(12)}"
                val matchedId = when (random.nextInt(4)) {
                    0 -> null
                    1 -> "orphan-${random.nextInt(3)}"
                    else -> "inv-${random.nextInt(invoicePool)}"
                }
                val amount = if (random.nextInt(6) == 0) weirdAmounts[random.nextInt(weirdAmounts.size)] else (random.nextInt(4_000) - 500).toLong()
                BankTransaction(txId, "", dates[random.nextInt(dates.size)], "Kunde", "", amount, "", matchedInvoiceId = matchedId)
            }

            val expected = legacyRecoverMatchedBankPayments(invoices, payments, transactions).withoutGeneratedIds()
            val actual = recoverMatchedBankPayments(invoices, payments, transactions).withoutGeneratedIds()
            assertEquals("Mismatch in generated case $caseIndex", expected, actual)
        }
    }

    private fun List<InvoicePayment>.withoutGeneratedIds() = map { it.copy(id = "") }

    private fun legacyRecoverMatchedBankPayments(
        invoices: List<Invoice>,
        payments: List<InvoicePayment>,
        transactions: List<BankTransaction>
    ): List<InvoicePayment> {
        val knownIds = payments.mapNotNullTo(mutableSetOf(), InvoicePayment::bankTransactionId)
        val remainingByInvoice = invoices.associate { invoice ->
            invoice.id to (invoice.paidCents - payments.filter { it.invoiceId == invoice.id }.sumOf(InvoicePayment::amountCents)).coerceAtLeast(0L)
        }.toMutableMap()
        val invoicesById = invoices.associateBy(Invoice::id)
        return transactions.asSequence()
            .filter { it.matchedInvoiceId != null && it.id !in knownIds && it.amountCents > 0 && runCatching { LocalDate.parse(it.date) }.isSuccess }
            .mapNotNull { transaction ->
                val invoiceId = transaction.matchedInvoiceId ?: return@mapNotNull null
                val invoice = invoicesById[invoiceId] ?: return@mapNotNull null
                val available = remainingByInvoice[invoiceId] ?: 0L
                if (transaction.amountCents > available) return@mapNotNull null
                remainingByInvoice[invoiceId] = available - transaction.amountCents
                InvoicePayment(invoiceId = invoice.id, amountCents = transaction.amountCents, date = transaction.date,
                    source = "Kontoauszug", bankTransactionId = transaction.id)
            }.toList()
    }
}

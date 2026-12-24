package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class BankTransactionsTest {
    private val statement = """<?xml version="1.0" encoding="UTF-8"?>
        <Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
          <BkToCstmrStmt><Stmt>
            <Acct><Id><IBAN>DE02120300000000202051</IBAN></Id></Acct>
            <Ntry><NtryRef>ENTRY-1</NtryRef><Amt Ccy="EUR">119.00</Amt><CdtDbtInd>CRDT</CdtDbtInd>
              <BookgDt><Dt>2026-09-14</Dt></BookgDt><NtryDtls><TxDtls>
                <Refs><EndToEndId>RE-2026-0042</EndToEndId></Refs>
                <RltdPties><Dbtr><Pty><Nm>Musterkunde GmbH</Nm></Pty></Dbtr></RltdPties>
                <RmtInf><Ustrd>Rechnung RE-2026-0042</Ustrd></RmtInf>
              </TxDtls></NtryDtls>
            </Ntry>
            <Ntry><NtryRef>ENTRY-2</NtryRef><Amt Ccy="EUR">19.95</Amt><CdtDbtInd>DBIT</CdtDbtInd>
              <BookgDt><DtTm>2026-09-15T09:30:00+02:00</DtTm></BookgDt>
              <NtryDtls><TxDtls><RltdPties><Cdtr><Nm>BueroPartner</Nm></Cdtr></RltdPties><RmtInf><Ustrd>Ordner</Ustrd></RmtInf></TxDtls></NtryDtls>
            </Ntry>
          </Stmt></BkToCstmrStmt>
        </Document>""".trimIndent()

    @Test fun parsesIso20022CreditAndDebitWithReferencesAndDates() {
        val parsed = parseCamt053(ByteArrayInputStream(statement.toByteArray()))
        assertEquals(listOf("DE02120300000000202051"), parsed.accountIbans)
        assertEquals(2, parsed.transactions.size)
        val incoming = parsed.transactions.first { it.amountCents > 0 }
        assertEquals(11900L, incoming.amountCents)
        assertEquals("Musterkunde GmbH", incoming.counterparty)
        assertEquals("Rechnung RE-2026-0042", incoming.description)
        assertEquals("2026-09-14", incoming.date)
        assertEquals("RE-2026-0042", incoming.reference.substringAfterLast(" · "))
        val outgoing = parsed.transactions.first { it.amountCents < 0 }
        assertEquals(-1995L, outgoing.amountCents)
        assertEquals("2026-09-15", outgoing.date)
    }

    @Test fun createsOnlyUnambiguousSuggestionsAndNeverMatchesDebits() {
        val invoice = Invoice(number = "RE-2026-0042", customer = "Musterkunde GmbH", description = "Leistung", amountCents = 11900, status = "Versendet")
        val transaction = parseCamt053(ByteArrayInputStream(statement.toByteArray())).transactions.first { it.amountCents > 0 }
        assertEquals(invoice, InvoiceMatcher(listOf(invoice)).match(transaction))
        assertNull(InvoiceMatcher(listOf(invoice)).match(transaction.copy(matchedInvoiceId = "already-matched")))
        assertNull(InvoiceMatcher(listOf(invoice)).match(transaction.copy(amountCents = -11900)))
        val competing = invoice.copy(id = "another", customer = "Other customer")
        assertNull(InvoiceMatcher(listOf(invoice, competing)).match(transaction.copy(description = "", reference = "", counterparty = "Unknown")))
    }

    @Test fun incomingTransferCanMatchPartialInvoiceRemainderAndPaymentIsCapped() {
        val invoice = Invoice(number = "RE-42", customer = "Musterkunde GmbH", description = "Leistung", amountCents = 11900, paidCents = 3000, status = "Teilbezahlt")
        val transaction = parseCamt053(ByteArrayInputStream(statement.toByteArray())).transactions.first { it.amountCents > 0 }

        assertEquals(invoice, InvoiceMatcher(listOf(invoice)).match(transaction.copy(amountCents = 4_000)))
        assertEquals(4_900L, invoiceOutstandingCents(applyInvoicePayment(invoice, 4_000)))
        assertEquals("Bezahlt", applyInvoicePayment(invoice, 8_900).status)
        assertNull(InvoiceMatcher(listOf(invoice)).match(transaction.copy(amountCents = 9_000)))
        assertTrue(runCatching { applyInvoicePayment(invoice, 9_000) }.isFailure)
    }

    @Test fun debitCanBeMatchedToUniqueRecordedExpenseWithoutChangingItsData() {
        val debit = parseCamt053(ByteArrayInputStream(statement.toByteArray())).transactions.single { it.amountCents < 0 }
        val expense = Expense(id = "expense-1", merchant = "BueroPartner", category = "Büro", amountCents = 1995, date = "2026-09-15")
        val competing = expense.copy(id = "expense-2", merchant = "Other Merchant")

        assertEquals(expense, ExpenseMatcher(listOf(expense)).match(debit))
        assertEquals(expense, ExpenseMatcher(listOf(expense, competing)).match(debit))
        assertNull(ExpenseMatcher(listOf(expense), listOf(debit.copy(id = "other", matchedExpenseId = expense.id))).match(debit))
        assertNull(ExpenseMatcher(listOf(expense)).match(debit.copy(matchedExpenseId = expense.id)))
        assertNull(ExpenseMatcher(listOf(expense)).match(debit.copy(amountCents = -1994)))
        assertNull(ExpenseMatcher(listOf(expense), payments = listOf(ExpensePayment(expenseId = expense.id, amountCents = 1995, date = "2026-09-15"))).match(debit))
        assertNull(ExpenseMatcher(listOf(expense, competing)).match(debit.copy(counterparty = "Unknown", description = "", reference = "")))
    }

    @Test fun rejectsDoctypeAndUnsupportedCurrencies() {
        val hostile = """<!DOCTYPE Document [<!ENTITY x SYSTEM "file:///etc/passwd">]><Document>&x;</Document>"""
        assertTrue(runCatching { parseCamt053(ByteArrayInputStream(hostile.toByteArray())) }.isFailure)
        val usd = statement.replace("Ccy=\"EUR\"", "Ccy=\"USD\"")
        assertTrue(runCatching { parseCamt053(ByteArrayInputStream(usd.toByteArray())) }.exceptionOrNull()?.message?.contains("nur EUR") == true)
    }

    @Test fun userClassificationIsExplicitAndCannotConflictWithReconciledRecords() {
        val transaction = parseCamt053(ByteArrayInputStream(statement.toByteArray())).transactions.last()
        val classified = classifyBankTransaction(transaction, "Privat")
        assertEquals("Privat", classified.userClassification)
        assertEquals(transaction.id, classified.id)
        assertEquals(transaction.amountCents, classified.amountCents)
        assertEquals("", classifyBankTransaction(classified, "").userClassification)
        assertTrue(runCatching { classifyBankTransaction(transaction, "Betriebsausgabe") }.isFailure)
        assertTrue(runCatching { classifyBankTransaction(transaction.copy(matchedExpenseId = "expense-1"), "Privat") }.isFailure)
    }

    @Test fun keepsEqualEntriesSkipsPendingOnesAndHonoursTheEncoding() {
        fun entry(status: String) = """<Ntry><Amt Ccy="EUR">3.00</Amt><CdtDbtInd>DBIT</CdtDbtInd><Sts>$status</Sts><BookgDt><Dt>2026-09-14</Dt></BookgDt>
            <NtryDtls><TxDtls><RltdPties><Cdtr><Nm>Bäcker</Nm></Cdtr></RltdPties></TxDtls></NtryDtls></Ntry>"""
        val xml = """<?xml version="1.0" encoding="ISO-8859-1"?><Document><BkToCstmrStmt><Stmt>
            ${entry("BOOK")}${entry("<Cd>BOOK</Cd>")}${entry("PDNG")}${entry("<Cd>PDNG</Cd>")}</Stmt></BkToCstmrStmt></Document>"""

        val parsed = parseCamt053(ByteArrayInputStream(xml.toByteArray(Charsets.ISO_8859_1))).transactions

        assertEquals(2, parsed.map { it.id }.distinct().size)
        assertEquals(listOf("Bäcker", "Bäcker"), parsed.map { it.counterparty })
    }

    @Test fun suggestsInvoicesOnlyOnEvidence() {
        val invoice = Invoice(number = "RE-1", customer = "Musterkunde GmbH", description = "Leistung", amountCents = 11900, status = "Versendet")
        val credit = BankTransaction("1", "", "2026-09-14", "Finanzamt", "Erstattung", 5_000, "")

        assertNull(InvoiceMatcher(listOf(invoice)).match(credit))
        assertEquals(invoice, InvoiceMatcher(listOf(invoice)).match(credit.copy(amountCents = 11900)))
        assertEquals(invoice, InvoiceMatcher(listOf(invoice)).match(credit.copy(description = "Zahlung RE-1.")))
        assertNull(InvoiceMatcher(listOf(invoice)).match(credit.copy(description = "Zahlung RE-10")))
    }
}

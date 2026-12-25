package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

class BankMatchesBehaviourTest {
    private val defaultDate = "2026-09-14"

    private fun invoice(
        id: String,
        number: String = "",
        customer: String = "",
        amountCents: Long = 10_000L,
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
        expensePayments: List<ExpensePayment> = emptyList(),
        label: String = ""
    ) {
        val expected = LegacyBankMatches.find(transactions, invoices, expenses, expensePayments)
        val actual = BankMatches.find(transactions, invoices, expenses, expensePayments)
        assertEquals("$label size", expected.size, actual.size)

        val expectedInvMatcher = LegacyInvoiceMatcher(invoices)
        val actualInvMatcher = InvoiceMatcher(invoices)
        val expectedExpMatcher = LegacyExpenseMatcher(expenses, transactions, expensePayments)
        val actualExpMatcher = ExpenseMatcher(expenses, transactions, expensePayments)

        for (tx in transactions) {
            assertEquals("$label find invoice for ${tx.id}", expected.invoiceFor(tx), actual.invoiceFor(tx))
            assertEquals("$label find expense for ${tx.id}", expected.expenseFor(tx), actual.expenseFor(tx))
            assertEquals("$label contains for ${tx.id}", tx in expected, tx in actual)
            assertEquals("$label InvoiceMatcher for ${tx.id}", expectedInvMatcher.match(tx), actualInvMatcher.match(tx))
            assertEquals("$label ExpenseMatcher for ${tx.id}", expectedExpMatcher.match(tx), actualExpMatcher.match(tx))
        }
    }

    @Test fun invoiceScoringAndTieBreakingAcrossAllTiers() {
        val invA = invoice("a", number = "RE-100", customer = "Nord GmbH", amountCents = 10_000)
        val invB = invoice("b", number = "RE-101", customer = "Nord GmbH", amountCents = 10_000)
        val invC = invoice("c", number = "RE-102", customer = "Sued AG", amountCents = 20_000)
        val invSameWord = invoice("same", number = "ACME", customer = "ACME", amountCents = 15_000)
        val invSameWordCompetitor = invoice("same-comp", number = "ACME", customer = "Other", amountCents = 15_000)

        val txs = listOf(
            // Score 16 (number + customer + exact) beats score 6 (customer + exact)
            booking("t16", 10_000, counterparty = "Nord GmbH", description = "Zahlung RE-100"),
            // Score 15 (number + customer, partial) beats score 5 (customer, partial)
            booking("t15", 5_000, counterparty = "Nord GmbH", description = "Teilzahlung RE-100"),
            // Score 11 (number + exact) beats score 6 (customer + exact)
            booking("t11", 10_000, counterparty = "Nord GmbH", description = "RE-101"),
            // Score 10 (number only) beats score 6 (customer + exact)
            booking("t10", 10_000, counterparty = "Nord GmbH", description = "RE-102"),
            // Tie at 10 (both RE-100 and RE-101 mentioned, partial): must return null, NOT fall through to tier 2 or 3
            booking("tie10", 4_000, counterparty = "Sued AG", description = "RE-100 RE-101"),
            // Tie at 16 (both RE-100 and RE-101 mentioned, customer + exact): must return null
            booking("tie16", 10_000, counterparty = "Nord GmbH", description = "RE-100 und RE-101"),
            // Score 6 (customer + exact) beats score 5 (customer only)
            booking("t6", 10_000, counterparty = "Nord GmbH", description = "Sammelzahlung"),
            // Tie at 6 (invA and invB share customer and exact amount): must return null, even if invC existed
            booking("tie6", 10_000, counterparty = "Nord GmbH"),
            // Tie at 5 (partial payment for Nord GmbH matches invA and invB): must return null, even if another matches exact amount
            booking("tie5", 5_000, counterparty = "Nord GmbH"),
            // Score 5 (unique customer, partial) beats score 1 (exact amount)
            booking("t5", 10_000, counterparty = "Sued AG"),
            // Score 1 (unique exact amount)
            booking("t1", 20_000, counterparty = "Unbekannt"),
            // Tie at 1 (equal amounts invA and invB, no text evidence)
            booking("tie1", 10_000, counterparty = "Unbekannt"),
            // Score 0 (partial amount, no text evidence)
            booking("t0", 1_000, counterparty = "Unbekannt"),
            // number == customer scores 16 vs competitor's 11
            booking("same-word", 15_000, description = "ACME")
        )
        assertEquivalent(txs, listOf(invA, invB, invC, invSameWord, invSameWordCompetitor), label = "tiers")

        // Verify key outcomes directly too
        val matcher = InvoiceMatcher(listOf(invA, invB, invC, invSameWord, invSameWordCompetitor))
        assertEquals(invA, matcher.match(txs[0]))
        assertNull(matcher.match(txs[4]))
        assertNull(matcher.match(txs[5]))
        assertNull(matcher.match(txs[7]))
        assertEquals(invC, matcher.match(txs[9]))
        assertEquals(invSameWord, matcher.match(txs[13]))

        // Duplicate identical Invoice objects must tie and yield null
        val dup = invoice("dup", number = "RE-999", customer = "Doppelt GmbH", amountCents = 8_000)
        assertEquivalent(
            listOf(booking("t-dup", 8_000, counterparty = "Doppelt GmbH", description = "RE-999")),
            listOf(dup, dup),
            label = "duplicate-invoices"
        )
        assertNull(InvoiceMatcher(listOf(dup, dup)).match(booking("t-dup", 8_000, counterparty = "Doppelt GmbH", description = "RE-999")))

        // Number matched on an ineligible (too-small) invoice must NOT block tier 2 customer match on a larger invoice
        val small = invoice("small", number = "RE-SMALL", customer = "Kunde X", amountCents = 500)
        val large = invoice("large", number = "RE-LARGE", customer = "Kunde X", amountCents = 2_000)
        val overSmall = booking("over", 1_000, counterparty = "Kunde X", description = "RE-SMALL")
        assertEquivalent(listOf(overSmall), listOf(small, large), label = "ineligible-number-fallthrough")
        assertEquals(large, InvoiceMatcher(listOf(small, large)).match(overSmall))
    }

    @Test fun wholeWordBoundariesAcrossScriptsAndDigits() {
        val invoices = listOf(
            invoice("1", number = "RE-1", customer = "Alpha", amountCents = 5_000),
            invoice("2", number = "RE-10", customer = "Alpha GmbH", amountCents = 6_000),
            invoice("3", number = "12", customer = "Alpha GmbH Nord", amountCents = 7_000),
            invoice("4", number = "123", customer = "Max", amountCents = 8_000),
            invoice("5", number = "ΟΔΟΣ-7", customer = "Μικρή Εταιρεία", amountCents = 9_000),
            invoice("6", number = "СЧЕТ-5", customer = "Фирма Восток", amountCents = 11_000),
            invoice("7", number = "東京-9", customer = "株式会社テスト", amountCents = 12_000),
            invoice("8", number = "رقم-٣", customer = "شركة النور", amountCents = 13_000),
            invoice("9", number = "इनवॉइस-4", customer = "मैक्सिमल", amountCents = 14_000),
            invoice("10", number = "M-2", customer = "Maximal", amountCents = 15_000)
        )
        val txs = listOf(
            // Numbers contained in longer numbers or adjacent to letters / Unicode digits (² is No, Ⅻ is Nl)
            booking("b1", 1_000, description = "Zahlung RE-1."),
            booking("b2", 1_000, description = "Zahlung RE-10"),
            booking("b3", 1_000, description = "Zahlung 1RE-1"),
            booking("b4", 1_000, description = "Zahlung RE-1A"),
            booking("b5", 1_000, description = "Zahlung RE-1²"),
            booking("b6", 1_000, description = "Zahlung RE-1Ⅻ"),
            booking("b7", 1_000, description = "Zahlung RE-1_ok"),
            booking("b8", 1_000, description = "Zahlung 123 und 12"),
            booking("b9", 1_000, description = "Zahlung 1234"),
            // Nested customer names
            booking("b10", 1_000, counterparty = "Alpha GmbH Nord"),
            booking("b11", 1_000, counterparty = "Alpha GmbH"),
            booking("b12", 1_000, counterparty = "Alpha"),
            booking("b13", 1_000, counterparty = "Maximal"),
            booking("b14", 1_000, counterparty = "Max und Maximal"),
            // Non-Latin scripts
            booking("b15", 1_000, counterparty = "Μικρή Εταιρεία", description = "ΟΔΟΣ-7"),
            booking("b16", 1_000, description = "οδος-7"),
            booking("b17", 1_000, description = "οδοσ-7"),
            booking("b18", 1_000, counterparty = "Фирма Восток", description = "СЧЕТ-5"),
            booking("b19", 1_000, counterparty = "ФИРМА ВОСТОК", description = "счет-5"),
            booking("b20", 1_000, description = "東京-9 株式会社テスト"),
            booking("b21", 1_000, description = "東京-90"),
            booking("b22", 1_000, description = "رقم-٣ شركة النور"),
            booking("b23", 1_000, description = "इनवॉइस-4"),
            booking("b24", 1_000, description = "M-2²"),
            booking("b25", 1_000, description = "(M-2)"),
            // ASCII words adjacent to German umlauts, ß and Euro sign
            booking("b26", 1_000, description = "Überweisung RE-1 für M-2"),
            booking("b27", 1_000, description = "RE-1ä"),
            booking("b28", 1_000, description = "äRE-1"),
            booking("b29", 1_000, description = "RE-1Ü"),
            booking("b30", 1_000, description = "RE-1€"),
            booking("b31", 1_000, description = "€RE-1"),
            booking("b32", 1_000, description = "RE-1ß"),
            booking("b33", 1_000, description = "RE-10 RE-1")
        )
        assertEquivalent(txs, invoices, label = "scripts-and-boundaries")
    }

    // Desktop Java's regex never finds ß in SS, Android's does. BankMatchesAndroidTest compares those spellings.
    @Test fun ignoreCaseUnicodeCombiningAndSurrogatePairs() {
        val invoices = listOf(
            invoice("u1", number = "RE-Ü1", customer = "Bäckerei Müller", amountCents = 10_000),
            invoice("u2", number = "RE-Ü2", customer = "BÄCKEREI MÜLLER", amountCents = 11_000),
            invoice("u3", number = "STR-1", customer = "Großhandel Weiß", amountCents = 12_000),
            invoice("u5", number = "STR-3", customer = "GROẞHANDEL", amountCents = 14_000),
            invoice("u6", number = "TR-1", customer = "İstanbul Ticaret", amountCents = 15_000),
            invoice("u7", number = "TR-2", customer = "I\u0307stanbul Ticaret", amountCents = 16_000),
            invoice("u8", number = "TR-3", customer = "Işık", amountCents = 17_000),
            invoice("u9", number = "SP-1", customer = "de\u017Fk \u212Aelvin", amountCents = 18_000),
            invoice("u10", number = "SP-2", customer = "\uFB01rma \uFB03ce", amountCents = 19_000),
            invoice("u11", number = "GR-1", customer = "a\u03B9b \u03BCicro", amountCents = 20_000),
            invoice("u12", number = "GR-2", customer = "a\u0345b", amountCents = 21_000),
            invoice("u13", number = "CB-1", customer = "Cafe\u0301", amountCents = 22_000),
            invoice("u14", number = "CB-2", customer = "Cafe", amountCents = 23_000),
            invoice("u15", number = "CB-3", customer = "\u0301Mark", amountCents = 24_000),
            invoice("u16", number = "SG-1", customer = "\uD801\uDC00\uD801\uDC01", amountCents = 25_000), // Deseret upper
            invoice("u17", number = "SG-2", customer = "\uD835\uDC00lpha", amountCents = 26_000), // Math bold A
            invoice("u18", number = "EM-1", customer = "Shop\uD83D\uDE00Berlin", amountCents = 27_000), // Emoji inside
            invoice("u19", number = "BR-1", customer = "\uD800broken", amountCents = 28_000) // Lone surrogate
        )
        val txs = listOf(
            booking("t1", 1_000, counterparty = "Bäckerei Müller"),
            booking("t2", 1_000, counterparty = "BÄCKEREI MÜLLER"),
            booking("t3", 1_000, counterparty = "bäckerei müller"),
            booking("t4", 1_000, counterparty = "Großhandel Weiß"),
            booking("t6", 1_000, counterparty = "großhandel weiß"),
            booking("t7", 1_000, counterparty = "GROẞHANDEL WEIẞ"),
            booking("t8", 1_000, counterparty = "İstanbul Ticaret"),
            booking("t9", 1_000, counterparty = "i\u0307stanbul ticaret"),
            booking("t10", 1_000, counterparty = "ISTANBUL TICARET"),
            booking("t11", 1_000, counterparty = "Işık"),
            booking("t12", 1_000, counterparty = "isik"),
            booking("t13", 1_000, counterparty = "desk kelvin"),
            booking("t14", 1_000, counterparty = "DESK KELVIN"),
            booking("t15", 1_000, counterparty = "de\u017Fk \u212Aelvin"),
            booking("t16", 1_000, counterparty = "firma ffice"),
            booking("t17", 1_000, counterparty = "FIRMA FFICE"),
            booking("t18", 1_000, counterparty = "a\u0345b \u00B5icro"),
            booking("t19", 1_000, counterparty = "a\u03B9b \u039Cicro"),
            booking("t20", 1_000, counterparty = "Cafe\u0301"),
            booking("t21", 1_000, counterparty = "Café"),
            booking("t22", 1_000, counterparty = "Cafe"),
            booking("t23", 1_000, counterparty = "e\u0301Mark"),
            booking("t24", 1_000, counterparty = " \u0301Mark"),
            booking("t25", 1_000, counterparty = "\uD801\uDC28\uD801\uDC29"), // Deseret lower
            booking("t26", 1_000, counterparty = "\uD801\uDC00\uD801\uDC01"),
            booking("t27", 1_000, counterparty = "\uD835\uDC00LPHA"),
            booking("t28", 1_000, counterparty = "SHOP\uD83D\uDE00BERLIN"),
            booking("t29", 1_000, counterparty = "\uD800BROKEN"),
            booking("t30", 1_000, description = "re-ü1 re-ü2")
        )
        assertEquivalent(txs, invoices, label = "unicode-default-locale")

        // Also check under Turkish default locale (critical for ExpenseMatcher lowercase() and InvoiceMatcher)
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr"))
            val expenses = listOf(
                expense("e1", "ISTANBUL SHOP", 2_500),
                expense("e2", "İSTANBUL CAFE", 2_500)
            )
            val turkishTxs = txs + listOf(
                booking("tr-e1", -2_500, counterparty = "istanbul shop"),
                booking("tr-e2", -2_500, counterparty = "ıstanbul shop"),
                booking("tr-e3", -2_500, counterparty = "İstanbul Cafe")
            )
            assertEquivalent(turkishTxs, invoices, expenses, label = "unicode-turkish-locale")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test fun emptyPunctuationAndRegexMetacharacters() {
        val invoices = listOf(
            invoice("e1", number = "", customer = "", amountCents = 5_000),
            invoice("e2", number = "   ", customer = "\t\n", amountCents = 6_000),
            invoice("p1", number = "---", customer = "€€", amountCents = 7_000),
            invoice("p2", number = "(AG)", customer = "#42", amountCents = 8_000),
            invoice("p3", number = "A.", customer = "A&B.", amountCents = 9_000),
            invoice("m1", number = "RE\\E.*+?\\Q[0-9]", customer = "Firma (1+2)$^|", amountCents = 10_000),
            invoice("m2", number = "A·B", customer = "Nord—Süd", amountCents = 11_000)
        )
        val txs = listOf(
            booking("t1", 5_000, description = ""),
            booking("t2", 6_000, description = "   "),
            booking("t3", 1_000, description = " --- "),
            booking("t4", 1_000, description = "a---b"),
            booking("t5", 1_000, description = "((AG))"),
            booking("t6", 1_000, description = "Foo(AG)Bar"),
            booking("t7", 1_000, description = "Nr #42!"),
            booking("t8", 1_000, description = "A.B"),
            booking("t9", 1_000, description = "A.."),
            booking("t10", 1_000, description = "A&B. "),
            booking("t11", 1_000, description = "Zahlung RE\\E.*+?\\Q[0-9] ok"),
            booking("t12", 1_000, counterparty = "Firma (1+2)$^|"),
            booking("t13", 1_000, description = "A·B"),
            booking("t14", 1_000, counterparty = "Nord—Süd")
        )
        assertEquivalent(txs, invoices, label = "empty-punctuation-meta")
    }

    @Test fun draftsPartlyPaidAndOverflowValues() {
        val invoices = listOf(
            invoice("draft", number = "RE-DRAFT", customer = "Draft GmbH", amountCents = 10_000, status = "Entwurf"),
            invoice("paid", number = "RE-PAID", customer = "Paid GmbH", amountCents = 10_000, paidCents = 10_000, status = "Bezahlt"),
            invoice("paid-status", number = "RE-PS", customer = "PaidStatus", amountCents = 10_000, paidCents = 0, status = "Bezahlt"),
            invoice("part", number = "RE-PART", customer = "Part GmbH", amountCents = 10_000, paidCents = 4_000, status = "Teilbezahlt"),
            invoice("neg-paid", number = "RE-NEG", customer = "NegPaid", amountCents = 10_000, paidCents = -5_000, status = "Versendet"),
            invoice("over-paid", number = "RE-OVER", customer = "OverPaid", amountCents = 10_000, paidCents = 12_000, status = "Teilbezahlt"),
            invoice("max", number = "RE-MAX", customer = "Max GmbH", amountCents = Long.MAX_VALUE, paidCents = 0, status = "Versendet"),
            invoice("min", number = "RE-MIN", customer = "Min GmbH", amountCents = Long.MIN_VALUE, paidCents = 0, status = "Versendet"),
            invoice("wrap", number = "RE-WRAP", customer = "Wrap GmbH", amountCents = Long.MIN_VALUE, paidCents = 1, status = "Versendet"),
            invoice("max-paid", number = "RE-MP", customer = "MaxPaid", amountCents = 100, paidCents = Long.MAX_VALUE, status = "Versendet")
        )
        val expenses = listOf(
            expense("ex-max", "MaxShop", Long.MAX_VALUE),
            expense("ex-min", "MinShop", Long.MIN_VALUE),
            expense("ex-zero", "ZeroShop", 0L),
            expense("ex-neg", "NegShop", -500L),
            expense("ex-one", "OneShop", 1L)
        )
        val txs = listOf(
            booking("t-draft", 10_000, counterparty = "Draft GmbH", description = "RE-DRAFT"),
            booking("t-paid", 10_000, counterparty = "Paid GmbH", description = "RE-PAID"),
            booking("t-ps", 10_000, counterparty = "PaidStatus", description = "RE-PS"),
            booking("t-part-ok", 6_000, counterparty = "Part GmbH", description = "RE-PART"),
            booking("t-part-over", 6_001, counterparty = "Part GmbH", description = "RE-PART"),
            booking("t-neg-paid", 10_000, counterparty = "NegPaid", description = "RE-NEG"),
            booking("t-over-paid", 1_000, counterparty = "OverPaid", description = "RE-OVER"),
            booking("t-max", Long.MAX_VALUE, counterparty = "Max GmbH", description = "RE-MAX"),
            booking("t-max-exact", Long.MAX_VALUE, counterparty = "Other"),
            booking("t-wrap", Long.MAX_VALUE, counterparty = "Wrap GmbH", description = "RE-WRAP"),
            booking("t-zero", 0L, counterparty = "Max GmbH", description = "RE-MAX"),
            booking("t-min", Long.MIN_VALUE, counterparty = "MinShop", description = "MinShop"),
            booking("t-min-plus-1", Long.MIN_VALUE + 1, counterparty = "MaxShop"),
            booking("t-minus-1", -1L, counterparty = "OneShop"),
            booking("t-500", 500L, counterparty = "NegShop")
        )
        assertEquivalent(txs, invoices, expenses, label = "drafts-partial-overflow")
    }

    @Test fun expenseMatcherMerchantTiesClaimsAndBoundaryLengths() {
        val expenses = listOf(
            expense("single-empty", "", 1_111),
            expense("dup-a", "BueroPartner GmbH", 2_000),
            expense("dup-b", "PapierWelt", 2_000),
            expense("dup-empty", "", 2_000),
            expense("same-m1", "CloudHost", 3_000),
            expense("same-m2", "cloud-host!", 3_000),
            expense("same-other", "BahnCard", 3_000),
            expense("short-a", "AutoHausNord", 4_000),
            expense("short-b", "BaeckerSued", 4_000),
            expense("claimed-tx", "ClaimedByTx", 5_000),
            expense("claimed-pay", "ClaimedByPay", 6_000),
            expense("all-empty-1", "---", 7_000),
            expense("all-empty-2", "   ", 7_000)
        )
        val payments = listOf(ExpensePayment(expenseId = "claimed-pay", amountCents = 6_000, date = defaultDate))
        val txs = listOf(
            // Unique amount with empty merchant and empty evidence still wins (score 1)
            booking("e-single", -1_111, counterparty = "", description = "", reference = ""),
            // Multiple expenses of same amount: unique merchant match wins (score 6)
            booking("e-dup-win", -2_000, counterparty = "BueroPartner GmbH"),
            // Multiple expenses of same amount: no merchant matches -> tie at score 1 -> null
            booking("e-dup-none", -2_000, counterparty = "Unknown"),
            // Multiple expenses of same amount: empty evidence -> tie at score 1 -> null
            booking("e-dup-empty-ev", -2_000, counterparty = "---"),
            // Multiple expenses of same amount: two match -> tie at score 6 -> null
            booking("e-dup-both", -2_000, counterparty = "BueroPartner GmbH", description = "PapierWelt"),
            // Duplicate normalized merchants ("CloudHost" and "cloud-host!") both match -> tie at 6 -> null
            booking("e-same-m-tie", -3_000, counterparty = "CloudHost"),
            // Duplicate normalized merchants don't match, third unique merchant does -> wins!
            booking("e-same-other-win", -3_000, counterparty = "BahnCard"),
            // Both duplicate merchant AND third merchant match -> tie at 6 -> null
            booking("e-same-all-tie", -3_000, counterparty = "CloudHost", description = "BahnCard"),
            // merchant.contains(evidence) requires evidence.length >= 4: length 3 must NOT match, length 4 MUST match
            booking("e-len3", -4_000, counterparty = "Aut"),
            booking("e-len4", -4_000, counterparty = "Auto"),
            // Claimed by existing transaction or ExpensePayment -> null
            booking("e-claimer", -5_000, counterparty = "ClaimedByTx", matchedExpenseId = "claimed-tx"),
            booking("e-after-tx-claim", -5_000, counterparty = "ClaimedByTx"),
            booking("e-after-pay-claim", -6_000, counterparty = "ClaimedByPay"),
            // All merchants empty after letters() -> always ties at 1 -> null
            booking("e-all-empty", -7_000, counterparty = "Something")
        )
        assertEquivalent(txs, emptyList(), expenses, payments, label = "expenses")

        // Duplicate identical Expense objects must tie and return null
        val dupExp = expense("same-id", "SoloShop", 8_888)
        assertEquivalent(
            listOf(booking("e-dup-obj", -8_888, counterparty = "SoloShop")),
            emptyList(),
            listOf(dupExp, dupExp),
            label = "duplicate-expenses"
        )
        assertNull(ExpenseMatcher(listOf(dupExp, dupExp)).match(booking("e-dup-obj", -8_888, counterparty = "SoloShop")))
    }

    @Test fun bankMatchesFindFiltersUndecidedAndKeepsLastOnDuplicateIds() {
        val inv1 = invoice("i1", number = "RE-1", customer = "Kunde A", amountCents = 1_000)
        val inv2 = invoice("i2", number = "RE-2", customer = "Kunde B", amountCents = 2_000)
        val exp1 = expense("e1", "Shop A", 1_000)

        val txs = listOf(
            // Blank/whitespace userClassification is still undecided
            booking("blank-ws", 1_000, description = "RE-1", userClassification = "   "),
            // Classified is skipped
            booking("classified", 1_000, description = "RE-1", userClassification = "Privat"),
            // Already matched is skipped
            booking("matched-inv", 1_000, description = "RE-1", matchedInvoiceId = "i1"),
            booking("matched-exp", -1_000, counterparty = "Shop A", matchedExpenseId = "other"),
            // Duplicate transaction id: first matches inv1, second matches nothing -> keeps inv1
            booking("dup-keep", 1_000, description = "RE-1"),
            booking("dup-keep", 500, description = "No match"),
            // Duplicate transaction id: first matches inv1, second matches inv2 -> keeps inv2
            booking("dup-overwrite", 1_000, description = "RE-1"),
            booking("dup-overwrite", 2_000, description = "RE-2")
        )
        assertEquivalent(txs, listOf(inv1, inv2), listOf(exp1), label = "find-filters-and-dups")
    }

    @Test fun matchesLegacyOnManyGeneratedAccountsWithFixedSeed() {
        val rng = Random(20261225L)
        val wordPool = listOf(
            "", "   ", "---", "(AG)", "#42", "A.", "A·B", "RE\\E.*+?\\Q",
            "RE-1", "RE-10", "RE-100", "RE-2026-0001", "RE-2026-0010",
            "Alpha", "Alpha GmbH", "Alpha GmbH Nord", "Max", "Maximal",
            "Bäckerei Müller", "BÄCKEREI MÜLLER", "Großhandel Weiß", "GROẞHANDEL",
            "İstanbul", "I\u0307stanbul", "Işık", "de\u017Fk", "\u212Aelvin", "\uFB01rma",
            "ΟΔΟΣ", "οδος", "οδοσ", "a\u03B9b", "a\u0345b",
            "Cafe\u0301", "Café", "Cafe", "\u0301Mark",
            "\uD801\uDC00\uD801\uDC01", "\uD801\uDC28\uD801\uDC29",
            "Shop\uD83D\uDE00Berlin", "RE-1²", "RE-1Ⅻ", "\uD800broken",
            "Musterfirma 1 GmbH", "Musterfirma 2 GmbH", "Musterfirma 10 GmbH"
        )
        val merchantPool = listOf(
            "", "   ", "---", "Papierladen", "Papier-Laden!", "BueroPartner", "Buero",
            "Bäckerei", "Großhandel", "GROSSHANDEL", "İstanbul", "Işık", "Shop A", "Shop AB", "Shop ABC"
        )
        val statuses = listOf("Versendet", "Versendet", "Teilbezahlt", "Entwurf", "Bezahlt")
        val amounts = listOf(0L, 1L, 500L, 1_000L, 2_500L, 5_000L, 10_000L, Long.MAX_VALUE, Long.MIN_VALUE)
        val separators = listOf(" ", "-", ".", "/", "_", "²", "Ⅻ", "\u0301", "😀", "(", ")", "·", "")

        fun pickText(): String {
            val parts = rng.nextInt(0, 4)
            if (parts == 0) return ""
            return buildString {
                repeat(parts) { idx ->
                    if (idx > 0) append(separators[rng.nextInt(separators.size)])
                    append(wordPool[rng.nextInt(wordPool.size)])
                }
            }
        }

        repeat(250) { account ->
            val invoiceCount = rng.nextInt(0, 25)
            val invoices = List(invoiceCount) { i ->
                val amount = amounts[rng.nextInt(amounts.size)]
                val paid = when (rng.nextInt(5)) {
                    0 -> 0L
                    1 -> 500L
                    2 -> amount
                    3 -> -100L
                    else -> 1L
                }
                val number = wordPool[rng.nextInt(wordPool.size)]
                val customer = if (rng.nextInt(8) == 0) number else wordPool[rng.nextInt(wordPool.size)]
                invoice(
                    id = if (rng.nextInt(15) == 0 && i > 0) "inv-${i - 1}" else "inv-$i",
                    number = number,
                    customer = customer,
                    amountCents = amount,
                    paidCents = paid,
                    status = statuses[rng.nextInt(statuses.size)]
                )
            }
            val expenseCount = rng.nextInt(0, 20)
            val expenses = List(expenseCount) { i ->
                expense(
                    id = if (rng.nextInt(15) == 0 && i > 0) "exp-${i - 1}" else "exp-$i",
                    merchant = merchantPool[rng.nextInt(merchantPool.size)],
                    amountCents = amounts[rng.nextInt(amounts.size)]
                )
            }
            val payments = expenses.filter { rng.nextInt(6) == 0 }.map {
                ExpensePayment(expenseId = it.id, amountCents = it.amountCents, date = defaultDate)
            }
            val txCount = rng.nextInt(0, 30)
            val txs = List(txCount) { i ->
                val rawAmount = amounts[rng.nextInt(amounts.size)]
                val signedAmount = if (rng.nextBoolean()) rawAmount else if (rawAmount == Long.MIN_VALUE) Long.MIN_VALUE else -rawAmount
                val id = if (rng.nextInt(20) == 0 && i > 0) "tx-${i - 1}" else "tx-$i"
                booking(
                    id = id,
                    amountCents = signedAmount,
                    counterparty = if (signedAmount < 0 && rng.nextBoolean()) merchantPool[rng.nextInt(merchantPool.size)] else pickText(),
                    description = pickText(),
                    reference = pickText(),
                    matchedInvoiceId = if (rng.nextInt(12) == 0 && invoices.isNotEmpty()) invoices[rng.nextInt(invoices.size)].id else null,
                    matchedExpenseId = if (rng.nextInt(12) == 0 && expenses.isNotEmpty()) expenses[rng.nextInt(expenses.size)].id else null,
                    userClassification = when (rng.nextInt(10)) {
                        0 -> "Privat"
                        1 -> "   "
                        else -> ""
                    }
                )
            }
            assertEquivalent(txs, invoices, expenses, payments, label = "seed-account-$account")
        }
    }

    @Test fun matchesLegacyOnLargerUntidyAndTidyAccounts() {
        val customers = List(40) { "Musterfirma ${it + 1} GmbH" }
        val merchants = listOf("Papierladen", "Hosting Beispiel", "Bahnreise", "Softwarehaus", "Coworking Mitte", "Telefonie Nord")
        for (untidy in listOf(false, true)) {
            val invoices = List(300) { i ->
                val cents = 25_000L + (i % 150) * 1_190L
                val open = if (untidy) i % 3 == 0 else i < 12
                invoice(
                    id = "inv-$i",
                    number = "RE-%04d".format(300 - i),
                    customer = customers[i % 40],
                    amountCents = cents,
                    paidCents = if (open) 0L else cents,
                    status = if (open) "Versendet" else "Bezahlt"
                )
            }
            val expenses = List(600) { i ->
                expense(id = "exp-$i", merchant = merchants[i % 6], amountCents = 990L + (i % 200) * 37L)
            }
            val transactions = List(1_500) { i ->
                when {
                    i % 10 == 0 -> invoices[i / 10].let {
                        booking("tx-$i", it.amountCents, it.customer, "Rechnung ${it.number}", "E2E-$i", matchedInvoiceId = it.id.takeIf { _ -> !untidy && i >= 120 })
                    }
                    i % 5 == 1 -> expenses[i / 5].let {
                        booking("tx-$i", -it.amountCents, it.merchant, "Kartenzahlung $i", "E2E-$i", matchedExpenseId = it.id.takeIf { _ -> !untidy && i >= 100 })
                    }
                    else -> booking("tx-$i", -(500L + i % 4_000), "Laden ${i % 90}", "Kartenzahlung $i", "E2E-$i", userClassification = if (!untidy && i > 60) "Privat" else "")
                }
            }
            assertEquivalent(transactions, invoices, expenses, label = if (untidy) "untidy-large" else "tidy-large")
        }
    }

    /** Plain copy of the original BankMatches / InvoiceMatcher / ExpenseMatcher before optimization. */
    private class LegacyBankMatches(private val invoices: Map<String, Invoice>, private val expenses: Map<String, Expense>) {
        val size get() = invoices.size + expenses.size
        fun invoiceFor(transaction: BankTransaction) = invoices[transaction.id]
        fun expenseFor(transaction: BankTransaction) = expenses[transaction.id]
        operator fun contains(transaction: BankTransaction) = transaction.id in invoices || transaction.id in expenses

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

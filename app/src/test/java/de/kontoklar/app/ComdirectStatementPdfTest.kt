package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComdirectStatementPdfTest {
    private fun report(giroClosing: String = "+1.087,50") = """
        Finanzreport Nr. 2 per 28.02.2026 - Seite 1
        Kundennummer 1234567
        comdirect – eine Marke der Commerzbank AG
        25449 Quickborn
        Girokonto DE89 3704 0044 0532 0130 00 $giroClosing
        Tagesgeld PLUS-Konto DE02 1203 0000 0000 2020 51 +5,00
        Tagesgeld PLUS-Konto DE75 5121 0800 1245 1261 99 +6,00
        Visa-Karte 4111 11XX XXXX 1111 -30,00
        Gesamtsaldo +1.068,50
        Girokonto Dispositionskredit 0 EUR
        Buchungstag
        Valuta
        Vorgang
        Referenz
        Auftraggeber/Empfänger
        IBAN/BIC
        Buchungstext Ausgang
        Eingang
        Alter Saldo 31.01.2026 +100,00
        04.02.2026
        05.02.2026
        Lastschrift /
        Belastung
        AB1C23DE4FGH
        56IJ/1
        Trade Republic Bank GmbH
        DE75512108001245126199
        TESTDEFFXXX
        Rechnung 4711
        -12,50
        Finanzreport Nr. 2 per 28.02.2026 - Seite 2
        Kundennummer 1234567
        06.02.2026
        06.02.2026
        Übertrag /
        Überweisung
        ZZ1C23DE4FGH
        99IJ/2
        Beispiel GmbH
        +1.000,00
        Neuer Saldo 28.02.2026 $giroClosing
        Tagesgeld PLUS-Konto
        Alter Saldo 31.01.2026 +4,00
        27.02.2026
        27.02.2026
        Zinsen
        +1,00
        Neuer Saldo 28.02.2026 +5,00
        Tagesgeld PLUS-Konto
        Alter Saldo 31.01.2026 +4,00
        27.02.2026
        27.02.2026
        Zinsen
        +2,00
        Neuer Saldo 28.02.2026 +6,00
        Visa-Karte
        Alter Saldo 31.01.2026 +0,00
        27.02.2026
        27.02.2026
        Kartenzahlung
        -30,00
        Neuer Saldo 28.02.2026 -30,00
    """.trimIndent()

    @Test fun readsBookingBlocksPerAccountEvenWhenAnotherBankIsThePayee() {
        val parsed = parseBankStatementText(report())

        assertEquals(listOf("2026-02-04", "2026-02-06"), parsed.transactions.map { it.date }.take(2))
        assertEquals(listOf(-1_250L, 100_000L, 100L, 200L, -3_000L), parsed.transactions.map { it.amountCents })
        assertEquals(
            listOf("DE89370400440532013000", "DE89370400440532013000", "DE02120300000000202051", "DE75512108001245126199", ""),
            parsed.transactions.map { it.accountIban }
        )
        assertEquals(listOf("Trade Republic Bank GmbH", "Beispiel GmbH"), parsed.transactions.map { it.counterparty }.take(2))
        assertEquals("AB1C23DE4FGH56IJ/1", parsed.transactions.first().reference)
        assertTrue(parsed.transactions.first().description.contains("Rechnung 4711"))
    }

    @Test fun refusesReportsThatDoNotAddUp() {
        val message = runCatching { parseBankStatementText(report(giroClosing = "+1.087,51")) }.exceptionOrNull()?.message.orEmpty()

        assertTrue(message.contains("Endsaldo"))
    }

    /** One booking of 1,00 per section, given as heading and closing balance. */
    private fun sections(overview: String, vararg sections: Pair<String, String>) = "Finanzreport Nr. 2 per 28.02.2026\ncomdirect\n$overview\n" +
        sections.joinToString("\n") { (heading, closing) ->
            "$heading\nAlter Saldo 31.01.2026 +0,00\n27.02.2026\n27.02.2026\nBuchung\n$closing\nNeuer Saldo 28.02.2026 $closing"
        }

    @Test fun assignsSectionsToTheAccountWithTheSameClosingBalance() {
        val savings = "Tagesgeld PLUS-Konto DE02 1203 0000 0000 2020 51 +5,00\nTagesgeld PLUS-Konto DE75 5121 0800 1245 1261 99 +6,00"
        val onlySecond = parseBankStatementText(sections(savings, "Tagesgeld PLUS-Konto" to "+6,00"))
        assertEquals("DE75512108001245126199", onlySecond.transactions.single().accountIban)

        val card = parseBankStatementText(
            sections("Girokonto DE89 3704 0044 0532 0130 00 +7,00\nVisa-Karte 4111 11XX XXXX 1111 -30,00", "Girokonto Dispositionskredit 0 EUR\nVisa-Karte" to "-30,00")
        )
        assertEquals("", card.transactions.single().accountIban)
    }

    @Test fun refusesAccountsThatCannotBeToldApart() {
        val twins = "Tagesgeld PLUS-Konto DE02 1203 0000 0000 2020 51 +5,00\nTagesgeld PLUS-Konto DE75 5121 0800 1245 1261 99 +5,00"
        val message = runCatching { parseBankStatementText(sections(twins, "Tagesgeld PLUS-Konto" to "+5,00")) }.exceptionOrNull()?.message.orEmpty()

        assertTrue(message.contains("nicht unterscheiden"))
    }
}

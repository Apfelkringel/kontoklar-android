package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeRepublicStatementPdfTest {
    private val nbsp = "\u00a0"

    @Test fun importsC24StatementRowsAndContinuationLines() {
        val text = """
            C24 Bank GmbH
            C24 Smartkonto
            IBAN: DE89370400440532013000
            Kontoauszug 05/2026 Kontostand 1.973,24 €
            Transaktionsübersicht
            Buchung Valuta Transaktionsinformation Betrag
            29.05. 29.05. Online-Kartenzahlung -91,27 €
            Supermarkt Beispiel
            28.05. 28.05. Überweisung +7.522,77 €
            Kundin GmbH
            IBAN: DE02120300000000202051 / BIC: TESTDEFFXXX
            Zusammenfassung
            Startsaldo 1.000,00 €
            Endsaldo 8.431,50 €
            C24 Bank GmbH Seite 1 von 1
        """.trimIndent()

        val parsed = parseC24StatementText(text)

        assertEquals(2, parsed.transactions.size)
        assertEquals(-9_127L, parsed.transactions[0].amountCents)
        assertEquals("2026-05-29", parsed.transactions[0].date)
        assertTrue(parsed.transactions[0].description.contains("Supermarkt Beispiel"))
        assertEquals(752_277L, parsed.transactions[1].amountCents)
        assertEquals("Kundin GmbH", parsed.transactions[1].counterparty)
    }

    @Test fun importsCurrentStatementRowsWithIncomingOutgoingAndBalances() {
        val text = """
            TRADE REPUBLIC BANK GMBH
            ACCOUNT STATEMENT
            ACCOUNT TRANSACTIONS
            DATE TYPE DESCRIPTION MONEY IN MONEY OUT BALANCE
            01 Apr 2026 Transfer Incoming transfer from MAIN BANK €800.00 €800.00
            02 Apr 2026 Card Transaction Supermarket €42.90 €757.10
            03 Apr 2026 Interest Interest payment €3.34 €760.44
            04 Apr 2026 Interest Interest payment €1,234.56 €1,995.00
        """.trimIndent()

        val parsed = parseTradeRepublicStatementText(text)

        assertEquals(4, parsed.transactions.size)
        assertEquals("2026-04-01", parsed.transactions[0].date)
        assertEquals(80_000L, parsed.transactions[0].amountCents)
        assertEquals(-4_290L, parsed.transactions[1].amountCents)
        assertEquals(334L, parsed.transactions[2].amountCents)
        assertEquals(123_456L, parsed.transactions[3].amountCents)
    }

    @Test fun importsLegacyGermanStatementAndExtractsIban() {
        val text = """
            TRADE REPUBLIC BANK GMBH
            KONTOAUSZUG zum 2020-03-31
            Aufstellung über die Buchungen in Deinem Verrechnungskonto DE02120300000000202051.
            BUCHUNGEN
            BUCHUNGSTAG / BUCHUNGSTEXT BETRAG IN EUR
            03.01.2020 Accepted PayIn: Absender to Empfänger 100,00
            02.01.2020
            08.01.2020 Ausführung Handel Direktkauf Aktie -1.478,00
        """.trimIndent()

        val parsed = parseTradeRepublicStatementText(text)

        assertEquals(listOf("DE02120300000000202051"), parsed.accountIbans)
        assertEquals(2, parsed.transactions.size)
        assertEquals(10_000L, parsed.transactions[0].amountCents)
        assertEquals(-147_800L, parsed.transactions[1].amountCents)
        assertEquals("2020-01-08", parsed.transactions[1].date)
    }

    @Test fun rejectsOtherPdfsAndAmbiguousDirectionInsteadOfGuessing() {
        assertTrue(runCatching { parseTradeRepublicStatementText("An unrelated PDF") }.isFailure)
        val ambiguous = """
            TRADE REPUBLIC BANK GMBH
            ACCOUNT TRANSACTIONS
            DATE TYPE DESCRIPTION MONEY IN MONEY OUT BALANCE
            01 Apr 2026 Transfer Internal transfer €10.00 €90.00
        """.trimIndent()
        assertTrue(runCatching { parseTradeRepublicStatementText(ambiguous) }.isFailure)
    }

    @Test fun importsC24BookingsWhoseAmountFollowsTheDetailsAndSpansPages() {
        val parsed = parseBankStatementText("""
            Erika Beispiel
            Musterweg 1
            C24 Smartkonto
            Girokonto
            IBAN: DE89 3704 0044 0532 0130 00
            BIC: TESTDEFFXXX
            Kontoauszug 01/2026
            Kontostand 1.089,98 €
            Transaktionsübersicht
            Buchung Valuta Transaktionsinformation Betrag
            02.01. 31.12. SEPA-Überweisung
            Trade Republic Bank
            IBAN: DE02120300000000202051
            -10,00 €
            30.12. 30.12. Zinsen
            C24 Bank
            01/2026
            C24 Bank GmbH
            Musterplatz 1
            Seite 1 von 2
            C24 Smartkonto
            Buchung Valuta Transaktionsinformation Betrag
            +1.000,00${nbsp}€
            Zusammenfassung
            Startsaldo 99,98 €
            Kontobelastungen -10,00 €
            Kontogutschriften +1.000,00 €
            Endsaldo 1.089,98 €
            Rechnungsabschluss
            Zusammenfassung
            Startsaldo 1,00 €
            Endsaldo 2,00 €
        """.trimIndent())

        assertEquals(listOf("DE89370400440532013000"), parsed.accountIbans)
        assertEquals(listOf("2026-01-02", "2025-12-30"), parsed.transactions.map { it.date })
        assertEquals(listOf(-1_000L, 100_000L), parsed.transactions.map { it.amountCents })
        assertEquals(listOf("Trade Republic Bank", "C24 Bank"), parsed.transactions.map { it.counterparty })
    }

    @Test fun keepsBookingsOfPocketsWithoutIbanApart() {
        fun statement(pocket: String) = parseBankStatementText("""
            $pocket
            Tagesgeldpocket
            Kontoauszug 09/2026
            Transaktionsübersicht
            Buchung Valuta Transaktionsinformation Betrag
            30.09. 30.09. Zinsen
            +0,02 €
            Zusammenfassung
            Startsaldo 0,00 €
            Endsaldo 0,02 €
            C24 Bank GmbH
        """.trimIndent()).transactions.single().id

        assertEquals(statement("Urlaub"), statement("Urlaub"))
        assertNotEquals(statement("Urlaub"), statement("Auto"))
    }

    @Test fun refusesStatementsThatDoNotAddUpAndNamesEmptyOnes() {
        fun statement(row: String, closing: String) = runCatching {
            parseBankStatementText("""
                C24 Bank GmbH
                Kontoauszug 09/2026
                Transaktionsübersicht
                Buchung Valuta Transaktionsinformation Betrag
                $row
                Zusammenfassung
                Startsaldo 1,00 €
                Endsaldo $closing €
            """.trimIndent())
        }.exceptionOrNull()?.message.orEmpty()

        assertTrue(statement("30.09. 30.09. Zinsen +0,02 €", "1,03").contains("Endsaldo"))
        assertEquals(NO_STATEMENT_BOOKINGS, statement("30.09. 30.09. Abschluss +0,00 €", "1,00"))
        val firstPageOnly = "C24 Bank GmbH\nKontoauszug 09/2026\nTransaktionsübersicht\n30.09. 30.09. Zinsen +0,02 €"
        assertTrue(runCatching { parseBankStatementText(firstPageOnly) }.exceptionOrNull()?.message.orEmpty().contains("unvollständig"))
        assertEquals(NO_STATEMENT_BOOKINGS, statement("Keine Transaktionen im Zeitraum vorhanden", "1,00"))
    }

    @Test fun readsTradeRepublicDirectionFromTheBalanceAcrossSplitRowsAndPages() {
        val parsed = parseBankStatementText("""
            TRADE REPUBLIC BANK GMBH   MUSTERSTRASSE 1 10119 BERLIN
            DATUM 01 Nov. 2026 - 30 Nov. 2026
            IBAN DE02120300000000202051
            BIC TESTDEBBXXX
            KONTOÜBERSICHT
            PRODUKT ANFANGSSALDO ZAHLUNGSEINGANG ZAHLUNGSAUSGANG ENDSALDO
            Cashkonto 10,00 € 1.054,40 € 1.071,40 € -7,00 €
            UMSATZÜBERSICHT
            DATUM TYP BESCHREIBUNG ZAHLUNGSEINGANG ZAHLUNGSAUSGANG SALDO
            01${' '}
            Nov.${' '}
            2026
            Bonus Saveback cash reward 4,40${nbsp}€ 14,40${nbsp}€
            TRADE REPUBLIC BANK GMBH  MUSTERSTRASSE 1 10119 BERLIN
            Trade Republic Bank GmbH
            Erstellt am 2026-12-01 Seite   1 von 2
            DATUM TYP BESCHREIBUNG ZAHLUNGSEINGANG ZAHLUNGSAUSGANG SALDO
            02${' '}
            Nov.${' '}
            2026
            Handel
            Sell trade DE0001234567 Beispiel AG, quantity:${' '}
            2.500000
            1.050,00 € 1.064,40 €
            03${' '}
            Nov.${' '}
            2026
            Überweisung Outgoing transfer for Erika Beispiel (DE89370400440532013000) 1.071,40 € -7,00 €
            BARMITTELÜBERSICHT
            30 Nov. 2026 Musterbank -7,00 €
        """.trimIndent())

        assertEquals(listOf(440L, 105_000L, -107_140L), parsed.transactions.map { it.amountCents })
        assertEquals(listOf("2026-11-01", "2026-11-02", "2026-11-03"), parsed.transactions.map { it.date })
        assertEquals("Erika Beispiel", parsed.transactions.last().counterparty)
        assertEquals(listOf("DE02120300000000202051"), parsed.accountIbans)
    }

    @Test fun readsTradeRepublicRowsWithBothColumnsAndIgnoresForeignIbans() {
        val parsed = parseBankStatementText("""
            TRADE REPUBLIC BANK GMBH
            DATE TYPE DESCRIPTION MONEY IN MONEY OUT BALANCE
            01 Apr 2026 Transfer Incoming transfer from Erika (DE89370400440532013000) €800.00 €0.00 €800.00
            02 Apr 2026 Card Transaction Shop €0.00 €42.90 €757.10
            03 Apr 2026 Card Transaction Shop -€7.10 €750.00
        """.trimIndent())

        assertEquals(listOf(80_000L, -4_290L, -710L), parsed.transactions.map { it.amountCents })
        assertEquals(emptyList<String>(), parsed.accountIbans)
    }

    @Test(timeout = 5_000) fun staysFastOnVeryLongLines() {
        val line = "01 Nov. 2026 x" + " ".repeat(200_000) + "y"
        assertTrue(runCatching { parseBankStatementText("TRADE REPUBLIC BANK GMBH\nDATUM TYP BESCHREIBUNG\n$line") }.isFailure)
    }

    @Test fun readsC24HeaderWithBicAndBookingsAcrossTheYearEnd() {
        val parsed = parseBankStatementText("""
            C24 Bank GmbH
            IBAN: DE89370400440532013000 / BIC: TESTDEFFXXX
            Kontoauszug 12/2026
            Transaktionsübersicht
            02.01. 31.12. Zinsen +0,02 €
            Zusammenfassung
            Startsaldo 0,00 €
            Endsaldo 0,02 €
        """.trimIndent())

        assertEquals("2027-01-02", parsed.transactions.single().date)
        assertEquals("DE89370400440532013000", parsed.transactions.single().accountIban)
    }
}

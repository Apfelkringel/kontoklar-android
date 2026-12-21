package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.time.YearMonth

class BankStatementCsvTest {
    @Test fun monthlyBankSummaryRespectsMonthBoundariesAndClassifications() {
        fun transaction(date: String, amount: Long, classification: String = "") = BankTransaction("$date-$amount", "", date, "", "", amount, "", userClassification = classification)
        val summary = bankMonthSummary(
            listOf(
                transaction("2026-01-31", 100_00L, "Geschäftliche Einnahme · ohne Rechnung"),
                transaction("2026-02-01", -20_00L, "Geschäftliche Ausgabe · ohne Beleg"),
                transaction("2026-02-28", -5_00L)
            ),
            YearMonth.of(2026, 2)
        )
        assertEquals(0L, summary.incomeMinor)
        assertEquals(25_00L, summary.expenseMinor)
        assertEquals(-25_00L, summary.netMinor)
        assertEquals(2, summary.transactionCount)
        assertEquals(1, summary.classifiedCounts["Geschäftliche Ausgabe · ohne Beleg"])
        assertEquals(1, summary.classifiedCounts["Nicht gekennzeichnet"])
    }

    @Test fun overviewTotalsDoNotMixCurrencies() {
        val accounts = listOf(
            BankAccountSummary("eur", "local", "EUR", "CHECKING", "EUR", 10_000L, ""),
            BankAccountSummary("usd", "local", "USD", "CHECKING", "USD", 99_999L, "")
        )
        val positions = listOf(
            BankSecurityPosition("eur-pos", "eur", "local", "ETF", "IE00", "", 1.0, "Stück", "", null, "", 20_000L, "EUR", null, ""),
            BankSecurityPosition("usd-pos", "eur", "local", "ETF", "US00", "", 1.0, "Stück", "", null, "", 88_888L, "USD", null, "")
        )

        assertEquals(BankEuroTotals(10_000L, 20_000L), euroBankTotals(accounts, positions))
    }

    @Test fun importsC24CsvWithQuotedSeparatorsAndGermanAmounts() {
        val csv = """Transaktionstyp;Buchungsdatum;Betrag;Zahlungsempfänger;IBAN;Verwendungszweck;Beschreibung
            SEPA-Überweisung;16.09.2026;-1.234,56;Lieferant GmbH;DE89370400440532013000;Rechnung 42;"Material; dringend"
            Gutschrift;2026-09-17;250,00;Kundin;DE02120300000000202051;RE-8;Überweisung
        """.trimIndent()

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(2, parsed.transactions.size)
        assertEquals("the IBAN column names the other party", emptyList<String>(), parsed.accountIbans)
        assertEquals(-123456L, parsed.transactions[0].amountCents)
        assertEquals("2026-09-16", parsed.transactions[0].date)
        assertEquals("Lieferant GmbH", parsed.transactions[0].counterparty)
        assertTrue(parsed.transactions[0].description.contains("Material; dringend"))
        assertEquals(25_000L, parsed.transactions[1].amountCents)
    }

    @Test fun importsC24ToStarmoneyCommunityExportColumns() {
        val csv = "Transaktionstyp;Buchungsdatum;Betrag;Zahlungsempfänger;IBAN;BIC;Verwendungszweck;Beschreibung;Kategorie;Unterkategorie\n" +
            "Kartenzahlung;03.08.2026;-4,99;Bäckerei Müller;DE89370400440532013000;TESTDEFFXXX;Frühstück;Kartenzahlung;Lebensmittel;Bäckerei\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(1, parsed.transactions.size)
        assertEquals(-499L, parsed.transactions.single().amountCents)
        assertEquals("2026-08-03", parsed.transactions.single().date)
        assertEquals("Bäckerei Müller", parsed.transactions.single().counterparty)
        assertTrue(parsed.transactions.single().description.contains("Frühstück"))
        assertTrue(parsed.transactions.single().description.contains("Kartenzahlung"))
    }

    @Test fun importsComdirectCsvWithBomAndSemicolonDecimal() {
        val csv = "\uFEFF\"Buchungstag\";\"Wertstellung (Valuta)\";\"Vorgang\";\"Buchungstext\";\"Umsatz in EUR\"\r\n" +
            "\"15.09.2026\";\"15.09.2026\";\"SEPA-Lastschrift\";\"Empfänger: Stadtwerke\";\"-87,42\"\r\n"

        val parsed = parseBankStatement(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(1, parsed.transactions.size)
        assertEquals(-8_742L, parsed.transactions.single().amountCents)
        assertEquals("2026-09-15", parsed.transactions.single().date)
        assertTrue(parsed.transactions.single().description.contains("SEPA-Lastschrift"))
        assertTrue(parsed.transactions.single().description.contains("Empfänger: Stadtwerke"))
    }

    @Test fun importsLegacyIso885915ComdirectCsv() {
        val csv = "Buchungstag;Vorgang;Betrag;Zahlungsempfänger;Verwendungszweck\n" +
            "16.09.2026;Kartenzahlung;-12,50;Müller €;Café\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(java.nio.charset.Charset.forName("ISO-8859-15"))))

        assertEquals(1, parsed.transactions.size)
        assertEquals("Müller €", parsed.transactions.single().counterparty)
        assertTrue(parsed.transactions.single().description.contains("Café"))
    }

    @Test fun importsPytrTradeRepublicExportLocally() {
        val csv = "Date;Type;Value;Name;ISIN;Shares;Taxes;Fees\n" +
            "2026-09-16;Deposit;1000.00;Eigene Einzahlung;;;;\n" +
            "2026-09-17;Dividend;12,34;ETF Ausschüttung;IE00B4L5Y983;0.42;1,23;0,00\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(2, parsed.transactions.size)
        assertEquals(100_000L, parsed.transactions[0].amountCents)
        assertEquals("Eigene Einzahlung", parsed.transactions[0].counterparty)
        assertTrue(parsed.transactions[1].description.contains("Dividend"))
        assertEquals(1_234L, parsed.transactions[1].amountCents)
    }

    @Test fun importsGermanPytrExportWithIsoTimestampAndLocalizedHeaders() {
        val csv = "Datum;Typ;Wert;Notiz;ISIN;Stück;Gebühren;Steuern\n" +
            "2026-09-16T16:32:07;Kartenzahlung;-3.002,80;Supermarkt;;;;\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(1, parsed.transactions.size)
        assertEquals("2026-09-16", parsed.transactions.single().date)
        assertEquals(-300_280L, parsed.transactions.single().amountCents)
        assertEquals("Supermarkt", parsed.transactions.single().counterparty)
        assertTrue(parsed.transactions.single().description.contains("Kartenzahlung"))
    }

    @Test fun importsNativeTradeRepublicCsvWithNetAmountAndStableId() {
        val csv = "datetime,date,category,type,asset_class,name,symbol,shares,price,amount,fee,tax,currency,transaction_id,counterparty_name,payment_reference,description\n" +
            "2026-09-17T10:00:00Z,2026-09-17,TRADING,BUY,STOCK,ETF,IE00B4L5Y983,1,100.00,-100.00,-1.00,-0.25,EUR,tr-42,,,Sparplan\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertEquals(1, parsed.transactions.size)
        assertEquals(-10_125L, parsed.transactions.single().amountCents)
        assertTrue(parsed.transactions.single().description.contains("BUY"))
        assertTrue(parsed.transactions.single().description.contains("Sparplan"))
        assertEquals("", parsed.transactions.single().reference)
        assertEquals(1, parsed.securities.size)
        assertEquals("IE00B4L5Y983", parsed.securities.single().isin)
        assertEquals(1.0, parsed.securities.single().quantityNominal!!, 0.000001)
        assertEquals(10_000L, parsed.securities.single().marketValueMinor)

        val duplicate = parseBankStatementCsv(ByteArrayInputStream(csv.replace("ETF", "Anderer Name").toByteArray(Charsets.UTF_8)))
        assertEquals(parsed.transactions.single().id, duplicate.transactions.single().id)
    }

    @Test fun keepsNativeTradeRepublicPositionRowsWhenCashAmountIsBlank() {
        val csv = "datetime,date,category,type,asset_class,name,symbol,shares,price,amount,fee,tax,currency,transaction_id\n" +
            "2026-09-17T10:00:00Z,2026-09-17,TRADING,BUY,STOCK,ETF,IE00B4L5Y983,2,100.00,,,EUR,tr-blank\n"

        val parsed = parseBankStatementCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))

        assertTrue(parsed.transactions.isEmpty())
        assertEquals(1, parsed.securities.size)
        assertEquals(2.0, parsed.securities.single().quantityNominal!!, 0.000001)
    }

    @Test fun rejectsUnknownExportsAndRowsWithInvalidAmounts() {
        val unknown = "name;sum\nA;12,00"
        assertTrue(runCatching { parseBankStatementCsv(ByteArrayInputStream(unknown.toByteArray())) }.isFailure)
        val invalid = "Buchungstag;Vorgang;Umsatz in EUR\n16.09.2026;Überweisung;falsch"
        assertTrue(runCatching { parseBankStatementCsv(ByteArrayInputStream(invalid.toByteArray())) }.isFailure)
    }

    @Test fun importsC24StyleXlsxWithSharedStringsAndExcelDateSerials() {
        val workbook = ByteArrayOutputStream()
        ZipOutputStream(workbook).use { zip ->
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.write("""<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Transactions" sheetId="1" r:id="rId9"/></sheets></workbook>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
            zip.write("""<Relationships><Relationship Id="rId9" Target="worksheets/export.xml"/></Relationships>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zip.write("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>Buchungsdatum</t></si><si><t>Betrag</t></si><si><t>Zahlungsempfänger</t></si><si><t>Verwendungszweck</t></si><si><t>15.09.2026</t></si><si><t>Lieferant GmbH</t></si><si><t>Rechnung 42</t></si></sst>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/export.xml"))
            zip.write("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c><c r="D1" t="s"><v>3</v></c></row><row r="2"><c r="A2"><v>46280</v></c><c r="B2"><v>-1234.56</v></c><c r="C2" t="s"><v>5</v></c><c r="D2" t="s"><v>6</v></c></row></sheetData></worksheet>""".toByteArray())
            zip.closeEntry()
        }

        val parsed = parseBankStatement(ByteArrayInputStream(workbook.toByteArray()))

        assertEquals(1, parsed.transactions.size)
        assertEquals("2026-09-15", parsed.transactions.single().date)
        assertEquals(-123_456L, parsed.transactions.single().amountCents)
        assertEquals("Lieferant GmbH", parsed.transactions.single().counterparty)
        assertTrue(parsed.transactions.single().description.contains("Rechnung 42"))
    }

    private fun csv(vararg lines: String) = parseBankStatement(ByteArrayInputStream(lines.joinToString("\n").toByteArray()))

    @Test fun readsThousandsSeparatorsInBothNotationsAndRefusesAmbiguousOnes() {
        fun cents(amount: String) = csv("Buchungstag;Betrag;Verwendungszweck", "16.09.2026;$amount;Test").transactions.single().amountCents

        assertEquals(123_000L, cents("1,230.00"))
        assertEquals(123_456_789L, cents("1.234.567,89"))
        assertEquals(-123_450L, cents("-1.234,5 €"))
        assertEquals(120_000L, cents("1200"))
        assertEquals(1_250L, cents("12.50"))
        assertTrue(runCatching { cents("1.200.00") }.isFailure)
        assertTrue(runCatching { cents("1.234,567.89") }.isFailure)
        assertTrue(runCatching { cents("1E100000000") }.isFailure)
        assertTrue(runCatching { cents("1.200") }.exceptionOrNull()?.message.orEmpty().contains("nicht eindeutig"))
    }

    @Test fun neverReadsTheRunningBalanceAsAnAmount() {
        assertTrue(runCatching { csv("Buchungstag;Saldo nach Buchung;Verwendungszweck", "16.09.2026;1.000,00;Test") }.isFailure)
    }

    @Test fun skipsComdirectPendingBookingsBalanceLinesAndRepeatedHeaders() {
        val header = "\"Buchungstag\";\"Wertstellung (Valuta)\";\"Vorgang\";\"Buchungstext\";\"Umsatz in EUR\";"
        val parsed = csv(
            "\"Umsätze Girokonto\";\"Zeitraum: 30 Tage\";", "\"Neuer Kontostand\";\"87,50 EUR\";", header,
            "\"offen\";\"--\";\"Kartenverfügung\";\" Buchungstext: Laden\";\"-5,00\";",
            "\"15.09.26\";\"15.09.2026\";\"Lastschrift\";\"Auftraggeber: Stadtwerke AG Buchungstext: Abschlag Ref. ABC/1\";\"-12,50\";",
            header, "\"Alter Kontostand\";\"100,00 EUR\";"
        )

        val booking = parsed.transactions.single()
        assertEquals("2026-09-15", booking.date)
        assertEquals("Stadtwerke AG", booking.counterparty)
        assertEquals(-1_250L, booking.amountCents)
    }

    @Test fun importsIngDkbAndN26Layouts() {
        val ing = csv(
            "Umsatzanzeige;Datei erstellt am: 16.09.2026, 10:00", "IBAN;DE89 3704 0044 0532 0130 00", "",
            "Buchung;Wertstellungsdatum;Auftraggeber/Empfänger;Buchungstext;Verwendungszweck;Saldo;Währung;Betrag;Währung",
            "15.09.2026;15.09.2026;Stadtwerke;Lastschrift;Abschlag;987,50;EUR;-12,50;EUR"
        )
        assertEquals(listOf("DE89370400440532013000"), ing.accountIbans)
        assertTrue("the currency behind the amount counts", runCatching {
            csv("Buchung;Auftraggeber/Empfänger;Saldo;Währung;Betrag;Währung", "15.09.2026;Shop;987,50;EUR;-12,50;USD")
        }.exceptionOrNull()?.message.orEmpty().contains("nur EUR"))
        assertEquals("Stadtwerke" to -1_250L, ing.transactions.single().run { counterparty to amountCents })

        val dkb = csv(
            "\"Girokonto\";\"DE89370400440532013000\"", "",
            "\"Buchungsdatum\";\"Wertstellung\";\"Status\";\"Zahlungspflichtige*r\";\"Zahlungsempfänger*in\";\"Verwendungszweck\";\"Umsatztyp\";\"IBAN\";\"Betrag (€)\"",
            "\"15.09.26\";\"15.09.26\";\"Gebucht\";\"Kundin GmbH\";\"Ich\";\"RE-1\";\"Eingang\";\"DE02120300000000202051\";\"100\"",
            "\"15.09.26\";\"15.09.26\";\"Gebucht\";\"Ich\";\"Laden\";\"Einkauf\";\"Ausgang\";\"DE02120300000000202051\";\"-7,25\"",
            "\"16.09.26\";\"\";\"Vorgemerkt\";\"Ich\";\"Laden\";\"Einkauf\";\"Ausgang\";\"\";\"-3,00\""
        )
        assertEquals(listOf("Kundin GmbH" to 10_000L, "Laden" to -725L), dkb.transactions.map { it.counterparty to it.amountCents })
        assertEquals(listOf("DE89370400440532013000"), dkb.accountIbans)

        val n26 = csv(
            "\"Booking Date\",\"Value Date\",\"Partner Name\",\"Partner Iban\",Type,\"Payment Reference\",\"Account Name\",\"Amount (EUR)\"",
            "2026-09-15,2026-09-15,\"Laden, Mitte\",,Presentment,Einkauf,Main,-1.99"
        )
        assertEquals("Laden, Mitte" to -199L, n26.transactions.single().run { counterparty to amountCents })
    }

    @Test fun acceptsNegativeDebitColumnsAndRefusesForeignCurrencies() {
        val parsed = csv("Datum;Zahlungseingang;Zahlungsausgang;Verwendungszweck", "15.09.2026;;-7,00;A", "15.09.2026;8,00;;B", "15.09.2026;;;C")
        assertEquals(listOf(-700L, 800L), parsed.transactions.map { it.amountCents })
        assertTrue(runCatching { csv("Datum;Betrag;Währung", "15.09.2026;7,00;USD") }.exceptionOrNull()?.message.orEmpty().contains("nur EUR"))
    }

    @Test fun subtractsSoldSharesWrittenWithMinusSignAndAcceptsLongPrices() {
        val parsed = csv(
            "datetime,date,category,type,asset_class,name,symbol,shares,price,amount,fee,tax,currency,transaction_id",
            "2026-09-16T10:00:00Z,2026-09-16,TRADING,BUY,STOCK,ETF,IE00B4L5Y983,3.000,24.5650,-73.700000,,,EUR,tr-1",
            "2026-09-17T10:00:00Z,2026-09-17,TRADING,SELL,STOCK,ETF,IE00B4L5Y983,-1.000,25.125,25.120000,,,EUR,tr-2"
        )

        assertEquals(listOf(-7_370L, 2_512L), parsed.transactions.map { it.amountCents })
        assertEquals(2.0, parsed.securities.single().quantityNominal!!, 0.000001)
        assertEquals(2_513L, parsed.securities.single().quoteMinor)
    }

    @Test fun readsExcelFloatNoise() {
        val workbook = ByteArrayOutputStream()
        ZipOutputStream(workbook).use { zip ->
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write("""<worksheet><sheetData><row><c r="A1" t="inlineStr"><is><t>Buchungsdatum</t></is></c><c r="B1" t="inlineStr"><is><t>Betrag</t></is></c></row><row><c r="A2"><v>46280</v></c><c r="B2"><v>12.340000000000001</v></c></row><row><c r="A3"><v>46280</v></c><c r="B3"><v>-1.2E3</v></c><c r="C3"><v>1E100000000</v></c></row></sheetData></worksheet>""".toByteArray())
            zip.closeEntry()
        }

        assertEquals(listOf(1_234L, -120_000L), parseBankStatement(ByteArrayInputStream(workbook.toByteArray())).transactions.map { it.amountCents })
    }

    @Test fun reportsWhatAnImportChanged() {
        val booking = BankTransaction("1", "", "2026-09-15", "", "", 1, "")
        val position = BankSecurityPosition("p", "a", "c", "ETF", "", "", 1.0, "", "", null, "EUR", null, "EUR", null, "")

        assertEquals("1 Depotpositionen aktualisiert. Keine neuen Bankumsätze.", importResultText(ParsedBankStatement(emptyList(), emptyList(), listOf(position)), 0))
        assertEquals("1 Bankumsätze importiert · Konto ••••3000", importResultText(ParsedBankStatement(listOf("DE89370400440532013000"), listOf(booking)), 1))
        assertTrue(importResultText(ParsedBankStatement(emptyList(), listOf(booking)), 0).contains("bereits importiert"))
    }

    @Test fun readsGermanTradeRepublicColumnsAndPrices() {
        val parsed = csv(
            "datetime;date;type;asset_class;name;symbol;shares;price;amount;Gebuehr;currency;transaction_id",
            "2026-09-16T10:00:00Z;2026-09-16;BUY;STOCK;ETF;IE00B4L5Y983;1;100,00;-100,00;-1,00;EUR;tr-1"
        )

        assertEquals(-10_100L, parsed.transactions.single().amountCents)
        assertEquals(10_000L, parsed.securities.single().quoteMinor)
    }
}

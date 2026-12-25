package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BankStatementCsvTest {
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

    @Test fun readsEveryDateNotation() {
        fun date(text: String) = runCatching { csv("Buchungstag;Betrag;Verwendungszweck", "$text;-1,00;Test").transactions.single().date }.getOrNull()

        listOf("16.09.2026", "16.9.26", "16/09/2026", "2026-09-16", "2026-09-16T23:59:59Z", "2026-09-16T10:00:00.5+02:00[Europe/Berlin]", "46281", "46281.75")
            .forEach { assertEquals(it, "2026-09-16", date(it)) }
        listOf("31.02.2026", "2026-02-29", "2026-09-16T25:00:00", "16.09", "20260916", "19999", "Vorgemerkt").forEach { assertEquals(it, null, date(it)) }
    }

    @Test fun readsThousandsSeparatorsInBothNotationsAndRefusesAmbiguousOnes() {
        fun cents(amount: String) = csv("Buchungstag;Betrag;Verwendungszweck", "16.09.2026;$amount;Test").transactions.single().amountCents

        assertEquals(123_000L, cents("1,230.00"))
        assertEquals(123_456_789L, cents("1.234.567,89"))
        assertEquals(-123_450L, cents("-1.234,5 €"))
        assertEquals(120_000L, cents("1200"))
        listOf("1 234,56", "1\u00a0234,56", "1\u202f234,56", "1\u2009234,56", "1'234.56", "1’234.56").forEach { assertEquals(it, 123_456L, cents(it)) }
        assertTrue(runCatching { cents("1\u001f234,56") }.isFailure)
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
            zip.write("""<worksheet><sheetData><row><c r="A1" t="inlineStr"><is><t>Buchungsdatum</t></is></c><c r="B1" t="inlineStr"><is><t>Betrag</t></is></c></row><row><c r="A2"><v>46280</v></c><c r="B2"><v>12.340000000000001</v></c></row><row><c r="A3"><v>46280</v></c><c r="B3"><v>-1.2E3</v></c><c r="C3"><v>1E100000000</v></c></row><row><c r="A4"><v>46280</v></c><c r="B4"><v>1E-16</v></c></row><row><c r="A5"><v>46280.0</v></c><c r="B5"><v>-1000.50</v></c></row></sheetData></worksheet>""".toByteArray())
            zip.closeEntry()
        }

        assertEquals(listOf(1_234L, -120_000L, -100_050L), parseBankStatement(ByteArrayInputStream(workbook.toByteArray())).transactions.map { it.amountCents })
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

    @Test fun withoutMoneyGroupingMatchesOldRegexForEveryBmpCharacter() {
        // Android's java.util.regex.Pattern always enables UNICODE_CHARACTER_CLASS (?U).
        val oldRegex = Regex("(?U)[\\s\\u00a0\\u202f'’]")
        for (code in 0..0xFFFF) {
            val s = "1${code.toChar()}2"
            assertEquals("U+%04X".format(Locale.ROOT, code), s.replace(oldRegex, ""), withoutMoneyGrouping(s))
        }
    }

    @Test fun sha256HexMatchesOldFormattingForAllBytesAndRandomTexts() {
        val allBytes = ByteArray(256) { it.toByte() }
        assertEquals(allBytes.joinToString("") { "%02x".format(it) }, bytesToHex(allBytes))
        val rng = Random(20261225L)
        val pieces = listOf("a", "Z", "0", " ", "\u001f", "ä", "Ö", "ß", "€", "💶", "👨‍👩‍👧‍👦", "\n", "\"", ";")
        val md = MessageDigest.getInstance("SHA-256")
        repeat(1_000) {
            val text = buildString { repeat(rng.nextInt(80)) { append(pieces[rng.nextInt(pieces.size)]) } }
            val expected = md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            assertEquals(expected, sha256Hex(text))
        }
    }

    @Test fun ordinaryDatesAndExcelNumbersMatchOriginalCode() {
        fun oldDate(value: String): String? = runCatching { LocalDate.parse(value.trim()).toString() }.getOrNull()
            ?: runCatching { DateTimeFormatter.ISO_DATE_TIME.parse(value.trim(), LocalDate::from).toString() }.getOrNull()
            ?: runCatching {
                val parts = value.trim().split('.', '/')
                require(parts.size == 3)
                LocalDate.of(parts[2].toInt() + if (parts[2].length == 2) 2000 else 0, parts[1].toInt(), parts[0].toInt()).toString()
            }.getOrNull()
            ?: runCatching {
                val serial = value.trim().toDouble().toLong()
                require(serial in 20_000..100_000)
                LocalDate.of(1899, 12, 30).plusDays(serial).toString()
            }.getOrNull()

        fun oldXlsx(raw: String): String {
            val number = raw.trim().toDoubleOrNull()?.takeIf { kotlin.math.abs(it) < 1e15 } ?: return raw
            return BigDecimal(number).round(MathContext(15)).setScale(15, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }

        val sampleYears = listOf(1900, 1999, 2000, 2024, 2026, 2099, 2100, 2199)
        for (year in sampleYears) {
            var d = LocalDate.of(year, 1, 1)
            val end = LocalDate.of(year, 12, 31)
            while (!d.isAfter(end)) {
                val iso = "%04d-%02d-%02d".format(Locale.ROOT, d.year, d.monthValue, d.dayOfMonth)
                val de4 = "%02d.%02d.%04d".format(Locale.ROOT, d.dayOfMonth, d.monthValue, d.year)
                assertEquals(iso, oldDate(iso), parseBankCsvDate(iso))
                assertEquals(de4, oldDate(de4), parseBankCsvDate(de4))
                if (year in 2000..2099) {
                    val de2 = "%02d.%02d.%02d".format(Locale.ROOT, d.dayOfMonth, d.monthValue, d.year % 100)
                    assertEquals(de2, oldDate(de2), parseBankCsvDate(de2))
                }
                d = d.plusDays(1)
            }
        }
        for (serial in listOf(19_999, 20_000, 20_001, 46_280, 99_999, 100_000, 100_001)) {
            val s = serial.toString()
            assertEquals(s, oldDate(s), parseBankCsvDate(s))
        }
        val badDayMonth = listOf(0, 1, 12, 13, 28, 29, 30, 31, 32, 99)
        for (m in badDayMonth) for (day in badDayMonth) {
            for (s in listOf("2026-%02d-%02d", "%02d.%02d.2026", "%02d.%02d.2024", "%02d.%02d.1900", "%02d.%02d.26").map { it.format(Locale.ROOT, if (it.startsWith("2026")) m else day, if (it.startsWith("2026")) day else m) }) {
                assertEquals(s, oldDate(s), parseBankCsvDate(s))
            }
        }
        for (cents in -10_000..10_000) {
            val sign = if (cents < 0) "-" else ""
            val a = kotlin.math.abs(cents)
            val s = "$sign${a / 100}.%02d".format(Locale.ROOT, a % 100)
            assertEquals(s, oldXlsx(s), normalizeXlsxNumber(s))
        }
        val xlsxEdges = listOf(
            "0", "-0", "-0.00", "0.00", ".5", "5.", "005", "46280", "-99999.99", "99999.99",
            "12.340000000000001", "-1.2E3", "1E-16", "1E100000000", "999999999999999", "1000000000000000",
            "12.340000000000", ".00000000000001", "-.", "--1", "1-2", "1.2.3", "", "   "
        )
        for (raw in xlsxEdges) assertEquals(raw, oldXlsx(raw), normalizeXlsxNumber(raw))
    }

    @Test fun singleColumnAndHeaderDelimiterSelectionMatchesOriginalCode() {
        val oneColumnHeaders = listOf(
            "Buchungstag", "Buchungsdatum", "Booking Date", "Date", "Datum", "Buchung",
            "Betrag", "Amount", "Umsatz in EUR", "Zahlungseingang", "Zahlungsausgang", "Credit", "Debit",
            "Buchungstag Betrag", "Datum Zahlungseingang", "\"Date,Amount\"", "\"Buchungstag;Betrag\""
        )
        for (header in oneColumnHeaders) {
            val err = runCatching { csv(header, "16.09.2026") }.exceptionOrNull()
            assertTrue("1-col '$header' must be refused", err?.message.orEmpty().contains("Umsatzexport"))
        }
        assertTrue(
            runCatching { csv("Buchungstag", "\"unclosed") }.exceptionOrNull()?.message.orEmpty().contains("Anführungszeichen")
        )
        val withOneColTitle = csv("Kontoauszug", "DE89 3704 0044 0532 0130 00", "Booking Date,Partner Name,Amount (EUR)", "2026-09-16,Shop,-5.00")
        assertEquals(listOf("DE89370400440532013000"), withOneColTitle.accountIbans)
        assertEquals(-500L, withOneColTitle.transactions.single().amountCents)
        val tabFile = csv("Titel", "Buchungstag\tBetrag\tVerwendungszweck", "16.09.2026\t-12,50\tTest")
        assertEquals(-1_250L, tabFile.transactions.single().amountCents)
    }
}

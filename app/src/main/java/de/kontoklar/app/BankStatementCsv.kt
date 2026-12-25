package de.kontoklar.app

import android.content.Context
import java.io.InputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

private const val MAX_BANK_CSV_BYTES = 20L * 1024 * 1024
private const val MAX_BANK_CSV_ROWS = 50_000
private const val MAX_BANK_XLSX_CELLS = 250_000
private const val MAX_BANK_XLSX_COLUMNS = 256

private val mt940Start = Regex("(?m)^:(?:20|25|60F|61):")

/** API-26-compatible equivalent of InputStream.readNBytes(limit). */
internal fun readUpTo(input: InputStream, limit: Int): ByteArray {
    require(limit >= 0) { "Leselimit darf nicht negativ sein." }
    val output = ByteArrayOutputStream(minOf(limit, 8192))
    val buffer = ByteArray(8192)
    var remaining = limit
    while (remaining > 0) {
        val count = input.read(buffer, 0, minOf(buffer.size, remaining))
        if (count < 0) break
        if (count == 0) continue
        output.write(buffer, 0, count)
        remaining -= count
    }
    return output.toByteArray()
}

fun parseBankStatement(input: InputStream, context: Context? = null): ParsedBankStatement {
    val buffered = if (input.markSupported()) input else BufferedInputStream(input)
    buffered.mark(512)
    val head = readUpTo(buffered, 512)
    buffered.reset()
    if (head.size >= 5 && String(head.copyOfRange(0, 5), Charsets.US_ASCII) == "%PDF-") {
        return parseBankStatementPdf(buffered, context ?: error("Zum Lesen des Kontoauszug-PDFs wird die Android-PDF-Komponente benötigt."))
    }
    if (head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
        return parseBankStatementXlsx(buffered)
    }
    val start = head.firstOrNull { !it.toInt().toChar().isWhitespace() && it != 0xEF.toByte() && it != 0xBB.toByte() && it != 0xBF.toByte() }
    return when {
        start == '<'.code.toByte() -> parseCamt053(buffered)
        mt940Start.containsMatchIn(String(head, Charsets.US_ASCII)) -> parseMt940(buffered)
        else -> parseBankStatementCsv(buffered)
    }
}

/** Reads the first worksheet of an Excel .xlsx export entirely on-device. */
fun parseBankStatementXlsx(input: InputStream): ParsedBankStatement {
    val archive = readUpTo(input, (MAX_BANK_CSV_BYTES + 1).toInt())
    require(archive.size <= MAX_BANK_CSV_BYTES) { "Die Excel-Datei ist größer als 20 MB." }
    val entries = mutableMapOf<String, ByteArray>()
    var totalBytes = 0L
    ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory) {
                val keepContent = entry.name in setOf(
                    "xl/sharedStrings.xml", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/worksheets/sheet1.xml"
                ) || (entry.name.startsWith("xl/worksheets/") && entry.name.endsWith(".xml"))
                val content = if (keepContent) ByteArrayOutputStream() else null
                val buffer = ByteArray(8192)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    totalBytes += count
                    require(totalBytes <= MAX_BANK_CSV_BYTES) { "Die Excel-Datei enthält mehr als 20 MB entpackte Daten." }
                    content?.write(buffer, 0, count)
                }
                content?.let { entries[entry.name] = it.toByteArray() }
            }
            zip.closeEntry()
        }
    }
    val sheetPath = if (entries["xl/workbook.xml"] != null && entries["xl/_rels/workbook.xml.rels"] != null) {
        readXlsxFirstSheetPath(entries.getValue("xl/workbook.xml"), entries.getValue("xl/_rels/workbook.xml.rels"))
    } else "xl/worksheets/sheet1.xml"
    val sheet = entries[sheetPath] ?: error("Die Excel-Datei enthält kein lesbares erstes Tabellenblatt.")
    val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::readXlsxSharedStrings).orEmpty()
    val rows = readXlsxRows(sheet, sharedStrings)
    require(rows.isNotEmpty()) { "Das Excel-Tabellenblatt ist leer." }
    return parseBankRows(rows)
}

private fun readXlsxFirstSheetPath(workbook: ByteArray, relationships: ByteArray): String {
    val workbookParser = XmlPullParserFactory.newInstance().newPullParser().apply {
        setInput(ByteArrayInputStream(workbook), "UTF-8")
    }
    var relationshipId: String? = null
    var event = workbookParser.eventType
    while (event != XmlPullParser.END_DOCUMENT && relationshipId == null) {
        if (event == XmlPullParser.START_TAG && workbookParser.name == "sheet") {
            for (index in 0 until workbookParser.attributeCount) {
                if (workbookParser.getAttributeName(index).substringAfter(':') == "id") {
                    relationshipId = workbookParser.getAttributeValue(index)
                    break
                }
            }
        }
        event = workbookParser.next()
    }
    val firstSheetId = relationshipId ?: error("Die Excel-Datei enthält kein Tabellenblatt.")

    val relsParser = XmlPullParserFactory.newInstance().newPullParser().apply {
        setInput(ByteArrayInputStream(relationships), "UTF-8")
    }
    var target: String? = null
    event = relsParser.eventType
    while (event != XmlPullParser.END_DOCUMENT && target == null) {
        if (event == XmlPullParser.START_TAG && relsParser.name == "Relationship" &&
            relsParser.getAttributeValue(null, "Id") == firstSheetId &&
            relsParser.getAttributeValue(null, "TargetMode") != "External") {
            target = relsParser.getAttributeValue(null, "Target")
        }
        event = relsParser.next()
    }
    val rawTarget = target ?: error("Das erste Excel-Tabellenblatt ist nicht mit einer Arbeitsmappe verknüpft.")
    val normalized = if (rawTarget.startsWith("/")) rawTarget.removePrefix("/")
    else "xl/$rawTarget"
    require(normalized.startsWith("xl/worksheets/") && !normalized.split('/').any { it == ".." }) {
        "Der Excel-Arbeitsmappenverweis ist ungültig."
    }
    return normalized
}

private fun readXlsxSharedStrings(xml: ByteArray): List<String> {
    val parser = XmlPullParserFactory.newInstance().newPullParser().apply { setInput(ByteArrayInputStream(xml), "UTF-8") }
    val values = mutableListOf<String>()
    var inItem = false
    var item = StringBuilder()
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> if (parser.name == "si") { inItem = true; item = StringBuilder() }
            XmlPullParser.TEXT -> if (inItem) item.append(parser.text)
            XmlPullParser.END_TAG -> if (parser.name == "si" && inItem) { values += item.toString(); inItem = false }
        }
        event = parser.next()
    }
    return values
}

private fun readXlsxRows(xml: ByteArray, sharedStrings: List<String>): List<List<String>> {
    val parser = XmlPullParserFactory.newInstance().newPullParser().apply { setInput(ByteArrayInputStream(xml), "UTF-8") }
    val rows = mutableListOf<List<String>>()
    var currentRow: MutableMap<Int, String>? = null
    var cellColumn = -1
    var cellType = ""
    var cellValue = StringBuilder()
    var inValue = false
    var parsedCells = 0
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> when (parser.name) {
                "row" -> currentRow = sortedMapOf()
                "c" -> {
                    cellColumn = xlsxColumnIndex(parser.getAttributeValue(null, "r").orEmpty())
                    cellType = parser.getAttributeValue(null, "t").orEmpty()
                    cellValue = StringBuilder()
                }
                "v", "t" -> if (currentRow != null && cellColumn >= 0) inValue = true
            }
            XmlPullParser.TEXT -> if (inValue) cellValue.append(parser.text)
            XmlPullParser.END_TAG -> when (parser.name) {
                "v", "t" -> inValue = false
                "c" -> if (currentRow != null && cellColumn >= 0) {
                    val raw = cellValue.toString()
                    currentRow!![cellColumn] = when (cellType) {
                        "s" -> sharedStrings.getOrNull(raw.toIntOrNull() ?: -1).orEmpty()
                        "", "n" -> normalizeXlsxNumber(raw)
                        else -> raw
                    }
                    parsedCells++
                    require(parsedCells <= MAX_BANK_XLSX_CELLS) { "Das Excel-Tabellenblatt enthält zu viele Zellen." }
                    cellColumn = -1
                }
                "row" -> currentRow?.let { values ->
                    if (values.isNotEmpty()) {
                        require(rows.size < MAX_BANK_CSV_ROWS) { "Das Excel-Tabellenblatt enthält zu viele Buchungszeilen." }
                        val last = values.keys.maxOrNull() ?: -1
                        rows += (0..last).map { values[it].orEmpty() }
                    }
                    currentRow = null
                }
            }
        }
        event = parser.next()
    }
    return rows
}

/** Excel stores binary floats such as 12.340000000000001 and shows 15 significant digits. */
internal fun normalizeXlsxNumber(raw: String): String {
    // Up to 15 characters cannot hold more than 15 digits, so there is no float noise to round away.
    if (raw.length in 1..15 && raw.all { it in '0'..'9' || it == '.' || it == '-' }) {
        runCatching { BigDecimal(raw).stripTrailingZeros().toPlainString() }.onSuccess { return it }
    }
    val number = raw.trim().toDoubleOrNull()?.takeIf { kotlin.math.abs(it) < 1e15 } ?: return raw
    return BigDecimal(number).round(MathContext(15)).setScale(15, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}

private fun xlsxColumnIndex(reference: String): Int {
    var value = 0
    var found = false
    for (character in reference) {
        if (!character.isLetter()) break
        found = true
        value = value * 26 + (character.uppercaseChar() - 'A' + 1)
    }
    return if (found && value <= MAX_BANK_XLSX_COLUMNS) value - 1 else -1
}

private val bookingDateHeaders = setOf("buchungstag", "buchungsdatum", "bookingdate", "date", "datum")
private val amountHeaders = setOf("umsatzineur", "betrag", "amount", "value", "wert", "betragineur", "betrageur")
private val pendingMarkers = setOf("offen", "vorgemerkt", "umsatz vorgemerkt", "pending")
private val csvIban = Regex("[A-Z]{2}\\d{2}[A-Z0-9]{11,30}")
private val comdirectPartner = Regex("(?:Auftraggeber|Empfänger):\\s*(.+?)(?=\\s+(?:Kto/IBAN:|BLZ/BIC:|Buchungstext:|Ref\\.)|$)")

/** Column positions of one supported export; -1 marks a column the export does not have. */
private class BankCsvColumns(row: List<String>) {
    private val headers = row.map(::normalizeBankCsvHeader)
    private fun find(vararg names: String) = headers.indexOfFirst { it in names }

    val date = headers.indexOfFirst(bookingDateHeaders::contains).takeIf { it >= 0 } ?: find("buchung")
    val amount = headers.indexOfFirst(amountHeaders::contains).takeIf { it >= 0 } ?: find("amounteur")
    val credit = headers.indexOfFirst { it.contains("zahlungseingang") || it == "credit" }
    val debit = headers.indexOfFirst { it.contains("zahlungsausgang") || it == "debit" }
    val fee = find("fee", "fees", "gebuhr", "gebuhren", "gebuehr", "gebuehren")
    val tax = find("tax", "taxes", "steuer", "steuern")
    val transactionId = find("transactionid", "transaktionsid")
    val type = find("transaktionstyp", "vorgang", "umsatzart", "typ", "type")
    val counterparty = find("zahlungsempfanger", "empfanger", "auftraggeber", "gegenkonto", "counterparty", "name", "note", "notiz")
    val counterpartyName = find("counterpartyname", "gegenparteiname")
    val otherCounterparty = find("auftraggeberempfanger", "partnername", "payee")
    val payer = find("zahlungspflichtiger")
    val payee = find("zahlungsempfangerin")
    val reference = find("paymentreference", "zahlungsreferenz", "referenz")
    val purposes = headers.indices.filter {
        headers[it] in setOf("verwendungszweck", "buchungstext", "beschreibung", "purpose", "description", "remittance")
    } + find("description", "beschreibung", "details")
    /** In most exports a plain "IBAN" column belongs to the other party, never to the exported account. */
    val partnerIban = headers.indexOfFirst { it.contains("iban") }
    val ownIban = find("auftragskonto", "ibanauftragskonto", "accountiban", "kontoiban")
    /** ING prints one currency behind the balance and one behind the amount. */
    val currency = setOf("currency", "waehrung", "wahrung").let { names ->
        if (headers.getOrNull(amount + 1) in names) amount + 1 else headers.indexOfFirst(names::contains)
    }
    val status = find("status", "info")
    val symbol = find("symbol", "isin")
    val shares = find("shares", "stuck", "anteile")
    val price = find("price", "kurs")
    val isTradeRepublicExport = headers.containsAll(listOf("datetime", "assetclass", "currency"))
    val hasTrades = isTradeRepublicExport && symbol >= 0 && shares >= 0 && price >= 0 && type >= 0

    val isBookingHeader = date >= 0 && (amount >= 0 || credit >= 0 || debit >= 0)
}

/** Imports supported bank exports without sending them off-device.
 *
 * This also accepts Trade Republic's native transaction export and the
 * documented pytr community export. The native export uses
 * datetime,date,category,type,...,amount,fee,tax,... and its three money
 * columns form the net cash movement.
 */
fun parseBankStatementCsv(input: InputStream): ParsedBankStatement {
    val bytes = readUpTo(input, (MAX_BANK_CSV_BYTES + 1).toInt())
    require(bytes.size <= MAX_BANK_CSV_BYTES) { "Die CSV-Datei ist größer als 20 MB." }
    val content = decodeBankCsv(bytes)
    // Title lines above the table may contain other separators, so the header decides.
    val rows = listOf(';', ',', '\t').firstNotNullOfOrNull { delimiter ->
        parseCsvRows(content, delimiter).takeIf { rows -> rows.any { it.size > 1 && BankCsvColumns(it).isBookingHeader } }
    }
    return parseBankRows(rows ?: emptyList())
}

private fun parseBankRows(rows: List<List<String>>): ParsedBankStatement {
    val headerIndex = rows.indexOfFirst { BankCsvColumns(it).isBookingHeader }
    require(headerIndex >= 0) { "Die Datei sieht nicht wie ein unterstützter Umsatzexport aus (C24, comdirect, DKB, ING, N26, Trade Republic)." }
    val header = rows[headerIndex]
    val columns = BankCsvColumns(header)
    val titleIban = rows.take(headerIndex).flatten()
        .firstNotNullOfOrNull { csvIban.matchEntire(it.replace(" ", ""))?.value }.orEmpty()

    val ids = StatementIds()
    val trades = mutableListOf<NativeTradeRow>()
    val transactions = rows.drop(headerIndex + 1).mapNotNull { row ->
        fun value(index: Int): String = row.getOrNull(index)?.trim().orEmpty()
        val rawDate = value(columns.date)
        if (rawDate.isBlank() || row == header || listOf(rawDate, value(columns.status)).any { it.lowercase() in pendingMarkers }) return@mapNotNull null
        val moneyColumns = listOf(columns.amount, columns.credit, columns.debit)
        val date = parseBankCsvDate(rawDate)
        if (date == null) {
            // Balance lines and footers have text instead of a date and no amount.
            if (moneyColumns.all { value(it).isBlank() }) return@mapNotNull null
            error("Ungültiges Buchungsdatum in der CSV: $rawDate")
        }
        val type = value(columns.type)
        val counterparty = value(columns.counterparty).ifBlank { value(columns.counterpartyName) }
        if (columns.hasTrades) parseBankCsvQuantity(value(columns.shares))?.takeIf { it > 0.0 }?.let { shares ->
            trades += NativeTradeRow(
                id = value(columns.transactionId),
                type = type,
                isin = value(columns.symbol),
                name = counterparty,
                shares = shares,
                priceMinor = parseBankCsvQuantity(value(columns.price))?.let { (it * 100).roundToLong() },
                currency = value(columns.currency).ifBlank { "EUR" },
                date = date
            )
        }

        fun money(index: Int) = parseBankCsvMoneyCents(value(index), decimalPoint = columns.isTradeRepublicExport)
        val amount = when {
            columns.isTradeRepublicExport -> money(columns.amount) + money(columns.fee) + money(columns.tax)
            columns.credit >= 0 || columns.debit >= 0 -> {
                val incoming = money(columns.credit)
                val outgoing = kotlin.math.abs(money(columns.debit))
                require(incoming >= 0 && (incoming == 0L || outgoing == 0L)) {
                    "Eine CSV-Buchung muss genau einen positiven Zahlungseingang oder -ausgang enthalten."
                }
                incoming - outgoing
            }
            else -> money(columns.amount)
        }
        if (amount == 0L) return@mapNotNull null
        val currency = value(columns.currency)
        require(currency.isBlank() || currency.equals("EUR", ignoreCase = true) || currency == "€") {
            "Dieser Kontoimport unterstützt derzeit nur EUR (gefunden: $currency)."
        }

        val description = (listOf(type) + columns.purposes.map(::value)).filter(String::isNotBlank).distinct().joinToString(" · ").take(800)
        val partnerIban = value(columns.partnerIban)
        val sourceId = value(columns.transactionId)
        // The id keeps the fields of earlier versions, so statements imported back then are still recognised.
        val partner = counterparty
            .ifBlank { value(columns.otherCounterparty) }
            .ifBlank { value(if (amount > 0) columns.payer else columns.payee) }
            .ifBlank { comdirectPartner.find(description)?.groupValues?.get(1).orEmpty() }
        BankTransaction(
            id = if (sourceId.isNotBlank()) ids.next(sourceId) else ids.next(partnerIban, date, amount.toString(), counterparty, description),
            accountIban = value(columns.ownIban).replace(" ", "").ifBlank { titleIban },
            date = date,
            counterparty = partner.ifBlank { "Unbekannter Zahlungspartner" },
            description = description,
            amountCents = amount,
            reference = value(columns.reference)
        )
    }
    require(transactions.isNotEmpty() || trades.isNotEmpty()) { "Die CSV-Datei enthält keine importierbaren Buchungen oder Depotdaten." }
    require(transactions.size <= MAX_BANK_CSV_ROWS) { "Die CSV-Datei enthält mehr als $MAX_BANK_CSV_ROWS Buchungen." }
    return ParsedBankStatement(
        transactions.map(BankTransaction::accountIban).filter(String::isNotBlank).distinct(),
        transactions,
        aggregateNativeTradeRepublicPositions(trades)
    )
}

private data class NativeTradeRow(
    val id: String,
    val type: String,
    val isin: String,
    val name: String,
    val shares: Double,
    val priceMinor: Long?,
    val currency: String,
    val date: String
)

private fun aggregateNativeTradeRepublicPositions(rows: List<NativeTradeRow>): List<BankSecurityPosition> {
    if (rows.isEmpty()) return emptyList()
    return rows.groupBy { it.isin.ifBlank { it.name } }.mapNotNull { (key, group) ->
        val latest = group.maxByOrNull { it.date } ?: return@mapNotNull null
        val quantity = group.sumOf { row ->
            when (row.type.uppercase()) {
                "SELL", "REMOVAL" -> -row.shares
                "BUY", "DEPOSIT", "SAVINGS_PLAN_EXECUTED" -> row.shares
                else -> 0.0
            }
        }
        if (quantity <= 0.0000001) return@mapNotNull null
        val marketValue = latest.priceMinor?.let { (it.toDouble() * quantity).roundToLong() }
        BankSecurityPosition(
            id = "trade-republic:csv:${key.ifBlank { latest.id }}",
            accountId = LOCAL_TRADE_REPUBLIC_ACCOUNT_ID,
            connectionId = LOCAL_TRADE_REPUBLIC_CONNECTION_ID,
            name = latest.name.ifBlank { key },
            isin = latest.isin,
            wkn = "",
            quantityNominal = quantity,
            quantityType = "Stück",
            quoteType = "",
            quoteMinor = latest.priceMinor,
            quoteCurrency = latest.currency,
            marketValueMinor = marketValue,
            marketValueCurrency = latest.currency,
            profitOrLossMinor = null,
            quoteDate = latest.date
        )
    }
}

internal const val LOCAL_TRADE_REPUBLIC_ACCOUNT_ID = "local:trade-republic-csv"
internal const val LOCAL_TRADE_REPUBLIC_CONNECTION_ID = "local:trade-republic-csv"

private fun decodeBankCsv(bytes: ByteArray): String {
    val decoded = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        else -> String(bytes, Charsets.UTF_8)
    }
    // Older comdirect exports are ISO-8859-15 without a BOM. A replacement
    // character is a reliable signal that UTF-8 decoding was not applicable.
    return if (decoded.contains('\uFFFD')) {
        String(bytes, charset("ISO-8859-15"))
    } else decoded
}

private fun charset(name: String): java.nio.charset.Charset = java.nio.charset.Charset.forName(name)

private fun parseCsvRows(content: String, delimiter: Char): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var index = 0
    while (index < content.length) {
        val character = content[index]
        when {
            character == '"' && quoted && content.getOrNull(index + 1) == '"' -> { field.append('"'); index++ }
            character == '"' -> quoted = !quoted
            character == delimiter && !quoted -> { row += field.toString(); field.setLength(0) }
            (character == '\n' || character == '\r') && !quoted -> {
                if (character == '\r' && content.getOrNull(index + 1) == '\n') index++
                row += field.toString(); field.setLength(0)
                if (row.any(String::isNotBlank)) rows += row
                row = mutableListOf()
            }
            else -> field.append(character)
        }
        index++
    }
    require(!quoted) { "Die CSV-Datei enthält ein nicht geschlossenes Anführungszeichen." }
    row += field.toString()
    if (row.any(String::isNotBlank)) rows += row
    return rows
}

private val combiningMarks = Regex("\\p{M}+")
private val excelEpoch = LocalDate.of(1899, 12, 30)

/** Removes the exact characters Android's `[\s\u00a0\u202f'’]` strips from amounts. */
internal fun withoutMoneyGrouping(value: String): String = value.filterNot {
    it == ' ' || it in '\t'..'\r' || it == '\'' ||
        (it >= '\u0085' && (it == '\u0085' || it == '\u00a0' || it == '\u1680' ||
            it in '\u2000'..'\u200a' || it == '’' || it == '\u2028' || it == '\u2029' ||
            it == '\u202f' || it == '\u205f' || it == '\u3000'))
}

private fun normalizeBankCsvHeader(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(combiningMarks, "").lowercase().filter(Char::isLetterOrDigit)

/** Answers plain-digit ordinary dates without throwing; everything else goes to the unchanged chain below. */
private fun ordinaryCsvDate(text: String): String? {
    fun intAt(start: Int, length: Int): Int {
        var value = 0
        for (i in start until start + length) {
            val digit = text[i] - '0'
            if (digit !in 0..9) return -1
            value = value * 10 + digit
        }
        return value
    }
    fun date(y: Int, m: Int, d: Int) = if (y < 0 || m !in 1..12 || d !in 1..31) null else runCatching { LocalDate.of(y, m, d).toString() }.getOrNull()
    return when {
        text.length == 10 && text[4] == '-' && text[7] == '-' -> date(intAt(0, 4), intAt(5, 2), intAt(8, 2))
        text.length == 10 && text[2] == '.' && text[5] == '.' -> date(intAt(6, 4), intAt(3, 2), intAt(0, 2))
        text.length == 8 && text[2] == '.' && text[5] == '.' -> intAt(6, 2).takeIf { it >= 0 }?.let { date(2000 + it, intAt(3, 2), intAt(0, 2)) }
        text.length in 5..6 -> intAt(0, text.length).takeIf { it in 20_000..100_000 }?.let { excelEpoch.plusDays(it.toLong()).toString() }
        else -> null
    }
}

internal fun parseBankCsvDate(value: String): String? = ordinaryCsvDate(value.trim())
    ?: runCatching { LocalDate.parse(value.trim()).toString() }.getOrNull()
    ?: runCatching { DateTimeFormatter.ISO_DATE_TIME.parse(value.trim(), LocalDate::from).toString() }.getOrNull()
    ?: runCatching {
        val parts = value.trim().split('.', '/')
        require(parts.size == 3)
        LocalDate.of(parts[2].toInt() + if (parts[2].length == 2) 2000 else 0, parts[1].toInt(), parts[0].toInt()).toString()
    }.getOrNull()
    ?: runCatching {
        val serial = value.trim().toDouble().toLong()
        require(serial in 20_000..100_000) // 1954 to 2173
        LocalDate.of(1899, 12, 30).plusDays(serial).toString()
    }.getOrNull()

/**
 * Reads German and English notation. The last separator is the decimal one; a lone separator before
 * exactly three digits could mean either, so it is refused unless the export is known to use points.
 */
private fun parseBankCsvMoneyCents(value: String, decimalPoint: Boolean): Long {
    val cleaned = withoutMoneyGrouping(value.replace("€", "").replace("EUR", "", ignoreCase = true).replace('−', '-'))
    if (cleaned.isBlank()) return 0L
    val lastSeparator = cleaned.indexOfLast { it == ',' || it == '.' }
    val separators = cleaned.filter { it == ',' || it == '.' }
    val isGroupingOnly = separators.length > 1 && separators.toSet().size == 1
    if (lastSeparator < 0 || (decimalPoint && separators == ".")) return exactCents(cleaned)
    require(isGroupingOnly || cleaned.length - lastSeparator - 1 != 3) { "Der Betrag $value ist nicht eindeutig: Tausender- oder Dezimalzeichen?" }
    val integer = if (isGroupingOnly) cleaned else cleaned.substring(0, lastSeparator)
    require(integer.none { it == ',' || it == '.' } || groupedInteger.matches(integer)) { "Ungültiger Betrag in der CSV: $value" }
    val decimals = if (isGroupingOnly) "" else cleaned.substring(lastSeparator + 1)
    return exactCents(integer.replace(",", "").replace(".", "") + "." + decimals)
}

private val groupedInteger = Regex("[+-]?\\d{1,3}([.,])\\d{3}(?:\\1\\d{3})*")

private fun parseBankCsvQuantity(value: String): Double? {
    if (value.isBlank()) return null
    val cleaned = value.trim().replace("\u00a0", "").replace(" ", "")
    val normalized = if (cleaned.contains(',')) cleaned.replace(".", "").replace(',', '.') else cleaned
    // Exports write sold shares with or without a minus sign; the booking type decides the direction.
    return normalized.toDoubleOrNull()?.takeIf(Double::isFinite)?.let { kotlin.math.abs(it) }
}

package de.kontoklar.app

import java.util.Locale
import kotlin.math.abs

private val trSplitDate = Regex("(?m)^(\\d{1,2})[ \\t]*\\n([A-Za-zÄÖÜäöü]{3,9}\\.?)[ \\t]*\\n(\\d{4})[ \\t]*$")
private val trRowStart = Regex("^(\\d{1,2}\\s+[A-Za-zÄÖÜäöü]{3,9}\\.?\\s+\\d{4})(?:\\s+(.*))?$")
private val trAmount = Regex("(?<![\\d.,-])(?:-?\\d{1,3}(?:\\.\\d{3})*,\\d{2} ?€|-?€-?\\d{1,3}(?:,\\d{3})*\\.\\d{2})(?!\\d)")
private val trOverviewHeader = Regex("^(?:PRODUKT ANFANGSSALDO|PRODUCT OPENING BALANCE)\\b.*", RegexOption.IGNORE_CASE)
private val trTableHeader = Regex("^(?:DATUM TYP|DATE TYPE)\\b.*", RegexOption.IGNORE_CASE)
private val trTableEnd = Regex("^(?:TRADE REPUBLIC BANK GMBH|BARMITTELÜBERSICHT|BALANCE OVERVIEW)\\b.*")
private val trTransfer = Regex("(?:Incoming|Outgoing) transfer (?:from|for) (.+?)(?: \\([A-Z]{2}\\d{2}[A-Z0-9]+\\))?$", RegexOption.IGNORE_CASE)
private val trIban = Regex("\\b([A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30})\\b")
private val trLegacyRow = Regex("^\\s*(\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[./]\\d{1,2}[./]\\d{4})\\s+(.+?)\\s*$")
private val trWhitespace = Regex("\\s+")

private class TradeRepublicRow(val date: String) {
    val lines = mutableListOf<String>()
}

/** Parses only recognized Trade Republic account-statement table layouts; no values are guessed from unknown PDFs. */
internal fun parseTradeRepublicStatementText(text: String): ParsedBankStatement {
    val lines = text.replace(trSplitDate, "$1 $2 $3").lines().map { it.replace(trWhitespace, " ").trim() }
    // Bookings name other people's IBANs, so only the lines above the first table count.
    val iban = lines.takeWhile { !trTableHeader.matches(it) && !it.startsWith("BUCHUNGSTAG", ignoreCase = true) }
        .firstNotNullOfOrNull { trIban.find(it)?.groupValues?.get(1) }.orEmpty().replace(" ", "")
    val transactions = when {
        lines.any(trTableHeader::matches) -> parseTradeRepublicTable(lines, iban)
        text.contains("BUCHUNGSTAG", ignoreCase = true) && text.contains("BETRAG IN EUR", ignoreCase = true) -> parseLegacyTradeRepublicTable(lines, iban)
        else -> error("Das Trade-Republic-PDF ist kein unterstützter Kontoauszug. Depotauszüge werden nicht importiert.")
    }
    require(transactions.isNotEmpty()) { NO_STATEMENT_BOOKINGS }
    return ParsedBankStatement(listOf(iban).filter(String::isNotBlank), transactions)
}

/**
 * Rows end with the unsigned amount and the running balance. The direction comes from the change of
 * that balance, because the extracted text does not say which column an amount was printed in.
 */
private fun parseTradeRepublicTable(lines: List<String>, iban: String): List<BankTransaction> {
    val overview = lines.getOrNull(lines.indexOfFirst(trOverviewHeader::matches).takeIf { it >= 0 }?.plus(1) ?: -1)
        ?.let { trAmount.findAll(it).map { match -> parseStatementMoney(match.value) }.toList() }?.takeIf { it.size == 4 }
    val ids = StatementIds()
    val transactions = mutableListOf<BankTransaction>()
    var balance: Long? = overview?.first()
    var row: TradeRepublicRow? = null
    var inTable = false
    for (line in lines) {
        if (trTableHeader.matches(line)) { inTable = true; continue }
        if (trTableEnd.matches(line)) { inTable = false; continue }
        if (!inTable || line.isBlank()) continue

        val start = trRowStart.matchEntire(line)
        val content = if (start != null && row == null) {
            row = TradeRepublicRow(parseStatementDate(start.groupValues[1]) ?: error("Ungültiges Datum im Trade-Republic-Kontoauszug."))
            start.groupValues[2]
        } else line
        val open = row ?: continue
        val (text, amounts) = splitTrailingAmounts(content)
        if (amounts.size < 2) {
            if (content.isNotBlank()) open.lines += content
            continue
        }
        if (text.isNotBlank()) open.lines += text
        val description = open.lines.joinToString(" ").take(800)
        require(description.isNotBlank()) { "Eine Buchung im Kontoauszug enthält keinen Buchungstext." }
        val newBalance = amounts.last()
        // Some layouts print both columns and fill the unused one with zero.
        val both = amounts.takeIf { it.size == 3 && (it[0] == 0L) != (it[1] == 0L) }
        val magnitude = abs(both?.let { it[0] + it[1] } ?: amounts[amounts.size - 2])
        val amount = balance?.let { newBalance - it }
            ?: both?.let { if (it[0] != 0L) magnitude else -magnitude }
            ?: (directionFromDescription(description) * magnitude)
        require(abs(amount) == magnitude) {
            "Betrag und Saldo einer Trade-Republic-Buchung vom ${open.date} passen nicht zusammen. Es wurde nichts importiert."
        }
        balance = newBalance
        row = null
        if (amount == 0L) continue
        val details = description.substringAfter(' ')
        transactions += BankTransaction(
            id = ids.next(iban, open.date, amount.toString(), description),
            accountIban = iban,
            date = open.date,
            counterparty = (trTransfer.find(details)?.groupValues?.get(1) ?: details).take(120),
            description = description,
            amountCents = amount,
            reference = ""
        )
    }
    require(row == null) { "Eine Trade-Republic-Buchung vom ${row?.date} enthält keinen Betrag." }
    if (overview != null) requireReconciled(overview.first(), transactions.map(BankTransaction::amountCents), overview.last())
    return transactions
}

/** Splits "text 7,50 € 20,00 €" into the text and the up to three amounts that end the line. */
private fun splitTrailingAmounts(line: String): Pair<String, List<Long>> {
    var end = line.length
    val amounts = ArrayDeque<Long>()
    for (match in trAmount.findAll(line).toList().asReversed()) {
        if (match.range.last + 1 != end || amounts.size == 3) break
        amounts.addFirst(parseStatementMoney(match.value))
        end = match.range.first
        while (end > 0 && line[end - 1] == ' ') end--
    }
    return line.substring(0, end) to amounts
}

/** Statements up to about 2020: one line per booking with a signed amount and no balance column. */
private fun parseLegacyTradeRepublicTable(lines: List<String>, iban: String): List<BankTransaction> {
    val ids = StatementIds()
    return lines.mapNotNull { line ->
        val match = trLegacyRow.matchEntire(line) ?: return@mapNotNull null
        val date = parseStatementDate(match.groupValues[1]) ?: return@mapNotNull null
        val rest = match.groupValues[2].trim()
        val amounts = statementAmount.findAll(rest).toList()
        if (amounts.isEmpty() || amounts.last().range.last != rest.lastIndex) return@mapNotNull null
        require(amounts.size == 1) { "Eine Buchungszeile im Kontoauszug konnte nicht sicher gelesen werden." }
        val amount = parseStatementMoney(amounts.single().value)
        val description = rest.substring(0, amounts.single().range.first).trim()
        require(amount != 0L && description.isNotBlank()) { "Eine Buchung im Kontoauszug ist unvollständig." }
        BankTransaction(
            id = ids.next(iban, date, amount.toString(), description),
            accountIban = iban,
            date = date,
            counterparty = description.substringBefore(':').trim().ifBlank { description.take(120) },
            description = description.take(800),
            amountCents = amount,
            reference = ""
        )
    }
}

private val trOutgoing = Regex("outgoing|card transaction|kartenzahlung|kartentransaktion|lastschrift|ausgehend|abbuchung|(?<!ver)kauf|buy trade|savings plan execution")
private val trIncoming = Regex("incoming|interest|zinsen|gutschrift|eingehend|einzahlung|dividende|verkauf|sell trade")

/** Only needed for the first booking of a statement without an opening balance. */
private fun directionFromDescription(description: String): Long {
    val value = description.lowercase(Locale.ROOT)
    val incoming = trIncoming.containsMatchIn(value)
    require(incoming != trOutgoing.containsMatchIn(value)) { "Die Ein-/Ausgangsrichtung einer Trade-Republic-Buchung ist nicht eindeutig." }
    return if (incoming) 1L else -1L
}

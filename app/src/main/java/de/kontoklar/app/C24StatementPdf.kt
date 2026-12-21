package de.kontoklar.app

import java.time.LocalDate

private const val C24_AMOUNT = "\\d{1,3}(?:\\.\\d{3})*,\\d{2}"
private val c24Period = Regex("Kontoauszug\\s+(\\d{1,2})/(\\d{4})", RegexOption.IGNORE_CASE)
private val c24HeaderIban = Regex("^IBAN:\\s*([A-Z]{2}\\d{2}[A-Z0-9 ]{11,40}?)(?:\\s*/.*)?$")
private val c24RowStart = Regex("^(\\d{1,2})\\.(\\d{1,2})\\.\\s+\\d{1,2}\\.\\d{1,2}\\.\\s+(.+?)(?:\\s+([+−-]\\s*$C24_AMOUNT)\\s*€?)?$")
private val c24RowAmount = Regex("^[+−-]\\s*$C24_AMOUNT\\s*€$")
private val c24PageMonth = Regex("^\\d{2}/\\d{4}$")
private val c24AccountKind = Regex("^(?:Girokonto|\\S*pocket)$", RegexOption.IGNORE_CASE)

private class C24Row(val date: String, val type: String, var amount: Long?) {
    val details = mutableListOf<String>()
}

/**
 * Parses C24's digital statement. A booking starts with two short dates and its type; the payee,
 * purpose and signed amount follow on their own lines. In older layouts the amount is on the first line.
 */
internal fun parseC24StatementText(text: String): ParsedBankStatement {
    val lines = text.lines().map(String::trim)
    val tableStart = lines.indexOfFirst { it.equals("Transaktionsübersicht", ignoreCase = true) }
    require(tableStart >= 0) { "Das PDF ist kein erkennbarer C24-Kontoauszug." }
    val header = lines.take(tableStart)
    val iban = header.firstNotNullOfOrNull { c24HeaderIban.find(it)?.groupValues?.get(1) }.orEmpty().replace(" ", "")
    // Savings pockets have no IBAN; their name keeps bookings of two pockets apart.
    val account = iban.ifBlank { header.getOrNull(header.indexOfFirst(c24AccountKind::matches) - 1).orEmpty() }
    val period = header.firstNotNullOfOrNull(c24Period::find) ?: error("Im C24-Kontoauszug fehlt der Monat.")
    val statementMonth = period.groupValues[1].toInt()
    val statementYear = period.groupValues[2].toInt()

    val rows = mutableListOf<C24Row>()
    var current: C24Row? = null
    fun close() {
        current?.let { row -> require(row.amount != null) { "Eine C24-Buchung vom ${row.date} enthält keinen Betrag." } }
        current = null
    }

    val body = lines.drop(tableStart + 1)
    val summaryStart = body.indexOfFirst { it.equals("Zusammenfassung", ignoreCase = true) }
    var inPageBreak = false
    body.take(if (summaryStart >= 0) summaryStart else body.size).forEachIndexed { index, line ->
        val start = c24RowStart.matchEntire(line)
        val row = current
        when {
            inPageBreak -> inPageBreak = !line.startsWith("Buchung Valuta")
            line.startsWith("C24 Bank GmbH") && (line.contains("Seite ") || body.getOrNull(index - 1)?.let(c24PageMonth::matches) == true) -> inPageBreak = true
            start != null -> {
                close()
                val month = start.groupValues[2].toInt()
                // Rows print no year; take the one that puts the booking next to the statement month.
                val year = statementYear + when {
                    month - statementMonth > 6 -> -1
                    statementMonth - month > 6 -> 1
                    else -> 0
                }
                val date = runCatching { LocalDate.of(year, month, start.groupValues[1].toInt()).toString() }
                    .getOrElse { error("Ungültiges C24-Buchungsdatum.") }
                current = C24Row(date, start.groupValues[3], start.groupValues[4].takeIf(String::isNotBlank)?.let(::parseStatementMoney))
                    .also(rows::add)
            }
            row == null || line.isBlank() || c24PageMonth.matches(line) -> Unit
            row.amount == null && c24RowAmount.matches(line) -> { row.amount = parseStatementMoney(line); close() }
            line.startsWith("IBAN:") || line.startsWith("BIC:") || line.startsWith("Buchung Valuta") -> Unit
            else -> row.details += line
        }
    }
    close()

    fun balance(label: String): Long = body.drop(maxOf(summaryStart, 0)).firstOrNull { it.startsWith("$label ") }?.removePrefix(label)?.let(::parseStatementMoney)
        ?: error("Im C24-Kontoauszug fehlt der $label. Die Datei ist unvollständig.")
    requireReconciled(balance("Startsaldo"), rows.map { it.amount!! }, balance("Endsaldo"))
    rows.removeAll { it.amount == 0L }
    require(rows.isNotEmpty()) { NO_STATEMENT_BOOKINGS }

    val ids = StatementIds()
    val transactions = rows.map { row ->
        val amount = row.amount!!
        val description = (listOf(row.type) + row.details).distinct().joinToString(" · ").take(800)
        BankTransaction(
            id = ids.next(account, row.date, amount.toString(), description),
            accountIban = iban,
            date = row.date,
            counterparty = (row.details.firstOrNull() ?: row.type).take(120),
            description = description,
            amountCents = amount,
            reference = ""
        )
    }
    return ParsedBankStatement(listOf(iban).filter(String::isNotBlank), transactions)
}

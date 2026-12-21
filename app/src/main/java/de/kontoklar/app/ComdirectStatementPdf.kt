package de.kontoklar.app

private const val COMDIRECT_AMOUNT = "[+−-]\\d{1,3}(?:\\.\\d{3})*,\\d{2}"
private const val COMDIRECT_IBAN = "[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}"
private const val COMDIRECT_DATE = "\\d{2}\\.\\d{2}\\.\\d{4}"
private val comdirectOverview = Regex("^(.+?)\\s+($COMDIRECT_IBAN)\\s+$COMDIRECT_AMOUNT$")
private val comdirectBalance = Regex("^(Alter|Neuer) Saldo $COMDIRECT_DATE\\s+($COMDIRECT_AMOUNT)$")
private val comdirectDate = Regex("^$COMDIRECT_DATE$")
private val comdirectAmount = Regex("^$COMDIRECT_AMOUNT$")
private val comdirectIban = Regex("^$COMDIRECT_IBAN$")
private val comdirectReferenceStart = Regex("^[A-Z0-9]{8,16}$")
private val comdirectReferenceEnd = Regex("^[A-Z0-9]{1,8}/\\d+$")
private val comdirectPageFrame = Regex(
    "^(?:Finanzreport Nr\\. .+ - Seite \\d+|Kundennummer .*|comdirect – eine Marke .*|25449 Quickborn|" +
        "Buchungstag|Valuta|Vorgang|Referenz|Auftraggeber/Empfänger|IBAN/BIC|Buchungstext Ausgang|Eingang)$"
)

private class ComdirectRow(val date: String) {
    val lines = mutableListOf<String>()
}

/**
 * Parses the account sections of a comdirect Finanzreport. Each section runs from "Alter Saldo" to
 * "Neuer Saldo"; a booking is a pair of dates, several text lines and a signed amount on its own line.
 */
internal fun parseComdirectStatementText(text: String): ParsedBankStatement {
    val lines = text.lines().map(String::trim).filterNot { it.isBlank() || comdirectPageFrame.matches(it) }
    val ibans = lines.mapNotNull(comdirectOverview::matchEntire)
        .groupByTo(mutableMapOf(), { it.groupValues[1] }, { it.groupValues[2].replace(" ", "") })
    require(ibans.isNotEmpty()) { "Im comdirect-Finanzreport fehlt die Kontoübersicht." }
    val accountNames = ibans.keys.sortedByDescending(String::length)

    val ids = StatementIds()
    val transactions = mutableListOf<BankTransaction>()
    var iban = ""
    var heading: String? = null
    var opening: Long? = null
    var sectionAmounts = mutableListOf<Long>()
    var row: ComdirectRow? = null
    var index = 0
    while (index < lines.size) {
        val line = lines[index++]
        val balance = comdirectBalance.matchEntire(line)
        val open = row
        when {
            balance != null && balance.groupValues[1] == "Alter" -> {
                require(opening == null) { "Im comdirect-Finanzreport fehlt der neue Saldo eines Kontos." }
                opening = parseStatementMoney(balance.groupValues[2])
                // Accounts of the same name follow the order of the overview. A card has no IBAN there and stays without one.
                iban = heading?.let(ibans::getValue)?.let { if (it.size > 1) it.removeAt(0) else it.first() }.orEmpty()
                sectionAmounts = mutableListOf()
            }
            balance != null -> {
                require(open == null) { "Eine comdirect-Buchung vom ${open?.date} enthält keinen Betrag." }
                requireReconciled(requireNotNull(opening) { "Im comdirect-Finanzreport fehlt der alte Saldo eines Kontos." }, sectionAmounts, parseStatementMoney(balance.groupValues[2]))
                opening = null
                heading = null
            }
            opening == null -> if (!comdirectOverview.matches(line)) {
                accountNames.firstOrNull { line == it || line.startsWith("$it ") }?.let { heading = it }
            }
            open == null -> {
                require(comdirectDate.matches(line) && lines.getOrNull(index)?.let(comdirectDate::matches) == true) {
                    "Eine Buchungszeile im comdirect-Finanzreport konnte nicht sicher gelesen werden."
                }
                index++ // value date
                row = ComdirectRow(parseStatementDate(line) ?: error("Ungültiges comdirect-Buchungsdatum."))
            }
            comdirectAmount.matches(line) -> {
                val amount = parseStatementMoney(line)
                sectionAmounts += amount
                if (amount != 0L) transactions += comdirectTransaction(open, iban, amount, ids)
                row = null
            }
            else -> open.lines += line
        }
    }
    require(opening == null) { "Der comdirect-Finanzreport ist unvollständig." }
    require(transactions.isNotEmpty()) { NO_STATEMENT_BOOKINGS }
    return ParsedBankStatement(transactions.map(BankTransaction::accountIban).filter(String::isNotBlank).distinct(), transactions)
}

private fun comdirectTransaction(row: ComdirectRow, iban: String, amount: Long, ids: StatementIds): BankTransaction {
    val lines = row.lines
    val referenceAt = (0 until lines.size - 1).firstOrNull {
        comdirectReferenceStart.matches(lines[it]) && comdirectReferenceEnd.matches(lines[it + 1])
    }
    val reference = referenceAt?.let { lines[it] + lines[it + 1] }.orEmpty()
    val type = lines.take(referenceAt ?: 0).joinToString(" ")
    val rest = lines.drop(referenceAt?.plus(2) ?: 0)
    val ibanAt = rest.indexOfFirst(comdirectIban::matches)
    val details = rest.filterIndexed { at, line ->
        // The line below a payee IBAN is its BIC.
        !(ibanAt >= 0 && at in ibanAt..ibanAt + 1) &&
            line != "nicht angegeben" && !(line == "End-to-End-Ref.:" && rest.getOrNull(at + 1) == "nicht angegeben")
    }
    val description = (listOf(type) + details).filter(String::isNotBlank).distinct().joinToString(" · ").take(800)
    return BankTransaction(
        id = ids.comdirect(iban, row.date, amount, reference, description),
        accountIban = iban,
        date = row.date,
        counterparty = details.firstOrNull().orEmpty().removeSuffix("End-to-End-Ref.:").trim()
            .ifBlank { type }.ifBlank { "Unbekannter Zahlungspartner" }.take(120),
        description = description,
        amountCents = amount,
        reference = reference
    )
}

package de.kontoklar.app

private const val COMDIRECT_AMOUNT = "[+−-]\\d{1,3}(?:\\.\\d{3})*,\\d{2}"
private const val COMDIRECT_IBAN = "[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}"
private const val COMDIRECT_DATE = "\\d{2}\\.\\d{2}\\.\\d{4}"
private val comdirectOverview = Regex("^(.+?)\\s+($COMDIRECT_IBAN)\\s+($COMDIRECT_AMOUNT)$")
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

private class ComdirectAccount(val name: String, val iban: String, val closing: Long)

private class ComdirectRow(val date: String) {
    val lines = mutableListOf<String>()
    var amount: Long? = null
}

/**
 * Parses the account sections of a comdirect Finanzreport. Each section runs from "Alter Saldo" to
 * "Neuer Saldo"; a booking is a pair of dates, several text lines and a signed amount on its own line.
 */
internal fun parseComdirectStatementText(text: String): ParsedBankStatement {
    val lines = text.lines().map(String::trim).filterNot { it.isBlank() || comdirectPageFrame.matches(it) }
    val accounts = lines.mapNotNull(comdirectOverview::matchEntire)
        .map { ComdirectAccount(it.groupValues[1], it.groupValues[2].replace(" ", ""), parseStatementMoney(it.groupValues[3])) }
    require(accounts.isNotEmpty()) { "Im comdirect-Finanzreport fehlt die Kontoübersicht." }
    val accountNames = accounts.map(ComdirectAccount::name).distinct().sortedByDescending(String::length)

    val ids = StatementIds()
    val transactions = mutableListOf<BankTransaction>()
    var heading: String? = null
    var opening: Long? = null
    val section = mutableListOf<ComdirectRow>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index++]
        val balance = comdirectBalance.matchEntire(line)
        val open = section.lastOrNull()?.takeIf { it.amount == null }
        when {
            balance != null && balance.groupValues[1] == "Alter" -> {
                require(opening == null) { "Im comdirect-Finanzreport fehlt der neue Saldo eines Kontos." }
                opening = parseStatementMoney(balance.groupValues[2])
            }
            balance != null -> {
                require(open == null) { "Eine comdirect-Buchung vom ${open?.date} enthält keinen Betrag." }
                val closing = parseStatementMoney(balance.groupValues[2])
                requireReconciled(requireNotNull(opening) { "Im comdirect-Finanzreport fehlt der alte Saldo eines Kontos." }, section.map { it.amount!! }, closing)
                // The closing balance tells accounts of the same name apart. A card has no IBAN in the overview and stays without one.
                val matches = accounts.filter { it.name == heading && it.closing == closing }
                require(matches.size < 2 || section.isEmpty()) {
                    "Zwei gleichnamige comdirect-Konten haben denselben Saldo und lassen sich nicht unterscheiden. Es wurde nichts importiert."
                }
                val iban = matches.firstOrNull()?.iban.orEmpty()
                section.filter { it.amount != 0L }.mapTo(transactions) { comdirectTransaction(it, iban, it.amount!!, ids) }
                section.clear()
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
                section += ComdirectRow(parseStatementDate(line) ?: error("Ungültiges comdirect-Buchungsdatum."))
            }
            comdirectAmount.matches(line) -> open.amount = parseStatementMoney(line)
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

package de.kontoklar.app

import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val MAX_MT940_BYTES = 20L * 1024 * 1024
private const val MAX_MT940_ENTRIES = 50_000
private val MT940_DATE = DateTimeFormatter.ofPattern("yyMMdd")
private val mt940Entry = Regex("^(\\d{6})(?:\\d{4})?(RC|RD|C|D)[A-Z]?(\\d+(?:[,.]\\d*)?|[,.]\\d+)(.*)$")
private val mt940Balance = Regex("^([CD])\\d{6}([A-Z]{3})(\\d+(?:[,.]\\d*)?|[,.]\\d+)$")
private val mt940Subfield = Regex("\\?(\\d{2})")
private val mt940SepaPurpose = Regex("SVWZ\\+(.*?)(?=(?:EREF|KREF|MREF|CRED|DEBT|COAM|OAMT|ABWA|ABWE|IBAN|BIC)\\+|$)")

/** One tagged field such as ":61:"; continuation lines belong to the field above them. */
private class Mt940Field(val tag: String, firstLine: String) {
    val lines = mutableListOf(firstLine)
}

/** Imports read-only MT940/Swift statements locally. No network access or credentials are involved. */
fun parseMt940(input: InputStream): ParsedBankStatement {
    val bytes = readUpTo(input, (MAX_MT940_BYTES + 1).toInt())
    require(bytes.size <= MAX_MT940_BYTES) { "Die MT940-Datei ist größer als 20 MB." }
    val fields = readMt940Fields(decodeMt940(bytes))
    val ids = StatementIds()
    val accounts = linkedSetOf<String>()
    val transactions = mutableListOf<BankTransaction>()
    var account = ""
    var opening: Long? = null
    var amounts = mutableListOf<Long>()
    fields.forEachIndexed { index, field ->
        when (field.tag) {
            "25" -> account = field.lines.first().trim().also { if (it.isNotBlank()) accounts += it }
            "60F", "60M" -> { requireClosed(opening); opening = parseMt940Balance(field.lines.first().trim()); amounts = mutableListOf() }
            "62F", "62M" -> {
                val closing = parseMt940Balance(field.lines.first().trim())
                opening?.let { requireReconciled(it, amounts, closing) }
                opening = null
            }
            "61" -> parseMt940Entry(field, fields.getOrNull(index + 1)?.takeIf { it.tag == "86" }, account, ids)?.let {
                amounts += it.amountCents
                transactions += it
                require(transactions.size <= MAX_MT940_ENTRIES) { "Die MT940-Datei enthält mehr als $MAX_MT940_ENTRIES Buchungen." }
            }
        }
    }
    requireClosed(opening)
    require(transactions.isNotEmpty()) { "Die MT940-Datei enthält keine importierbaren Buchungen." }
    return ParsedBankStatement(accounts.toList(), transactions)
}

private fun requireClosed(opening: Long?) =
    require(opening == null) { "In der MT940-Datei fehlt ein Endsaldo. Die Datei ist unvollständig." }

private fun readMt940Fields(content: String): List<Mt940Field> {
    val fields = mutableListOf<Mt940Field>()
    val tag = Regex("^:(\\d{2}[A-Z]?):(.*)$")
    for (line in content.lines()) {
        val start = tag.matchEntire(line)
        when {
            start != null -> fields += Mt940Field(start.groupValues[1], start.groupValues[2])
            line.isBlank() || line.trim() in setOf("-", "-}") -> Unit
            else -> fields.lastOrNull()?.lines?.add(line)
        }
    }
    return fields
}

private fun parseMt940Entry(entry: Mt940Field, information: Mt940Field?, account: String, ids: StatementIds): BankTransaction? {
    val match = mt940Entry.matchEntire(entry.lines.first().trim()) ?: error("Eine MT940-Buchung konnte nicht gelesen werden.")
    val (rawDate, mark, rawAmount, rawReference) = match.destructured
    val date = runCatching { LocalDate.parse(rawDate, MT940_DATE).toString() }
        .getOrElse { error("Eine MT940-Buchung enthält ein ungültiges Datum.") }
    // RC cancels an earlier credit and RD an earlier debit, so both move the balance the other way.
    val amount = if (mark == "C" || mark == "RD") parseMt940Amount(rawAmount) else -parseMt940Amount(rawAmount)
    if (amount == 0L) return null
    val reference = rawReference.trim().take(300)
    val supplement = entry.lines.drop(1).map(String::trim)

    // Earlier versions read only one of the two text blocks; the id keeps that text to recognise old imports.
    val idText = listOf(reference, supplement.ifEmpty { information?.lines.orEmpty().map(String::trim).filter(String::isNotBlank) }.joinToString(" "))
        .filter(String::isNotBlank).joinToString(" · ").take(800)
    val details = parseMt940Information(information?.lines.orEmpty())
    return BankTransaction(
        id = "mt940:" + ids.nextKeepingFirst(listOf(account, date, amount.toString(), idText, reference).joinToString("\u001f")),
        accountIban = account,
        date = date,
        counterparty = details.name.ifBlank { "Unbekannter Zahlungspartner" }.take(120),
        description = (listOf(details.text) + supplement).filter(String::isNotBlank).joinToString(" · ").ifBlank { reference }.take(800),
        amountCents = amount,
        reference = reference
    )
}

private class Mt940Information(val name: String, val text: String)

/** Splits the German ":86:" layout ("166?00Text?20Purpose?32Name"); other layouts stay plain text. */
private fun parseMt940Information(lines: List<String>): Mt940Information {
    val marks = mt940Subfield.findAll(lines.joinToString("")).toList()
    if (marks.isEmpty()) return Mt940Information("", lines.joinToString(" ", transform = String::trim))
    val raw = lines.joinToString("")
    val values = marks.mapIndexed { index, mark ->
        mark.groupValues[1].toInt() to raw.substring(mark.range.last + 1, marks.getOrNull(index + 1)?.range?.first ?: raw.length)
    }
    fun join(vararg codes: IntRange) = values.filter { (code, _) -> codes.any { code in it } }.joinToString("") { it.second }.trim()
    val purpose = join(20..29, 60..63)
    val readable = mt940SepaPurpose.find(purpose)?.groupValues?.get(1)?.trim()?.ifBlank { null } ?: purpose
    return Mt940Information(join(32..33), listOf(join(0..0), readable).filter(String::isNotBlank).joinToString(" · "))
}

private fun parseMt940Balance(value: String): Long {
    val match = mt940Balance.matchEntire(value) ?: error("Ein MT940-Saldo konnte nicht gelesen werden.")
    val (mark, currency, amount) = match.destructured
    require(currency == "EUR") { "Dieser Kontoimport unterstützt derzeit nur EUR (gefunden: $currency)." }
    return if (mark == "C") parseMt940Amount(amount) else -parseMt940Amount(amount)
}

private fun parseMt940Amount(value: String): Long = exactCents(value.replace(',', '.'))

private fun decodeMt940(bytes: ByteArray): String {
    val utf8 = String(bytes, Charsets.UTF_8)
    return if ('�' in utf8) String(bytes, Charsets.ISO_8859_1) else utf8
}

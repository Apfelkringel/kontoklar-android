package de.kontoklar.app

import android.content.Context
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale

private const val MAX_STATEMENT_PDF_BYTES = 60L * 1024 * 1024
private const val MAX_STATEMENT_TEXT_LENGTH = 20 * 1024 * 1024
internal const val NO_STATEMENT_BOOKINGS = "Dieser Kontoauszug enthält keine Buchungen."

internal val statementAmount = Regex("(?<![\\w/])(?:EUR\\s*)?(?:€\\s*)?[+−-]?(?:\\d{1,3}(?:[ ,.'’]\\d{3})+|\\d+)(?:[,.]\\d{2})(?!\\d)", RegexOption.IGNORE_CASE)

fun parseBankStatementPdf(input: InputStream, context: Context): ParsedBankStatement {
    initializePdfBoxIfNeeded(context)
    val text = PDDocument.load(
        LimitedPdfInputStream(input, MAX_STATEMENT_PDF_BYTES),
        MemoryUsageSetting.setupTempFileOnly()
    ).use(::extractBankStatementPdfText)
    return parseBankStatementText(text)
}

internal fun extractBankStatementPdfText(document: PDDocument): String =
    FastPdfTextStripper().getText(document)

/**
 * Picks the bank-specific parser for text extracted from a statement PDF.
 *
 * Every bank can name another one as a payee, so the issuer is recognised by its document layout
 * and not by the mere mention of a bank name.
 */
internal fun parseBankStatementText(text: String): ParsedBankStatement {
    require(text.length <= MAX_STATEMENT_TEXT_LENGTH) { "Der extrahierte Kontoauszug ist zu groß." }
    // Banks print non-breaking spaces between amount and currency; \s does not match them.
    val normalized = text.replace(Regex("[\\u00a0\\u202f]"), " ").replace("\r\n", "\n")
    fun has(value: String) = normalized.contains(value, ignoreCase = true)
    return when {
        has("comdirect") && has("Finanzreport Nr.") -> parseComdirectStatementText(normalized)
        has("C24 Bank") && has("Transaktionsübersicht") -> parseC24StatementText(normalized)
        has("Trade Republic Bank") -> parseTradeRepublicStatementText(normalized)
        else -> error("Das PDF ist kein unterstützter C24-, comdirect- oder Trade-Republic-Kontoauszug.")
    }
}

/** Fails instead of importing a statement whose bookings do not add up to its printed balances. */
internal fun requireReconciled(openingCents: Long, bookings: List<Long>, closingCents: Long) {
    require(bookings.fold(openingCents, Math::addExact) == closingCents) {
        "Die gelesenen Buchungen ergeben nicht den Endsaldo des Kontoauszugs. Es wurde nichts importiert."
    }
}

/** Derives repeatable ids, so importing the same statement twice adds nothing. */
internal class StatementIds {
    private val ordinals = mutableMapOf<String, Int>()

    fun next(vararg fields: String): String {
        val key = fields.joinToString("\u001f")
        return sha256Hex("$key\u001f${ordinalOf(key)}")
    }

    /** The bank's own reference is the same on the Finanzreport and in the comdirect API, so both name one booking. */
    fun comdirect(iban: String, date: String, amount: Long, reference: String, description: String): String =
        if (reference.isNotBlank()) next("comdirect", iban, amount.toString(), reference)
        else next(iban, date, amount.toString(), description)

    /** For formats whose ids had no ordinal at first: the first of several equal bookings keeps its old id. */
    fun nextKeepingFirst(key: String): String {
        val ordinal = ordinalOf(key)
        return sha256Hex(if (ordinal == 0) key else "$key\u001f$ordinal")
    }

    /** Counts how often [key] occurred before; tells apart equal bookings on the same day. */
    private fun ordinalOf(key: String): Int = ordinals.getOrDefault(key, 0).also { ordinals[key] = it + 1 }
}

private val HEX_BYTES = Array(256) { "%02x".format(Locale.ROOT, it) }

internal fun bytesToHex(bytes: ByteArray): String =
    bytes.joinToString("") { HEX_BYTES[it.toInt() and 0xff] }

internal fun sha256Hex(value: String): String =
    bytesToHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

private val dateSeparators = Regex("[\\s./]+")

private val statementMonths = listOf(
    setOf("jan"), setOf("feb"), setOf("mär", "mar", "mrz"), setOf("apr"), setOf("mai", "may"), setOf("jun"),
    setOf("jul"), setOf("aug"), setOf("sep"), setOf("okt", "oct"), setOf("nov"), setOf("dez", "dec")
)

/** Reads ISO, numeric German and written German or English dates such as "01 Nov. 2026". */
internal fun parseStatementDate(value: String): String? = runCatching {
    val text = value.trim()
    val parts = text.split(dateSeparators).filter(String::isNotBlank)
    when {
        text.contains('-') -> LocalDate.parse(text)
        else -> {
            require(parts.size == 3)
            val month = parts[1].toIntOrNull()
                ?: (statementMonths.indexOfFirst { parts[1].lowercase().take(3) in it } + 1)
            LocalDate.of(parts[2].toInt(), month, parts[0].toInt())
        }
    }.toString()
}.getOrNull()

internal fun parseStatementMoney(value: String): Long {
    val cleaned = withoutMoneyGrouping(value.replace("EUR", "", ignoreCase = true).replace("€", "").replace("−", "-")).trim()
    val sign = if (cleaned.startsWith('-')) -1 else 1
    val unsigned = cleaned.removePrefix("-").removePrefix("+")
    val decimalSeparator = maxOf(unsigned.lastIndexOf(','), unsigned.lastIndexOf('.'))
    require(decimalSeparator >= 0) { "Ungültiger Betrag im Kontoauszug." }
    val integer = unsigned.substring(0, decimalSeparator).replace(",", "").replace(".", "")
    val decimal = unsigned.substring(decimalSeparator + 1)
    require(decimal.length == 2 && integer.isNotBlank()) { "Ungültiger Betrag im Kontoauszug." }
    return exactCents("$integer.$decimal") * sign
}

private class LimitedPdfInputStream(input: InputStream, private val maxBytes: Long) : FilterInputStream(input) {
    private var consumed = 0L
    override fun read(): Int = super.read().also { if (it >= 0) count(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        super.read(buffer, offset, length).also { if (it > 0) count(it) }

    private fun count(bytes: Int) {
        consumed += bytes
        require(consumed <= maxBytes) { "Das Kontoauszug-PDF ist größer als 60 MB." }
    }
}

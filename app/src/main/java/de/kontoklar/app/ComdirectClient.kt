package de.kontoklar.app

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.UUID

internal const val COMDIRECT_CONNECTION_ID = "comdirect"
private const val COMDIRECT_BASE_URL = "https://api.comdirect.de"
private const val COMDIRECT_API = "/api"
private const val MAX_COMDIRECT_RESPONSE_BYTES = 20 * 1024 * 1024
private const val MAX_COMDIRECT_PAGES = 500
private const val INCOMPLETE_COMDIRECT_LIST = "comdirect hat die Liste nicht vollständig geliefert."

internal class ComdirectResponse(val status: Int, val body: String, val authenticationInfo: String? = null)

internal fun interface ComdirectHttp {
    fun send(method: String, path: String, headers: Map<String, String>, body: String?): ComdirectResponse
}

/** API access that comdirect issues to each customer for their own applications. */
internal class ComdirectCredentials(val clientId: String, val clientSecret: String)

internal enum class ComdirectTanType { PUSH, PHOTO, SMS }

/** A login that waits for its TAN. Holds tokens, so it stays in memory only and is no data class. */
internal class ComdirectLogin(
    val credentials: ComdirectCredentials,
    val requestSession: String,
    val sessionId: String,
    val challengeId: String,
    val tanType: ComdirectTanType,
    /** The photoTAN image as Base64 PNG or the masked phone number. */
    val challenge: String,
    @Volatile var token: String
) {
    var tanAccepted = false
    var mayReadAccounts = false
}

/**
 * Reads the customer's own comdirect accounts straight from the bank, without a KontoKlar server.
 *
 * Follows comdirect's REST API: password login, session TAN, then a token that may read accounts.
 * There is no call for transfers or orders. comdirect blocks online banking after three wrong PINs or
 * TANs and after five unused TAN requests, so nothing here is ever repeated automatically.
 */
internal class ComdirectClient(private val http: ComdirectHttp = ComdirectHttp(::sendToComdirect)) {

    /** Signs in and requests one TAN. */
    fun start(credentials: ComdirectCredentials, accessNumber: String, pin: String): ComdirectLogin {
        val token = requestToken(
            credentials, "grant_type" to "password", "username" to accessNumber, "password" to pin,
            failure = "comdirect hat die Anmeldung abgelehnt. Prüfe Zugangsnummer, PIN und API-Zugangsdaten. Nach drei falschen PIN-Eingaben sperrt comdirect den Zugang."
        )
        try {
            return requestTan(credentials, token)
        } catch (failure: Exception) {
            revoke(token)
            throw failure
        }
    }

    private fun requestTan(credentials: ComdirectCredentials, token: String): ComdirectLogin {
        val requestSession = UUID.randomUUID().toString().replace("-", "")
        val sessions = call("GET", "$COMDIRECT_API/session/clients/user/v1/sessions", token, requestSession)
        val sessionId = JSONArray(sessions.body).optJSONObject(0)?.text("identifier").orEmpty()
        check(sessionId.isNotBlank()) { "comdirect hat keine Sitzung eröffnet." }

        val validated = call("POST", "${sessionPath(sessionId)}/validate", token, requestSession, body = activeSession(sessionId))
        val info = JSONObject(validated.authenticationInfo ?: error("comdirect hat keine TAN angefordert."))
        return ComdirectLogin(
            credentials = credentials,
            requestSession = requestSession,
            sessionId = sessionId,
            challengeId = info.text("id"),
            tanType = when (val type = info.text("typ")) {
                "P_TAN_PUSH" -> ComdirectTanType.PUSH
                "P_TAN" -> ComdirectTanType.PHOTO
                "M_TAN" -> ComdirectTanType.SMS
                else -> error("Das TAN-Verfahren $type wird nicht unterstützt.")
            },
            challenge = info.text("challenge"),
            token = token
        )
    }

    /** Activates the TAN and loads everything. After a failed download it can be called again without a new TAN. */
    fun finish(login: ComdirectLogin, tan: String = ""): LiveBankSnapshot {
        if (!login.tanAccepted) {
            require(login.tanType == ComdirectTanType.PUSH || tan.isNotBlank()) { "Bitte gib die TAN ein." }
            val headers = buildMap {
                put("x-once-authentication-info", JSONObject().put("id", login.challengeId).toString())
                if (login.tanType != ComdirectTanType.PUSH) put("x-once-authentication", tan.trim())
            }
            call(
                "PATCH", sessionPath(login.sessionId), login.token, login.requestSession, headers, activeSession(login.sessionId),
                failure = "comdirect hat die TAN nicht angenommen. Nach drei falschen TANs sperrt comdirect den Zugang."
            )
            login.tanAccepted = true
        }
        if (!login.mayReadAccounts) {
            login.token = requestToken(
                login.credentials, "grant_type" to "cd_secondary", "token" to login.token,
                failure = "comdirect hat den Kontozugriff nicht freigegeben."
            )
            login.mayReadAccounts = true
        }
        val snapshot = loadSnapshot(login)
        signOut(login)
        return snapshot
    }

    /** Ends the access at the bank, once. */
    fun signOut(login: ComdirectLogin) {
        val token = login.token
        login.token = ""
        if (token.isNotBlank()) revoke(token)
    }

    /** The token expires on its own after ten minutes, so a failure here must not hide the result or its error. */
    private fun revoke(token: String) {
        runCatching { http.send("DELETE", "/oauth/revoke", authorization(token) + formType, null) }
    }

    private fun loadSnapshot(login: ComdirectLogin): LiveBankSnapshot {
        val ids = StatementIds()
        val balances = loadAll(login, "$COMDIRECT_API/banking/clients/user/v2/accounts/balances")
        val transactions = balances.filter { it.obj("balance").text("unit") == "EUR" }.flatMap { balance ->
            loadAll(login, "$COMDIRECT_API/banking/v1/accounts/${pathSegment(balance.text("accountId"))}/transactions?transactionState=BOOKED")
                .mapNotNull { comdirectTransaction(it, balance.obj("account").text("iban"), ids) }
        }
        val depots = loadAll(login, "$COMDIRECT_API/brokerage/clients/user/v3/depots")
        val positions = depots.flatMap { depot ->
            loadAll(login, "$COMDIRECT_API/brokerage/v3/depots/${pathSegment(depot.text("depotId"))}/positions?with-attr=instrument")
                .map { comdirectPosition(it, depot.text("depotId")) }
        }
        return LiveBankSnapshot(
            connection = LiveBankConnection(COMDIRECT_CONNECTION_ID, "comdirect", "READY"),
            transactions = transactions,
            accounts = balances.map(::comdirectAccount) + depots.map(::comdirectDepot),
            securities = positions
        )
    }

    /** Pages through a list; comdirect names the offset "paging-first" and the total "matches". */
    private fun loadAll(login: ComdirectLogin, path: String): List<JSONObject> {
        val values = mutableListOf<JSONObject>()
        var expected = -1
        var previous = ""
        repeat(MAX_COMDIRECT_PAGES) {
            val page = if (values.isEmpty()) path else "$path${if ('?' in path) '&' else '?'}paging-first=${values.size}"
            val json = JSONObject(call("GET", page, login.token, login.requestSession).body)
            val rows = json.optJSONArray("values")
            val paging = json.obj("paging")
            val total = paging.optInt("matches", -1)
            check(rows != null && total >= 0 && paging.optInt("index", values.size) == values.size) { INCOMPLETE_COMDIRECT_LIST }
            // A booking that arrives meanwhile moves the others to a later page, and one would be read twice.
            check(expected < 0 || total == expected) { "Bei comdirect kam gerade eine Buchung dazu. Lade noch einmal." }
            expected = total
            check(rows.length() == 0 || rows.toString() != previous) { INCOMPLETE_COMDIRECT_LIST }
            previous = rows.toString()
            repeat(rows.length()) { values += rows.getJSONObject(it) }
            if (values.size >= total) return values
            check(rows.length() > 0) { INCOMPLETE_COMDIRECT_LIST }
        }
        error("comdirect hat ungewöhnlich viele Einträge geliefert.")
    }

    private fun requestToken(credentials: ComdirectCredentials, vararg fields: Pair<String, String>, failure: String): String {
        val form = (listOf("client_id" to credentials.clientId, "client_secret" to credentials.clientSecret) + fields)
            .joinToString("&") { (name, value) -> "$name=${formEncoded(value)}" }
        val response = http.send("POST", "/oauth/token", formType, form)
        if (response.status in 400..403) error(failure)
        requireSuccess(response)
        return JSONObject(response.body).text("access_token").ifBlank { error(failure) }
    }

    private fun call(
        method: String,
        path: String,
        token: String,
        requestSession: String,
        extraHeaders: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        failure: String? = null
    ): ComdirectResponse {
        val requestInfo = JSONObject().put(
            "clientRequestId",
            JSONObject().put("sessionId", requestSession).put("requestId", (System.currentTimeMillis() % 1_000_000_000).toString().padStart(9, '0'))
        )
        val headers = authorization(token) + extraHeaders + ("x-http-request-info" to requestInfo.toString()) +
            if (body != null) mapOf("Content-Type" to "application/json") else emptyMap()
        val response = http.send(method, path, headers, body?.toString())
        if (failure != null && response.status in 400..499) error(failure)
        requireSuccess(response)
        return response
    }

    private fun requireSuccess(response: ComdirectResponse) {
        if (response.status in 200..299) return
        val message = runCatching { JSONObject(response.body).getJSONArray("messages").getJSONObject(0).text("message") }.getOrDefault("")
        error(message.ifBlank { "comdirect ist gerade nicht erreichbar (HTTP ${response.status})." })
    }

    private val formType = mapOf("Content-Type" to "application/x-www-form-urlencoded")
    private fun authorization(token: String) = mapOf("Authorization" to "Bearer $token")
    private fun sessionPath(id: String) = "$COMDIRECT_API/session/clients/user/v1/sessions/${pathSegment(id)}"
    private fun activeSession(id: String) = JSONObject().put("identifier", id).put("sessionTanActive", true).put("activated2FA", true)
    private fun formEncoded(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun pathSegment(value: String) = formEncoded(value).replace("+", "%20")
}

private fun sendToComdirect(method: String, path: String, headers: Map<String, String>, body: String?): ComdirectResponse {
    val connection = (URL(COMDIRECT_BASE_URL + path).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        instanceFollowRedirects = false
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("Accept", "application/json")
        // Waiting for the TAN outlasts a kept connection, and a dead one would fail the next request.
        setRequestProperty("Connection", "close")
        headers.forEach(::setRequestProperty)
    }
    return try {
        if (body != null) {
            connection.doOutput = true
            val payload = body.toByteArray()
            // Android silently repeats a buffered request after a connection error. A streamed PIN or TAN goes out once.
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
        }
        val status = connection.responseCode
        val bytes = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.use { readUpTo(it, MAX_COMDIRECT_RESPONSE_BYTES + 1) } ?: ByteArray(0)
        check(bytes.size <= MAX_COMDIRECT_RESPONSE_BYTES) { "Die Antwort von comdirect ist unerwartet groß." }
        ComdirectResponse(status, String(bytes), connection.getHeaderField("x-once-authentication-info"))
    } finally {
        connection.disconnect()
    }
}

private fun comdirectAccount(json: JSONObject): BankAccountSummary {
    val account = json.obj("account")
    return BankAccountSummary(
        id = "comdirect:${json.text("accountId")}",
        connectionId = COMDIRECT_CONNECTION_ID,
        name = "comdirect ••••${account.text("iban").ifBlank { account.text("accountDisplayId") }.takeLast(4)}",
        type = account.obj("accountType").text("text").ifBlank { "Konto" },
        currency = json.obj("balance").text("unit").ifBlank { "EUR" },
        balanceMinor = json.obj("balance").cents("value"),
        asOfDate = LocalDate.now().toString()
    )
}

private fun comdirectDepot(json: JSONObject) = BankAccountSummary(
    id = "comdirect:${json.text("depotId")}",
    connectionId = COMDIRECT_CONNECTION_ID,
    name = "comdirect-Depot ••••${json.text("depotDisplayId").takeLast(4)}",
    type = "SECURITY",
    currency = "EUR",
    balanceMinor = null,
    asOfDate = LocalDate.now().toString()
)

private fun comdirectTransaction(json: JSONObject, iban: String, ids: StatementIds): BankTransaction? {
    if (json.text("bookingStatus") == "NOTBOOKED") return null
    check(json.obj("amount").text("unit") == "EUR") { "Eine comdirect-Buchung ist nicht in Euro." }
    val amount = exactCents(json.obj("amount").text("value"))
    if (amount == 0L) return null
    // The specification shows the booking date as an object, live answers may send plain text.
    val date = listOf(json.obj("bookingDate").text("date"), json.text("bookingDate"), json.obj("valutaDate").text("date"), json.text("valutaDate"))
        .firstNotNullOfOrNull { value -> runCatching { LocalDate.parse(value).toString() }.getOrNull() }
        ?: error("Eine comdirect-Buchung enthält kein gültiges Datum.")
    val type = json.obj("transactionType").text("text")
    val partner = (if (amount < 0) listOf("creditor") else listOf("remitter", "deptor", "debtor"))
        .firstNotNullOfOrNull { json.obj(it).text("holderName").ifBlank { null } }.orEmpty()
    val reference = json.text("reference")
    val description = listOf(type, comdirectPurpose(json.text("remittanceInfo"))).filter(String::isNotBlank).joinToString(" · ").take(800)
    return BankTransaction(
        id = ids.comdirect(iban, date, amount, reference, description),
        accountIban = iban,
        date = date,
        counterparty = partner.ifBlank { type }.ifBlank { "Unbekannter Zahlungspartner" }.take(120),
        description = description,
        amountCents = amount,
        reference = reference
    )
}

/** Purposes arrive as numbered lines of 35 characters ("01first line   02second line"). */
internal fun comdirectPurpose(raw: String): String {
    val lines = raw.chunked(37)
    if (lines.withIndex().any { (index, line) -> !line.startsWith("%02d".format(index + 1)) }) return raw.trim()
    return lines.joinToString("") { line -> line.drop(2).let { if (it.endsWith(' ')) it.trimEnd() + " " else it } }.trim()
}

private fun comdirectPosition(json: JSONObject, depotId: String): BankSecurityPosition {
    val instrument = json.obj("instrument")
    val price = json.obj("currentPrice")
    return BankSecurityPosition(
        id = "comdirect:${json.text("positionId")}",
        accountId = "comdirect:$depotId",
        connectionId = COMDIRECT_CONNECTION_ID,
        name = instrument.text("name").ifBlank { "WKN ${json.text("wkn")}" },
        isin = instrument.text("isin"),
        wkn = json.text("wkn"),
        quantityNominal = json.obj("quantity").text("value").toDoubleOrNull(),
        quantityType = if (json.obj("quantity").text("unit") == "XXX") "Stück" else json.obj("quantity").text("unit"),
        quoteType = price.text("type"),
        quoteMinor = price.obj("price").cents("value"),
        quoteCurrency = price.obj("price").text("unit"),
        marketValueMinor = json.obj("currentValue").cents("value"),
        marketValueCurrency = json.obj("currentValue").text("unit"),
        profitOrLossMinor = json.obj("profitLossPurchaseAbs").cents("value"),
        quoteDate = price.text("priceDateTime").take(10)
    )
}

private fun JSONObject.obj(name: String): JSONObject = optJSONObject(name) ?: JSONObject()
private fun JSONObject.text(name: String): String = opt(name)?.takeUnless { it == JSONObject.NULL || it is JSONObject || it is JSONArray }?.toString()?.trim().orEmpty()
private fun JSONObject.cents(name: String): Long? =
    text(name).ifBlank { null }?.let { BigDecimal(it).setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact() }

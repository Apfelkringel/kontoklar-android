package de.kontoklar.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays the bank with the answers from comdirect's REST API specification; names and numbers are invented. */
private class FakeComdirect(private val tanType: String = "P_TAN_PUSH") : ComdirectHttp {
    class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String?)

    val requests = mutableListOf<Request>()
    val overrides = mutableMapOf<String, ArrayDeque<ComdirectResponse>>()

    override fun send(method: String, path: String, headers: Map<String, String>, body: String?): ComdirectResponse {
        requests += Request(method, path, headers, body)
        overrides["$method $path"]?.removeFirstOrNull()?.let { return it }
        val accounts = "/api/banking/v1/accounts/ACC1/transactions?transactionState=BOOKED"
        return when ("$method $path") {
            "POST /oauth/token" ->
                ComdirectResponse(200, """{"access_token":"${if ("cd_secondary" in body!!) "second" else "first"}","expires_in":599}""")
            "GET /api/session/clients/user/v1/sessions" ->
                ComdirectResponse(200, """[{"identifier":"SESSION","sessionTanActive":false,"activated2FA":false}]""")
            "POST /api/session/clients/user/v1/sessions/SESSION/validate" ->
                ComdirectResponse(201, "{}", """{"id":"7654321","typ":"$tanType","challenge":"+49-160-99XXXX","availableTypes":["P_TAN","M_TAN"]}""")
            "PATCH /api/session/clients/user/v1/sessions/SESSION" -> ComdirectResponse(200, "{}")
            "GET /api/banking/clients/user/v2/accounts/balances" -> ComdirectResponse(200, """{"paging":{"index":0,"matches":1},"values":[
                {"accountId":"ACC1","account":{"accountDisplayId":"123456700","currency":"EUR","iban":"DE89370400440532013000","accountType":{"key":"CA","text":"Girokonto"}},
                 "balance":{"value":"1234.56","unit":"EUR"}}]}""")
            "GET $accounts" -> ComdirectResponse(200, """{"paging":{"index":0,"matches":3},"values":[
                {"reference":"AB1C23DE4FGH56IJ/1","bookingStatus":"BOOKED","bookingDate":{"date":"2026-02-04"},"amount":{"value":"-12.5","unit":"EUR"},
                 "creditor":{"holderName":"Trade Republic Bank GmbH"},"transactionType":{"key":"DIRECT_DEBIT","text":"Lastschrift"},
                 "remittanceInfo":"01Rechnung 4711 fuer die Dienstleistu02ngen im Januar                    "},
                {"reference":"ZZ1C23DE4FGH99IJ/2","bookingStatus":"BOOKED","bookingDate":"2026-02-06","amount":{"value":"1000","unit":"EUR"},
                 "deptor":{"holderName":"Beispiel GmbH"},"transactionType":{"key":"TRANSFER","text":"Übertrag"},"remittanceInfo":null}]}""")
            "GET $accounts&paging-first=2" -> ComdirectResponse(200, """{"paging":{"index":2,"matches":3},"values":[
                {"reference":"YY1C23DE4FGH99IJ/3","bookingStatus":"BOOKED","bookingDate":null,"valutaDate":"2026-02-07","amount":{"value":"-1.00","unit":"EUR"},
                 "transactionType":{"key":"FEE","text":"Gebühr"}}]}""")
            "GET /api/brokerage/clients/user/v3/depots" ->
                ComdirectResponse(200, """{"paging":{"index":0,"matches":1},"values":[{"depotId":"DEP1","depotDisplayId":"987654321"}]}""")
            "GET /api/brokerage/v3/depots/DEP1/positions?with-attr=instrument" -> ComdirectResponse(200, """{"paging":{"index":0,"matches":1},"values":[
                {"depotId":"DEP1","positionId":"POS1","wkn":"A1B2C3","quantity":{"value":"2.5","unit":"XXX"},
                 "currentPrice":{"type":"BID","price":{"value":"100.255","unit":"EUR"},"priceDateTime":"2026-02-06T12:29:30+01"},
                 "currentValue":{"value":"250.64","unit":"EUR"},"profitLossPurchaseAbs":{"value":"-3.10","unit":"EUR"},
                 "instrument":{"isin":"IE00TEST1234","name":"ETF Muster"}}]}""")
            "DELETE /oauth/revoke" -> ComdirectResponse(204, "")
            else -> ComdirectResponse(404, "")
        }
    }
}

class ComdirectClientTest {
    private val credentials = ComdirectCredentials("User_1", "s&cret")

    @Test fun signsInWaitsForTheTanAndLoadsEverything() {
        val bank = FakeComdirect()
        val client = ComdirectClient(bank)

        val login = client.start(credentials, "12345678", "11 22")
        assertEquals(ComdirectTanType.PUSH, login.tanType)
        assertEquals("client_id=User_1&client_secret=s%26cret&grant_type=password&username=12345678&password=11+22", bank.requests.first().body)
        assertFalse("nothing is activated before the user confirmed", bank.requests.any { it.method == "PATCH" })

        val snapshot = client.finish(login)
        val activation = bank.requests.single { it.method == "PATCH" }
        assertEquals("7654321", JSONObject(activation.headers.getValue("x-once-authentication-info")).getString("id"))
        assertFalse("x-once-authentication" in activation.headers)
        assertTrue(JSONObject(activation.body!!).getBoolean("activated2FA"))
        assertEquals(9, JSONObject(activation.headers.getValue("x-http-request-info")).getJSONObject("clientRequestId").getString("requestId").length)
        assertTrue(bank.requests.filter { "/banking/" in it.path || "/brokerage/" in it.path }.all { it.headers["Authorization"] == "Bearer second" })
        assertEquals("/oauth/revoke", bank.requests.last().path)

        assertEquals(listOf(-1_250L, 100_000L, -100L), snapshot.transactions.map { it.amountCents })
        assertEquals(listOf("2026-02-04", "2026-02-06", "2026-02-07"), snapshot.transactions.map { it.date })
        assertEquals(listOf("Trade Republic Bank GmbH", "Beispiel GmbH", "Gebühr"), snapshot.transactions.map { it.counterparty })
        assertEquals("Lastschrift · Rechnung 4711 fuer die Dienstleistungen im Januar", snapshot.transactions.first().description)
        assertEquals(listOf(123_456L, null), snapshot.accounts.map { it.balanceMinor })
        val position = snapshot.securities.single()
        assertEquals("comdirect:DEP1", position.accountId)
        assertEquals("ETF Muster" to 25_064L, position.name to position.marketValueMinor)
        assertEquals(-310L, position.profitOrLossMinor)
    }

    @Test fun recognisesBookingsAlreadyImportedFromTheFinanzreport() {
        val report = parseBankStatementText("""
            comdirect
            Finanzreport Nr. 2 per 28.02.2026 - Seite 1
            Girokonto DE89 3704 0044 0532 0130 00 +87,50
            Girokonto
            Alter Saldo 31.01.2026 +100,00
            05.02.2026
            05.02.2026
            Lastschrift
            AB1C23DE4FGH
            56IJ/1
            Trade Republic Bank GmbH
            -12,50
            Neuer Saldo 28.02.2026 +87,50
        """.trimIndent())
        val client = ComdirectClient(FakeComdirect())

        assertEquals(report.transactions.single().id, client.finish(client.start(credentials, "1", "2")).transactions.first().id)
    }

    @Test fun sendsTypedTansAndNeverRepeatsThem() {
        val bank = FakeComdirect(tanType = "M_TAN")
        val client = ComdirectClient(bank)
        val login = client.start(credentials, "1", "2")
        assertEquals("+49-160-99XXXX", login.challenge)
        assertTrue(runCatching { client.finish(login, " ") }.isFailure)
        assertTrue("an empty TAN is not sent", bank.requests.none { it.method == "PATCH" })

        bank.overrides["GET /api/banking/clients/user/v2/accounts/balances"] = ArrayDeque(listOf(ComdirectResponse(503, "")))
        assertTrue(runCatching { client.finish(login, "123456") }.exceptionOrNull()!!.message!!.contains("503"))
        assertEquals(3, client.finish(login).transactions.size)
        assertEquals("123456", bank.requests.single { it.method == "PATCH" }.headers["x-once-authentication"])
    }

    @Test fun explainsRejectedLoginsAndTans() {
        val bank = FakeComdirect()
        val client = ComdirectClient(bank)
        bank.overrides["POST /oauth/token"] = ArrayDeque(listOf(ComdirectResponse(400, """{"error":"invalid_grant"}""")))
        assertTrue(runCatching { client.start(credentials, "1", "2") }.exceptionOrNull()!!.message!!.contains("drei falschen PIN"))
        assertEquals("a rejected PIN is not tried again", 1, bank.requests.size)

        val login = client.start(credentials, "1", "2")
        bank.overrides["PATCH /api/session/clients/user/v1/sessions/SESSION"] = ArrayDeque(listOf(ComdirectResponse(400, "")))
        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("nicht angenommen"))
        assertFalse(login.tanAccepted)
    }

    @Test fun refusesIncompleteLists() {
        val bank = FakeComdirect()
        val client = ComdirectClient(bank)
        val login = client.start(credentials, "1", "2")
        bank.overrides["GET /api/banking/v1/accounts/ACC1/transactions?transactionState=BOOKED&paging-first=2"] =
            ArrayDeque(listOf(ComdirectResponse(200, """{"paging":{"index":0,"matches":3},"values":[]}""")))

        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("nicht vollständig"))

        for (body in listOf("{}", """{"values":[]}""", """{"paging":{"index":0,"matches":-1},"values":[]}""")) {
            bank.overrides["GET /api/banking/clients/user/v2/accounts/balances"] = ArrayDeque(listOf(ComdirectResponse(200, body)))
            assertTrue(body, runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("nicht vollständig"))
        }
    }

    @Test fun refusesForeignCurrencyAndFractionsOfCents() {
        val client = ComdirectClient(FakeComdirect().also { bank ->
            bank.overrides["GET /api/banking/v1/accounts/ACC1/transactions?transactionState=BOOKED"] = ArrayDeque(
                listOf(""""-1.00","unit":"USD"""", """"-1.005","unit":"EUR"""").map {
                    ComdirectResponse(200, """{"paging":{"index":0,"matches":1},"values":[{"bookingDate":"2026-02-04","amount":{"value":$it}}]}""")
                }
            )
        })
        val login = client.start(credentials, "1", "2")

        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("nicht in Euro"))
        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("Nachkommastellen"))
        assertEquals("the next download works again", 3, client.finish(login).transactions.size)
    }

    @Test fun endsTheAccessWhenTheTanRequestFails() {
        val bank = FakeComdirect(tanType = "UNKNOWN")
        assertTrue(runCatching { ComdirectClient(bank).start(credentials, "1", "2") }.exceptionOrNull()!!.message!!.contains("UNKNOWN"))
        assertEquals("/oauth/revoke" to "Bearer first", bank.requests.last().let { it.path to it.headers["Authorization"] })
        assertEquals("application/x-www-form-urlencoded", bank.requests.last().headers["Content-Type"])
    }

    @Test fun endsTheAccessOnce() {
        val bank = FakeComdirect()
        val client = ComdirectClient(bank)
        val login = client.start(credentials, "1", "2")
        client.signOut(login)
        client.signOut(login)
        assertEquals(1, bank.requests.count { it.path == "/oauth/revoke" })
    }

    @Test fun refusesRepeatedAndShiftedPages() {
        val bank = FakeComdirect()
        val client = ComdirectClient(bank)
        val login = client.start(credentials, "1", "2")
        val path = "GET /api/banking/clients/user/v2/accounts/balances"
        fun page(total: Int, account: String) = ComdirectResponse(200, """{"paging":{"matches":$total},"values":[{"accountId":"$account"}]}""")
        bank.overrides[path] = ArrayDeque(listOf(page(2, "A"), page(2, "A")))
        bank.overrides["$path?paging-first=1"] = ArrayDeque(listOf(page(2, "A"), page(3, "B")))

        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("nicht vollständig"))
        assertTrue(runCatching { client.finish(login) }.exceptionOrNull()!!.message!!.contains("kam gerade eine Buchung dazu"))
        assertEquals("the next download works again", 3, client.finish(login).transactions.size)
    }
}

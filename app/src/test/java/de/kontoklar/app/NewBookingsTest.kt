package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same comdirect booking reaches the app as CSV, as Finanzreport and from the API, each with its own id. */
class NewBookingsTest {
    private val giro = "DE02200411110123456789"

    private fun booking(id: String, iban: String = giro, day: Int = 15, partner: String = "Laden", text: String = "", cents: Long = -1_000, reference: String = "") =
        BankTransaction(id, iban, "2026-09-%02d".format(day), partner, text, cents, reference = reference)

    private fun added(known: List<BankTransaction>, incoming: List<BankTransaction>) = newBookings(known, incoming).map { it.id }

    private val r1 = "AB1C23DE4FGH56IJ/1"
    private val r12 = "AB1C23DE4FGH56IJ/12"

    @Test fun theReferenceInTheCsvTextNamesTheBooking() {
        val csv = booking("csv", iban = "", day = 14, partner = "Stadtwerke AG", text = "Lastschrift · Auftraggeber: Stadtwerke AG Buchungstext: Abschlag Ref. $r1")
        for (account in listOf(giro, "")) {
            val api = listOf(booking("a", iban = account, reference = r12), booking("b", iban = account, reference = r1))
            assertEquals(listOf("a"), added(listOf(csv), api))
            assertEquals("the other way round", emptyList<String>(), added(api, listOf(csv)))
        }
    }

    @Test fun withoutReferenceThePartnerDecides() {
        val report = listOf(booking("report", partner = "Bäcker"))
        val api = booking("api", partner = "BÄCKER", reference = r1)
        assertEquals(emptyList<String>(), added(report, listOf(api)))
        assertEquals(emptyList<String>(), added(listOf(api), report))
        assertEquals("a second equal payment", listOf("second"), added(report, listOf(booking("first", partner = "Bäcker"), booking("second", partner = "Bäcker"))))
    }

    /** The amount and the day alone prove nothing. A duplicate is visible, a lost booking is not. */
    @Test fun anotherPartnerIsNeverDropped() {
        val fee = listOf(booking("fee", partner = "Entgelt"))
        for (reference in listOf("", r1)) {
            val baker = booking("baker", partner = "Bäcker", reference = reference)
            assertEquals(listOf("baker"), added(fee, listOf(baker)))
            assertEquals(listOf("fee"), added(listOf(baker), fee))
            assertEquals(listOf("baker"), added(fee, listOf(baker, booking("same", partner = "Entgelt", reference = r12))))
        }
    }

    @Test fun differentPaymentsStay() {
        val known = listOf(booking("known", reference = r1))
        val incoming = listOf(
            booking("otherReference", reference = r12), booking("otherDay", day = 16),
            booking("otherAmount", cents = -1_001), booking("otherAccount", iban = "DE02200411110999999999")
        )
        assertEquals(incoming.map { it.id }, added(known, incoming))
    }

    /** Statements of other banks and of cards come without an account, so the same shop on the same day proves nothing. */
    @Test fun bookingsWithoutAccountNeedTheReference() {
        assertEquals(listOf("api"), added(listOf(booking("card", iban = "")), listOf(booking("api", reference = r1))))
        assertEquals("a repeated reference of another bank is no proof", listOf("october"),
            added(listOf(booking("september", iban = "", reference = "RENT")), listOf(booking("october", iban = "", day = 30, reference = "RENT"))))
    }

    @Test fun thousandsOfBookingsStayFast() {
        val known = List(20_000) { booking("known$it", day = it % 28 + 1, text = "Kartenzahlung") }
        val incoming = List(20_000) { booking("new$it", day = it % 28 + 1, text = "Kartenzahlung") }
        val start = System.nanoTime()
        assertEquals(emptyList<String>(), added(known, incoming))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
    }

    @Test fun aKnownIdIsNotUsedForAnotherBooking() {
        val a = booking("a")
        assertEquals(listOf("b"), added(listOf(a), listOf(booking("b"), a)))
    }

    @Test fun otherBanksAreComparedByIdOnly() {
        val iban = "DE89370400440532013000"
        assertEquals(listOf("pdf"), added(listOf(booking("csv", iban = iban)), listOf(booking("pdf", iban = iban))))
    }
}

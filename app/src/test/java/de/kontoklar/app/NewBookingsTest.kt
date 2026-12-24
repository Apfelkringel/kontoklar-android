package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same comdirect booking reaches the app as CSV, as Finanzreport and from the API, each with its own id. */
class NewBookingsTest {
    private val giro = "DE02200411110123456789"

    private fun booking(id: String, iban: String = giro, day: Int = 15, partner: String = "Laden", text: String = "", cents: Long = -1_000, reference: String = "") =
        BankTransaction(id, iban, "2026-09-%02d".format(day), partner, text, cents, reference = reference)

    private fun added(known: List<BankTransaction>, incoming: List<BankTransaction>) = newBookings(known, incoming).map { it.id }

    @Test fun theReferenceInTheCsvTextNamesTheBooking() {
        val csv = booking("csv", iban = "", day = 14, partner = "Stadtwerke AG", text = "Lastschrift · Auftraggeber: Stadtwerke AG Buchungstext: Abschlag Ref. ABC/1")
        val api = listOf(booking("a", reference = "ABC/1"), booking("b", reference = "ABC/12"))
        assertEquals(listOf("b"), added(listOf(csv), api))
        assertEquals("the other way round", emptyList<String>(), added(api, listOf(csv)))
    }

    @Test fun withoutReferenceEachKnownBookingStandsForOneNewBooking() {
        val known = listOf(booking("csv", iban = "", partner = "Bäcker"))
        assertEquals(listOf("shop"), added(known, listOf(booking("shop"), booking("baker", partner = "BÄCKER"))))
        assertEquals(listOf("second"), added(listOf(booking("report", text = "Zinsen")), listOf(booking("first", partner = "Zins"), booking("second", partner = "Zins"))))
    }

    @Test fun differentPaymentsStay() {
        val known = listOf(booking("known", reference = "R/1"))
        val incoming = listOf(
            booking("otherReference", reference = "R/2"), booking("otherDay", day = 16),
            booking("otherAmount", cents = -1_001), booking("otherAccount", iban = "DE02200411110999999999")
        )
        assertEquals(incoming.map { it.id }, added(known, incoming))
        assertEquals("nothing in common but day and amount", listOf("new"), added(listOf(booking("csv", iban = "", partner = "Bäcker")), listOf(booking("new"))))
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

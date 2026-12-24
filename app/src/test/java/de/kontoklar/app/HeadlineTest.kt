package de.kontoklar.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class HeadlineTest {
    private val today = LocalDate.parse("2026-12-23")
    private fun invoice(customer: String, cents: Long, due: String, status: String = "Versendet", paid: Long = 0) =
        Invoice(id = customer, number = "RE-$customer", customer = customer, description = "", amountCents = cents, paidCents = paid, status = status, dueDate = due, date = "2026-12-01")

    private fun expect(text: String, action: String, invoices: List<Invoice>, opens: String? = null) {
        val headline = headline(invoices, today)
        assertEquals(text, headline.text)
        assertEquals(action, headline.actionLabel)
        assertEquals(opens, headline.invoice?.customer)
    }

    @Test fun nothingWrittenYet() = expect("Schreib deine erste Rechnung. Danach steht hier, was dir noch zusteht.", "Rechnung schreiben", emptyList())

    @Test fun everythingPaid() = expect("Alles ist bezahlt.", "Rechnung schreiben", listOf(invoice("Nord", 10_000, "2026-12-01", "Bezahlt", 10_000)))

    @Test fun onlyADraft() = expect("Noch ist nichts verschickt. Ein Entwurf über 100,00 € wartet.", "Entwurf öffnen", listOf(invoice("Nord", 10_000, "2026-12-30", "Entwurf")), "Nord")

    @Test fun nextDueInvoice() {
        val later = invoice("Süd", 20_000, "2027-01-04")
        expect("Dir stehen noch 300,00 € zu. Die Rechnung an Nord ist heute fällig.", "Rechnung öffnen", listOf(later, invoice("Nord", 10_000, "2026-12-23")), "Nord")
        expect("Dir stehen noch 300,00 € zu. Die Rechnung an Nord ist morgen fällig.", "Rechnung öffnen", listOf(later, invoice("Nord", 10_000, "2026-12-24")), "Nord")
        expect("Dir stehen noch 200,00 € zu. Die Rechnung an Süd ist am 4. Januar fällig.", "Rechnung öffnen", listOf(later), "Süd")
    }

    @Test fun overdueInvoicesCountOnlyWhatIsLeft() {
        val half = invoice("Nord", 10_000, "2026-12-22", "Teilbezahlt", 4_000)
        expect("Dir stehen noch 60,00 € zu. Die Rechnung an Nord ist seit gestern überfällig.", "Rechnung öffnen", listOf(half), "Nord")
        expect(
            "Dir stehen noch 360,00 € zu. Davon sind 260,00 € überfällig, am längsten bei Süd seit 13\u00A0Tagen.", "Älteste Rechnung öffnen",
            listOf(half, invoice("Süd", 20_000, "2026-12-10"), invoice("West", 10_000, "2027-01-04")), "Süd"
        )
    }

    @Test fun invoiceWithoutReadableDueDate() = expect("Dir stehen noch 100,00 € zu.", "Rechnung öffnen", listOf(invoice("Nord", 10_000, "")), "Nord")

    @Test fun waitingItemsComeInOrderOfPressure() {
        val draft = invoice("Nord", 10_000, "2026-12-30", "Entwurf")
        val late = TaxDeadline(title = "Voranmeldung", dueDate = "2026-12-10")
        val far = TaxDeadline(title = "Jahreserklärung", dueDate = "2027-07-31")
        val expense = Expense(merchant = "Papierladen", category = "Büro", amountCents = 1_995, date = "2026-12-01")
        val matches = BankMatches(mapOf("t" to draft), emptyMap())

        val waiting = todos(listOf(draft, invoice("Süd", 5_000, "2027-01-04")), listOf(expense), matches, listOf(far, late), emptyList(), emptyList(), today)

        assertEquals(listOf("Voranmeldung" to "überfällig", "1 Buchung passt zu einem Eintrag" to "Zuordnen", "1 Entwurf ist nicht verschickt" to "100,00 €", "1 Ausgabe ohne Beleg" to "19,95 €"), waiting.map { it.text to it.amount })
        assertEquals(emptyList<Todo>(), todos(emptyList(), emptyList(), BankMatches.None, listOf(far), emptyList(), emptyList(), today))
    }
}

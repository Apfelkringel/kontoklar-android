package de.kontoklar.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class SearchScreensBehaviourTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bankingScreenSearchFiltersOrderingAndClearing() {
        val transactions = listOf(
            BankTransaction("t-nov", "DE11000000000000000001", "2026-11-10", "Bäckerei Süd", "Brötchen", -50L, "REF-NOV"),
            BankTransaction("t-dec-early", "DE22000000000000000002", "2026-12-05", "CloudNord GmbH", "Servermiete", -1L, "REF-CLOUD", userClassification = "Steuerzahlung"),
            BankTransaction("t-dec-late", "DE33000000000000000003", "2026-12-24", "Atelier Sonne", "Honorar", 123_456L, "REF-WEIHNACHT")
        )
        compose.setContent {
            KontoKlarTheme {
                BankingScreen(
                    transactions = transactions,
                    accounts = emptyList(),
                    securities = emptyList(),
                    invoices = emptyList(),
                    expenses = emptyList(),
                    matches = BankMatches.None,
                    live = null,
                    onImportStatement = {},
                    onOpenUrl = {},
                    onMatchInvoice = { _, _ -> },
                    onMatchExpense = { _, _ -> },
                    onClassifyTransaction = { _, _ -> },
                    onDeleteTransaction = {}
                )
            }
        }

        // Descending month grouping and booking order within a month.
        val decTop = compose.onNodeWithText("Dezember 2026").fetchSemanticsNode().boundsInRoot.top
        val novTop = compose.onNodeWithText("November 2026").fetchSemanticsNode().boundsInRoot.top
        val lateTop = compose.onNodeWithText("Atelier Sonne").fetchSemanticsNode().boundsInRoot.top
        val earlyTop = compose.onNodeWithText("CloudNord GmbH").fetchSemanticsNode().boundsInRoot.top
        assertTrue("December must appear before November", decTop < novTop)
        assertTrue("2026-12-24 must appear before 2026-12-05", lateTop < earlyTop)

        val searchBox = compose.onNodeWithText("Buchungen durchsuchen")

        // German formatted date
        searchBox.performTextReplacement("24.12.2026")
        compose.onNodeWithText("Atelier Sonne").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Bäckerei Süd").fetchSemanticsNodes().isEmpty())

        // German formatted euro amount with thousands separator
        searchBox.performTextReplacement("1.234,56")
        compose.onNodeWithText("Atelier Sonne").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("CloudNord GmbH").fetchSemanticsNodes().isEmpty())

        // Negative cent amount (-0,01 €)
        searchBox.performTextReplacement("-0,01")
        compose.onNodeWithText("CloudNord GmbH").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Atelier Sonne").fetchSemanticsNodes().isEmpty())

        // Uppercase query matching umlaut lowercase text
        searchBox.performTextReplacement("BÄCKEREI")
        compose.onNodeWithText("Bäckerei Süd").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Atelier Sonne").fetchSemanticsNodes().isEmpty())

        // User classification search
        searchBox.performTextReplacement("steuerzahlung")
        compose.onNodeWithText("CloudNord GmbH").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Bäckerei Süd").fetchSemanticsNodes().isEmpty())

        // Non-matching search shows the empty note
        searchBox.performTextReplacement("gibt-es-nicht")
        compose.onNodeWithText("Keine Buchung passt zu „gibt-es-nicht“.").assertIsDisplayed()

        // Clear search restores all bookings
        compose.onNodeWithContentDescription("Suche löschen").performClick()
        compose.onNodeWithText("Atelier Sonne").assertIsDisplayed()
        compose.onNodeWithText("Bäckerei Süd").assertIsDisplayed()

        // Filters work with empty search
        compose.onNode(hasText("Eingänge") and isSelectable()).performClick()
        compose.onNodeWithText("Atelier Sonne").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Bäckerei Süd").fetchSemanticsNodes().isEmpty())

        compose.onNode(hasText("Ausgänge") and isSelectable()).performClick()
        compose.onNodeWithText("Bäckerei Süd").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Atelier Sonne").fetchSemanticsNodes().isEmpty())

        compose.onNode(hasText("Nicht zugeordnet") and isSelectable()).performClick()
        compose.onNodeWithText("Atelier Sonne").assertIsDisplayed()
        compose.onNodeWithText("Bäckerei Süd").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("CloudNord GmbH").fetchSemanticsNodes().isEmpty())
    }

    @Test fun bankingScreenDataChangeWhileSearchActiveUpdatesResults() {
        val initial = listOf(
            BankTransaction("tx-target", "DE00", "2026-12-20", "Zielpartner GmbH", "Testbuchung", -4_200L, "R-T"),
            BankTransaction("tx-other", "DE00", "2026-12-24", "Standard", "Buchung", -500L, "R-O")
        )
        var current by mutableStateOf(initial)

        compose.setContent {
            KontoKlarTheme {
                BankingScreen(
                    transactions = current,
                    accounts = emptyList(),
                    securities = emptyList(),
                    invoices = emptyList(),
                    expenses = emptyList(),
                    matches = BankMatches.None,
                    live = null,
                    onImportStatement = {},
                    onOpenUrl = {},
                    onMatchInvoice = { _, _ -> },
                    onMatchExpense = { _, _ -> },
                    onClassifyTransaction = { _, _ -> },
                    onDeleteTransaction = {}
                )
            }
        }

        compose.onNodeWithText("Buchungen durchsuchen").performTextInput("Steuerzahlung")
        compose.onNodeWithText("Keine Buchung passt zu „Steuerzahlung“.").assertIsDisplayed()

        // Data changes while search is active: booking now matches "Steuerzahlung".
        compose.runOnUiThread {
            current = current.map { if (it.id == "tx-target") it.copy(userClassification = "Steuerzahlung") else it }
        }
        compose.onNodeWithText("Zielpartner GmbH").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Keine Buchung passt zu „Steuerzahlung“.").fetchSemanticsNodes().isEmpty())

        // Data changes again: booking no longer matches.
        compose.runOnUiThread {
            current = current.map { if (it.id == "tx-target") it.copy(userClassification = "") else it }
        }
        compose.onNodeWithText("Keine Buchung passt zu „Steuerzahlung“.").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Zielpartner GmbH").fetchSemanticsNodes().isEmpty())
    }

    @Test fun expensesScreenSearchGroupingAndClearing() {
        val expenses = listOf(
            Expense(id = "e-1", merchant = "PapierHaus", category = "Büro", amountCents = 123_456L, date = "2026-12-24", note = "Kalender", receiptUri = "content://ok"),
            Expense(id = "e-2", merchant = "ReiseBüro", category = "Reise", amountCents = 4_900L, date = "2026-11-03", note = "Bahnticket", receiptUri = null),
            Expense(id = "e-3", merchant = "Altbeleg", category = "Sonstiges", amountCents = 500L, date = "2026-02-29", note = "Defektes Datum", receiptUri = "content://ok")
        )
        compose.setContent {
            KontoKlarTheme {
                ExpensesScreen(expenses = expenses, onScan = {}, onImportInvoice = {}, onSelect = {})
            }
        }

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Ohne gültiges Datum"))
        compose.onNodeWithText("Ohne gültiges Datum").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Ausgaben durchsuchen"))

        val searchBox = compose.onNodeWithText("Ausgaben durchsuchen")
        searchBox.performTextReplacement("24.12.2026")
        compose.onNodeWithText("PapierHaus").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("ReiseBüro").fetchSemanticsNodes().isEmpty())

        searchBox.performTextReplacement("1.234,56")
        compose.onNodeWithText("PapierHaus").assertIsDisplayed()

        searchBox.performTextReplacement("BELEG FEHLT")
        compose.onNodeWithText("ReiseBüro").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("PapierHaus").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithContentDescription("Suche löschen").performClick()
        compose.onNodeWithText("PapierHaus").assertIsDisplayed()
        compose.onNodeWithText("ReiseBüro").assertIsDisplayed()
    }

    @Test fun invoicesScreenSearchGroupingAndClearing() {
        val today = LocalDate.now()
        val lateDate = today.minusDays(20).toString()
        val openDue = today.plusDays(14).toString()
        val invoices = listOf(
            Invoice(id = "i-late", number = "RE-2026-0001", customer = "SpätKunde GmbH", description = "Wartung", amountCents = 234_567L, date = today.minusDays(40).toString(), dueDate = lateDate, status = "Versendet"),
            Invoice(id = "i-open", number = "RE-2026-0002", customer = "OffenFirma AG", description = "Beratung", amountCents = 50_000L, date = today.toString(), dueDate = openDue, status = "Versendet"),
            Invoice(id = "i-draft", number = "RE-2026-0003", customer = "EntwurfWerk", description = "Skizze", amountCents = 12_000L, date = today.toString(), dueDate = openDue, status = "Entwurf"),
            Invoice(id = "i-paid", number = "RE-2026-0004", customer = "BezahltPartner", description = "Abschluss", amountCents = 80_000L, paidCents = 80_000L, date = today.minusDays(5).toString(), dueDate = today.toString(), status = "Bezahlt")
        )
        compose.setContent {
            KontoKlarTheme {
                InvoicesScreen(invoices = invoices, onSelect = {})
            }
        }

        val lateHeadingTop = compose.onNodeWithText("Überfällig").fetchSemanticsNode().boundsInRoot.top
        val openHeadingTop = compose.onNodeWithText("Offen").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Overdue group must appear before Open group", lateHeadingTop < openHeadingTop)

        val searchBox = compose.onNodeWithText("Rechnungen durchsuchen")
        searchBox.performTextReplacement(formatDate(lateDate))
        compose.onNodeWithText("SpätKunde GmbH").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("OffenFirma AG").fetchSemanticsNodes().isEmpty())

        searchBox.performTextReplacement("2.345,67")
        compose.onNodeWithText("SpätKunde GmbH").assertIsDisplayed()

        searchBox.performTextReplacement("ENTWURF")
        compose.onNodeWithText("EntwurfWerk").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("SpätKunde GmbH").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithContentDescription("Suche löschen").performClick()
        compose.onNodeWithText("SpätKunde GmbH").assertIsDisplayed()
        compose.onNodeWithText("OffenFirma AG").assertIsDisplayed()
    }
}

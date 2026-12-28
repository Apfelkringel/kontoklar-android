package de.kontoklar.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.LocalDate

/** Opens every page and dialog with three working years of data in each look. The pictures end up in the CI artifact `app-screens`. */
@RunWith(Parameterized::class)
class LooksTest(private val look: Look) {
    enum class Look(val on: String, val off: String) {
        Day("cmd uimode night no", "cmd uimode night no"),
        Night("cmd uimode night yes", "cmd uimode night no"),
        LargeText("settings put system font_scale 1.8", "settings put system font_scale 1.0"),
        Tablet("wm size 2560x1600", "wm size reset")
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun looks() = Look.entries
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule(order = 0) val setting = object : ExternalResource() {
        override fun before() {
            shell("settings put global hide_error_dialogs 1")
            switchLook(look.on, largeText = look == Look.LargeText)
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
            val years = threeYears()
            LocalData(instrumentation.targetContext).apply {
                clearAllLocalData()
                saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
                saveInvoices(years.invoices)
                saveExpenses(years.expenses)
                saveBankTransactions(years.transactions)
                saveTaxDeadlines(listOf(TaxDeadline(title = "Umsatzsteuer-Voranmeldung", dueDate = LocalDate.now().plusDays(5).toString())))
                val names = listOf("Musterfirma 1 GmbH", "Buchhandlung am alten Marktplatz", "Café Nord")
                saveCustomers(names.map { Customer(name = it, email = "post@example.com", city = "Berlin") })
                saveProducts(listOf(Product(name = "Beratung", description = "Beratung je Stunde", unitPriceCents = 9_500), Product(name = "Workshop", unitPriceCents = 120_000)))
                saveOffers(listOf("Entwurf", "Versendet", "Angenommen").mapIndexed { i, status -> Offer(number = "AN-000${i + 1}", customer = names[i], description = "Gestaltung der neuen Webseite", amountCents = 240_000, status = status) })
                saveProjects(listOf(Project(id = "p1", name = "Webseite", description = "Neuer Auftritt"), Project(name = "Katalog", active = false)))
                saveTimeEntries(listOf(TimeEntry(projectId = "p1", minutes = 90, note = "Entwurf"), TimeEntry(projectId = "p1", minutes = 45)))
                val today = LocalDate.now()
                saveRecurringInvoicePlans(listOf(recurringPlanFromInvoice(years.invoices.first(), 1, today, 14), recurringPlanFromInvoice(years.invoices[1], 3, today.plusDays(9), 14)))
                saveRecurringExpensePlans(listOf(0L, 9L).map { RecurringExpensePlan(merchant = "Hosting Beispiel", category = "Büro", amountCents = 1_190, intervalMonths = 1, nextRunDate = today.plusDays(it).toString()) })
            }
        }

        override fun after() {
            LocalData(instrumentation.targetContext).clearAllLocalData()
            switchLook(look.off, largeText = false)
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun everyPageOpens() {
        app.onNodeWithText("Dir stehen noch", substring = true).assertExists()
        screenshot("1-uebersicht")
        app.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText("Letzte Aktivitäten"))
        screenshot("2-jahr")
        openTab(R.string.nav_invoices)
        screenshot("3-rechnungen")
        openTab(R.string.nav_expenses)
        screenshot("4-ausgaben")
        openTab(R.string.nav_more)
        screenshot("5-mehr")
        app.onNodeWithText("Umsatzsteuer, Zahlungen und Termine").performClick()
        screenshot("6-steuern")
        openTab(R.string.nav_banking)
        screenshot("7-bank")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Laden 2"))
        screenshot("8-buchungen")
        app.onNode(hasText("Laden 2") and hasClickAction()).performClick()
        app.onNodeWithText("Selbst kennzeichnen").assertExists()
        screenshot("9-buchung")
    }

    @Test fun everyDialogOpens() {
        openTab(R.string.nav_more)
        dialog("a-kunden", "Kunden")
        dialog("b-angebote", "Angebote", editor = "Angebot erstellen")
        dialog("c-projekte", "Projekte", editor = "Projekt anlegen")
        dialog("d-produkte", "Produkte und Leistungen")
        dialog("e-wiederkehrende-rechnungen", "Rechnungen")
        dialog("f-wiederkehrende-ausgaben", "Ausgaben", editor = "Ausgabevorlage hinzufügen")
        dialog("g-datensicherung", app.activity.getString(R.string.menu_documents))
        dialog("h-einstellungen", app.activity.getString(R.string.menu_settings), close = "Abbrechen")
        dialog("i-hilfe", app.activity.getString(R.string.menu_help))
        openTab(R.string.nav_invoices)
        dialog("j-rechnung", "Musterfirma 1 GmbH")
        openTab(R.string.nav_expenses)
        dialog("k-ausgabe", "Papierladen")
    }

    /** Opens the dialog behind a row of the page, and the form behind its [editor] button. */
    private fun dialog(name: String, row: String, editor: String? = null, close: String = "Schließen") {
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(row) and hasClickAction())
        app.onAllNodes(hasText(row) and hasClickAction() and hasAnyAncestor(hasScrollToNodeAction())).onFirst().performClick()
        screenshot(name)
        if (editor != null) {
            app.onNodeWithText(editor).performSemanticsAction(SemanticsActions.OnClick)
            screenshot("$name-neu")
            app.onNodeWithText("Abbrechen").performClick()
        }
        app.onNodeWithText(close).performClick()
    }

    private fun openTab(label: Int) = app.onNode(hasText(app.activity.getString(label)) and hasClickAction() and !hasAnyAncestor(hasScrollToNodeAction())).performClick()

    /** Android passes a new font size on with a delay, and drops it when the next change comes too early. */
    private fun switchLook(command: String, largeText: Boolean) {
        shell(command)
        val end = SystemClock.elapsedRealtime() + 20_000
        while ((instrumentation.targetContext.resources.configuration.fontScale > 1.5f) != largeText) {
            check(SystemClock.elapsedRealtime() < end) { "The font size of $look did not arrive" }
            SystemClock.sleep(50)
        }
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    private fun screenshot(name: String) {
        app.waitForIdle()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(directory, "$look-$name.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

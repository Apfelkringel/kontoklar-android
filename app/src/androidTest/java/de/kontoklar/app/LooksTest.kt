package de.kontoklar.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.LocalDate

/** Opens every page with three working years of data in each look. The pictures end up in the CI artifact `app-screens`. */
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
            shell(look.on)
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
            val years = threeYears()
            LocalData(instrumentation.targetContext).apply {
                clearAllLocalData()
                saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
                saveInvoices(years.invoices)
                saveExpenses(years.expenses)
                saveBankTransactions(years.transactions)
                saveTaxDeadlines(listOf(TaxDeadline(title = "Umsatzsteuer-Voranmeldung", dueDate = LocalDate.now().plusDays(5).toString())))
            }
        }

        override fun after() {
            LocalData(instrumentation.targetContext).clearAllLocalData()
            shell(look.off)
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
        app.onNodeWithText("comdirect direkt abrufen").performClick()
        app.onNodeWithText("Anmelden").assertExists()
        screenshot("7a-comdirect")
        app.onNodeWithText("Abbrechen").performClick()
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Laden 2"))
        screenshot("8-buchungen")
        app.onNode(hasText("Laden 2") and hasClickAction()).performClick()
        app.onNodeWithText("Selbst kennzeichnen").assertExists()
        screenshot("9-buchung")
    }

    private fun openTab(label: Int) = app.onNode(hasText(app.activity.getString(label)) and hasClickAction()).performClick()

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    private fun screenshot(name: String) {
        app.waitForIdle()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(directory, "$look-$name.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

package de.kontoklar.app

import android.Manifest
import android.app.UiAutomation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Drives the real app with sample data. The pictures end up in the CI artifact `app-screens`. */
@RunWith(AndroidJUnit4::class)
class AppFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val today = LocalDate.now()

    @get:Rule(order = 0) val sampleData = object : ExternalResource() {
        override fun before() {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS)
            LocalData(instrumentation.targetContext).apply {
                clearAllLocalData()
                saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
                saveInvoices(listOf(
                    Invoice(number = "RE-0002", customer = "Muster GmbH", description = "Website", amountCents = 119_000, vatRatePercent = 19),
                    Invoice(number = "RE-0001", customer = "Café Beispiel", description = "Speisekarte", amountCents = 47_600, vatRatePercent = 19, status = "Versendet", date = today.minusMonths(1).toString())
                ))
                saveExpenses(listOf(Expense(merchant = "Papierladen", category = "Büro", amountCents = 3_490)))
            }
        }

        override fun after() {
            LocalData(instrumentation.targetContext).clearAllLocalData()
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun draftCanBeSentAndPaidInParts() {
        screenshot("1-uebersicht")
        openTab(R.string.nav_invoices)
        screenshot("2-rechnungen")
        app.onNodeWithText("Muster GmbH").performClick()
        screenshot("3-entwurf")
        app.onNodeWithText("Als versendet markieren").performScrollTo().performClick()

        app.onNodeWithText("Muster GmbH").performClick()
        app.onNodeWithText("Zahlungseingang (€)").performScrollTo().performTextInput("400")
        app.onNodeWithText("Zahlung erfassen").performScrollTo().performClick()

        app.onNodeWithText("400,00 € · manuell erfasst", substring = true).performScrollTo().assertIsDisplayed()
        screenshot("4-teilzahlung")
    }

    @Test fun licensesAreReadable() {
        openTab(R.string.nav_more)
        screenshot("5-mehr")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(app.activity.getString(R.string.menu_licenses)))
        app.onNodeWithText(app.activity.getString(R.string.menu_licenses)).performClick()
        screenshot("6-lizenzen")
        app.onNodeWithText("Jetpack Compose", substring = true).assertIsDisplayed()
    }

    @Test fun backReturnsToTheOverview() {
        openTab(R.string.nav_expenses)
        screenshot("7-ausgaben")
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.onNodeWithText("Dir stehen noch 476,00\u00A0€ zu.", substring = true).assertIsDisplayed()
    }

    @Test fun paymentDateComesFromACalendar() {
        openTab(R.string.nav_expenses)
        app.onNodeWithText("Papierladen").performClick()
        app.onNodeWithText("Zahlungsdatum").performScrollTo().performClick()
        screenshot("8-kalender")
        app.onNodeWithText("Übernehmen").performClick()
        app.onNodeWithText(formatDate(today.toString())).assertIsDisplayed()
    }

    @Test fun everyDayOfTheMonthCanBeReachedInLandscape() {
        val target = today.withDayOfMonth(28)
        openTab(R.string.nav_expenses)
        app.onNodeWithText("Papierladen").performClick()
        app.onNodeWithText("Zahlungsdatum").performScrollTo()
        try {
            rotate(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE)
            app.onNodeWithText("Zahlungsdatum").performScrollTo().performClick()
            app.onNode(calendarDay(today.withDayOfMonth(1))).assertIsDisplayed()
            app.onNode(isDialog() and hasAnyDescendant(hasText("Übernehmen"))).performTouchInput { swipeUp(startY = centerY, endY = top) }
            screenshot("10-kalender-quer")
            app.onNode(calendarDay(target)).assertIsDisplayed().performClick()
            app.onNodeWithText("Übernehmen").performClick()
            app.onNodeWithText(formatDate(target.toString())).assertExists()
        } finally {
            rotate(UiAutomation.ROTATION_FREEZE_0, Configuration.ORIENTATION_PORTRAIT)
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    @Test fun everyPageIsReachableInLandscape() {
        try {
            rotate(UiAutomation.ROTATION_FREEZE_90, Configuration.ORIENTATION_LANDSCAPE)
            screenshot("11-navigation-quer")
            listOf(R.string.nav_overview, R.string.nav_invoices, R.string.nav_expenses, R.string.nav_banking, R.string.nav_more).forEach { label ->
                val title = app.activity.getString(label)
                app.onNode(hasText(title) and hasClickAction()).assertIsDisplayed()
                app.onNode(hasText(title) and hasClickAction()).performClick()
            }
        } finally {
            rotate(UiAutomation.ROTATION_FREEZE_0, Configuration.ORIENTATION_PORTRAIT)
            instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    @Test fun searchFindsTheDateShownInTheList() {
        val shown = formatDate(today.toString())
        openTab(R.string.nav_expenses)
        app.onNodeWithText("Ausgaben durchsuchen").performTextInput(shown)
        app.onNodeWithText("Papierladen").assertIsDisplayed()
        openTab(R.string.nav_invoices)
        app.onNodeWithText("Rechnungen durchsuchen").performTextInput(shown)
        app.onNodeWithText("Muster GmbH").assertIsDisplayed()
    }

    @Test fun recentInvoiceOpensFromTheOverview() {
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Letzte Aktivitäten"))
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Muster GmbH"))
        app.onNodeWithText("Muster GmbH").performClick()
        app.onNodeWithText("Als versendet markieren").performScrollTo().assertIsDisplayed()
    }

    @Test fun overviewShowsAnotherYear() {
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Dein Jahr ${today.year}"))
        app.onNodeWithContentDescription("Vorjahr").performClick()
        app.onNodeWithText("Dein Jahr ${today.year - 1}").assertIsDisplayed()
    }

    private fun openTab(label: Int) = app.onNode(hasText(app.activity.getString(label)) and hasClickAction()).performClick()

    private fun calendarDay(date: LocalDate) =
        hasText(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)), substring = true) and hasClickAction()

    private fun rotate(rotation: Int, orientation: Int) {
        instrumentation.uiAutomation.setRotation(rotation)
        app.waitUntil(10_000) { app.activity.resources.configuration.orientation == orientation }
        app.waitForIdle()
    }

    private fun screenshot(name: String) {
        app.waitForIdle()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        File(directory, "$name.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

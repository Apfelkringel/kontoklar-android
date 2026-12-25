package de.kontoklar.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File

/** Starts the real app with the lists of an older version and no room to move them. */
@RunWith(AndroidJUnit4::class)
class SpaceNoticeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @get:Rule(order = 0) val fullDevice = object : ExternalResource() {
        override fun before() {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            val saved = LocalData(context).run {
                clearAllLocalData()
                saveInvoices(listOf(Invoice(id = "invoice-1", number = "RE-0001", customer = "Café Beispiel", description = "Speisekarte", amountCents = 47_600, vatRatePercent = 19, status = "Versendet")))
                exportSnapshot().getJSONArray("invoices").toString().also { clearAllLocalData() }
            }
            // Version 0.88.0 kept its lists here.
            check(SecureLocalPreferences(context).putStrings(mapOf("invoices" to saved)))
            LocalStore.usableSpace = { 400_000 }
        }

        override fun after() {
            LocalStore.usableSpace = File::getUsableSpace
            LocalData(context).clearAllLocalData()
            InvoiceReminderScheduler.reconcile(context, emptyList())
            TaxDeadlineReminderScheduler.cancel(context, "deadline-1")
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun appExplainsWhatIsMissingAndGoesOnOnceThereIsSpace() {
        app.onNodeWithText("Zu wenig freier Speicher").assertIsDisplayed()
        app.onNodeWithText("Dafür braucht die App etwa 2 MB freien Speicher. Frei sind gerade 0 MB.", substring = true).assertIsDisplayed()
        app.onNodeWithText("Es gehen keine Daten verloren.", substring = true).assertIsDisplayed()
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { directory ->
            File(directory, "zu-wenig-speicher.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        app.onNodeWithText("Erneut versuchen").performClick()
        app.onNodeWithText("Zu wenig freier Speicher").assertIsDisplayed()

        LocalStore.usableSpace = File::getUsableSpace
        app.onNodeWithText("Erneut versuchen").performClick()
        app.onNodeWithText("Zu wenig freier Speicher").assertDoesNotExist()
        app.onNodeWithText("Dir stehen noch 476,00\u00A0€ zu.", substring = true).assertIsDisplayed()
    }

    @Test fun remindersWorkWithoutTheLists() {
        InvoiceReminderRebootReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        InvoiceReminderReceiver().onReceive(context, Intent().putExtra("invoice_id", "invoice-1").putExtra("invoice_due_date", "2026-12-01"))
        TaxDeadlineReminderReceiver().onReceive(context, Intent().putExtra("tax_deadline_id", "deadline-1").putExtra("tax_deadline_date", "2026-12-10"))

        assertTrue(InvoiceReminderScheduler.alreadyNotified(context, "invoice-1", "2026-12-01"))
        assertTrue(TaxDeadlineReminderScheduler.alreadyNotified(context, "deadline-1", "2026-12-10"))
        assertFalse(context.getDatabasePath("kontoklar_data.db").exists())
        assertEquals(setOf("invoices"), context.getSharedPreferences("kontoklar_data_v1", Context.MODE_PRIVATE).all.keys)
        notifications.cancelAll()
    }
}

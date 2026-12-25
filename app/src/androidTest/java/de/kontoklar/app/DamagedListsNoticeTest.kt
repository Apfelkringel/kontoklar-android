package de.kontoklar.app

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File

/** Starts the real app with a booking list that cannot be decrypted. */
@RunWith(AndroidJUnit4::class)
class DamagedListsNoticeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule(order = 0) val damagedData = object : ExternalResource() {
        override fun before() {
            val context = instrumentation.targetContext
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            val saved = LocalData(context).run {
                clearAllLocalData()
                saveInvoices(listOf(Invoice(number = "RE-0001", customer = "Café Beispiel", description = "Speisekarte", amountCents = 47_600, vatRatePercent = 19, status = "Versendet")))
                exportSnapshot().getJSONArray("invoices").toString().also { clearAllLocalData() }
            }
            // Version 0.88.0 kept its lists here.
            check(SecureLocalPreferences(context).putStrings(mapOf("invoices" to saved)))
            val preferences = context.getSharedPreferences("kontoklar_data_v1", Context.MODE_PRIVATE)
            val invoices = preferences.getString("invoices", null)!!
            val swapped = if (invoices[40] == 'A') 'B' else 'A'
            check(preferences.edit().putString("bank_transactions", invoices.replaceRange(40, 41, swapped.toString())).commit())
        }

        override fun after() {
            LocalData(instrumentation.targetContext).clearAllLocalData()
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun appStartsAndNamesTheDamagedList() {
        app.onNodeWithText("Nicht mehr lesbar: Bankbuchungen.", substring = true).assertIsDisplayed()
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { directory ->
            File(directory, "beschaedigte-liste.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        app.onNodeWithText("Verstanden").performClick()

        app.onNodeWithText("Nicht mehr lesbar", substring = true).assertDoesNotExist()
        app.onNodeWithText("Dir stehen noch 476,00\u00A0€ zu.", substring = true).assertIsDisplayed()
    }
}

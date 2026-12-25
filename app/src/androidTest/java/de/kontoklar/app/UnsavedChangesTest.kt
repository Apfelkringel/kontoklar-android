package de.kontoklar.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/** The real app while changes are not on disk yet. */
@RunWith(AndroidJUnit4::class)
class UnsavedChangesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @get:Rule(order = 0) val emptyData = object : ExternalResource() {
        override fun before() {
            if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            LocalData(context).clearAllLocalData()
        }

        override fun after() {
            LocalData(context).clearAllLocalData()
            context.deleteSharedPreferences("kontoklar_stop_copy")
        }
    }

    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    @Test fun leavingTheAppWaitsForTheDisk() {
        val bookings = List(20_000) { randomBooking(Random(it), it).copy(matchedInvoiceId = null) }
        LocalData(context).saveBankTransactions(bookings)
        app.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        val folder = File(context.applicationInfo.dataDir, "shared_prefs")
        File(folder, "kontoklar_data_v1.xml").copyTo(File(folder, "kontoklar_stop_copy.xml"), overwrite = true)
        assertEquals(bookings, LocalData(isolatedContext("kontoklar_stop_copy")).bankTransactions())
    }

    @Test fun theUserHearsThatChangesAreNotSaved() {
        LocalData(context).writeFailed = true
        app.onNodeWithText("Deine letzten Änderungen sind nicht gespeichert").assertIsDisplayed()
        InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { directory ->
            File(directory, "nicht-gespeichert.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        app.onNodeWithText("Erneut versuchen").performClick()
        app.waitUntil(10_000) { !LocalData(context).writeFailed }
        app.onNodeWithText("Deine letzten Änderungen sind nicht gespeichert").assertDoesNotExist()
    }
}

package de.kontoklar.app

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class InvoiceReminderReconcileTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val reminders get() = context.getSharedPreferences("invoice_reminders_v1", Context.MODE_PRIVATE)
    private val open = Invoice(id = "open", number = "RE-1", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet", dueDate = LocalDate.now().plusDays(14).toString())
    private val shown = open.copy(id = "shown", number = "RE-2")

    @Before fun setUp() {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        reminders.edit().clear().commit()
        InvoiceReminderScheduler.reconcile(context, listOf(open, shown))
        InvoiceReminderScheduler.markNotified(context, shown.id, shown.dueDate)
    }

    @After fun tearDown() = InvoiceReminderScheduler.reconcile(context, emptyList())

    @Test fun paidAndDeletedInvoicesLoseTheirReminder() {
        assertEquals(setOf("scheduled_open", "notified_shown", "scheduled_invoice_ids"), reminders.all.keys)

        InvoiceReminderScheduler.reconcile(context, listOf(shown.copy(status = "Bezahlt", paidCents = 10_000)))

        assertEquals(emptySet<String>(), reminders.all.keys - "scheduled_invoice_ids")
        assertEquals(emptySet<String>(), reminders.getStringSet("scheduled_invoice_ids", emptySet()))
    }
}

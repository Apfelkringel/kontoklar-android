package de.kontoklar.app

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlin.random.Random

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

    @After fun tearDown() {
        InvoiceReminderScheduler.reconcile(context, emptyList())
        TaxDeadlineReminderScheduler.reconcile(context, emptyList())
    }

    private fun openInvoices(count: Int) = List(count) { open.copy(id = "$it", dueDate = LocalDate.now().plusDays(14L + it).toString()) }

    private fun plannedInvoices() = reminders.getStringSet("scheduled_invoice_ids", emptySet()).orEmpty()

    @Test fun onlyTheNextInvoicesGetAnAlarmAndLaterOnesFollow() {
        val invoices = openInvoices(600)

        InvoiceReminderScheduler.reconcile(context, invoices.shuffled(Random(1)))
        assertEquals(List(400) { "$it" }.toSet(), plannedInvoices())

        InvoiceReminderScheduler.reconcile(context, invoices.drop(10), forceSchedule = true)
        assertEquals(List(400) { "${it + 10}" }.toSet(), plannedInvoices())

        // An invoice that is due earlier takes the place of the last one.
        InvoiceReminderScheduler.reconcile(context, invoices.drop(9))
        assertEquals(List(400) { "${it + 9}" }.toSet(), plannedInvoices())
    }

    @Test fun onlyTheNextTaxDeadlinesGetAnAlarmAndLaterOnesFollow() {
        val deadlines = List(600) { TaxDeadline(id = "$it", title = "Frist", dueDate = LocalDate.now().plusDays(14L + it).toString()) }
        fun planned() = context.getSharedPreferences("tax_deadline_reminders_v1", Context.MODE_PRIVATE).getStringSet("scheduled_deadline_ids", emptySet())

        TaxDeadlineReminderScheduler.reconcile(context, deadlines.shuffled(Random(1)))
        assertEquals(List(50) { "$it" }.toSet(), planned())

        TaxDeadlineReminderScheduler.reconcile(context, deadlines.mapIndexed { index, deadline -> deadline.copy(completed = index < 10) }, forceSchedule = true)
        assertEquals(List(50) { "${it + 10}" }.toSet(), planned())
    }

    @Test fun placesTakenByOtherAlarmsAreFilledLater() {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val others = List(300) {
            PendingIntent.getBroadcast(context, it, Intent("de.kontoklar.app.TEST").setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        try {
            others.forEach { alarms.set(AlarmManager.RTC, System.currentTimeMillis() + 86_400_000L, it) }
            InvoiceReminderScheduler.reconcile(context, openInvoices(600))
            assertTrue("${plannedInvoices().size} planned", plannedInvoices().size in 100..200)
        } finally {
            others.forEach(alarms::cancel)
        }

        InvoiceReminderScheduler.reconcile(context, openInvoices(600))
        assertEquals(400, plannedInvoices().size)
    }

    @Test fun paidAndDeletedInvoicesLoseTheirReminder() {
        assertEquals(setOf("scheduled_open", "notified_shown", "scheduled_invoice_ids"), reminders.all.keys)

        InvoiceReminderScheduler.reconcile(context, listOf(shown.copy(status = "Bezahlt", paidCents = 10_000)))

        assertEquals(emptySet<String>(), reminders.all.keys - "scheduled_invoice_ids")
        assertEquals(emptySet<String>(), reminders.getStringSet("scheduled_invoice_ids", emptySet()))
    }
}

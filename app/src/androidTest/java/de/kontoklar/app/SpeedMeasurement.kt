package de.kontoklar.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.measureNanoTime

/**
 * Runs only with `-e measure true`. Fills the app with working years and logs medians under the tag KKSpeed.
 * `-e scale 10` makes the account ten times as large, `-e runs 5` changes the number of timed runs.
 */
@RunWith(AndroidJUnit4::class)
class SpeedMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val scale = arguments.getString("scale")?.toInt() ?: 1
    private val runs = arguments.getString("runs")?.toInt() ?: 15

    @Before fun onlyOnRequest() = assumeTrue(arguments.getString("measure") == "true")

    @Test fun threeWorkingYears() {
        val store = LocalData(context)
        store.clearAllLocalData()
        val years = threeYears(scale = scale)
        val invoicePayments = recoverMatchedBankPayments(years.invoices, emptyList(), years.transactions)
        val expensePayments = recoverMatchedBankExpensePayments(years.expenses, emptyList(), years.transactions)
        store.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
        store.saveInvoices(years.invoices)
        store.saveExpenses(years.expenses)
        store.saveBankTransactions(years.transactions)
        store.saveInvoicePayments(invoicePayments)
        store.saveExpensePayments(expensePayments)

        report("load everything") { AppState(LocalData(context)) }
        report("read bookings") { check(store.bankTransactions().size == years.transactions.size) }
        report("save bookings") { store.saveBankTransactions(years.transactions) }
        report("label one booking") { store.updateBankTransactionClassification(years.transactions[7].id, "Privat") }
        report("suggestions for all bookings") { BankMatches.find(years.transactions, years.invoices, years.expenses, emptyList()) }
        report("check all reminders") { InvoiceReminderScheduler.reconcile(context, years.invoices) }
        report("recover invoice payments") { check(store.migrateMatchedInvoicePayments() == 0) }
        report("recover expense payments") { check(store.migrateMatchedExpensePayments() == 0) }
        report("tax report") { taxYearReport(LocalDate.now().year, years.invoices, years.expenses) }

        val password = "nur ein Beispiel"
        val file = File(context.cacheDir, "speed.kkbackup")
        val refused = runCatching { exportBackup(context, Uri.fromFile(file), store, password.toCharArray()) }.exceptionOrNull()
        if (refused != null) Log.i("KKSpeed", "scale $scale | export backup refused: ${refused.message}")
        else {
            report("export backup", slow = true) { exportBackup(context, Uri.fromFile(file), store, password.toCharArray()) }
            report("restore backup", slow = true) { restoreBackup(context, Uri.fromFile(file), store, password.toCharArray()) }
            check(store.bankTransactions().size == years.transactions.size && store.invoicePayments().size == invoicePayments.size)
        }
        file.delete()
        store.clearAllLocalData()
    }

    @Test fun startRecovery() {
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val store = LocalData(context)
        val years = threeYears(scale = scale)
        val invoicePayments = recoverMatchedBankPayments(years.invoices, emptyList(), years.transactions)
        val expensePayments = recoverMatchedBankExpensePayments(years.expenses, emptyList(), years.transactions)
        val app = context.applicationContext as Application
        val mainHandler = Handler(Looper.getMainLooper())
        val sentinel = File(File(context.cacheDir, "receipt-previews").apply { mkdirs() }, "start-probe")
        val count = minOf(runs, 7)
        val samples = mutableListOf<Double>()
        try {
            store.clearAllLocalData()
            store.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
            store.saveInvoices(years.invoices)
            store.saveExpenses(years.expenses)
            store.saveBankTransactions(years.transactions)
            store.saveInvoicePayments(invoicePayments)
            store.saveExpensePayments(expensePayments)
            context.getSharedPreferences("kontoklar_data_v1", Context.MODE_PRIVATE).edit().commit()

            repeat(count + 1) { iteration ->
                sentinel.writeText("1")
                val frameDone = CountDownLatch(1)
                val recorded = AtomicBoolean(false)
                val firstFrameNs = AtomicLong(0L)
                val callbacks = object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                        if (activity !is MainActivity) return
                        val decor = activity.window.decorView
                        decor.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                            override fun onDraw() {
                                if (recorded.compareAndSet(false, true)) {
                                    decor.post { if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnDrawListener(this) }
                                    mainHandler.post { firstFrameNs.set(SystemClock.elapsedRealtimeNanos()); frameDone.countDown() }
                                }
                            }
                        })
                    }
                    override fun onActivityStarted(activity: Activity) {}
                    override fun onActivityResumed(activity: Activity) {}
                    override fun onActivityPaused(activity: Activity) {}
                    override fun onActivityStopped(activity: Activity) {}
                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                    override fun onActivityDestroyed(activity: Activity) {}
                }
                app.registerActivityLifecycleCallbacks(callbacks)
                var scenario: ActivityScenario<MainActivity>? = null
                try {
                    scenario = ActivityScenario.launch(MainActivity::class.java)
                    check(frameDone.await(30, TimeUnit.SECONDS))
                    val deadline = SystemClock.elapsedRealtimeNanos() + TimeUnit.SECONDS.toNanos(60)
                    while (sentinel.exists() && SystemClock.elapsedRealtimeNanos() < deadline) Thread.sleep(1)
                    val effectDoneNs = SystemClock.elapsedRealtimeNanos()
                    check(!sentinel.exists())
                    if (iteration > 0) samples += (effectDoneNs - firstFrameNs.get()) / 1e6
                } finally {
                    app.unregisterActivityLifecycleCallbacks(callbacks)
                    scenario?.close()
                }
            }
            val sorted = samples.sorted()
            Log.i("KKSpeed", "scale %d | start recovery: median %.1f ms, min %.1f, max %.1f, n=%d".format(
                Locale.US, scale, sorted[sorted.size / 2], sorted.first(), sorted.last(), sorted.size
            ))
        } finally {
            sentinel.delete()
            store.clearAllLocalData()
        }
    }

    private fun report(name: String, slow: Boolean = false, work: () -> Unit) {
        val count = if (slow) minOf(runs, 5) else runs
        work()
        val millis = List(count) { measureNanoTime(work) / 1e6 }.sorted()
        Log.i("KKSpeed", "scale %d | %s: median %.1f ms, min %.1f, max %.1f, n=%d".format(Locale.US, scale, name, millis[count / 2], millis.first(), millis.last(), count))
    }
}

internal class WorkingYears(val invoices: List<Invoice>, val expenses: List<Expense>, val transactions: List<BankTransaction>)

/** 300 invoices, 600 expenses and 3000 bookings times [scale] in the same three years, always the same for the same day. */
internal fun threeYears(today: LocalDate = LocalDate.now(), scale: Int = 1): WorkingYears {
    val customers = List(40) { "Musterfirma ${it + 1} GmbH" }
    val merchants = listOf("Papierladen", "Hosting Beispiel", "Bahnreise", "Softwarehaus", "Coworking Mitte", "Telefonie Nord")
    val invoices = List(300 * scale) { i ->
        val cents = 25_000L + i * 1_190L
        val date = today.minusDays(i * 3L / scale + 1)
        val open = i < 12
        Invoice(id = "inv-$i", number = "RE-%04d".format(300 * scale - i), customer = customers[i % 40], description = "Projektarbeit ${i + 1}", amountCents = cents, vatRatePercent = 19,
            date = date.toString(), serviceDate = date.toString(), dueDate = date.plusDays(14).toString(), status = if (open) "Versendet" else "Bezahlt", paidCents = if (open) 0 else cents)
    }
    val expenses = List(600 * scale) { i ->
        Expense(id = "exp-$i", merchant = merchants[i % 6], category = if (i % 2 == 0) "Büro" else "Reise", amountCents = 990L + i * 37L, date = today.minusDays(i * 2L / scale).toString(), inputVatCents = 158)
    }
    val transactions = List(3_000 * scale) { i ->
        val date = today.minusDays(i / (3L * scale)).toString()
        when {
            i % 10 == 0 -> invoices[i / 10].let { BankTransaction("tx-$i", "DE00000000000000000000", date, it.customer, "Rechnung ${it.number}", it.amountCents, "E2E-$i", matchedInvoiceId = it.id.takeIf { _ -> i >= 120 }) }
            i % 5 == 1 -> expenses[i / 5].let { BankTransaction("tx-$i", "DE00000000000000000000", date, it.merchant, "Kartenzahlung $i", -it.amountCents, "E2E-$i", matchedExpenseId = it.id.takeIf { _ -> i >= 100 }) }
            else -> BankTransaction("tx-$i", "DE00000000000000000000", date, "Laden ${i % 90}", "Kartenzahlung $i", -(500L + i % 4_000), "E2E-$i", userClassification = if (i > 60) "Privat" else "")
        }
    }
    return WorkingYears(invoices, expenses, transactions)
}

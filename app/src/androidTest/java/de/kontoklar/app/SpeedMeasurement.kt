package de.kontoklar.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlin.system.measureNanoTime

/** Runs only with `-e measure true`. Fills the app with three working years and logs medians under the tag KKSpeed. */
@RunWith(AndroidJUnit4::class)
class SpeedMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun onlyOnRequest() = assumeTrue(InstrumentationRegistry.getArguments().getString("measure") == "true")

    @Test fun threeWorkingYears() {
        val store = LocalData(context)
        store.clearAllLocalData()
        val years = threeYears()
        store.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
        store.saveInvoices(years.invoices)
        store.saveExpenses(years.expenses)
        store.saveBankTransactions(years.transactions)

        report("load everything") { AppState(LocalData(context)) }
        report("label one booking") { store.updateBankTransactionClassification(years.transactions[7].id, "Privat") }
        report("suggestions for all bookings") {
            years.transactions.filter { it.userClassification.isBlank() }.forEach {
                suggestInvoiceMatch(it, years.invoices)
                suggestExpenseMatch(it, years.expenses, years.transactions)
            }
        }
        report("check all reminders") { InvoiceReminderScheduler.reconcile(context, years.invoices) }
    }

    private fun report(name: String, runs: Int = 15, work: () -> Unit) {
        work()
        val millis = List(runs) { measureNanoTime(work) / 1e6 }.sorted()
        Log.i("KKSpeed", "%s: median %.1f ms, min %.1f, max %.1f, n=%d".format(name, millis[runs / 2], millis.first(), millis.last(), runs))
    }
}

internal class WorkingYears(val invoices: List<Invoice>, val expenses: List<Expense>, val transactions: List<BankTransaction>)

/** 300 invoices, 600 expenses and 3000 bookings, always the same for the same day. */
internal fun threeYears(today: LocalDate = LocalDate.now()): WorkingYears {
    val customers = List(40) { "Musterfirma ${it + 1} GmbH" }
    val merchants = listOf("Papierladen", "Hosting Beispiel", "Bahnreise", "Softwarehaus", "Coworking Mitte", "Telefonie Nord")
    val invoices = List(300) { i ->
        val cents = 25_000L + i * 1_190L
        val date = today.minusDays(i * 3L + 1)
        val open = i < 12
        Invoice(id = "inv-$i", number = "RE-%04d".format(300 - i), customer = customers[i % 40], description = "Projektarbeit ${i + 1}", amountCents = cents, vatRatePercent = 19,
            date = date.toString(), serviceDate = date.toString(), dueDate = date.plusDays(14).toString(), status = if (open) "Versendet" else "Bezahlt", paidCents = if (open) 0 else cents)
    }
    val expenses = List(600) { i ->
        Expense(id = "exp-$i", merchant = merchants[i % 6], category = if (i % 2 == 0) "Büro" else "Reise", amountCents = 990L + i * 37L, date = today.minusDays(i * 2L).toString(), inputVatCents = 158)
    }
    val transactions = List(3_000) { i ->
        val date = today.minusDays(i / 3L).toString()
        when {
            i % 10 == 0 -> invoices[i / 10].let { BankTransaction("tx-$i", "DE00000000000000000000", date, it.customer, "Rechnung ${it.number}", it.amountCents, "E2E-$i", matchedInvoiceId = it.id.takeIf { _ -> i >= 120 }) }
            i % 5 == 1 -> expenses[i / 5].let { BankTransaction("tx-$i", "DE00000000000000000000", date, it.merchant, "Kartenzahlung $i", -it.amountCents, "E2E-$i", matchedExpenseId = it.id.takeIf { _ -> i >= 100 }) }
            else -> BankTransaction("tx-$i", "DE00000000000000000000", date, "Laden ${i % 90}", "Kartenzahlung $i", -(500L + i % 4_000), "E2E-$i", userClassification = if (i > 60) "Privat" else "")
        }
    }
    return WorkingYears(invoices, expenses, transactions)
}

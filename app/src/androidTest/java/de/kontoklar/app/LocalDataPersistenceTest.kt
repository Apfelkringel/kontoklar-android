package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class LocalDataPersistenceTest {
    private val preferencesName = "kontoklar_local_data_instrumentation_test"
    private val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var context: Context
    private lateinit var store: LocalData

    private val invoice = Invoice(id = "invoice-1", number = "RE-2026-0001", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")
    private val expense = Expense(id = "expense-1", merchant = "Papierladen", category = "Büro", amountCents = 5_000)

    @Before fun setUp() {
        context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().context) {
            override fun getSharedPreferences(name: String, mode: Int) = targetContext.getSharedPreferences(preferencesName, mode)
        }
        store = LocalData(context)
        store.saveInvoices(listOf(invoice))
        store.saveExpenses(listOf(expense))
    }

    @After fun tearDown() {
        targetContext.deleteSharedPreferences(preferencesName)
    }

    @Test fun everyRecordedPaymentIsKept() {
        store.recordInvoicePayment(invoice.id, 2_000, LocalDate.parse("2026-12-01"))
        store.recordInvoicePayment(invoice.id, 3_000, LocalDate.parse("2026-12-02"))
        store.recordExpensePayment(expense.id, 1_000, LocalDate.parse("2026-12-03"))
        store.recordExpensePayment(expense.id, 1_500, LocalDate.parse("2026-12-04"))

        assertEquals(listOf("2026-12-01" to 2_000L, "2026-12-02" to 3_000L), store.invoicePayments().map { it.date to it.amountCents })
        assertEquals(listOf("2026-12-03" to 1_000L, "2026-12-04" to 1_500L), store.expensePayments().map { it.date to it.amountCents })
    }

    @Test fun backupWithPaymentsCanBeRestored() {
        store.recordInvoicePayment(invoice.id, 2_000, LocalDate.parse("2026-12-01"))
        store.recordExpensePayment(expense.id, 1_000, LocalDate.parse("2026-12-03"))
        val invoicePayments = store.invoicePayments()
        val expensePayments = store.expensePayments()
        val backup = JSONObject(store.exportSnapshot().toString())

        store.clearAllLocalData()
        store.restoreSnapshot(backup)

        assertEquals(1, invoicePayments.size)
        assertEquals(invoicePayments, store.invoicePayments())
        assertEquals(expensePayments, store.expensePayments())
    }

    /** Versions up to 0.85.0 wrote `null` instead of each payment. */
    @Test fun nullPaymentsFromOlderVersionsAreDroppedAndTheirBackupsRestore() {
        val bankPayment = BankTransaction(id = "a".repeat(64), accountIban = "", date = "2026-12-01", counterparty = "Muster GmbH", description = "", amountCents = 2_000, reference = "", matchedInvoiceId = invoice.id)
        store.saveInvoices(listOf(invoice.copy(paidCents = 2_000, status = "Teilbezahlt")))
        store.saveBankTransactions(listOf(bankPayment))
        val backup = JSONObject(store.exportSnapshot().toString()).put("invoicePayments", JSONArray("[null]")).put("expensePayments", JSONArray("[null]"))

        store.restoreSnapshot(backup)
        assertEquals(emptyList<InvoicePayment>(), store.invoicePayments())
        store.migrateMatchedInvoicePayments()
        store.recordExpensePayment(expense.id, 1_000)

        assertEquals(listOf(2_000L), store.invoicePayments().map { it.amountCents })
        assertEquals(listOf(1_000L), store.expensePayments().map { it.amountCents })
    }

    @Test fun backupsWithAnExplicitlyEmptyBankTransactionRestore() {
        store.recordInvoicePayment(invoice.id, 2_000, LocalDate.parse("2026-12-01"))
        store.recordExpensePayment(expense.id, 1_000, LocalDate.parse("2026-12-03"))
        val invoicePayments = store.invoicePayments()
        val expensePayments = store.expensePayments()
        val backup = JSONObject(store.exportSnapshot().toString())
        listOf("invoicePayments", "expensePayments").forEach { backup.getJSONArray(it).put(JSONObject.NULL).getJSONObject(0).put("bankTransactionId", JSONObject.NULL) }

        store.restoreSnapshot(backup)

        assertEquals(invoicePayments, store.invoicePayments())
        assertEquals(expensePayments, store.expensePayments())
        assertEquals(1, store.exportSnapshot().getJSONArray("invoicePayments").length())
        assertEquals(1, store.exportSnapshot().getJSONArray("expensePayments").length())
    }

    @Test fun deletingAProjectKeepsBackupsRestorable() {
        val project = Project(id = "project-1", name = "Website")
        store.saveProjects(listOf(project, Project(id = "project-2", name = "Shop")))
        store.saveTimeEntries(listOf(TimeEntry(projectId = "project-1", minutes = 30), TimeEntry(projectId = "project-2", minutes = 45)))
        store.saveInvoices(listOf(invoice.copy(projectId = "project-1")))
        store.saveExpenses(listOf(expense.copy(projectId = "project-1")))

        store.deleteProject("project-1")
        store.restoreSnapshot(JSONObject(store.exportSnapshot().toString()))

        assertEquals(listOf("project-2"), store.projects().map(Project::id))
        assertEquals(listOf(45), store.timeEntries().map(TimeEntry::minutes))
        assertTrue(store.invoices().single().projectId == null && store.expenses().single().projectId == null)
    }

    @Test fun backupsWithTimeEntriesOfDeletedProjectsRestore() {
        store.saveTimeEntries(listOf(TimeEntry(projectId = "deleted-project", minutes = 30)))

        store.restoreSnapshot(JSONObject(store.exportSnapshot().toString()))

        assertEquals(emptyList<TimeEntry>(), store.timeEntries())
    }

    @Test fun reloadShowsEverythingARestoreBroughtBack() {
        store.saveProjects(listOf(Project(id = "project-1", name = "Website")))
        store.saveTimeEntries(listOf(TimeEntry(projectId = "project-1", minutes = 30)))
        store.recordExpensePayment(expense.id, 1_000)
        store.saveRecurringExpensePlans(listOf(RecurringExpensePlan(merchant = "Hoster", category = "Software", amountCents = 900, nextRunDate = "2027-01-01", anchorDay = 1, intervalMonths = 1)))
        val backup = JSONObject(store.exportSnapshot().toString())
        store.clearAllLocalData()
        val state = AppState(store)

        store.restoreSnapshot(backup)
        state.reload()

        assertEquals(store.projects(), state.projects)
        assertEquals(1, state.timeEntries.size)
        assertEquals(1, state.expensePayments.size)
        assertEquals(1, state.recurringExpensePlans.size)
    }
}

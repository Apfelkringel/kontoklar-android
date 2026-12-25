package de.kontoklar.app

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.core.app.ActivityScenario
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
import java.io.File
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

    @Test fun startupRecoveryPreservesUserEditsMadeAfterLoading() {
        val invLegacy = Invoice(id = "inv-legacy", number = "RE-2026-0002", customer = "Alt GmbH", description = "Altauftrag", amountCents = 2_000, status = "Bezahlt", paidCents = 2_000)
        val invOpen = Invoice(id = "inv-open", number = "RE-2026-0003", customer = "Neu GmbH", description = "Neuauftrag", amountCents = 5_000, status = "Versendet", paidCents = 0)
        val expLegacy = Expense(id = "exp-legacy", merchant = "Hoster Alt", category = "Software", amountCents = 3_000)
        val expEdited = Expense(id = "exp-edited", merchant = "Büro Mitte", category = "Büro", amountCents = 4_000)
        val expDeleted = Expense(id = "exp-deleted", merchant = "Reise Alt", category = "Reise", amountCents = 1_500)
        val expOpen = Expense(id = "exp-open", merchant = "Druckerei", category = "Büro", amountCents = 6_000)
        store.saveInvoices(listOf(invLegacy, invOpen))
        store.saveExpenses(listOf(expLegacy, expEdited, expDeleted, expOpen))
        store.saveBankTransactions(listOf(
            BankTransaction("tx-inv-legacy", "", "2026-12-01", "Alt GmbH", "", 2_000, "", matchedInvoiceId = invLegacy.id),
            BankTransaction("tx-exp-legacy", "", "2026-12-01", "Hoster Alt", "", -3_000, "", matchedExpenseId = expLegacy.id),
            BankTransaction("tx-exp-edited", "", "2026-12-01", "Büro Mitte", "", -4_000, "", matchedExpenseId = expEdited.id),
            BankTransaction("tx-exp-deleted", "", "2026-12-01", "Reise Alt", "", -1_500, "", matchedExpenseId = expDeleted.id)
        ))

        val loadedAtStart = AppState(store)
        assertTrue(recoverMatchedBankPayments(loadedAtStart.invoices, loadedAtStart.invoicePayments, loadedAtStart.bankTransactions).isNotEmpty())
        assertTrue(recoverMatchedBankExpensePayments(loadedAtStart.expenses, loadedAtStart.expensePayments, loadedAtStart.bankTransactions).isNotEmpty())

        // User edits land after startup loaded its in-memory snapshot.
        store.recordInvoicePayment(invOpen.id, 1_500, LocalDate.parse("2026-12-10"))
        store.recordExpensePayment(expEdited.id, 500, LocalDate.parse("2026-12-10"))
        store.deleteExpense(expDeleted.id)
        store.recordExpensePayment(expOpen.id, 1_200, LocalDate.parse("2026-12-10"))

        assertEquals(1, store.migrateMatchedInvoicePayments())
        assertEquals(1, store.migrateMatchedExpensePayments())

        val invoicePayments = store.invoicePayments()
        assertEquals(2, invoicePayments.size)
        assertTrue(invoicePayments.any { it.invoiceId == invOpen.id && it.amountCents == 1_500L && it.source == "Manuell" })
        assertTrue(invoicePayments.any { it.invoiceId == invLegacy.id && it.amountCents == 2_000L && it.bankTransactionId == "tx-inv-legacy" })

        val expensePayments = store.expensePayments()
        assertEquals(3, expensePayments.size)
        assertTrue(expensePayments.any { it.expenseId == expEdited.id && it.amountCents == 500L && it.source == "Manuell" })
        assertTrue(expensePayments.none { it.expenseId == expEdited.id && it.bankTransactionId == "tx-exp-edited" })
        assertTrue(expensePayments.none { it.expenseId == expDeleted.id })
        assertTrue(expensePayments.any { it.expenseId == expOpen.id && it.amountCents == 1_200L && it.source == "Manuell" })
        assertTrue(expensePayments.any { it.expenseId == expLegacy.id && it.amountCents == 3_000L && it.bankTransactionId == "tx-exp-legacy" })
    }

    @Test fun mainActivityStartupRecoversLegacyPaymentsAndPreservesUserEdits() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                targetContext.packageName, Manifest.permission.POST_NOTIFICATIONS
            )
        }
        val appStore = LocalData(targetContext)
        val sentinel = File(File(targetContext.cacheDir, "receipt-previews").apply { mkdirs() }, "startup-check-test")
        try {
            appStore.clearAllLocalData()
            val invLegacy = Invoice(id = "inv-start-1", number = "RE-2026-0101", customer = "Start GmbH", description = "Beratung", amountCents = 2_000, status = "Bezahlt", paidCents = 2_000)
            val invOpen = Invoice(id = "inv-start-2", number = "RE-2026-0102", customer = "Offen GmbH", description = "Entwurf", amountCents = 5_000, status = "Versendet", paidCents = 0)
            val expLegacy = Expense(id = "exp-start-1", merchant = "Start Hoster", category = "Software", amountCents = 3_000)
            val expOpen = Expense(id = "exp-start-2", merchant = "Start Laden", category = "Büro", amountCents = 4_000)
            appStore.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", contactName = "Alex Beispiel"))
            appStore.saveInvoices(listOf(invLegacy, invOpen))
            appStore.saveExpenses(listOf(expLegacy, expOpen))
            appStore.saveBankTransactions(listOf(
                BankTransaction("tx-start-inv", "", "2026-12-01", "Start GmbH", "", 2_000, "", matchedInvoiceId = invLegacy.id),
                BankTransaction("tx-start-exp", "", "2026-12-01", "Start Hoster", "", -3_000, "", matchedExpenseId = expLegacy.id)
            ))

            sentinel.writeText("1")
            ActivityScenario.launch(MainActivity::class.java).use {
                waitUntilGone(sentinel)
            }
            assertEquals(listOf("tx-start-inv"), appStore.invoicePayments().mapNotNull(InvoicePayment::bankTransactionId))
            assertEquals(listOf("tx-start-exp"), appStore.expensePayments().mapNotNull(ExpensePayment::bankTransactionId))

            // Second launch has nothing to recover; an edit landing during start must stay intact.
            sentinel.writeText("1")
            ActivityScenario.launch(MainActivity::class.java).use {
                appStore.recordInvoicePayment(invOpen.id, 1_000, LocalDate.parse("2026-12-11"))
                appStore.recordExpensePayment(expOpen.id, 800, LocalDate.parse("2026-12-11"))
                waitUntilGone(sentinel)
            }
            assertEquals(2, appStore.invoicePayments().size)
            assertTrue(appStore.invoicePayments().any { it.invoiceId == invOpen.id && it.amountCents == 1_000L })
            assertEquals(2, appStore.expensePayments().size)
            assertTrue(appStore.expensePayments().any { it.expenseId == expOpen.id && it.amountCents == 800L })
        } finally {
            sentinel.delete()
            appStore.clearAllLocalData()
        }
    }

    private fun waitUntilGone(file: File, timeoutMs: Long = 15_000L) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (file.exists() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue("Startup effect did not reach receipt cleanup in time", !file.exists())
    }
}

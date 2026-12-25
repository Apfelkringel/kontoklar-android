package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlin.random.Random

/** What [LocalData] promises, however it stores its lists. */
@RunWith(AndroidJUnit4::class)
class LocalDataBehaviourTest {
    private val context = isolatedContext("kontoklar_behaviour_test")
    private val store = LocalData(context)

    @Before @After fun clear() { store.clearAllLocalData() }

    /** What the next start reads from the disk. */
    private fun restarted(): LocalData {
        LocalStore.of(context, SecureLocalPreferences(context)).close()
        return LocalData(context)
    }

    @Test fun anyListReadsBackLikeOneJsonArray() {
        val random = Random(20_261_225)
        var next = 0
        var bookings = emptyList<BankTransaction>()
        repeat(150) { step ->
            bookings = randomChange(random, bookings, { randomBooking(random, next++) }, { it.copy(userClassification = "Privat ${random.nextInt()}") })
            store.saveBankTransactions(bookings)
            bookings = throughOneJsonArray(bookings)
            assertEquals("step $step", bookings, store.bankTransactions())
            assertEquals("step $step", bookings, restarted().bankTransactions())
        }
    }

    @Test fun valuesReadBackAsTheyDidBefore() {
        val text = "Grüße \"quoted\" \\ / \u0000 \u001f \u2028 </b> 🧾"
        store.saveInvoices(listOf(Invoice(id = "a", customer = text, description = "\ud83d", amountCents = Long.MAX_VALUE, customerId = "", projectId = " ", date = "", serviceDate = "", dueDate = "")))
        store.saveBankSecurities(listOf(BankSecurityPosition("p", "a", "c", "", "", "", 2.0, "", "", null, "", Long.MIN_VALUE, "", null, "")))

        val store = restarted()
        val invoice = store.invoices().single()
        assertEquals(text, invoice.customer)
        assertEquals("Half an emoji cannot be stored.", "?", invoice.description)
        assertEquals(Long.MAX_VALUE, invoice.amountCents)
        assertNull(invoice.customerId)
        assertNull(invoice.projectId)
        assertEquals(2.0, store.bankSecurities().single().quantityNominal!!, 0.0)
        assertEquals(Long.MIN_VALUE, store.bankSecurities().single().marketValueMinor)
    }

    @Test fun aRefusedValueChangesNothing() {
        val position = BankSecurityPosition("p", "a", "c", "", "", "", 2.0, "", "", null, "", null, "", null, "")
        store.saveBankSecurities(listOf(position))
        assertThrows(Exception::class.java) { store.saveBankSecurities(listOf(position.copy(quantityNominal = Double.NaN))) }
        assertEquals(listOf(position), store.bankSecurities())
    }

    @Test fun laterChangesToASavedListStayOutside() {
        val customers = mutableListOf(Customer(id = "1", name = "Eins"))
        store.saveCustomers(customers)
        customers += Customer(id = "2", name = "Zwei")
        assertEquals(listOf("1"), store.customers().map(Customer::id))
    }

    @Test fun restoredItemsMayMissFieldsOrKnowMore() {
        val snapshot = JSONObject(store.exportSnapshot().toString())
            .put("expenses", JSONArray("""[{"merchant":"Papierladen","amountCents":500,"date":"2026-01-02"},{"id":"e2","merchant":"Hoster","amountCents":700,"date":"2026-01-03","fromTheFuture":{"a":[1,2.5,null]}}]"""))
            .put("customers", JSONArray("""[null,{"id":"c1","name":"Muster GmbH"}]"""))
        store.restoreSnapshot(snapshot)

        assertEquals(listOf("Papierladen", "Hoster"), store.expenses().map(Expense::merchant))
        assertEquals("Sonstiges", store.expenses().first().category)
        assertEquals(listOf(Customer(id = "c1", name = "Muster GmbH")), store.customers())
        assertEquals("""{"a":[1,2.5,null]}""", store.exportSnapshot().getJSONArray("expenses").getJSONObject(1).getJSONObject("fromTheFuture").toString())

        store.saveExpenses(store.expenses().map { it.copy(note = "geändert") })
        assertEquals(false, store.exportSnapshot().getJSONArray("expenses").getJSONObject(1).has("fromTheFuture"))
    }

    @Test fun matchingAndDeletingChangeEveryListTogether() {
        val date = LocalDate.parse("2026-12-01")
        val income = BankTransaction("in", "", "2026-12-01", "Muster GmbH", "", 4_000, "", userClassification = "Privat")
        val spending = BankTransaction("out", "", "2026-12-01", "Papierladen", "", -900, "")
        store.saveInvoices(listOf(Invoice(id = "i", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")))
        store.saveExpenses(listOf(Expense(id = "e", merchant = "Papierladen", category = "Büro", amountCents = 900)))
        store.saveBankTransactions(listOf(income, spending))

        assertEquals("Teilbezahlt", store.recordInvoicePayment("i", 4_000, date, "Kontoauszug", "in").status)
        store.recordExpensePayment("e", 900, date, "Kontoauszug", "out")
        assertEquals(4_000L, store.invoices().single().paidCents)
        assertEquals("in", store.invoicePayments().single().bankTransactionId)
        assertEquals("out", store.expensePayments().single().bankTransactionId)
        assertEquals(listOf(income.copy(matchedInvoiceId = "i", userClassification = ""), spending.copy(matchedExpenseId = "e")), store.bankTransactions())

        val before = store.exportSnapshot().toString()
        assertThrows(IllegalArgumentException::class.java) { store.recordInvoicePayment("i", 4_000, date, "Kontoauszug", "in") }
        assertThrows(IllegalStateException::class.java) { store.recordInvoicePayment("missing", 1) }
        assertThrows(IllegalArgumentException::class.java) { store.deleteUnmatchedBankTransaction("in") }
        assertEquals(before, store.exportSnapshot().toString())

        store.deleteExpense("e")
        assertEquals(emptyList<Expense>(), store.expenses())
        assertEquals(emptyList<ExpensePayment>(), store.expensePayments())
        assertNull(store.bankTransactions().last().matchedExpenseId)
        store.deleteUnmatchedBankTransaction("out")
        assertEquals(listOf("in"), store.bankTransactions().map(BankTransaction::id))
    }

    @Test fun hugeItemsAndLongListsSurvive() {
        val note = "Langer Text äöü ".repeat(200_000)
        store.saveExpenses(listOf(Expense(id = "1", merchant = "A", category = "B", amountCents = 1), Expense(id = "2", merchant = "A", category = "B", amountCents = 1, note = note)))
        val bookings = List(30_000) { randomBooking(Random(it), it) }
        store.saveBankTransactions(bookings)
        store.updateBankTransactionClassification(bookings.last().id, "Privat")

        assertEquals(note, restarted().expenses().last().note)
        assertEquals(throughOneJsonArray(bookings.dropLast(1) + bookings.last().copy(userClassification = "Privat")), restarted().bankTransactions())
    }

    @Test fun deletingEverythingLeavesAWorkingStore() {
        val folder = Uri.parse("content://example/folder")
        store.saveBackupDriveFolder(folder)
        store.saveBusinessProfile(BusinessProfile(businessName = "Atelier Beispiel", paymentTermsDays = 500))
        store.saveProducts(listOf(Product(id = "1", name = "Stunde", unitPriceCents = 9_000)))
        assertEquals(folder.toString(), store.backupDriveFolder())
        assertEquals("Out of range values are corrected on reading.", 90, store.businessProfile().paymentTermsDays)

        assertEquals(true, store.clearAllLocalData())
        assertNull(store.backupDriveFolder())
        assertEquals(BusinessProfile(), store.businessProfile())
        assertEquals(emptyList<Product>(), store.products())
        assertEquals("RE-${LocalDate.now().year}-0001", store.nextInvoiceNumber())

        store.saveProducts(listOf(Product(id = "2", name = "Tag", unitPriceCents = 70_000)))
        assertEquals(listOf("2"), restarted().products().map(Product::id))
    }

    @Test fun deletingEverythingThatFailsDeletesNothing() {
        val refusing = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val preferences = context.getSharedPreferences(name, mode)
                return object : SharedPreferences by preferences {
                    override fun edit() = object : SharedPreferences.Editor by preferences.edit() {
                        override fun clear() = this
                        override fun commit() = false
                    }
                }
            }
        }
        val products = listOf(Product(id = "1", name = "Stunde", unitPriceCents = 9_000))
        store.saveProducts(products)

        assertEquals(false, LocalData(refusing).clearAllLocalData())
        assertEquals(products, restarted().products())
    }

    @Test fun androidNeverBacksTheDataUp() =
        assertEquals(0, InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
}

/** Files of the app process under names of their own, so a test never meets the data of another one. */
internal fun isolatedContext(name: String): Context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
    override fun getSharedPreferences(ignored: String, mode: Int) = baseContext.getSharedPreferences(name, mode)
    override fun getDatabasePath(ignored: String) = baseContext.getDatabasePath("$name.db")
}

/** The ways the app changes lists, and a few it does not use yet. */
internal fun <T> randomChange(random: Random, list: List<T>, create: () -> T, edit: (T) -> T): List<T> {
    val some = random.nextInt(1, 12)
    val at = random.nextInt(list.size + 1)
    return when (random.nextInt(12)) {
        0 -> List(some) { create() } + list
        1 -> list + create()
        2 -> list.take(at) + List(some) { create() } + list.drop(at)
        3 -> list.take(at) + list.drop(at + some)
        4 -> list.filter { random.nextInt(8) > 0 }
        5 -> list.mapIndexed { index, item -> if (index == at) edit(item) else item }
        6 -> list.map { if (random.nextInt(10) == 0) edit(it) else it }
        7 -> list.shuffled(random)
        8 -> list + list.take(some)
        9 -> if (random.nextInt(6) == 0) emptyList() else list
        10 -> list.drop(1).map { if (random.nextInt(10) == 0) edit(it) else it } + create()
        else -> List(random.nextInt(60)) { create() }
    }
}

internal fun randomBooking(random: Random, index: Int) = BankTransaction(
    id = if (random.nextInt(20) == 0) "same" else "tx-$index", accountIban = "", date = "2026-01-02",
    counterparty = listOf("Café \"Beispiel\"", "Laden\n2", "🧾", "").random(random), description = "Zahlung $index",
    amountCents = random.nextLong(), reference = "", matchedInvoiceId = listOf(null, "", "inv").random(random)
)

/** Before the lists moved into a database, each one was a single JSON array. */
private fun throughOneJsonArray(values: List<BankTransaction>): List<BankTransaction> {
    val stored = JSONArray(values.map {
        JSONObject().put("id", it.id).put("accountIban", it.accountIban).put("date", it.date)
            .put("counterparty", it.counterparty).put("description", it.description)
            .put("amountCents", it.amountCents).put("reference", it.reference)
            .put("matchedInvoiceId", it.matchedInvoiceId).put("matchedExpenseId", it.matchedExpenseId)
            .put("userClassification", it.userClassification)
    }).toString()
    val array = JSONArray(stored)
    return List(array.length()) { index ->
        val it = array.getJSONObject(index)
        BankTransaction(
            it.optString("id"), it.optString("accountIban"), it.optString("date"), it.optString("counterparty"),
            it.optString("description"), it.optLong("amountCents"), it.optString("reference"),
            it.optString("matchedInvoiceId").takeIf(String::isNotBlank), it.optString("matchedExpenseId").takeIf(String::isNotBlank),
            it.optString("userClassification")
        )
    }
}

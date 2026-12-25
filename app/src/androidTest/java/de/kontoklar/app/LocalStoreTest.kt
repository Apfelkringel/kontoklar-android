package de.kontoklar.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Saves return before the lists are on disk. These tests hold the disk back or let it fail in between. */
@RunWith(AndroidJUnit4::class)
class LocalStoreTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val disk = TestDisk(target.getSharedPreferences(NAME, Context.MODE_PRIVATE))
    private val context = object : ContextWrapper(target) {
        override fun getSharedPreferences(ignored: String, mode: Int) = disk
    }
    private val store = LocalData(context)
    private val date = LocalDate.parse("2026-12-01")
    private val invoice = Invoice(id = "i", number = "RE-1", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")
    private val booking = BankTransaction("in", "", "2026-12-01", "Muster GmbH", "", 4_000, "")

    @Before fun fill() {
        store.clearAllLocalData()
        store.saveInvoices(listOf(invoice))
        store.saveBankTransactions(listOf(booking))
        check(store.flush())
        disk.forget()
    }

    @After fun tearDown() {
        disk.full = false
        disk.broken = false
        disk.beforeRead = {}
        disk.release()
        store.clearAllLocalData()
        target.deleteSharedPreferences(COPY)
    }

    @Test fun everyReaderSeesASaveBeforeItIsOnDisk() {
        disk.hold()
        store.recordInvoicePayment("i", 4_000, date, "Kontoauszug", "in")

        assertEquals(4_000L, LocalData(context).invoices().single().paidCents)
        assertEquals("i", store.exportSnapshot().getJSONArray("bankTransactions").getJSONObject(0).getString("matchedInvoiceId"))
        assertEquals(0L, onDisk { invoices().single().paidCents })

        disk.release()
        assertTrue(store.flush())
        assertEquals(4_000L, onDisk { invoices().single().paidCents })
    }

    @Test fun oneActionIsOneWrite() {
        store.recordInvoicePayment("i", 4_000, date, "Kontoauszug", "in")
        store.flush()

        assertEquals(listOf(setOf("invoices", "invoice_payments", "bank_transactions")), disk.writes)
    }

    @Test fun severalSavesOfOneTapAreOneWrite() {
        disk.hold()
        store.saveCustomers(listOf(Customer(name = "Muster GmbH")))
        disk.awaitWrite()
        store.saveProducts(listOf(Product(name = "Tag", unitPriceCents = 1)))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            store.saveInvoices(store.invoices() + invoice.copy(id = "j"))
            // The writer goes on with the open list of the tap before.
            disk.release()
            Thread.sleep(300)
            store.saveOffers(listOf(Offer(id = "o", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, convertedInvoiceId = "j")))
        }
        store.flush()

        assertEquals(listOf(setOf("customers"), setOf("products"), setOf("invoices", "offers")), disk.writes)
    }

    @Test fun versionsReplacedDuringAWriteAreSkipped() {
        disk.hold()
        repeat(50) { store.recordInvoicePayment("i", 10, date) }
        disk.awaitWrite()
        repeat(50) { store.recordInvoicePayment("i", 10, date) }
        store.updateBankTransactionClassification("in", "Privat")
        disk.release()
        store.flush()

        assertEquals(2, disk.writes.size)
        assertEquals(listOf(1_000L, 100, "Privat"), onDisk { listOf(invoices().single().paidCents, invoicePayments().size, bankTransactions().single().userClassification) })
    }

    @Test fun aFailedWriteIsReportedAndTakenAlongByTheNextOne() {
        for (fail in listOf<(Boolean) -> Unit>({ disk.full = it }, { disk.broken = it })) {
            val before = store.invoicePayments().size
            fail(true)
            store.recordInvoicePayment("i", 100, date)
            assertFalse(store.flush())
            assertTrue(store.writeFailed)
            assertEquals(before + 1, store.invoicePayments().size)
            assertEquals(before, onDisk { invoicePayments().size })

            fail(false)
            store.saveCustomers(listOf(Customer(name = "Muster GmbH")))
            assertTrue(store.flush())
            assertFalse(store.writeFailed)
            assertEquals(before + 1, onDisk { invoicePayments().size })
            assertEquals((before + 1) * 100L, onDisk { invoices().single().paidCents })
        }
    }

    @Test fun aRestoreWaitsForTheRunningWriteAndWins() {
        val backup = JSONObject(store.exportSnapshot().toString())
        disk.hold()
        store.recordInvoicePayment("i", 100, date)
        disk.awaitWrite()
        val restore = thread { store.restoreSnapshot(backup) }
        store.recordInvoicePayment("i", 100, date)
        disk.release()
        restore.join()

        for (state in listOf(store.exportSnapshot().toString(), onDisk { exportSnapshot().toString() })) assertEquals(backup.toString(), state)
        store.flush()
        assertEquals(backup.toString(), onDisk { exportSnapshot().toString() })
    }

    @Test fun aRestoreChangesNothingWhileTheDiskIsFull() {
        val backup = JSONObject(store.exportSnapshot().toString())
        disk.full = true
        store.recordInvoicePayment("i", 100, date)

        assertThrows(IllegalStateException::class.java) { store.restoreSnapshot(backup) }
        assertEquals(1, store.invoicePayments().size)
        disk.full = false
        assertTrue(store.flush())
        assertEquals(1, onDisk { invoicePayments().size })
    }

    @Test fun nothingComesBackAfterDeletingEverything() {
        disk.hold()
        store.recordInvoicePayment("i", 100, date)
        disk.awaitWrite()
        store.recordInvoicePayment("i", 100, date)
        val delete = thread { store.clearAllLocalData() }
        // Only waits until the other thread is at the lock. Without this the test could pass by chance.
        while (delete.state != Thread.State.BLOCKED) Thread.sleep(1)
        disk.release()
        delete.join()
        store.flush()

        assertEquals(emptyList<Invoice>(), store.invoices())
        assertEquals(emptyMap<String, Any>(), disk.all)
        assertEquals(emptyList<Invoice>(), onDisk { invoices() })
    }

    @Test fun aFailedDeleteKeepsOpenChangesAndASuccessfulOneEndsTheNotice() {
        disk.full = true
        store.recordInvoicePayment("i", 100, date)
        assertFalse(store.flush())

        assertFalse(store.clearAllLocalData())
        assertEquals(1, store.invoicePayments().size)
        assertTrue(store.writeFailed)

        disk.full = false
        assertTrue(store.clearAllLocalData())
        assertEquals(emptyList<InvoicePayment>(), store.invoicePayments())
        assertFalse(store.writeFailed)
    }

    @Test fun aSlowReadDoesNotBringBackWhatWasDeletedMeanwhile() {
        val lists = LocalStore.of(SecureLocalPreferences(context))
        var deleteWhileDecoding = false
        val notes = StoredList("notes", { json: JSONObject -> if (deleteWhileDecoding) check(lists.clear()); json.getString("text") }, { JSONObject().put("text", it) })
        var reads = 0
        disk.beforeRead = { name ->
            // The first read finds nothing, the second one gets the list to decode.
            if (name == "notes" && ++reads == 2) {
                lists.save(notes.with(listOf("deleted")))
                check(lists.flush())
                deleteWhileDecoding = true
            }
        }
        lists.read(notes)
        disk.beforeRead = {}

        assertEquals(emptyList<String>(), lists.read(notes))
    }

    @Test fun anOpenWriteFromBeforeADeleteOrRestoreIsDropped() {
        val backup = JSONObject(store.exportSnapshot().toString())
        for (replaceAll in listOf<() -> Unit>({ store.clearAllLocalData() }, { store.restoreSnapshot(backup) })) {
            // All stores share one writer, so another one can keep it busy.
            val otherDisk = TestDisk(target.getSharedPreferences(COPY, Context.MODE_PRIVATE))
            val other = LocalData(object : ContextWrapper(target) {
                override fun getSharedPreferences(ignored: String, mode: Int) = otherDisk
            })
            otherDisk.hold()
            other.saveInvoices(listOf(invoice))
            otherDisk.awaitWrite()
            store.saveInvoices(listOf(invoice.copy(customer = "Before")))
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            replaceAll()
            disk.forget()

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                store.saveInvoices(listOf(invoice.copy(customer = "After")))
                otherDisk.release()
                Thread.sleep(300)
                assertEquals(emptyList<Set<String>>(), disk.writes)
            }
            store.flush()
            assertEquals("After", onDisk { invoices().single().customer })
        }
    }

    @Test fun movedReceiptsAreOnDiskBeforeTheOldFilesGo() {
        store.saveExpenses(listOf(Expense(id = "e", merchant = "Papierladen", category = "Büro", amountCents = 900, receiptUri = "content://old")))
        store.replaceReceiptUris(mapOf("content://old" to "content://new"))
        assertEquals("content://new", onDisk { expenses().single().receiptUri })

        disk.full = true
        assertThrows(IllegalStateException::class.java) { store.replaceReceiptUris(mapOf("content://new" to "content://newer")) }
    }

    /** What a new process would find now. */
    private fun <T> onDisk(read: LocalData.() -> T): T {
        target.deleteSharedPreferences(COPY)
        val folder = File(target.applicationInfo.dataDir, "shared_prefs")
        File(folder, "$NAME.xml").copyTo(File(folder, "$COPY.xml"), overwrite = true)
        return LocalData(isolatedContext(COPY)).read()
    }

    private companion object {
        const val NAME = "kontoklar_store_test"
        const val COPY = "kontoklar_store_test_copy"
    }
}

/** Real preferences whose writes can be held back or fail. */
private class TestDisk(private val real: SharedPreferences) : SharedPreferences by real {
    /** The keys of each write that reached the disk. */
    val writes = CopyOnWriteArrayList<Set<String>>()
    @Volatile var full = false
    @Volatile var broken = false
    @Volatile var beforeRead: (String) -> Unit = {}
    @Volatile private var gate = CountDownLatch(0)
    private val arrived = Semaphore(0)

    fun forget() { writes.clear(); arrived.drainPermits() }
    fun hold() { arrived.drainPermits(); gate = CountDownLatch(1) }
    fun release() = gate.countDown()
    fun awaitWrite() = check(arrived.tryAcquire(20, TimeUnit.SECONDS)) { "Nothing was written." }

    override fun getString(key: String, defValue: String?): String? {
        beforeRead(key)
        return real.getString(key, defValue)
    }

    override fun edit(): SharedPreferences.Editor {
        check(!broken) { "No key" }
        val editor = real.edit()
        val keys = mutableSetOf<String>()
        return object : SharedPreferences.Editor by editor {
            override fun putString(key: String, value: String?) = apply { keys += key; editor.putString(key, value) }
            override fun clear() = apply { editor.clear() }
            override fun commit(): Boolean {
                arrived.release()
                gate.await()
                return !full && editor.commit().also { writes += keys }
            }
        }
    }
}

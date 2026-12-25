package de.kontoklar.app

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.util.Base64
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class LocalStoreTest {
    private val context = isolatedContext("kontoklar_store_test")
    private val file = context.getDatabasePath("")
    private val rawPreferences = context.getSharedPreferences("", Context.MODE_PRIVATE)
    private val preferences = SecureLocalPreferences(context)
    private val notes = StoredList("invoices", { it.getString("id") to it.optString("text") }, { JSONObject().put("id", it.first).put("text", it.second) })
    private val others = StoredList("expenses", notes.decode, notes.encode)

    private val store = LocalStore(file, preferences, blockItems = 4)

    /** A new store knows only what is on disk, like the app after a restart. */
    private fun <T> afterRestart(work: LocalStore.() -> T): T = LocalStore(file, preferences, blockItems = 4).run { try { work() } finally { close() } }

    @Before @After fun clear() {
        LocalStore.usableSpace = File::getUsableSpace
        store.close()
        LocalData(context).clearAllLocalData()
    }

    @Test fun anyChangeSurvivesARestart() {
        val random = Random(7)
        var next = 0
        val create = { "${next++}" to "Text ${random.nextInt()}" }
        val edit = { item: Pair<String, String> -> item.copy(second = "Neu ${random.nextInt()}") }
        var first = emptyList<Pair<String, String>>()
        var second = emptyList<Pair<String, String>>()
        repeat(200) { step ->
            first = randomChange(random, first, create, edit)
            second = randomChange(random, second, create, edit)
            assertTrue(store.save(notes.with(first), others.with(second)))
            assertEquals("step $step", first, store.read(notes))
            assertEquals("step $step", first to second, afterRestart { read(notes) to read(others) })
        }
    }

    @Test fun aSmallChangeWritesOneRow() {
        val items = List(400) { "$it" to "alt" }
        store.save(notes.with(items))
        val before = rows()
        store.save(notes.with(listOf("neu" to "") + items.map { if (it.first == "0") it.copy(second = "neu") else it }))
        assertEquals(100, before.size)
        assertEquals("Fresh rows get a fresh IV, untouched rows stay byte for byte.", 99, rows().count { it in before })
        store.save(notes.with(items.take(8)))
        assertEquals(2, rows().size)
        store.save(notes.with(emptyList()))
        assertEquals(0, rows().size)
    }

    @Test fun aFailedSaveChangesNeitherMemoryNorDisk() {
        val data = LocalData(context)
        data.saveInvoices(listOf(Invoice(id = "i", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")))
        val before = data.exportSnapshot().toString()
        // The first list is already written when the second one fails.
        edit { execSQL("CREATE TRIGGER full BEFORE INSERT ON blocks WHEN NEW.list = 'invoice_payments' BEGIN SELECT RAISE(ABORT, 'full'); END") }

        val error = assertThrows(IllegalStateException::class.java) { data.recordInvoicePayment("i", 100, LocalDate.parse("2026-12-01")) }
        assertEquals("Rechnung und Zahlungseingang konnten nicht dauerhaft gespeichert werden.", error.message)
        assertEquals(0L, data.invoices().single().paidCents)
        assertEquals(before, data.exportSnapshot().toString())
        assertEquals(1, afterRestart { stored("invoices").length() })
        assertEquals(0L, afterRestart { stored("invoices").getJSONObject(0).getLong("paidCents") })

        edit { execSQL("CREATE TRIGGER full2 BEFORE INSERT ON blocks WHEN NEW.list = 'business_profile' BEGIN SELECT RAISE(ABORT, 'full'); END") }
        val backup = JSONObject(before).put("invoices", JSONArray()).put("businessProfile", JSONObject("""{"businessName":"Neu"}"""))
        assertThrows(IllegalStateException::class.java) { data.restoreSnapshot(backup) }
        assertEquals(before, data.exportSnapshot().toString())

        edit { execSQL("DROP TRIGGER full") }
        data.recordInvoicePayment("i", 100)
        assertEquals(100L, afterRestart { stored("invoices").getJSONObject(0).getLong("paidCents") })
    }

    @Test fun anUnreadableBlockIsKeptAsideAndTheOthersStay() {
        fun afterDamage(remaining: IntRange, change: SQLiteDatabase.() -> Unit) {
            clear()
            val items = List(8) { "$it" to "a" }
            store.save(notes.with(items), others.with(items))
            edit(change)
            store.close()
            val before = rows()

            val left = remaining.map(items::get)
            assertEquals(left, store.read(notes))
            assertEquals(items, store.read(others))
            assertEquals("Every row is still there, byte for byte.", before.groupingBy { it }.eachCount(), rows().groupingBy { it }.eachCount())
            assertEquals((8 - left.size) / 4, store.damagedCopies().size)

            val aside = before.toSet() - rows("invoices").toSet() - rows("expenses").toSet()
            store.save(notes.with(List(20) { "neu $it" to "" } + left))
            assertEquals(List(20) { "neu $it" to "" } + left, afterRestart { read(notes) })
            assertTrue("Later saves do not touch it.", rows().containsAll(aside))
            store.save(notes.with(emptyList()))
            assertEquals((8 - left.size) / 4, afterRestart { read(notes); damagedCopies().size })
        }
        afterDamage(remaining = 4..7) { damage("invoices", 0) }
        afterDamage(remaining = 0..3) { damage("invoices", 1) }
        afterDamage(remaining = 0..3) { execSQL("UPDATE blocks SET data = x'' WHERE list = 'invoices' AND position = 1") }
        // Moved to another place
        afterDamage(remaining = IntRange.EMPTY) { execSQL("UPDATE blocks SET position = 11 - position WHERE list = 'invoices'"); execSQL("UPDATE blocks SET position = position - 10 WHERE list = 'invoices'") }
        afterDamage(remaining = IntRange.EMPTY) { execSQL("UPDATE blocks SET data = (SELECT data FROM blocks other WHERE other.list = 'expenses' AND other.position = blocks.position) WHERE list = 'invoices'") }
    }

    @Test fun aBlockDamagedWhileItsListIsInMemoryIsWrittenAgain() {
        val items = List(8) { "$it" to "a" }
        store.save(notes.with(items))
        edit { damage("invoices", 0) }
        val before = rows()

        assertThrows(IllegalStateException::class.java) { store.stored("invoices") }
        assertEquals(before, rows())
        assertEquals(items, store.read(notes))
        val changed = listOf("0" to "b") + items.drop(1)
        assertTrue(store.save(notes.with(changed)))
        assertEquals(changed to emptyList<String>(), afterRestart { read(notes) to damagedCopies() })
    }

    @Test fun anUnreadableDataKeyChangesNothing() {
        store.save(notes.with(List(8) { "$it" to "a" }))
        store.close()
        val before = rows()
        for (wrapped in listOf("AAAA", "A".repeat(100))) {
            edit { execSQL("UPDATE data_key SET wrapped = ?", arrayOf(wrapped)) }
            val error = assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
            assertEquals("Lokale Daten konnten nicht entschlüsselt werden.", error.message)
            assertEquals(before, rows())
        }
    }

    @Test fun aDamagedBlockIsNamedUntilConfirmedAndTheBackupStaysUsable() {
        val data = LocalData(context)
        data.saveInvoices(listOf(Invoice(id = "i", customer = "Muster GmbH", description = "Beratung", amountCents = 10_000, status = "Versendet")))
        data.saveBankTransactions(List(300) { BankTransaction("tx-$it", "", "2026-12-01", "Muster GmbH", "", 100, "") })
        data.recordInvoicePayment("i", 100, LocalDate.parse("2026-12-01"), "Kontoauszug", "tx-0")
        fun restartWithDamage() {
            edit { damage("bank_transactions", 0) }
            LocalStore.of(context, preferences).close()
        }

        restartWithDamage()
        assertEquals(List(172) { "tx-${it + 128}" }, data.bankTransactions().map(BankTransaction::id))
        assertEquals(listOf("Bankbuchungen"), data.unconfirmedDamagedLists())
        data.confirmDamagedLists()
        assertEquals(emptyList<String>(), LocalData(context).unconfirmedDamagedLists())

        data.restoreSnapshot(JSONObject(data.exportSnapshot().toString()))
        assertEquals("Manuell" to 100L, data.invoicePayments().single().let { it.source to it.amountCents })
        assertEquals(172, data.bankTransactions().size)

        restartWithDamage()
        assertEquals(44, data.bankTransactions().size)
        assertEquals(listOf("Bankbuchungen"), data.unconfirmedDamagedLists())
        assertEquals(2, LocalStore.of(context, preferences).damagedCopies().size)
    }

    @Test fun aDamagedFileIsKept() {
        val garbage = ByteArray(10_000) { it.toByte() }
        file.parentFile!!.mkdirs()
        file.writeBytes(garbage)
        repeat(2) { assertThrows(Exception::class.java) { afterRestart { read(notes) } } }
        assertArrayEquals(garbage, file.readBytes())
        assertTrue(LocalData(context).clearAllLocalData())
        assertEquals(emptyList<Invoice>(), LocalData(context).invoices())
    }

    @Test fun savesReachTheDiskBeforeTheyReturn() {
        store.read(notes)
        val database = LocalStore::class.java.getDeclaredField("database").apply { isAccessible = true }.get(store) as SQLiteDatabase
        database.beginTransactionNonExclusive()
        fun pragma(name: String) = database.rawQuery("PRAGMA $name", null).use { it.moveToFirst(); it.getString(0) }
        assertEquals("wal" to "2", pragma("journal_mode") to pragma("synchronous"))
        database.endTransaction()
    }

    @Test fun parallelChangesAreAllKept() {
        val bookings = List(60) { BankTransaction("tx-$it", "", "2026-01-02", "Laden", "", -100, "") }
        LocalData(context).saveBankTransactions(bookings)
        val workers = List(4) { worker ->
            thread {
                val data = LocalData(context)
                bookings.filterIndexed { index, _ -> index % 4 == worker }.forEach { data.updateBankTransactionClassification(it.id, "Privat") }
            }
        } + thread { repeat(30) { LocalData(context).saveCustomers(List(it + 1) { index -> Customer(id = "$index", name = "Name") }) } }
        workers.forEach(Thread::join)

        assertEquals(bookings.map { it.copy(userClassification = "Privat") }, LocalData(context).bankTransactions())
        assertEquals(60 to 30, afterRestart { stored("bank_transactions").length() to stored("customers").length() })
    }

    // Moving over from the preferences

    private val oldInvoices = """[null,{"customer":"Ohne Kennung","amountCents":5},{"id":"a","customer":"Grüße \"🧾\"","amountCents":10,"neu":[1,2.5,null]}]"""

    private fun saveOld() {
        preferences.putStrings(mapOf(
            "invoices" to oldInvoices, "invoice_payments" to "[null]", "expenses" to JSONArray(List(9) { JSONObject().put("id", "e$it") }).toString(),
            "bank_transactions" to """[{"amountCents":-5}]""", "business_profile" to """{"businessName":"Atelier Beispiel"}""",
            "backup_drive_folder" to "content://example", "live_banking_installation_token_v1" to "token"
        ))
        rawPreferences.edit().putString("customers", """[{"id":"c","name":"Aus Klartext"}]""").commit()
    }

    private fun assertMoved(data: LocalData = LocalData(context)) {
        assertEquals(listOf("Ohne Kennung", "Grüße \"🧾\""), data.invoices().map(Invoice::customer))
        assertEquals(data.invoices().first().id, afterRestart { stored("invoices").getJSONObject(0).getString("id") })
        assertEquals("[1,2.5,null]", afterRestart { stored("invoices").getJSONObject(1).getString("neu") })
        assertEquals(emptyList<InvoicePayment>(), data.invoicePayments())
        assertEquals(List(9) { "e$it" }, data.expenses().map(Expense::id))
        assertEquals("" to -5L, data.bankTransactions().single().let { it.id to it.amountCents })
        assertEquals("Atelier Beispiel", data.businessProfile().businessName)
        assertEquals("Aus Klartext", data.customers().single().name)
        assertEquals("content://example", data.backupDriveFolder())
        assertEquals("token", preferences.getString("live_banking_installation_token_v1"))
        assertEquals(setOf("backup_drive_folder", "live_banking_installation_token_v1"), rawPreferences.all.keys)
    }

    @Test fun oldListsMoveOnceAndStayMoved() {
        saveOld()
        assertMoved()
        LocalData(context).saveCustomers(emptyList())

        val preferencesFile = File(context.applicationInfo.dataDir, "shared_prefs/kontoklar_store_test.xml")
        val untouched = preferencesFile.readBytes() to preferencesFile.lastModified()
        assertEquals(0, afterRestart { stored("customers").length() })
        assertArrayEquals(untouched.first, preferencesFile.readBytes())
        assertEquals(untouched.second, preferencesFile.lastModified())
    }

    @Test fun aMoveThatFailsHalfwayStartsOver() {
        saveOld()
        val before = rawPreferences.all
        createEmptyDatabase()
        edit { execSQL("CREATE TRIGGER full BEFORE INSERT ON blocks WHEN NEW.list = 'expenses' BEGIN SELECT RAISE(ABORT, 'full'); END") }
        assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
        assertEquals(before, rawPreferences.all)
        assertEquals(0, rows().size)

        edit { execSQL("DROP TRIGGER full") }
        assertMoved()
    }

    @Test fun withoutEnoughSpaceNothingMovesUntilThereIsSome() {
        saveOld()
        val before = rawPreferences.all
        LocalStore.usableSpace = { 1_000_000 }
        repeat(2) {
            val missing = LocalData(context).missingSpace()!!
            assertTrue(missing.needed > 1_000_000)
            assertEquals(1_000_000L, missing.free)
            assertThrows(NotEnoughSpaceException::class.java) { LocalData(context).invoices() }
            assertEquals(before, rawPreferences.all)
            assertFalse(file.exists())
        }
        LocalStore.usableSpace = { it.usableSpace }
        assertNull(LocalData(context).missingSpace())
        assertMoved()
    }

    @Test fun aDiskThatFillsUpDuringTheMoveLeavesNothingBehind() {
        saveOld()
        val before = rawPreferences.all
        createEmptyDatabase()
        edit { execSQL("CREATE TRIGGER full BEFORE INSERT ON blocks WHEN NEW.list = 'expenses' BEGIN SELECT RAISE(ABORT, 'full'); END") }
        var asked = 0
        LocalStore.usableSpace = { if (asked++ == 0) Long.MAX_VALUE else 0 }
        assertEquals(0L, LocalData(context).missingSpace()!!.free)
        assertTrue(asked > 1)
        assertEquals(before, rawPreferences.all)
        assertEquals(emptyList<String>(), file.parentFile!!.list()!!.filter { it.startsWith(file.name) })

        LocalStore.usableSpace = File::getUsableSpace
        assertNull(LocalData(context).missingSpace())
        assertMoved()
    }

    @Test fun theReasonOfAFailedMoveSurvivesWhenSqliteRollsBackByItself() {
        saveOld()
        val before = rawPreferences.all
        createEmptyDatabase()
        edit { execSQL("CREATE TRIGGER full BEFORE INSERT ON blocks WHEN NEW.list = 'expenses' BEGIN SELECT RAISE(ROLLBACK, 'full'); END") }
        val error = assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
        assertTrue("${error.cause}", error.cause is SQLiteConstraintException)
        assertEquals(before, rawPreferences.all)

        edit { execSQL("DROP TRIGGER full") }
        assertMoved()
    }

    @Test fun aFullDiskLaterNeverDeletesTheDatabase() {
        saveOld()
        assertMoved()
        LocalStore.of(context, preferences).close()
        LocalStore.usableSpace = { 0 }
        assertNull(LocalData(context).missingSpace())
        assertMoved()
    }

    @Test fun aRowMissingAfterTheMoveKeepsTheOldLists() =
        keepsTheOldLists("DELETE FROM blocks WHERE list = 'expenses' AND position = 1", "Vorhandene lokale Daten konnten nicht sicher migriert werden.")

    @Test fun aRowDamagedAfterTheMoveKeepsTheOldLists() =
        keepsTheOldLists("UPDATE blocks SET data = zeroblob(100) WHERE list = 'expenses' AND position = 1", "Lokale Daten konnten nicht entschlüsselt werden.")

    private fun keepsTheOldLists(loss: String, message: String) {
        saveOld()
        val before = rawPreferences.all
        createEmptyDatabase()
        edit { execSQL("CREATE TRIGGER lost AFTER INSERT ON blocks WHEN NEW.list = 'expenses' AND NEW.position = 1 BEGIN $loss; END") }
        val error = assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
        assertEquals(message, error.message)
        assertEquals(before, rawPreferences.all)

        // The rows are written but not confirmed, as if the app had been stopped right after writing them.
        assertNotEquals(0, rows().size)
        edit { execSQL("DROP TRIGGER lost") }
        assertMoved()
    }

    @Test fun oldListsLeftAfterTheMoveNeverComeBack() {
        saveOld()
        assertMoved()
        LocalData(context).saveExpenses(emptyList())
        preferences.putString("expenses", """[{"id":"old"}]""", commit = true)

        assertEquals(0, afterRestart { stored("expenses").length() })
        assertFalse(rawPreferences.contains("expenses"))
    }

    @Test fun anUnreadableOldListStopsTheMove() {
        saveOld()
        rawPreferences.edit().putString("offers", "KKENC1:AAAA").commit()
        val before = rawPreferences.all
        repeat(2) {
            val error = assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
            assertEquals("Lokale Daten konnten nicht entschlüsselt werden.", error.message)
        }
        assertEquals(before, rawPreferences.all)
        rawPreferences.edit().remove("offers").commit()
        assertMoved()
    }

    @Test fun aDamagedOldListIsKeptWhileTheOthersMove() {
        saveOld()
        val damaged = "KKENC1:" + "A".repeat(200)
        rawPreferences.edit().putString("offers", damaged).commit()
        createEmptyDatabase()
        edit { execSQL("CREATE TRIGGER full BEFORE INSERT ON blocks WHEN NEW.list = 'expenses' BEGIN SELECT RAISE(ABORT, 'full'); END") }
        assertThrows(IllegalStateException::class.java) { afterRestart { read(notes) } }
        edit { execSQL("DROP TRIGGER full") }

        val data = LocalData(context)
        assertEquals(emptyList<Offer>(), data.offers())
        assertEquals(listOf("Angebote"), data.unconfirmedDamagedLists())
        assertEquals("Kept once, although the first move failed.", mapOf("damaged:offers:0" to damaged), rawPreferences.all.filterKeys { it.startsWith("damaged:") })
        rawPreferences.edit().remove("damaged:offers:0").commit()
        assertMoved(data)
    }

    @Test fun moreThanTheKeystoreCanCarryAtOnceSurvives() {
        val long = List(3_000) { UUID(it.toLong(), 1).toString() to "Text ".repeat(20) }
        assertTrue(store.save(notes.with(long), others.with(listOf("x" to "y".repeat(400_000)))))
        assertEquals(long, afterRestart { read(notes) })
        assertEquals(400_000, afterRestart { read(others).single().second.length })
    }

    private fun createEmptyDatabase() {
        file.parentFile!!.mkdirs()
        edit { execSQL("CREATE TABLE blocks (list TEXT NOT NULL, position INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY (list, position))") }
    }

    private fun edit(change: SQLiteDatabase.() -> Unit) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use(change)

    /** Changes one byte. */
    private fun SQLiteDatabase.damage(list: String, position: Int) {
        val data = rawQuery("SELECT data FROM blocks WHERE list = ? AND position = $position", arrayOf(list)).use { it.moveToFirst(); it.getBlob(0) }
        data[20] = (data[20].toInt() xor 1).toByte()
        execSQL("UPDATE blocks SET data = ? WHERE list = ? AND position = ?", arrayOf<Any>(data, list, position))
    }

    private fun rows(list: String = "%"): List<List<Byte>> {
        val rows = mutableListOf<List<Byte>>()
        edit { rawQuery("SELECT data FROM blocks WHERE list LIKE ? ORDER BY list DESC, position", arrayOf(list)).use { while (it.moveToNext()) rows += it.getBlob(0).toList() } }
        return rows
    }
}

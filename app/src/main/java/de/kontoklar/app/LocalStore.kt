package de.kontoklar.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class StoredList<T>(val name: String, val decode: (JSONObject) -> T, val encode: (T) -> JSONObject) {
    fun with(values: List<T>) = ListChange(this, values)
}

/** The device has no room for the move. The old lists are untouched and the next access tries again. */
internal class NotEnoughSpaceException(val needed: Long, val free: Long, cause: Throwable) :
    IllegalStateException("Zu wenig freier Speicher, um die lokalen Daten zu öffnen.", cause)

internal class ListChange<T>(val list: StoredList<T>, val values: List<T>)

/**
 * The lists of [LocalData] in an encrypted database. A list is cut into blocks of up to [blockItems] items, one row
 * each, and a save writes only the blocks that changed. Everything read or saved once stays in memory.
 *
 * There is one store per file and process. Hold its monitor to read, change and write without another thread between.
 */
internal class LocalStore(private val file: File, private val preferences: SecureLocalPreferences, private val blockItems: Int = 128) {
    private class SavedList<T>(val items: List<T>, val blocks: List<Block>)
    private class Rows<T>(val list: String, val changed: List<Pair<Long, ByteArray>>, val removed: List<Long>, val saved: SavedList<T>)

    private val lists = HashMap<String, SavedList<*>>()
    private var database: SQLiteDatabase? = null
    private lateinit var dataKey: SecretKey

    /** Opens the database, which takes over the old lists first. Any other access does the same. */
    fun prepare() { synchronized(this) { open() } }

    fun <T> read(list: StoredList<T>): List<T> = synchronized(this) { saved(list).items }

    /** The items as they are stored, including fields this version does not know. */
    fun stored(name: String): JSONArray = synchronized(this) {
        // If the list is in memory, it still holds what a damaged block has lost. Then fail and change nothing.
        JSONArray(blocks(open(), name, setAsideDamaged = name !in lists).flatMap { it.second }.toList())
    }

    /** One entry `<list>:<copy>` for each block that was set aside. */
    fun damagedCopies(): List<String> = synchronized(this) {
        open().rawQuery("SELECT list FROM blocks WHERE list LIKE '$DAMAGED_PREFIX%' ORDER BY list", null).use { rows ->
            List(rows.count) { rows.moveToNext(); rows.getString(0).removePrefix(DAMAGED_PREFIX) }
        }
    }

    /** Saves all changes or none of them. False means that nothing was saved. */
    fun save(vararg changes: ListChange<*>): Boolean = synchronized(this) {
        val database = open()
        val rows = changes.map { rows(it) }
        val saved = rows.all { it.changed.isEmpty() && it.removed.isEmpty() } || commit(database) {
            rows.forEach { list ->
                list.removed.forEach { database.execSQL("DELETE FROM blocks WHERE list = ? AND position = ?", arrayOf<Any>(list.list, it)) }
                list.changed.forEach { (position, json) -> put(database, list.list, position, json) }
            }
        }
        if (saved) rows.forEach { lists[it.list] = it.saved }
        saved
    }

    /** Replaces whole lists with items from a backup, all or none. */
    fun replace(values: Map<String, JSONArray>): Boolean = synchronized(this) {
        val database = open()
        val saved = commit(database) { values.forEach { (name, items) -> putAll(database, name, items) } }
        if (saved) lists -= values.keys
        saved
    }

    fun clear(): Boolean = synchronized(this) {
        close()
        SQLiteDatabase.deleteDatabase(file)
        !file.exists()
    }

    /** Forgets everything in memory. The next access opens the file again. */
    fun close() = synchronized(this) {
        lists.clear()
        database?.close()
        database = null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> saved(list: StoredList<T>): SavedList<T> = lists.getOrPut(list.name) {
        val items = mutableListOf<T>()
        SavedList(items, blocks(open(), list.name, setAsideDamaged = true).map { (position, stored) ->
            stored.mapTo(items, list.decode)
            Block(position, items.size - stored.size, items.size)
        }.toList())
    } as SavedList<T>

    private fun <T> rows(change: ListChange<T>): Rows<T> {
        val saved = saved(change.list)
        val next = planBlocks(saved.items, saved.blocks, change.values, blockItems)
        val items = change.values.toMutableList()
        val changed = next.changed.map { block ->
            val json = JSONArray(items.subList(block.from, block.to).map(change.list.encode)).toString().toByteArray()
            // Keep what a later start will read. A blank customer id, for example, comes back as null.
            objects(json).forEachIndexed { index, item -> items[block.from + index] = change.list.decode(item) }
            block.position to json
        }
        return Rows(change.list.name, changed, next.removed, SavedList(items, next.blocks))
    }

    private fun commit(database: SQLiteDatabase, write: () -> Unit): Boolean = try {
        transaction(database, write)
        true
    } catch (_: SQLiteException) {
        false
    }

    private fun transaction(database: SQLiteDatabase, write: () -> Unit) {
        database.beginTransactionNonExclusive()
        try {
            write()
            database.setTransactionSuccessful()
        } catch (error: Throwable) {
            // On a full disk SQLite has already rolled back. Ending the transaction then fails too and would hide the reason.
            runCatching { database.endTransaction() }
            throw error
        }
        database.endTransaction()
    }

    private fun open(): SQLiteDatabase = database ?: run {
        var connection: SQLiteDatabase? = null
        // While this is true, the old lists are complete and the file holds nothing else.
        var unfinished = !file.exists()
        try {
            var opened = connect().also { connection = it }
            if (opened.version == 0) {
                unfinished = true
                if (freeSpace() < neededSpace()) throw SQLiteFullException()
                val old = OLD_KEYS.filter(preferences::contains)
                transaction(opened) { move(opened, old) }
                if (old.isNotEmpty()) {
                    // A new connection has to fetch the rows from the file again.
                    opened.close()
                    opened = connect().also { connection = it }
                    dataKey = readKey(opened)
                    check(old.all { moved(opened, it) }) { MOVE_FAILED }
                }
                opened.version = 1
                unfinished = false
            } else dataKey = readKey(opened)
            // From version 1 on the database counts. Old lists that are still there were left by an interrupted start.
            preferences.remove(OLD_KEYS)
            opened.also { database = it }
        } catch (error: Throwable) {
            val full = error is SQLiteFullException || unfinished && freeSpace() < SPARE_BYTES
            connection?.close()
            if (full && unfinished) SQLiteDatabase.deleteDatabase(file)
            throw when {
                full -> NotEnoughSpaceException(neededSpace(), freeSpace(), error)
                unfinished && error is SQLiteException -> IllegalStateException(MOVE_FAILED, error)
                else -> error
            }
        }
    }

    private fun freeSpace(): Long = usableSpace(file.parentFile!!)

    /**
     * The move writes everything twice, into the log and from there into the database, each a little smaller than the old
     * text. Setting a damaged list aside writes the old file once more.
     */
    private fun neededSpace(): Long = 3 * preferences.storedLength(OLD_KEYS) + SPARE_BYTES

    private fun connect(): SQLiteDatabase {
        file.parentFile?.mkdirs()
        // Android's own handler deletes a damaged database. These are people's books, so keep the file and fail.
        val database = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING) { }
        try {
            database.execSQL("PRAGMA synchronous=FULL")
        } catch (error: Throwable) {
            database.close()
            throw error
        }
        return database
    }

    /** Fills version 0, which may hold the remains of an interrupted move. */
    private fun move(database: SQLiteDatabase, old: List<String>) {
        database.execSQL("CREATE TABLE IF NOT EXISTS data_key (wrapped TEXT NOT NULL)")
        database.execSQL("CREATE TABLE IF NOT EXISTS blocks (list TEXT NOT NULL, position INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY (list, position))")
        database.execSQL("DELETE FROM data_key")
        database.execSQL("DELETE FROM blocks")
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        dataKey = SecretKeySpec(key, "AES")
        val wrapped = AesGcmValueCodec.encrypt(Base64.getEncoder().encodeToString(key), LocalDataEncryptionKey.key())
        database.execSQL("INSERT INTO data_key (wrapped) VALUES (?)", arrayOf(wrapped))
        old.forEach { putAll(database, it, oldItems(it)) }
    }

    private fun moved(database: SQLiteDatabase, name: String): Boolean {
        val expected = items(name, oldItems(name)).iterator()
        val same = blocks(database, name, setAsideDamaged = false).flatMap { it.second }.all { expected.hasNext() && expected.next().toString() == it.toString() }
        return same && !expected.hasNext()
    }

    private fun readKey(database: SQLiteDatabase): SecretKey {
        val wrapped = database.rawQuery("SELECT wrapped FROM data_key", null).use { if (it.moveToFirst()) it.getString(0) else "" }
        return runCatching { SecretKeySpec(Base64.getDecoder().decode(AesGcmValueCodec.decrypt(wrapped, LocalDataEncryptionKey.key())), "AES") }
            .getOrElse { throw IllegalStateException("Lokale Daten konnten nicht entschlüsselt werden.", it) }
    }

    private fun oldItems(name: String): JSONArray {
        val value = try {
            preferences.getString(name)
        } catch (damaged: DamagedLocalDataException) {
            preferences.setAsideDamaged(name, damaged.storedValue)
            null
        } ?: return JSONArray()
        if (name != "business_profile") return JSONArray(value)
        return JSONArray(listOfNotNull(runCatching { JSONObject(value) }.getOrNull()))
    }

    /**
     * Leaves out `null` entries, which every reader skips. The decoders invent an id for items without one. It is
     * written down here, so that payments still find their item after the next start.
     */
    private fun items(name: String, array: JSONArray): List<JSONObject> = (0 until array.length()).filterNot(array::isNull).map { index ->
        array.getJSONObject(index).apply {
            if (name !in KEYS_WITHOUT_INVENTED_ID && !has("id")) put("id", UUID.nameUUIDFromBytes("$index$this".toByteArray()).toString())
        }
    }

    private fun putAll(database: SQLiteDatabase, name: String, array: JSONArray) {
        database.execSQL("DELETE FROM blocks WHERE list = ?", arrayOf(name))
        items(name, array).chunked(blockItems).forEachIndexed { position, items ->
            put(database, name, position.toLong(), JSONArray(items).toString().toByteArray())
        }
    }

    private fun put(database: SQLiteDatabase, name: String, position: Long, json: ByteArray) =
        database.execSQL("INSERT OR REPLACE INTO blocks (list, position, data) VALUES (?, ?, ?)", arrayOf<Any>(name, position, BlockCodec.encrypt(json, dataKey, "$name:$position")))

    /**
     * One block at a time, because a long list takes several times its size while it is parsed. An unreadable block is
     * set aside if [setAsideDamaged], so that the other blocks of its list stay usable. Otherwise reading fails.
     */
    private fun blocks(database: SQLiteDatabase, name: String, setAsideDamaged: Boolean): Sequence<Pair<Long, List<JSONObject>>> {
        val sizes = database.rawQuery("SELECT position, length(data) FROM blocks WHERE list = ? ORDER BY position", arrayOf(name)).use { rows ->
            List(rows.count) { rows.moveToNext(); rows.getLong(0) to rows.getInt(1) }
        }
        return sizes.asSequence().mapNotNull { (position, size) ->
            try {
                position to objects(BlockCodec.decrypt(data(database, name, position, size), dataKey, "$name:$position"))
            } catch (damaged: BadPaddingException) {
                if (!setAsideDamaged) throw IllegalStateException("Lokale Daten konnten nicht entschlüsselt werden.", damaged)
                setAside(database, name, position)
                null
            }
        }
    }

    /** Keeps the block unchanged under a list name of its own, where no save, restore or later damage replaces it. */
    private fun setAside(database: SQLiteDatabase, name: String, position: Long) = check(commit(database) {
        database.execSQL(
            "UPDATE blocks SET list = ? || (SELECT count(*) FROM blocks WHERE list LIKE '$DAMAGED_PREFIX%') WHERE list = ? AND position = ?",
            arrayOf<Any>("$DAMAGED_PREFIX$name:block", name, position)
        )
    }) { "Beschädigte lokale Daten konnten nicht gesichert werden." }

    /** A cursor cannot carry more than 2 MB per row, so larger blocks come in parts. */
    private fun data(database: SQLiteDatabase, name: String, position: Long, size: Int): ByteArray {
        val data = ByteArray(size)
        for (start in 0 until size step PART_BYTES) {
            database.rawQuery("SELECT substr(data, ?, $PART_BYTES) FROM blocks WHERE list = ? AND position = ?", arrayOf("${start + 1}", name, "$position")).use {
                it.moveToFirst()
                it.getBlob(0).copyInto(data, start)
            }
        }
        return data
    }

    private fun objects(json: ByteArray): List<JSONObject> = JSONArray(String(json)).let { array -> List(array.length(), array::getJSONObject) }

    companion object {
        private const val PART_BYTES = 1 shl 20
        private const val DAMAGED_PREFIX = "damaged:"
        private const val SPARE_BYTES = 1_000_000L
        private const val MOVE_FAILED = "Vorhandene lokale Daten konnten nicht sicher migriert werden."
        private val stores = HashMap<String, LocalStore>()

        /** Tests replace this to fill the disk. */
        var usableSpace: (File) -> Long = File::getUsableSpace

        /** What versions up to 0.88.0 kept in the preferences and this store takes over. */
        val OLD_KEYS = setOf(
            "invoices", "invoice_payments", "offers", "expenses", "expense_payments", "bank_transactions", "bank_accounts", "bank_securities",
            "customers", "products", "tax_deadlines", "recurring_invoices", "recurring_expenses", "projects", "time_entries", "business_profile"
        )
        private val KEYS_WITHOUT_INVENTED_ID = setOf("bank_transactions", "bank_accounts", "bank_securities", "business_profile")

        fun of(context: Context, preferences: SecureLocalPreferences): LocalStore = synchronized(stores) {
            val file = context.getDatabasePath("kontoklar_data.db")
            stores.getOrPut(file.path) { LocalStore(file, preferences) }
        }
    }
}

/** Items [from] until [to] of a list, stored together in one row. */
internal data class Block(val position: Long, val from: Int, val to: Int)

internal class BlockPlan(val blocks: List<Block>, val changed: List<Block>, val removed: List<Long>)

/**
 * Finds the blocks to write when [old], stored as [blocks], becomes [new]. The app adds at the front or at the end and
 * changes or removes in between, so blocks before and after a change keep their row even when their items move.
 */
internal fun <T> planBlocks(old: List<T>, blocks: List<Block>, new: List<T>, blockItems: Int): BlockPlan {
    val shift = new.size - old.size
    fun kept(block: Block, by: Int) = block.from + by >= 0 && block.to + by <= new.size &&
        old.subList(block.from, block.to) == new.subList(block.from + by, block.to + by)
    if (shift == 0) return BlockPlan(blocks, blocks.filterNot { kept(it, 0) }, emptyList())

    var head = blocks.takeWhile { kept(it, 0) }
    val headEnd = head.lastOrNull()?.to ?: 0
    var tail = blocks.drop(head.size).takeLastWhile { it.from + shift >= headEnd && kept(it, shift) }
    if (head.size + tail.size == blocks.size) {
        // Only additions between two blocks: fill up a neighbour instead of starting a tiny block each time.
        if (tail.isNotEmpty() && tail.first().run { to - from } + shift <= blockItems) tail = tail.drop(1)
        else if (head.isNotEmpty() && head.last().run { to - from } + shift <= blockItems) head = head.dropLast(1)
    }
    fun cuts(): List<Pair<Int, Int>> {
        val end = tail.firstOrNull()?.let { it.from + shift } ?: new.size
        return ((head.lastOrNull()?.to ?: 0) until end step blockItems).map { it to minOf(it + blockItems, end) }
    }
    // Between two kept blocks no position is free, so rewrite up to the end when the middle needs more rows.
    if (head.isNotEmpty() && cuts().size > blocks.size - head.size - tail.size) tail = emptyList()

    val cuts = cuts()
    val free = blocks.subList(head.size, blocks.size - tail.size).map(Block::position)
    val missing = cuts.size - free.size
    val positions = when {
        missing <= 0 -> free
        tail.isEmpty() -> free + (blocks.lastOrNull()?.position ?: -1L).let { last -> List(missing) { last + 1 + it } }
        else -> blocks.first().position.let { first -> List(missing) { first - missing + it } } + free
    }
    val changed = cuts.zip(positions) { (from, to), position -> Block(position, from, to) }
    return BlockPlan(head + changed + tail.map { Block(it.position, it.from + shift, it.to + shift) }, changed, free.drop(cuts.size))
}

/** AES-256-GCM in software. [place] is authenticated too, so a block is only readable where it was written. */
internal object BlockCodec {
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16

    fun encrypt(plain: ByteArray, key: SecretKey, place: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        return iv + cipher(Cipher.ENCRYPT_MODE, key, iv, place).doFinal(plain)
    }

    fun decrypt(data: ByteArray, key: SecretKey, place: String): ByteArray {
        if (data.size < IV_BYTES + TAG_BYTES) throw BadPaddingException()
        return cipher(Cipher.DECRYPT_MODE, key, data.copyOf(IV_BYTES), place).doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }

    private fun cipher(mode: Int, key: SecretKey, iv: ByteArray, place: String) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(TAG_BYTES * 8, iv))
        updateAAD(place.toByteArray())
    }
}

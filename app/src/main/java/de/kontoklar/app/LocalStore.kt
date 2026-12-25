package de.kontoklar.app

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executors

internal class StoredList<T>(val name: String, val decode: (JSONObject) -> T, val encode: (T) -> JSONObject) {
    fun with(values: List<T>) = ListChange(this, values.toList())
}

internal class ListChange<T>(val list: StoredList<T>, val values: List<T>) {
    fun json() = JSONArray(values.map(list.encode))
}

/**
 * The lists of [LocalData]. Each one is a JSON array in one encrypted text.
 *
 * A save only puts the new lists into memory. One thread writes them right after the tap, always all open lists in one
 * step, so no action reaches the disk in halves. Every read in the process sees the newest version. There is one store per file.
 */
internal class LocalStore private constructor(private val secure: SecureLocalPreferences) {
    /** What a later start will read. [unsaved] is set until that is on disk, afterwards [text] tells whether the disk still holds it. */
    private class Held<T>(val values: List<T>, val unsaved: ListChange<T>?, val text: String?)

    /** Also the lock for itself. Never wait for the disk while holding it. */
    private val lists = HashMap<String, Held<*>>()

    /** All open lists at the end of the last tap. Only such a state reaches the disk. */
    private var ready = emptyMap<String, Held<*>>()

    /** Counts everything that changes [lists], so that a slow read cannot bring back what was deleted meanwhile. */
    private var version = 0

    /** Held from before a list is encrypted until it is on disk. */
    private val writing = Any()

    /** The last write failed. The changes are in memory only and the next write takes them along. */
    var failed by mutableStateOf(false)

    fun <T> read(list: StoredList<T>): List<T> {
        val before = synchronized(lists) { version }
        val text = secure.preferences.getString(list.name, null)
        held(list)?.let { if (it.unsaved != null || it.text == text) return it.values }
        val array = stored(list.name)
        val values = (0 until array.length()).filterNot(array::isNull).map { list.decode(array.getJSONObject(it)) }
        synchronized(lists) {
            if (version == before && secure.preferences.getString(list.name, null) == text) lists[list.name] = Held(values, null, text)
        }
        return values
    }

    /** The items as they are stored, including fields this version does not know. A damaged list is set aside. */
    fun stored(name: String): JSONArray = try {
        val unsaved = synchronized(lists) { lists[name]?.unsaved }
        val text = if (unsaved != null) text(name, unsaved.json()) else secure.getString(name)
        when {
            text == null -> JSONArray()
            name == PROFILE -> JSONArray(listOfNotNull(runCatching { JSONObject(text) }.getOrNull()))
            else -> JSONArray(text)
        }
    } catch (damaged: DamagedLocalDataException) {
        // The writer must not put a new list there between the check and the removal.
        synchronized(writing) { secure.setAsideDamaged(name, damaged.storedValue) }
        stored(name)
    }

    /** Takes over all changes at once. Call [flush] where they have to be on disk before going on. */
    fun save(vararg changes: ListChange<*>) {
        val held = changes.associate { it.list.name to hold(it) }
        synchronized(lists) { lists += held; version++ }
        // Some taps save several times. Their handler finishes first, so that one write takes everything along.
        main.postAtFrontOfQueue {
            collect()
            writer.execute { write() }
        }
    }

    /** Writes everything that is open and waits for a running write. False if something is not on disk. */
    fun flush(): Boolean = synchronized(writing) {
        collect()
        write()
    }

    private fun collect() = synchronized(lists) { ready = lists.filterValues { it.unsaved != null } }

    private fun write(): Boolean = synchronized(writing) {
        // Without the lists that are on disk by now.
        val open = synchronized(lists) { ready.filterKeys { lists[it]?.unsaved != null } }
        // Whatever goes wrong, the user has to hear that the changes are not saved.
        val saved = open.isEmpty() || runCatching { secure.putStrings(open.mapValues { (name, it) -> text(name, it.unsaved!!.json()) }) }.getOrDefault(false)
        if (saved) synchronized(lists) {
            open.forEach { (name, it) -> if (lists[name] === it) lists[name] = Held(it.values, null, secure.preferences.getString(name, null)) }
            ready = ready.filter { (name, it) -> open[name] !== it }
        }
        failed = !saved
        saved
    }

    /** Replaces whole lists with items from a backup, all or none. They are on disk when this returns true. */
    fun replace(values: Map<String, JSONArray>): Boolean = synchronized(writing) {
        val saved = flush() && secure.putStrings(values.mapValues { (name, items) -> text(name, items) })
        if (saved) synchronized(lists) { lists -= values.keys; ready -= values.keys; version++ }
        saved
    }

    fun clear(): Boolean = synchronized(writing) {
        val cleared = secure.clear()
        if (cleared) {
            synchronized(lists) { lists.clear(); ready = emptyMap(); version++ }
            failed = false
        }
        cleared
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> held(list: StoredList<T>) = synchronized(lists) { lists[list.name] } as Held<T>?

    private fun <T> hold(change: ListChange<T>): Held<T> {
        val known = Collections.newSetFromMap(IdentityHashMap<T, Boolean>()).apply { addAll(held(change.list)?.values.orEmpty()) }
        // A blank customer id, for example, comes back as null. New and changed items have to go through that as well.
        val values = change.values.map { if (it in known) it else change.list.decode(JSONObject(String(change.list.encode(it).toString().toByteArray()))) }
        return Held(values, change, null)
    }

    /** The profile is the only list that is stored without its brackets. */
    private fun text(name: String, items: JSONArray) = if (name == PROFILE) items.getJSONObject(0).toString() else items.toString()

    companion object {
        private const val PROFILE = "business_profile"
        private val main = Handler(Looper.getMainLooper())

        /** Drawing the result of the tap must not hold up the write. On one core that took four times as long. */
        private val writer = Executors.newSingleThreadExecutor {
            Thread { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY); it.run() }
        }
        private val stores = HashMap<SharedPreferences, LocalStore>()

        fun of(secure: SecureLocalPreferences): LocalStore = synchronized(stores) { stores.getOrPut(secure.preferences) { LocalStore(secure) } }
    }
}

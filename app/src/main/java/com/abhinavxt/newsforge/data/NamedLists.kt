package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.lists.NamedListRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The reader's named lists of stocks, a line each. A change is in the preferences at once and goes to
 * the disk behind the caller, which is often the main thread; only [restore], which reports what it
 * added, waits for the disk. A line that does not read is kept.
 */
class NamedLists(
    private val prefs: SharedPreferences,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("named_lists", Context.MODE_PRIVATE))

    private var unread: List<String>
    private val state: MutableStateFlow<List<NamedList>>

    init {
        val read = prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() }.map { it to decode(it) }
        unread = read.filter { it.second == null }.map { it.first }
        state = MutableStateFlow(read.mapNotNull { it.second }.distinctBy { it.id })
    }

    val lists: StateFlow<List<NamedList>> = state.asStateFlow()

    /** The new list's id; null when the name is refused. */
    @Synchronized
    fun create(name: String): String? {
        if (NamedListRules.nameRefusal(name, state.value) != null) return null
        val list = NamedList(newId(), NamedListRules.cleanName(name))
        store(state.value + list)
        return list.id
    }

    @Synchronized
    fun rename(id: String, name: String): Boolean =
        NamedListRules.nameRefusal(name, state.value, id) == null && change(id) { it.copy(name = NamedListRules.cleanName(name)) }

    @Synchronized
    fun delete(id: String): Boolean {
        store(state.value.filterNot { it.id == id })
        return true
    }

    /** False also when the list is full. */
    @Synchronized
    fun add(id: String, symbol: String): Boolean {
        val key = NamedListRules.symbol(symbol)
        val list = state.value.firstOrNull { it.id == id } ?: return false
        if (key.isEmpty() || key !in list.symbols && NamedListRules.isFull(list)) return false
        return change(id) { if (key in it.symbols) it else it.copy(symbols = it.symbols + key) }
    }

    @Synchronized
    fun remove(id: String, symbol: String): Boolean = change(id) { it.copy(symbols = it.symbols - NamedListRules.symbol(symbol)) }

    fun export(): String = encodeAll(state.value)

    /** Adds the lists whose names this phone lacks; a list of the same name stays as it is. Returns how many were added. */
    @Synchronized
    fun restore(raw: String): Int {
        val lines = raw.lines().filter { it.isNotBlank() }.map { it to decode(it) }
        val before = state.value
        val ids = before.mapTo(HashSet()) { it.id }
        val added = lines.mapNotNull { it.second }
            .distinctBy { it.name.lowercase() }
            .filter { new -> before.none { NamedListRules.sameName(it.name, new.name) } }
            // A list renamed here since the backup keeps its id; the old one comes back beside it.
            .map { if (ids.add(it.id)) it else it.copy(id = newId()) }
        val odd = lines.filter { it.second == null && it.first !in unread }.map { it.first }.distinct()
        if (added.isEmpty() && odd.isEmpty()) return 0
        val kept = unread
        unread = unread + odd
        val written = prefs.getString(KEY, null)
        val next = before + added
        if (prefs.edit().putString(KEY, encodeAll(next)).commit()) {
            state.value = next
            return added.size
        }
        // The memory copy changes even when the disk does not.
        prefs.edit().putString(KEY, written).apply()
        unread = kept
        return 0
    }

    /** False when there is no such list. */
    private fun change(id: String, edit: (NamedList) -> NamedList): Boolean {
        if (state.value.none { it.id == id }) return false
        store(state.value.map { if (it.id == id) edit(it) else it })
        return true
    }

    private fun store(next: List<NamedList>) {
        prefs.edit().putString(KEY, encodeAll(next)).apply()
        state.value = next
    }

    private fun encodeAll(lists: List<NamedList>): String = (lists.map(::encode) + unread).joinToString("\n")

    private fun encode(list: NamedList): String =
        JSONObject().put("i", list.id).put("n", list.name).put("s", JSONArray(list.symbols)).toString()

    private fun decode(line: String): NamedList? = runCatching {
        val json = JSONObject(line)
        val symbols = json.getJSONArray("s")
        NamedList(
            json.getString("i"),
            NamedListRules.cleanName(json.getString("n")),
            (0 until symbols.length()).map { SymbolRenames.current(NamedListRules.symbol(symbols.getString(it))) }.filter { it.isNotEmpty() }.distinct().take(NamedListRules.MAX_STOCKS),
        ).takeIf { it.id.isNotEmpty() && it.name.isNotEmpty() }
    }.getOrNull()

    private companion object {
        const val KEY = "lists"
    }
}

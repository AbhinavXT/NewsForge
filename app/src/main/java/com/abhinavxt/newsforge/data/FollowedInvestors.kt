package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.Investor
import com.abhinavxt.newsforge.core.research.Shareholders
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Holders' names the reader follows beside the known investors. Every change is committed and answers
 * whether it was, and a line that does not read is kept.
 */
class FollowedInvestors(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("investors", Context.MODE_PRIVATE))

    private var unread: List<String>
    private val state: MutableStateFlow<List<String>>

    init {
        val read = prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() }.map { it to decode(it) }
        unread = read.filter { it.second == null }.map { it.first }
        state = MutableStateFlow(read.mapNotNull { it.second }.distinctBy(Shareholders::nameWords))
    }

    val names: StateFlow<List<String>> = state.asStateFlow()

    val investors: List<Investor> get() = state.value.map(::investor)

    /** False when it could not be written. A known investor's name, or one already followed, changes nothing. */
    @Synchronized
    fun follow(name: String): Boolean = if (isNew(name, state.value)) store(state.value + name.trim()) else true

    @Synchronized
    fun unfollow(name: String): Boolean {
        val words = Shareholders.nameWords(name)
        return store(state.value.filterNot { Shareholders.nameWords(it) == words })
    }

    fun export(): String = (state.value.map(::encode) + unread).joinToString("\n")

    /** Adds what is not followed here; the phone's spelling wins. Returns how many names were new. */
    @Synchronized
    fun restore(raw: String): Int {
        val lines = raw.lines().filter { it.isNotBlank() }.map { it to decode(it) }
        val before = state.value
        val added = lines.mapNotNull { it.second }.distinctBy(Shareholders::nameWords).filter { isNew(it, before) }
        val odd = lines.filter { it.second == null && it.first !in unread }.map { it.first }.distinct()
        if (added.isEmpty() && odd.isEmpty()) return 0
        val kept = unread
        unread = unread + odd
        if (store(before + added)) return added.size
        unread = kept
        return 0
    }

    private fun isNew(name: String, followed: List<String>): Boolean {
        val words = Shareholders.nameWords(name)
        return words.isNotEmpty() && followed.none { Shareholders.nameWords(it) == words } && Shareholders.KNOWN.none { it.owns(name) }
    }

    private fun store(next: List<String>): Boolean {
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, (next.map(::encode) + unread).joinToString("\n")).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        state.value = next
        return true
    }

    private fun encode(name: String): String = JSONObject().put("n", name).toString()

    private fun decode(line: String): String? =
        runCatching { JSONObject(line).getString("n").trim() }.getOrNull()?.takeIf { Shareholders.nameWords(it).isNotEmpty() }

    companion object {
        fun investor(name: String): Investor = Investor(name, listOf(name), exact = true)

        private const val KEY = "names"
    }
}

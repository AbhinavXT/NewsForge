package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanValues
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The reader's table over scan results (one for all scans) and the figures at the top of a stock (one choice
 * for all stocks). Stored as `name=value` lines: each change is committed, and a line or a column name this
 * version does not know is kept and not shown.
 */
class ColumnChoices(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("columns", Context.MODE_PRIVATE))

    /**
     * [columns] come after [ScanTable.FIXED]. [sort] is a column's word, [ScanTable.BY_SYMBOL], or null for the
     * scan's own order. [figures] is null until the reader chooses, and the screen then shows what it always has.
     */
    data class Choices(val columns: List<String>, val sort: String?, val ascending: Boolean, val table: Boolean, val figures: List<String>?)

    private val state = MutableStateFlow(read())
    val choices: StateFlow<Choices> = state.asStateFlow()

    @Synchronized
    fun setColumns(words: List<String>): Boolean = write(lines() + (COLUMNS to chosen(COLUMNS, words.filterNot { it in ScanTable.FIXED })))

    /** A null or empty [words] goes back to no choice. */
    @Synchronized
    fun setFigures(words: List<String>?): Boolean =
        write(if (words.isNullOrEmpty()) lines() - FIGURES else lines() + (FIGURES to chosen(FIGURES, words)))

    @Synchronized
    fun setSort(by: String?, ascending: Boolean): Boolean = write(lines() + (SORT to "${by.orEmpty()} ${if (ascending) ASC else DESC}"))

    @Synchronized
    fun setTable(table: Boolean): Boolean = write(lines() + (VIEW to if (table) TABLE else CARDS))

    fun export(): String = prefs.getString(KEY, null).orEmpty()

    /** Takes the settings [raw] has and this phone does not: the phone's own choice wins. Returns how many. */
    @Synchronized
    fun restore(raw: String): Int {
        val here = lines()
        val new = parse(raw).filterKeys { it !in here }
        return if (new.isNotEmpty() && write(here + new)) new.keys.count { it in NAMES } else 0
    }

    /** The known words chosen, at most [MAX]; unknown ones already stored stay after them. */
    private fun chosen(key: String, words: List<String>): String =
        (words.filter { ScanValues.of(it) != null }.distinct().take(MAX) + words(lines()[key]).filter { ScanValues.of(it) == null }).joinToString(",")

    private fun words(value: String?) = value.orEmpty().split(',').filter { it.isNotEmpty() }

    /** A line without "=" is kept under a name no setting has, its value null, and written back as it was. */
    private fun parse(raw: String): Map<String, String?> = raw.lines().filter { it.isNotBlank() }
        .associate { if ('=' in it) it.substringBefore('=') to it.substringAfter('=') else "\n$it" to null }

    private fun lines(): Map<String, String?> = parse(export())

    private fun write(next: Map<String, String?>): Boolean {
        val before = prefs.getString(KEY, null)
        val text = next.entries.joinToString("\n") { (k, v) -> if (v == null) k.removePrefix("\n") else "$k=$v" }
        if (!prefs.edit().putString(KEY, text).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        state.value = read()
        return true
    }

    private fun read(): Choices {
        val lines = lines()
        fun known(key: String) = lines[key]?.let { value -> words(value).filter { ScanValues.of(it) != null }.take(MAX) }
        val sort = lines[SORT].orEmpty().split(' ')
        return Choices(
            columns = known(COLUMNS) ?: DEFAULT_COLUMNS,
            sort = sort.first().takeIf { it == ScanTable.BY_SYMBOL || ScanValues.of(it) != null },
            ascending = sort.getOrNull(1) == ASC,
            table = lines[VIEW] == TABLE,
            figures = known(FIGURES)?.takeIf { it.isNotEmpty() },
        )
    }

    companion object {
        const val MAX = 8

        /** Price alone: company figures are known only for stocks whose page was opened. */
        val DEFAULT_COLUMNS = listOf("ret", "volratio", "rsi", "fromsma", "from52h")

        private const val KEY = "choices"
        private const val COLUMNS = "columns"
        private const val FIGURES = "figures"
        private const val SORT = "sort"
        private const val VIEW = "view"
        private val NAMES = setOf(COLUMNS, FIGURES, SORT, VIEW)
        private const val ASC = "asc"
        private const val DESC = "desc"
        private const val TABLE = "table"
        private const val CARDS = "cards"
    }
}

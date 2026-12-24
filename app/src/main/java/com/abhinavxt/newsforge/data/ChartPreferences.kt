package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.ta.ChartDrawing
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.ChartType
import com.abhinavxt.newsforge.core.ta.StudyInstance
import com.abhinavxt.newsforge.core.ta.Timeframe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The chart's indicators and starred favourites. One set for every stock, as a trading
 * terminal keeps it: a reader sets the chart up once, not per company.
 */
class ChartPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("chart", Context.MODE_PRIVATE)

    private val studiesState = MutableStateFlow(
        StudyInstance.decode(prefs.getString(KEY_STUDIES, null)) ?: ChartStudies.defaults,
    )
    private val favouritesState = MutableStateFlow(
        prefs.getStringSet(KEY_FAVOURITES, null)?.toSet() ?: ChartStudies.defaultFavourites,
    )

    val studies: StateFlow<List<StudyInstance>> = studiesState.asStateFlow()
    val favourites: StateFlow<Set<String>> = favouritesState.asStateFlow()

    /** The full-screen chart's bar size and look, kept from one stock to the next. */
    var timeframe: Timeframe
        get() = Timeframe.entries.firstOrNull { it.name == prefs.getString(KEY_TIMEFRAME, null) } ?: Timeframe.DAY
        set(value) = prefs.edit().putString(KEY_TIMEFRAME, value.name).apply()

    var chartType: ChartType
        get() = ChartType.entries.firstOrNull { it.name == prefs.getString(KEY_TYPE, null) } ?: ChartType.CANDLES
        set(value) = prefs.edit().putString(KEY_TYPE, value.name).apply()

    fun drawings(symbol: String): List<ChartDrawing> = ChartDrawing.decode(prefs.getString(KEY_DRAWINGS + symbol, null))

    fun saveDrawings(symbol: String, list: List<ChartDrawing>) =
        prefs.edit().putString(KEY_DRAWINGS + symbol, ChartDrawing.encode(list)).apply()

    /** Every stock's lines, one `SYMBOL=lines` row each, for the backup file. */
    fun exportDrawings(): String = prefs.all.entries
        .filter { it.key.startsWith(KEY_DRAWINGS) && (it.value as? String).orEmpty().isNotEmpty() }
        .joinToString("\n") { it.key.removePrefix(KEY_DRAWINGS) + "=" + it.value }

    /** Adds the lines not already here; returns how many. */
    fun restoreDrawings(raw: String): Int = raw.lines().sumOf { row ->
        val symbol = row.substringBefore('=', "").trim()
        if (symbol.isEmpty()) return@sumOf 0
        val held = drawings(symbol)
        val fresh = ChartDrawing.decode(row.substringAfter('=')).filter { it !in held }
        if (fresh.isNotEmpty()) saveDrawings(symbol, held + fresh)
        fresh.size
    }

    @Synchronized
    fun add(id: String) {
        val def = ChartStudies.byId(id) ?: return
        val key = (studiesState.value.maxOfOrNull { it.key } ?: 0L) + 1
        // Volume belongs in one place only; a second copy would draw over the first.
        if (id == "volume" && studiesState.value.any { it.id == id }) return
        save(studiesState.value + StudyInstance(key, id, def.defaults()))
    }

    @Synchronized
    fun remove(key: Long) = save(studiesState.value.filterNot { it.key == key })

    @Synchronized
    fun update(key: Long, params: List<Double>) =
        save(studiesState.value.map { if (it.key == key) it.copy(params = params) else it })

    @Synchronized
    fun reset() = save(ChartStudies.defaults)

    @Synchronized
    fun toggleFavourite(id: String) {
        val next = favouritesState.value.let { if (id in it) it - id else it + id }
        favouritesState.value = next
        prefs.edit().putStringSet(KEY_FAVOURITES, next).apply()
    }

    private fun save(list: List<StudyInstance>) {
        studiesState.value = list
        prefs.edit().putString(KEY_STUDIES, StudyInstance.encode(list)).apply()
    }

    private companion object {
        const val KEY_STUDIES = "studies"
        const val KEY_FAVOURITES = "favourites"
        const val KEY_TIMEFRAME = "timeframe"
        const val KEY_TYPE = "type"
        const val KEY_DRAWINGS = "drawings:"
    }
}

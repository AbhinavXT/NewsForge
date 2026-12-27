package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.Holdings
import com.abhinavxt.newsforge.core.research.ResearchNotes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Positions typed in by the reader, on SharedPreferences behind a flow. */
class HoldingsRepository(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("holdings", Context.MODE_PRIVATE))

    private val state = MutableStateFlow(Holdings.decode(prefs.getString(KEY, null)))
    val holdings: StateFlow<List<Holding>> = state.asStateFlow()

    @Synchronized
    fun upsert(h: Holding) = write(Holdings.upsert(state.value, h))

    /** As [upsert], on disk before it returns; false, with nothing changed, when it could not be. */
    @Synchronized
    fun upsertNow(h: Holding): Boolean {
        val list = Holdings.upsert(state.value, h)
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, Holdings.encode(list)).commit()) {
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        state.value = list
        return true
    }

    @Synchronized
    fun add(h: Holding) = write(Holdings.add(state.value, h))

    @Synchronized
    fun bringBack(removed: Holding) = write(Holdings.bringBack(state.value, removed))

    @Synchronized
    fun remove(symbol: String) = write(state.value.filterNot { it.symbol.equals(symbol, ignoreCase = true) })

    fun export(): String = Holdings.encode(state.value)

    /** Stocks held here whose reason in [raw] a restore leaves out, because this phone has another. */
    fun wordsNotTaken(raw: String): List<String> {
        val here = state.value.associateBy { it.symbol }
        return Holdings.decode(raw).filter { file ->
            val h = here[file.symbol] ?: return@filter false
            ResearchNotes.differs(h.thesis, file.thesis) || ResearchNotes.differs(h.exitIf, file.exitIf)
        }.map { it.symbol }
    }

    /** Adds holdings not already here; one typed in on this phone wins over the file's, whose reasons fill its empty ones. */
    @Synchronized
    fun restore(raw: String): Int {
        val file = Holdings.decode(raw)
        val byName = file.associateBy { it.symbol }
        val kept = state.value.map { h ->
            val other = byName[h.symbol] ?: return@map h
            h.copy(thesis = h.thesis.ifBlank { other.thesis }, exitIf = h.exitIf.ifBlank { other.exitIf })
        }
        val filled = kept.indices.count { kept[it] != state.value[it] }
        val fresh = file.filter { it.symbol !in symbols() }
        if (filled + fresh.size > 0) write(kept + fresh)
        return filled + fresh.size
    }

    fun symbols(): Set<String> = state.value.map { it.symbol }.toSet()

    @Synchronized
    private fun write(list: List<Holding>) {
        prefs.edit().putString(KEY, Holdings.encode(list)).apply()
        state.value = list
    }

    private companion object {
        const val KEY = "holdings"
    }
}

package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.Holdings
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

    fun remove(symbol: String) = write(state.value.filterNot { it.symbol.equals(symbol, ignoreCase = true) })

    fun export(): String = Holdings.encode(state.value)

    /** Adds holdings not already here; one typed in on this phone wins over the file's. */
    fun restore(raw: String): Int {
        val fresh = Holdings.decode(raw).filter { it.symbol !in symbols() }
        if (fresh.isNotEmpty()) write(state.value + fresh)
        return fresh.size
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

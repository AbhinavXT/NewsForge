package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.Holdings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Positions typed in by the reader, on SharedPreferences behind a flow. */
class HoldingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("holdings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Holdings.decode(prefs.getString(KEY, null)))
    val holdings: StateFlow<List<Holding>> = state.asStateFlow()

    fun upsert(h: Holding) = write(Holdings.upsert(state.value, h))

    fun remove(symbol: String) = write(state.value.filterNot { it.symbol.equals(symbol, ignoreCase = true) })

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

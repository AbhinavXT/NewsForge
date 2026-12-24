package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.portfolio.Portfolio
import com.abhinavxt.newsforge.core.portfolio.Trade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Trades imported from a broker's tradebook, merged so a second import adds only what is new. */
class PortfolioRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("portfolio", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(Portfolio.decode(prefs.getString(KEY, null)))
    val trades: StateFlow<List<Trade>> = state.asStateFlow()

    /** Adds the file's trades; returns how many were new. */
    @Synchronized
    fun import(csv: String): Int = merge(Portfolio.parseTradebook(csv))

    fun export(): String = Portfolio.encode(state.value)

    @Synchronized
    fun restore(raw: String): Int = merge(Portfolio.decode(raw))

    private fun merge(incoming: List<Trade>): Int {
        if (incoming.isEmpty()) return 0
        // Identical fills on one day are real (one order filled in parts), so merge by count:
        // a re-import of the same file adds nothing, an overlapping one adds only the new days.
        val have = state.value.groupingBy { it }.eachCount()
        val got = incoming.groupingBy { it }.eachCount()
        val next = (have.keys + got.keys).flatMap { t -> List(maxOf(have[t] ?: 0, got[t] ?: 0)) { t } }.sortedBy { it.date }
        val added = next.size - state.value.size
        write(next)
        return added
    }

    @Synchronized
    fun clear() = write(emptyList())

    private fun write(trades: List<Trade>) {
        prefs.edit().putString(KEY, Portfolio.encode(trades)).apply()
        state.value = trades
    }

    private companion object {
        const val KEY = "trades"
    }
}

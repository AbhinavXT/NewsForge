package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The paper book on SharedPreferences: starting cash and every trade. */
class PaperRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("paper", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(PaperBook.decode(prefs.getString(KEY, null)))

    /** Starting cash and the trades. */
    val book: StateFlow<Pair<Double, List<PaperTrade>>> = state.asStateFlow()

    fun openSymbols(): Set<String> = state.value.second.filter { it.open }.map { it.symbol }.toSet()

    @Synchronized
    fun open(trade: PaperTrade) = write(state.value.first, state.value.second + trade)

    @Synchronized
    fun close(id: Long, price: Double, atMillis: Long, reason: String = "Closed") = write(
        state.value.first,
        state.value.second.map { if (it.id == id && it.open) it.copy(exit = price, closedAtMillis = atMillis, exitReason = reason) else it },
    )

    /** Applies automatic exits; returns the ones that were still open here, so each rings once. */
    @Synchronized
    fun applyExits(exits: List<PaperTrade>): List<PaperTrade> {
        val stillOpen = state.value.second.filter { it.open }.map { it.id }.toSet()
        val fresh = exits.filter { it.id in stillOpen }
        if (fresh.isEmpty()) return emptyList()
        val byId = fresh.associateBy { it.id }
        write(state.value.first, state.value.second.map { byId[it.id] ?: it })
        return fresh
    }

    @Synchronized
    fun delete(id: Long) = write(state.value.first, state.value.second.filterNot { it.id == id })

    @Synchronized
    fun reset(startCash: Double) = write(startCash, emptyList())

    @Synchronized
    private fun write(cash: Double, trades: List<PaperTrade>) {
        prefs.edit().putString(KEY, PaperBook.encode(cash, trades)).apply()
        state.value = cash to trades
    }

    private companion object {
        const val KEY = "book"
    }
}

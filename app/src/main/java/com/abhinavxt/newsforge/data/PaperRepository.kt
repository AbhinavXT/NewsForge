package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.plan.putBack
import android.content.Context
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.strategy.Flip
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

/** The paper book on SharedPreferences: starting cash and every trade. */
class PaperRepository(context: Context, name: String = "paper") {
    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val state = MutableStateFlow(PaperBook.decode(prefs.getString(KEY, null)))

    /** Starting cash and the trades. */
    val book: StateFlow<Pair<Double, List<PaperTrade>>> = state.asStateFlow()

    fun openSymbols(): Set<String> = state.value.second.filter { it.open }.map { it.symbol }.toSet()

    @Synchronized
    fun open(trade: PaperTrade) = write(state.value.first, state.value.second + trade)

    @Synchronized
    fun close(id: Long, shares: Int, price: Double, atMillis: Long, tradeToTrade: Set<String>) =
        write(state.value.first, PaperBook.close(state.value.second, id, shares, price, atMillis, tradeToTrade))

    @Synchronized
    fun update(id: Long, change: (PaperTrade) -> PaperTrade) = write(state.value.first, state.value.second.map { if (it.id == id) change(it) else it })

    /** Turns a strategy's changes of mind into orders for the next open. */
    @Synchronized
    fun applyFlips(flips: List<Flip>, nowMillis: Long) = write(state.value.first, StrategyTrades.apply(state.value.second, state.value.first, flips, nowMillis))

    /** Carries the book to the latest quotes; returns the trades that filled or closed, so each rings once. */
    @Synchronized
    fun advance(
        quotes: Map<String, DeskPayload>, nowMillis: Long, shares: Map<String, List<Pair<LocalDate, Double>>>, unasked: Set<String>,
        tradeToTrade: Set<String>,
    ): List<PaperTrade> {
        val before = state.value.second
        val after = PaperBook.advance(before, quotes, nowMillis, shares = shares, cash = state.value.first, unasked = unasked, tradeToTrade = tradeToTrade)
        if (after == before) return emptyList()
        write(state.value.first, after)
        return before.zip(after).filter { (old, new) -> old.pending != new.pending || old.open != new.open }.map { it.second }
    }

    @Synchronized
    fun delete(id: Long) = write(state.value.first, state.value.second.filterNot { it.id == id })

    @Synchronized
    fun putBack(trade: PaperTrade, index: Int) = write(state.value.first, state.value.second.putBack(index, trade) { it.id == trade.id })

    @Synchronized
    fun reset(startCash: Double) = write(startCash, emptyList())

    fun export(): String = PaperBook.encode(state.value.first, state.value.second)

    /** Adds trades this book does not have; returns how many. The cash comes along only into an empty book. */
    @Synchronized
    fun restore(raw: String): Int {
        val (cash, trades) = PaperBook.decode(raw)
        val have = state.value.second.map { it.id }.toSet()
        val fresh = trades.filter { it.id !in have }
        if (fresh.isNotEmpty()) write(if (have.isEmpty()) cash else state.value.first, (state.value.second + fresh).sortedBy { it.openedAtMillis })
        return fresh.size
    }

    @Synchronized
    private fun write(cash: Double, trades: List<PaperTrade>) {
        prefs.edit().putString(KEY, PaperBook.encode(cash, trades)).apply()
        state.value = cash to trades
    }

    private companion object {
        const val KEY = "book"
    }
}

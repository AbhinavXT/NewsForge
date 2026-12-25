package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock

/**
 * A stretch of a stock's past, dealt one day at a time and traded without seeing what comes next.
 *
 * The paper book does the trading, so fills, slippage and charges are the same ones.
 *
 * @param at index of the last bar shown. An order goes in after that day's close and fills at the next open.
 */
data class Replay(val symbol: String, val bars: List<Candle>, val start: Int, val at: Int, val trades: List<PaperTrade> = emptyList()) {
    val shown: List<Candle> get() = bars.subList(0, at + 1)
    val done: Boolean get() = at >= minOf(bars.lastIndex, start + LENGTH)
    val position: PaperTrade? get() = trades.firstOrNull { it.open }
    val last: Double get() = bars[at].close

    fun stats(): PaperStats = PaperBook.stats(CASH, trades, mapOf(symbol to last))

    /** What buying on the first day and doing nothing would have made, in per cent. */
    val holdPercent: Double get() = (last / bars[start].close - 1) * 100

    /** Buys, or sells short, with what is in the book; [stopPercent] away from the last close. */
    fun enter(long: Boolean, stopPercent: Double?): Replay {
        if (done || position != null) return this
        val shares = (stats().cash * 0.95 / last).toInt()
        if (shares < 1) return this
        val stop = stopPercent?.let { last * (1 + (if (long) -it else it) / 100) }
        return copy(trades = trades + PaperTrade(trades.size + 1L, symbol, long, shares, last, stop, null, closeOf(bars[at]), pending = true))
    }

    /** Out at the last close shown; an order still waiting is simply dropped. */
    fun exit(): Replay {
        val open = position ?: return this
        return copy(trades = if (open.pending) trades - open else PaperBook.close(trades, open.id, open.quantity, last, closeOf(bars[at])))
    }

    fun next(): Replay {
        if (done) return this
        val bar = bars[at + 1]
        val stamp = closeOf(bar)
        val quotes = mapOf(symbol to DeskPayload(symbol = symbol, kind = DeskPayload.KIND_QUOTE, timestampMillis = stamp, ltp = bar.close, dayOpen = bar.open, dayHigh = bar.high, dayLow = bar.low))
        val waiting = position?.takeIf { it.pending }
        // Its bars are already adjusted for splits and bonuses.
        val none = mapOf(symbol to emptyList<Pair<java.time.LocalDate, Double>>())
        var after = PaperBook.advance(trades, quotes, stamp, shares = none, cash = CASH, dayOrders = false)
        if (waiting != null) {
            // Filled at the open, so all of this day's range came after it: check the stop against it too.
            after = PaperBook.advance(after.map { if (it.id == waiting.id) it.copy(openedAtMillis = waiting.openedAtMillis) else it }, quotes, stamp, shares = none, cash = CASH, dayOrders = false)
                .map { if (it.id == waiting.id) it.copy(openedAtMillis = bar.openTimeMillis) else it }
        }
        val moved = copy(at = at + 1, trades = after)
        return if (moved.done) moved.exit() else moved
    }

    companion object {
        const val CASH = PaperBook.DEFAULT_CASH

        /** About three months of sessions, after enough history to judge a trend by. */
        const val LENGTH = 60
        const val HISTORY = 120

        /** Starts somewhere in the past chosen by [pick], given how many starts there are. Null when there is too little history. */
        fun deal(symbol: String, bars: List<Candle>, pick: (Int) -> Int): Replay? {
            val starts = bars.size - HISTORY - LENGTH
            if (starts < 1) return null
            val start = HISTORY + pick(starts)
            return Replay(symbol, bars, start, start)
        }

        private fun closeOf(bar: Candle): Long {
            val day = java.time.Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
            return day.atTime(MarketClock.CLOSE_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        }
    }
}

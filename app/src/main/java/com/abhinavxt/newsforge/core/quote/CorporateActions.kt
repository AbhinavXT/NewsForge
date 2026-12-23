package com.abhinavxt.newsforge.core.quote

/**
 * Back-adjusts daily bars for splits, bonuses and demergers.
 *
 * NSE's history is as traded: a 1:2 split shows as the price halving overnight, which a
 * 52-week high, a six-month return or a backtest would read as a crash. Indian price
 * bands cap a session's move at 20 %, so an overnight gap of [MIN_GAP] or more (the last
 * close over the next open) can only be a corporate action. Everything before it is
 * divided by the gap, and its volume multiplied, the way an adjusted series reads.
 */
object CorporateActions {

    /** Last close over next open at which a gap is taken as an action, not a move. */
    const val MIN_GAP = 1.45

    fun adjust(bars: List<Candle>): List<Candle> {
        if (bars.size < 2) return bars
        val sorted = bars.sortedBy { it.openTimeMillis }
        val factors = DoubleArray(sorted.size) { 1.0 }
        var factor = 1.0
        for (i in sorted.lastIndex downTo 1) {
            factors[i] = factor
            val prev = sorted[i - 1].close
            val open = sorted[i].open.takeIf { it > 0 } ?: sorted[i].close
            if (prev > 0 && open > 0 && prev / open >= MIN_GAP) factor *= open / prev
        }
        factors[0] = factor
        if (factors.all { it == 1.0 }) return sorted
        return sorted.mapIndexed { i, c ->
            val f = factors[i]
            if (f == 1.0) c else c.copy(open = c.open * f, high = c.high * f, low = c.low * f, close = c.close * f, volume = c.volume / f)
        }
    }
}

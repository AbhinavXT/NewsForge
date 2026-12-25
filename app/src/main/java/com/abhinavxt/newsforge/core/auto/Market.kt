package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate

/** Bars by date, and what each rule said at each close, worked out once per rule and stock. */
class Market(series: Map<String, List<Candle>>) {
    private class Stock(val bars: List<Candle>, val days: LongArray) {
        val signals = HashMap<String, BooleanArray>()
        fun at(day: Long): Int = days.binarySearch(day)
    }

    private val stocks: Map<String, Stock> = series.mapValues { (_, raw) ->
        val byDay = raw.sortedBy { it.openTimeMillis }.associateBy { ScanDigest.dayOf(it.openTimeMillis) }
        Stock(byDay.values.toList(), byDay.keys.toLongArray())
    }

    /** Epoch days, oldest first: trading days on which at least half the stocks have a bar. */
    val sessions: List<Long> = stocks.values.flatMap { it.days.asList() }.groupingBy { it }.eachCount()
        .filter { (day, n) -> n * 2 >= stocks.size && MarketClock.isTradingDay(LocalDate.ofEpochDay(day)) }
        .keys.sorted()

    fun isSession(day: Long): Boolean = sessions.binarySearch(day) >= 0

    /** Sessions after [after] up to and including [through]. */
    fun sessionsSince(after: Long, through: Long): Int = (upTo(through) - upTo(after)).coerceAtLeast(0)

    private fun upTo(day: Long): Int = sessions.binarySearch(day).let { if (it >= 0) it + 1 else -it - 1 }

    fun bar(symbol: String, day: Long): Candle? = stocks[symbol]?.let { s -> s.at(day).let { if (it >= 0) s.bars[it] else null } }

    /** Average close times volume over the stock's last 20 bars up to and including [day]. */
    fun tradedValue(symbol: String, day: Long): Double {
        val s = stocks[symbol] ?: return 0.0
        val end = s.at(day).let { if (it >= 0) it + 1 else -it - 1 }
        val last = s.bars.subList(maxOf(0, end - 20), end)
        return if (last.isEmpty()) 0.0 else last.sumOf { it.close * it.volume } / last.size
    }

    /** Whether [rule] wants the stock at [day]'s close; null without a bar that day or enough history before it. */
    fun holds(rule: Watched, symbol: String, day: Long): Boolean? {
        val s = stocks[symbol] ?: return null
        val i = s.at(day)
        if (i < MIN_BARS - 1) return null
        return signals(s, rule)[i]
    }

    /** True when [rule] turned to in at [day]'s close, false to out, null when it did not change. */
    fun turned(rule: Watched, symbol: String, day: Long): Boolean? {
        val now = holds(rule, symbol, day) ?: return null
        val s = stocks.getValue(symbol)
        return if (signals(s, rule)[s.at(day) - 1] == now) null else now
    }

    // Every rule is causal, so running it once over all the bars gives each day what that day knew.
    private fun signals(s: Stock, rule: Watched): BooleanArray = s.signals.getOrPut(rule.key) { rule.strategy.positions(s.bars, rule.params) }

    private companion object {
        /** As [com.abhinavxt.newsforge.core.strategy.Flip] asks before it reads a rule. */
        const val MIN_BARS = 60
    }
}

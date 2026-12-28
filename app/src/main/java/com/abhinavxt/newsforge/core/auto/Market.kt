package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * Bars by date, and what each rule said at each close, worked out once per rule and stock.
 * Safe to share between threads.
 */
class Market(
    series: Map<String, List<Candle>>,
    /** Held stocks that trade, but whose latest bars cannot be read yet: they have not stopped trading. */
    val withheld: Set<String> = emptySet(),
    /** By stock, ex-dates that still show in its bars as a fall. */
    private val skewed: Map<String, List<Long>> = emptyMap(),
    /** Stocks known to be in BE now, taken to have been so in every session read. */
    val tradeToTrade: Set<String> = emptySet(),
) {
    private class Stock(val bars: List<Candle>, val days: LongArray) {
        val signals = ConcurrentHashMap<String, BooleanArray>()
        fun at(day: Long): Int = days.binarySearch(day)
    }

    private val stocks: Map<String, Stock> = series.mapValues { (_, raw) ->
        val byDay = raw.sortedBy { it.openTimeMillis }.associateBy { ScanDigest.dayOf(it.openTimeMillis) }
        Stock(byDay.values.toList(), byDay.keys.toLongArray())
    }

    val symbols: List<String> = stocks.keys.sorted()

    /** The stock's bars, oldest first and one a day, as every rule here reads them. */
    fun bars(symbol: String): List<Candle> = stocks[symbol]?.bars.orEmpty()

    /** Epoch days, oldest first: trading days on which at least half the stocks have a bar. */
    val sessions: List<Long> = stocks.values.flatMap { it.days.asList() }.groupingBy { it }.eachCount()
        .filter { (day, n) -> n * 2 >= stocks.size && MarketClock.isTradingDay(LocalDate.ofEpochDay(day)) }
        .keys.sorted()

    fun isSession(day: Long): Boolean = sessions.binarySearch(day) >= 0

    /** Sessions after [after] up to and including [through]. */
    fun sessionsSince(after: Long, through: Long): Int = (upTo(through) - upTo(after)).coerceAtLeast(0)

    private fun upTo(day: Long): Int = sessions.binarySearch(day).let { if (it >= 0) it + 1 else -it - 1 }

    fun bar(symbol: String, day: Long): Candle? = stocks[symbol]?.let { s -> s.at(day).let { if (it >= 0) s.bars[it] else null } }

    /** Whether an ex-date in the year up to [day] shows in the stock's bars as a fall that never was. */
    fun skewed(symbol: String, day: Long): Boolean = skewed[symbol].orEmpty().any { it in day - 365..day }

    /** The session of the stock's latest bar up to and including [day]. */
    fun lastBarDay(symbol: String, day: Long): Long? {
        val s = stocks[symbol] ?: return null
        return s.days.getOrNull(s.at(day).let { if (it >= 0) it else -it - 2 })
    }

    /** Average close times volume over the stock's last 20 bars up to and including [day]. */
    fun tradedValue(symbol: String, day: Long): Double {
        val s = stocks[symbol] ?: return 0.0
        val end = s.at(day).let { if (it >= 0) it + 1 else -it - 1 }
        val last = s.bars.subList(maxOf(0, end - 20), end)
        return if (last.isEmpty()) 0.0 else last.sumOf { it.close * it.volume } / last.size
    }

    /** Whether [rule] wants the stock at [day]'s close; null, meaning unknown, without a bar that day or before the rule is warm. */
    fun holds(rule: Watched, symbol: String, day: Long): Boolean? {
        val s = stocks[symbol] ?: return null
        val i = s.at(day)
        if (i < warmBars(rule) - 1) return null
        return signals(s, rule)[i]
    }

    /** True when [rule] turned to in at [day]'s close, false to out, null when it did not change. */
    fun turned(rule: Watched, symbol: String, day: Long): Boolean? {
        val now = holds(rule, symbol, day) ?: return null
        val s = stocks.getValue(symbol)
        // A rule first answering "in" has not turned: the day before is unknown, not "out".
        val before = holds(rule, symbol, s.days.getOrNull(s.at(day) - 1) ?: return null) ?: return null
        return if (before == now) null else now
    }

    /**
     * Whether these bars show [rule] in at any close from the one before [since] to [day]. A rule
     * that remembers its entry reads "out" once the bar it entered on has left the history.
     */
    fun wasIn(rule: Watched, symbol: String, since: Long, day: Long): Boolean {
        val s = stocks[symbol] ?: return false
        val first = s.at(since).let { if (it >= 0) it else -it - 1 } - 1
        val last = s.at(day).let { if (it >= 0) it else -it - 2 }
        val from = maxOf(first, warmBars(rule) - 1)
        return from <= last && signals(s, rule).let { said -> (from..last).any { said[it] } }
    }

    // Every rule is causal, so running it once over all the bars gives each day what that day knew.
    private fun signals(s: Stock, rule: Watched): BooleanArray = s.signals.computeIfAbsent(rule.key) { rule.strategy.positions(s.bars, rule.params) }

    internal companion object {
        /** As [com.abhinavxt.newsforge.core.strategy.Flip] asks before it reads a rule. */
        private const val MIN_BARS = 60

        /** Bars [rule] needs before its averages and look-backs are all defined, and never under [MIN_BARS]. */
        fun warmBars(rule: Watched): Int {
            val p = rule.params.map { it.toInt() }
            val needs = when (rule.strategy) {
                Strategy.SMA_CROSS, Strategy.EMA_CROSS, Strategy.MACD_ZERO -> p[1]
                Strategy.PRICE_SMA, Strategy.SUPERTREND, Strategy.BOLLINGER_REVERT, Strategy.CCI_REVERT -> p[0]
                Strategy.MOMENTUM, Strategy.RSI_REVERT -> p[0] + 1
                Strategy.MACD_CROSS -> p[1] + p[2] - 1
                Strategy.ST_ADX -> maxOf(p[0], 2 * p[2])
                Strategy.PULLBACK -> maxOf(p[0], p[1] + 1)
                Strategy.STOCH_REVERT -> p[0] + p[1] - 1
                Strategy.DONCHIAN -> maxOf(p[0], p[1]) + 1
                Strategy.KELTNER -> maxOf(p[0], p[2])
                Strategy.SQUEEZE -> p[0] + p[2] - 1
                Strategy.VOLUME_BREAKOUT -> maxOf(p[0], p[1], p[3]) + 1
            }
            return maxOf(MIN_BARS, needs)
        }
    }
}

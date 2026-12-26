package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.StrengthBacktest
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.sqrt

/** Mean delivery per cent, and the newest session in the mean's window. */
data class Delivery(val percent: Double, val upTo: LocalDate)

/** Price values a scan can ask for. Null is unknown. Bars are daily, oldest first. */
object PriceMeasures {

    private const val YEAR = 252.0

    /** Share of the [n] pairs beta needs, so a long suspension or a short history is not passed off as a figure. */
    private const val PAIRS = 0.9

    /**
     * The mean daily delivery per cent over the [n] trading sessions ending at the newest of [published].
     * A session with no file makes it unknown. A session the stock is absent from is left out of the mean
     * only when [bars] reach both sides of it and show no volume; otherwise it makes it unknown.
     * A stock that traded on fewer than half of the sessions is unknown.
     *
     * @param days this stock's rows from the published files.
     * @param published the dates a file was read for.
     * @param closed days with no file that turned out not to be sessions, a holiday the app's list lacks.
     */
    fun delivery(days: List<DeliveryDay>, published: Set<LocalDate>, bars: List<Candle>, n: Int, closed: Set<LocalDate> = emptySet()): Delivery? {
        val upTo = published.maxOrNull() ?: return null
        if (n < 1 || n > published.size) return null
        val window = window(upTo, n, closed)
        val rows = days.associateBy { it.day }
        val volumes = RelativeStrength.closes(bars.map { it.openTimeMillis to it.volume })
        val first = volumes.keys.minOrNull()
        val last = volumes.keys.maxOrNull()
        val percents = ArrayList<Double>(n)
        for (day in window) {
            if (day !in published) return null
            val row = rows[day]
            if (row != null) {
                percents += row.percent.takeIf { it.isFinite() } ?: return null
            } else if (first == null || day < first || day > last!! || (volumes[day] ?: 0.0) > 0) {
                return null
            }
        }
        // [upTo] may be a special Saturday session, which the window leaves out.
        return if (percents.size * 2 < n) null else Delivery(percents.average(), window.first())
    }

    /** Whether there is a file for each of the [n] sessions ending at the newest of [published]. */
    fun complete(published: Set<LocalDate>, n: Int, closed: Set<LocalDate> = emptySet()): Boolean =
        published.maxOrNull()?.let { upTo -> n <= published.size && window(upTo, n, closed).all(published::contains) } == true

    private fun window(upTo: LocalDate, n: Int, closed: Set<LocalDate>) =
        generateSequence(upTo) { it.minusDays(1) }.filter { MarketClock.isTradingDay(it) && it !in closed }.take(n).toList()

    /** One day's traded value in crore rupees: (high + low + close) / 3 × volume / 10^7. No volume or a price not above zero is unknown. */
    fun turnover(bar: Candle): Double? = (bar.typicalPrice * bar.volume / 1e7)
        .takeIf { minOf(bar.high, bar.low, bar.close) > 0 && it.isFinite() && it > 0 }

    /**
     * Yearly volatility in per cent: s × √252 × 100, where s is the sample standard deviation (divisor n − 1)
     * of the [n] daily changes close / previous close − 1 between the stock's last n + 1 bars. A change
     * across days the stock did not trade counts as one.
     *
     * @param breaks ex-dates still showing in the bars; one inside the window makes it unknown.
     */
    fun volatility(bars: List<Candle>, n: Int, breaks: Set<LocalDate> = emptySet()): Double? =
        volatility(bars, RelativeStrength.days(bars.map { it.openTimeMillis }), bars.lastIndex, n, breaks)

    /** [volatility] as it stood on bar [end], with each bar's date already worked out. */
    fun volatility(bars: List<Candle>, days: List<LocalDate>, end: Int, n: Int, breaks: Set<LocalDate> = emptySet()): Double? {
        if (n < 2 || end < n) return null
        // Newest first; a date's last bar is its close.
        val closes = ArrayList<Double>(n + 1)
        var i = end
        var first = end
        while (i >= 0 && closes.size <= n) {
            if (i == end || days[i] != days[i + 1]) {
                closes += bars[i].close
                first = i
            }
            i--
        }
        if (closes.size <= n) return null
        val moves = changes(closes.asReversed()) ?: return null
        if (broken(breaks, days[first], days[end])) return null
        return (StrengthBacktest.stdev(moves) * sqrt(YEAR) * 100).takeIf { it.isFinite() }
    }

    /**
     * Beta against the Nifty: covariance of the two daily changes over the variance of the index's.
     * The window is the index's last [n] + 1 dates. A date either side lacks is dropped from both, so the
     * next change spans the same days for each. Fewer than 90% of n pairs, or an index that did not move,
     * is unknown.
     *
     * @param nifty index closes by date.
     * @param breaks ex-dates still showing in the bars; one inside the window makes it unknown.
     */
    fun beta(bars: List<Candle>, nifty: Map<LocalDate, Double>, n: Int, breaks: Set<LocalDate> = emptySet()): Double? {
        if (n < 2 || nifty.size <= n) return null
        val stock = closes(bars)
        val dates = nifty.keys.sorted().takeLast(n + 1).filter { it in stock }
        if (dates.size - 1 < maxOf(2, ceil(n * PAIRS).toInt())) return null
        if (broken(breaks, dates.first(), dates.last())) return null
        val y = changes(dates.map { stock.getValue(it) }) ?: return null
        val x = changes(dates.map { nifty.getValue(it) }) ?: return null
        val mx = x.average()
        val my = y.average()
        val spread = x.sumOf { (it - mx) * (it - mx) }
        // Rounding leaves a trace of spread on an index that rose by the same per cent every day.
        if (!(spread > 1e-20)) return null
        return (x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / spread).takeIf { it.isFinite() }
    }

    private fun closes(bars: List<Candle>) = RelativeStrength.closes(bars.map { it.openTimeMillis to it.close })

    /** Null when any price is not a positive number. */
    private fun changes(prices: List<Double>): List<Double>? =
        if (prices.any { !(it > 0 && it.isFinite()) }) null else prices.zipWithNext { a, b -> b / a - 1 }

    /** The move into [from] is outside the window; the move into [to] is inside. */
    private fun broken(breaks: Set<LocalDate>, from: LocalDate, to: LocalDate) = breaks.any { it > from && it <= to }
}

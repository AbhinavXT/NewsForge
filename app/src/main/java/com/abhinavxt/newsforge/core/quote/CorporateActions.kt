package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import java.time.LocalDate

/**
 * Back-adjusts daily bars for splits, bonuses and demergers.
 *
 * NSE's history is as traded: a 1:2 split shows as the price halving overnight, which a
 * 52-week high, a six-month return or a backtest would read as a crash. Indian price
 * bands cap a session's move at 20 %, so an overnight gap of [MIN_GAP] or more (the last
 * close over the next open) can only be a corporate action. Everything before it is
 * divided by the gap, and its volume multiplied, the way an adjusted series reads.
 * Where the announced ratio is listed and fits the gap, it is divided by that instead:
 * the gap also carries the move at the open.
 * Across sessions that are missing a fall can be trading, so none is read as an action there.
 */
object CorporateActions {

    /** Last close over next open at which a gap is taken as an action, not a move. */
    const val MIN_GAP = 1.45

    /** How far a session can open from the previous close: the widest price band, and rounding. */
    private const val BAND = 0.205

    private fun day(c: Candle): LocalDate = java.time.Instant.ofEpochMilli(c.openTimeMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()

    /** Whether two bars are near enough for a gap between them to be overnight, by the calendar alone, which may not know a holiday. */
    private fun near(older: Candle, newer: Candle): Boolean {
        return NseSeries.sessionsBetween(day(older), day(newer)) <= NseSeries.HOLE
    }

    /** Whether the bars before bar [at] of [sorted] were divided by the overnight gap itself: its open is the close before it, within rounding. */
    fun gapScaled(sorted: List<Candle>, at: Int): Boolean =
        at > 0 && at < sorted.size && sorted[at].open > 0 && kotlin.math.abs(sorted[at - 1].close / sorted[at].open - 1) < 1e-3

    /**
     * Whether [bars] can be the exchange's as traded divided by [factor]: every volume over it is whole, as traded
     * volumes are. Divided by a gap that is not the factor they are not, unless every one of them happens to be a
     * multiple of the difference. Prices tell less: a 5-paisa tick times a ratio such as 1.2 still falls on a paisa.
     */
    fun sizedBy(bars: List<Candle>, factor: Double): Boolean = bars.isNotEmpty() && bars.all { whole(it.volume / factor) }

    /** Whether [bars] are as a source sends them: prices on a paisa and whole volumes, which a division by a gap seldom leaves. */
    fun asSent(bars: List<Candle>): Boolean =
        bars.isNotEmpty() && bars.all { b -> listOf(b.open, b.high, b.low, b.close).all(::paise) && whole(b.volume) }

    private fun paise(price: Double) = (price * 100).let { kotlin.math.abs(it - Math.rint(it)) < 1e-6 }

    private fun whole(volume: Double) = kotlin.math.abs(volume - Math.rint(volume)) < 1e-3

    /** The smallest announced ratio that a gap can have been sized by: [MIN_GAP] less a band's move. */
    const val MIN_ANNOUNCED = MIN_GAP / (1 + BAND)

    /** [adjust] by each row's own previous close, which tells a session left out from a holiday or a day without trades. */
    fun adjustDays(
        days: List<NseHistory.Day>,
        sized: MutableMap<Long, Boolean>? = null,
        listed: (from: LocalDate, to: LocalDate) -> List<PriceEvent> = { _, _ -> emptyList() },
    ): List<Candle> {
        val holes = days.zipWithNext().filter { (a, b) -> NseSeries.hole(a, b) }.mapTo(HashSet()) { it.second.bar.openTimeMillis }
        return adjust(
            days.map { it.bar },
            follows = { older, newer -> if (days.any { it.previousClose == null }) near(older, newer) else newer.openTimeMillis !in holes },
            listed = listed,
            sized = sized,
        )
    }

    /**
     * @param listed the events with an ex-date from the first day to the second, both included.
     * @param sized told of each gap taken out, by its first bar after: whether the announced ratio sized it.
     */
    fun adjust(
        bars: List<Candle>,
        follows: (older: Candle, newer: Candle) -> Boolean = ::near,
        sized: MutableMap<Long, Boolean>? = null,
        listed: (from: LocalDate, to: LocalDate) -> List<PriceEvent> = { _, _ -> emptyList() },
    ): List<Candle> {
        if (bars.size < 2) return bars
        val sorted = bars.sortedBy { it.openTimeMillis }
        val gaps = (1..sorted.lastIndex).mapNotNull { i ->
            val prev = sorted[i - 1].close
            val open = sorted[i].open.takeIf { it > 0 } ?: sorted[i].close
            if (prev > 0 && open > 0 && prev / open >= MIN_GAP && follows(sorted[i - 1], sorted[i])) {
                val gap = prev / open
                val told = announced(listed(day(sorted[i - 1]).plusDays(1), day(sorted[i])))?.takeIf { kotlin.math.abs(it / gap - 1) <= BAND }
                sized?.put(sorted[i].openTimeMillis, told != null)
                sorted[i].openTimeMillis to (told ?: gap)
            } else null
        }
        return scaled(sorted, gaps)
    }

    /**
     * Shares per old share by [events], all of one gap; null when none is listed or when one's size
     * is not known (a demerger or rights issue).
     */
    fun announced(events: List<PriceEvent>): Double? {
        val factors = events.distinctBy { it.action to it.factor }.map { it.factor ?: return null }
        return if (factors.isEmpty()) null else 1 / factors.fold(1.0, Double::times)
    }

    /** [bars] restated for actions given as (first moment after, shares per old share), as [actions] lists them. */
    fun scaled(bars: List<Candle>, factors: List<Pair<Long, Double>>): List<Candle> {
        if (factors.isEmpty()) return bars
        return bars.map { c ->
            val f = factors.fold(1.0) { all, (at, factor) -> if (c.openTimeMillis < at) all * factor else all }
            if (f == 1.0) c else c.copy(open = c.open / f, high = c.high / f, low = c.low / f, close = c.close / f, volume = c.volume * f)
        }
    }

    private val COMMON = doubleArrayOf(1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0, 20.0, 25.0, 50.0, 100.0)

    /**
     * Actions in an as-traded series: (first bar after, shares per old share). A gap near a
     * usual ratio (a 1:1 bonus is 2, a 1:5 split is 5) snaps to it, since the open also
     * carries the day's move; a demerger's odd ratio is kept as measured.
     */
    fun actions(raw: List<Candle>): List<Pair<Long, Double>> {
        val sorted = raw.sortedBy { it.openTimeMillis }
        val out = ArrayList<Pair<Long, Double>>()
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1].close
            val open = sorted[i].open.takeIf { it > 0 } ?: sorted[i].close
            if (prev <= 0 || open <= 0) continue
            val ratio = prev / open
            if (ratio < MIN_GAP || !near(sorted[i - 1], sorted[i])) continue
            val snapped = COMMON.minByOrNull { kotlin.math.abs(it / ratio - 1) }?.takeIf { kotlin.math.abs(it / ratio - 1) <= 0.08 } ?: ratio
            out += sorted[i].openTimeMillis to snapped
        }
        return out
    }
}

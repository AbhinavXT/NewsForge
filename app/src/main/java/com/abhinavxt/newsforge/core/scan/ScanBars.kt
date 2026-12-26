package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ln

/**
 * The daily bars the scans read: each stock's from the history held for it or from NSE's daily
 * files, never a mix of the two. Neither is written over the other.
 */
object ScanBars {

    /** Files when they hold over 10/9 as many sessions as [stored], or end later with at least 9/10 as many. */
    fun fromFiles(stored: List<Candle>, files: List<Candle>): Boolean {
        if (files.isEmpty()) return false
        if (stored.isEmpty()) return true
        return files.size * 9L > stored.size * 10L || day(files.last()) > day(stored.last()) && files.size * 10L >= stored.size * 9L
    }

    /**
     * [bars] as traded, restated for the splits, bonuses and consolidations listed for them. An action
     * whose size is not listed, or a day the list does not cover, is left for [EventGaps] to judge.
     */
    fun adjusted(symbol: String, bars: List<Candle>, events: EventLookup?): List<Candle> {
        if (bars.size < 2) return bars
        val listed = events?.invoke(symbol, day(bars.first()).plusDays(1), day(bars.last())).orEmpty()
            .filter { it.factor != null && it.factor > 0 && it.action in SIZED }
        if (listed.isEmpty()) return bars
        val days = bars.map(::day)
        fun at(event: PriceEvent) = days.indexOfFirst { it >= event.exDate }
        /** How far the move on the event's day is from what the event would make. */
        fun off(event: PriceEvent): Double {
            val i = at(event)
            val open = bars[i].open.takeIf { it > 0 } ?: bars[i].close
            return abs(ln(open / bars[i - 1].close / event.factor!!))
        }
        // One moved to another date stays listed on both: the date whose price moved as it would is taken.
        val once = listed.filter { at(it) > 0 }.groupBy { it.action }.values.flatMap { same ->
            val runs = ArrayList<ArrayList<PriceEvent>>()
            for (event in same.sortedBy { it.exDate }) {
                val run = runs.lastOrNull()?.takeIf { ChronoUnit.DAYS.between(it.last().exDate, event.exDate) <= MOVED_DAYS }
                if (run != null) run += event else runs += arrayListOf(event)
            }
            runs.map { run -> run.minBy(::off) }
        }
        return CorporateActions.scaled(bars, once.map { bars[at(it)].openTimeMillis to 1 / it.factor!! })
    }

    /** One stock's bars for a scan; today's bar from [stored], which no file has yet, is kept on a file's history. */
    fun of(symbol: String, stored: List<Candle>, files: List<Candle>, events: EventLookup?, now: Long): List<Candle> {
        if (!fromFiles(stored, files)) return stored
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        val last = day(files.last())
        val forming = stored.lastOrNull()?.takeIf { bar ->
            day(bar) == today && last < today &&
                // Only onto the session before it: a hole would read as one day's move.
                generateSequence(last.plusDays(1)) { it.plusDays(1) }.takeWhile { it < today }.none(MarketClock::isTradingDay)
        }
        return adjusted(symbol, if (forming == null) files else files + forming, events)
    }

    /**
     * [of] for each of [symbols] that has bars, made when asked for and not held: the whole market
     * over a year is some 600,000 bars.
     */
    fun merged(
        symbols: Set<String>,
        stored: Map<String, List<Candle>>,
        inFiles: Set<String>,
        files: (String) -> List<Candle>,
        events: EventLookup?,
        now: Long,
    ): Map<String, List<Candle>> {
        val held = symbols.filterTo(LinkedHashSet()) { it in inFiles || !stored[it].isNullOrEmpty() }
        return object : AbstractMap<String, List<Candle>>() {
            private fun make(symbol: String) = of(symbol, stored[symbol].orEmpty(), files(symbol), events, now)
            override val keys: Set<String> get() = held
            override val size: Int get() = held.size
            override fun containsKey(key: String) = key in held
            override fun get(key: String): List<Candle>? = if (key in held) make(key) else null
            override val entries: Set<Map.Entry<String, List<Candle>>>
                get() = object : AbstractSet<Map.Entry<String, List<Candle>>>() {
                    override val size: Int get() = held.size
                    override fun iterator() = held.asSequence().map { java.util.AbstractMap.SimpleImmutableEntry(it, make(it)) }.iterator()
                }
        }
    }

    private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    private val SIZED = setOf(PriceAction.BONUS, PriceAction.SPLIT, PriceAction.CONSOLIDATION)

    private const val MOVED_DAYS = 60L
}

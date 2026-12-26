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
 * The daily bars the scans read: each stock's from the history held for it, from NSE's daily files,
 * or one carried on with the other where their closes agree. Neither is written over the other.
 */
object ScanBars {

    /**
     * The end decides before the length. Files that end earlier than [stored] never win, however long,
     * unless [stored] is a single bar, which is no history. Those that end later win with at least 9/10
     * as many sessions, and those that end on the same day with over 10/9 as many.
     */
    fun fromFiles(stored: List<Candle>, files: List<Candle>): Boolean {
        if (files.isEmpty()) return false
        if (stored.size < 2) return true
        val ends = day(files.last()).compareTo(day(stored.last()))
        return if (ends < 0) false else if (ends > 0) files.size * 10L >= stored.size * 9L else files.size * 9L > stored.size * 10L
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

    /**
     * One stock's bars for a scan, ending on the files' last session or later. The stored bar of the
     * session right after it is put on the end of the files. A longer stored history that ends earlier
     * is carried on with the files' later bars; where the two do not fit together the files are read alone.
     */
    fun of(symbol: String, stored: List<Candle>, files: List<Candle>, events: EventLookup?, now: Long): List<Candle> {
        if (files.isEmpty()) return stored
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        val last = day(files.last())
        val next = stored.lastOrNull()?.takeIf { bar ->
            day(bar) in last.plusDays(1)..today &&
                // Only onto the session before it: a hole would read as one day's move.
                generateSequence(last.plusDays(1)) { it.plusDays(1) }.takeWhile { it < day(bar) }.none(MarketClock::isTradingDay) &&
                // Restated for a later event, it is on another scale than the files.
                (events == null || day(bar) == today || events(symbol, day(bar).plusDays(1), today)?.isEmpty() == true)
        }
        val longer = if (next == null) files else files + next
        return when {
            fromFiles(stored, longer) -> adjusted(symbol, longer, events)
            day(stored.last()) >= day(longer.last()) -> stored
            else -> carriedOn(symbol, stored, files, events) ?: adjusted(symbol, files, events)
        }
    }

    /** [stored] with the sessions of [files] after it; null unless both have its last day, at the same close. */
    private fun carriedOn(symbol: String, stored: List<Candle>, files: List<Candle>, events: EventLookup?): List<Candle>? {
        val end = day(stored.last())
        val at = files.indexOfFirst { day(it) == end }
        if (at < 0 || abs(stored.last().close / files[at].close - 1) > SAME_CLOSE) return null
        // Stored is restated up to its end already.
        val later: EventLookup? = events?.let { { s, from, to -> it(s, maxOf(from, end.plusDays(1)), to) } }
        return adjusted(symbol, stored.dropLast(1) + files.drop(at), later)
    }

    /** [of] for each of [symbols] that has bars. */
    fun merged(
        symbols: Set<String>,
        stored: Map<String, List<Candle>>,
        inFiles: Set<String>,
        files: (String) -> List<Candle>,
        events: EventLookup?,
        now: Long,
    ): Map<String, List<Candle>> =
        made(symbols.filterTo(LinkedHashSet()) { it in inFiles || !stored[it].isNullOrEmpty() }) { of(it, stored[it].orEmpty(), files(it), events, now) }

    /** [bars] and [more], none of them copied. */
    fun joined(bars: Map<String, List<Candle>>, more: Map<String, List<Candle>>): Map<String, List<Candle>> =
        if (more.isEmpty()) bars else made(bars.keys + more.keys) { more[it] ?: bars.getValue(it) }

    /**
     * Each stock's bars made when asked for and not held: the whole market over a year is some 600,000
     * bars. Go through the entries one at a time; a copy of this map would hold them all.
     */
    internal fun made(symbols: Set<String>, make: (String) -> List<Candle>): Map<String, List<Candle>> = object : AbstractMap<String, List<Candle>>() {
        override val keys: Set<String> get() = symbols
        override val size: Int get() = symbols.size
        override fun containsKey(key: String) = key in symbols
        override fun get(key: String): List<Candle>? = if (key in symbols) make(key) else null
        override val entries: Set<Map.Entry<String, List<Candle>>>
            get() = object : AbstractSet<Map.Entry<String, List<Candle>>>() {
                override val size: Int get() = symbols.size
                override fun iterator() = symbols.asSequence().map { java.util.AbstractMap.SimpleImmutableEntry(it, make(it)) }.iterator()
            }
    }

    private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    private val SIZED = setOf(PriceAction.BONUS, PriceAction.SPLIT, PriceAction.CONSOLIDATION)

    private const val MOVED_DAYS = 60L

    /** The last trade, which some stored bars close at, is seldom further from the official close. */
    private const val SAME_CLOSE = 0.01
}

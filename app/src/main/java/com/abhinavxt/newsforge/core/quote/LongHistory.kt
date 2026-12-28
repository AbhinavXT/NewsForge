package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Where a long history came from, which says whether bonuses are still in its prices. */
enum class BarSource {
    /** As traded, less the large gaps the app divides out. */
    NSE,
    /** Adjusted by the broker. */
    ZERODHA,
    /** Stored before the source was written down, or some of each. */
    UNKNOWN,
}

/** What a long history may be missing: [CUT], the source gave only part of it; [FAILED], it gave none. */
enum class Shortfall { NONE, CUT, FAILED }

/** Years of daily bars: how a stored history is topped up, and how it is restated for the chart. */
object LongHistory {

    /** How many sessions before an ex-date are read to tell whether the history was divided by it. */
    private const val SIZED_BARS = 20

    /** Days before the last bar held that a top-up asks for again, to see that nothing was restated. */
    const val OVERLAP_DAYS = 10
    /** The most days a top-up can ask for and stay within one request to NSE. */
    private const val MAX_TOP_UP_DAYS = 85L

    /** A source's answer, and how many days back its whole history goes; [cut] when part of it did not answer. */
    class Read(val bars: List<Candle>, val spanDays: Long, val source: BarSource = BarSource.UNKNOWN, val cut: Boolean = false)

    /**
     * The history to store: [held] topped up with the days since its last bar, or read whole when
     * there is none, it is too old, or the days both have differ, which says prices were restated.
     * It is also read whole when the last whole read was [heldCut] or its source is not known, and only
     * topped up if that read is not one to replace it with. No bars when the source gave nothing newer than what is held.
     *
     * @param ask the source's bars for the last so many days, or for all of them on null.
     */
    suspend fun refreshed(
        held: List<Candle>,
        today: LocalDate,
        heldSource: BarSource,
        heldCut: Boolean = false,
        ask: suspend (days: Int?) -> Read,
    ): Read {
        var whole: Read? = null
        suspend fun whole() = whole ?: ask(null).also { whole = it }
        if (held.isNotEmpty()) {
            if (heldCut || heldSource == BarSource.UNKNOWN) {
                val got = whole()
                if (replacesHistory(held, got.bars)) return got
            }
            val last = day(held.last())
            val days = ChronoUnit.DAYS.between(last, today) + OVERLAP_DAYS
            if (days <= MAX_TOP_UP_DAYS) {
                val got = ask(days.toInt())
                val none = Read(emptyList(), got.spanDays)
                if (got.bars.isEmpty()) return none
                val closes = held.associate { day(it) to it.close }
                val both = got.bars.mapNotNull { bar -> closes[day(bar)]?.let { bar.close to it } }
                if (both.isNotEmpty() && both.all { (a, b) -> kotlin.math.abs(a - b) <= b * 1e-6 }) {
                    if (day(got.bars.last()) < last) return none
                    val first = day(got.bars.first())
                    val floor = today.minusDays(got.spanDays)
                    val bars = (held.filter { day(it) < first } + got.bars).dropWhile { day(it) < floor }
                    // A top-up from another source than the bars it was added to leaves some of each.
                    return Read(bars, got.spanDays, heldSource.takeIf { it == got.source } ?: BarSource.UNKNOWN, heldCut)
                }
            }
        }
        return whole()
    }

    /**
     * [bars] with today's session from [daily] added, for a week still being traded: the long history holds
     * finished sessions only. Left out when sessions would be missing before it.
     */
    fun withToday(bars: List<Candle>, daily: List<Candle>, today: LocalDate): List<Candle> {
        val session = daily.lastOrNull()?.takeIf { day(it) == today } ?: return bars
        val last = bars.lastOrNull()?.let { day(it) } ?: return bars
        if (last >= today || NseSeries.sessionsBetween(last, today) > 0) return bars
        return bars + session
    }

    /** Why a bonus could not be dealt with. */
    enum class Unclear { MISSING_PRICES, BIG_MOVE }

    /** [factors] are for [CorporateActions.scaled]; [unclear] by the first day after, newest first. */
    class Steps(val factors: List<Pair<Long, Double>>, val unclear: List<Pair<LocalDate, Unclear>>)

    /** Those of [splits] the history divided out: the bars reach them and their gap is no longer there. */
    private fun divided(sorted: List<Candle>, splits: List<Pair<LocalDate, Double>>) = splits.filter { (ex, factor) ->
        val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
        val open = if (at > 0) sorted[at].open.takeIf { it > 0 } ?: sorted[at].close else 0.0
        // A consolidation raises the price, which the history never divides out.
        factor > 1 && open > 0 && sorted[at - 1].close / open < 1 + (factor - 1) / 2
    }

    /**
     * The bonuses still in [sorted]. Where [source] is known it decides: a price can rally on an ex-date, so the gap
     * cannot. From NSE each is taken out unless the app divided it already; from Zerodha none is.
     *
     * With the source unknown the gap decides. The long history takes out only gaps of [CorporateActions.MIN_GAP] or more, so a small bonus is still in it.
     * [bonuses] are those whose ex-date has come. A large fall on a small bonus's ex-date can make a gap the long
     * history did take out; the volumes before it show that, and it is left alone. Otherwise one is taken out here when the gap at its ex-date is near its
     * size, and left when the gap is near none, as in a history that arrived adjusted; in the middle third between
     * the two it cannot be told.
     *
     * Known limits: a 1:10 bonus the source had adjusted, falling about 6 to 9 % on its ex-date, is adjusted again;
     * and one in an unadjusted history that opens about 3 % or less below the close before is left in.
     */
    fun bonusSteps(
        sorted: List<Candle>,
        bonuses: List<Pair<LocalDate, Double>>,
        splits: List<Pair<LocalDate, Double>>,
        source: BarSource = BarSource.UNKNOWN,
    ): Steps {
        if (source == BarSource.ZERODHA) return Steps(emptyList(), emptyList())
        val asTraded = source == BarSource.NSE
        val factors = ArrayList<Pair<Long, Double>>()
        val unclear = ArrayList<Pair<LocalDate, Unclear>>()
        // The bonuses after the one in hand that the long history divided out, which the bars before it carry too.
        var later = 1.0
        // So do they the splits it divided out.
        val divided = divided(sorted, splits)
        val newestFirst = bonuses.sortedByDescending { it.first }
        for ((i, bonus) in newestFirst.withIndex()) {
            val (ex, factor) = bonus
            val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
            // Every bar is after it.
            if (at == 0) continue
            if (at < 0) {
                // The history ends before it, so none of it can have been restated.
                factors += (sorted.last().openTimeMillis + 1) to factor
                continue
            }
            // As traded is as traded, with or without the sessions around the ex-date.
            if (!asTraded && NseSeries.sessionsBetween(day(sorted[at - 1]), day(sorted[at])) > NseSeries.HOLE) {
                unclear += day(sorted[at]) to Unclear.MISSING_PRICES
                continue
            }
            val previous = newestFirst.getOrNull(i + 1)?.first
            val since = if (previous == null) 0 else sorted.indexOfFirst { !day(it).isBefore(previous) }
            val before = sorted.subList(maxOf(since, at - SIZED_BARS), at)
            // The long history divided this one out if the volumes before it are no longer as traded, and are whole
            // once divided by its ratio times that of every later action divided out. The later ones alone must
            // not be enough: after a 1:10 split, volumes ten times those traded are whole over 1.25 as well.
            val split = divided.filter { !it.first.isBefore(ex) }.fold(1.0) { all, s -> all * s.second }
            val open = sorted[at].open.takeIf { it > 0 } ?: sorted[at].close
            val gap = if (open > 0) sorted[at - 1].close / open else 0.0
            val third = (factor - 1) / 3
            // Volumes whole over the later actions alone were not divided by this gap, however flat it is.
            val laterOnly = later * split > 1 && CorporateActions.sizedBy(before, later * split)
            val asSent = CorporateActions.asSent(before)
            // As traded, a price on a 5-paisa tick over 5 is still on a paisa, so there the lack of a gap tells too.
            if (CorporateActions.sizedBy(before, factor * later * split) && (!asSent || asTraded && open > 0 && gap < 1 + third)) {
                later *= factor
                continue
            }
            if (asTraded) {
                // Divided by the gap itself, for want of the announced ratio, the volumes are not whole over it.
                if (asSent || laterOnly || !CorporateActions.gapScaled(sorted, at)) factors += sorted[at].openTimeMillis to factor
                continue
            }
            if (open <= 0) continue
            if (gap > 1 + 2 * third) {
                factors += sorted[at].openTimeMillis to factor
            } else if (gap >= 1 + third) {
                unclear += day(sorted[at]) to Unclear.BIG_MOVE
            }
        }
        return Steps(factors, unclear)
    }

    /** A sentence for under the chart about the day [day]. */
    data class Note(val day: LocalDate, val text: String)

    /** The daily bars as the chart draws them, what is said under it and the ex-dates to mark. */
    class Chart(val bars: List<Candle>, val notes: List<Note>, val events: List<PriceEvent>, val shortfall: Shortfall = Shortfall.NONE) {
        fun short(of: Shortfall) = Chart(bars, notes, events, of)
    }

    /**
     * [bars], the long history of [symbol], restated for the announced bonuses and splits it still holds.
     * Where that cannot be told the prices are left, and a note says so. No ratio is announced for a
     * demerger, so none is guessed. [events] is null when NSE did not give them.
     */
    fun chart(symbol: String, bars: List<Candle>, events: ShareEvents?, today: LocalDate, source: BarSource = BarSource.UNKNOWN): Chart {
        val sorted = bars.sortedBy { it.openTimeMillis }
        if (sorted.isEmpty()) return Chart(sorted, emptyList(), emptyList())
        if (events == null) {
            return Chart(sorted, listOf(Note(today, "NSE did not give the list of bonuses, so a bonus may show here as a fall.")), emptyList())
        }
        val past = { it: Pair<LocalDate, Double> -> !it.first.isAfter(today) }
        val bonuses = events.bonuses.filter(past)
        // [ShareEvents.factors] holds the bonuses too, one entry each.
        val splits = events.bonuses.fold(events.factors) { left, bonus -> left - bonus }.filter(past)
        val done = divided(sorted, splits)
        // A split still in the prices is a step like a bonus; a consolidation is left as it is.
        val steps = bonusSteps(sorted, bonuses + splits.filter { it.second > 1 && it !in done }, done, source)
        val notes = steps.unclear.map { (day, why) ->
            Note(
                day,
                when (why) {
                    Unclear.MISSING_PRICES -> "Prices are missing around a bonus or split on ${DAY.format(day)}, so earlier ones are not adjusted for it."
                    Unclear.BIG_MOVE -> "The price moved so much on a bonus or split on ${DAY.format(day)} that it cannot be told whether it is adjusted for. Left as it is."
                },
            )
        }.toMutableList()
        for (ex in events.demergers) {
            val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
            if (at <= 0 || ex.isAfter(today)) continue
            val open = sorted[at].open.takeIf { it > 0 } ?: sorted[at].close
            val text = when {
                CorporateActions.gapScaled(sorted, at) -> "Demerger on ${DAY.format(ex)}: earlier prices are scaled by that day's fall, which is an estimate."
                open > 0 && sorted[at - 1].close / open > DEMERGER_FALL -> "The price fell for a demerger on ${DAY.format(ex)}, not adjusted."
                else -> "Demerger on ${DAY.format(ex)}, not adjusted."
            }
            notes += Note(ex, text)
        }
        val marks = bonuses.map { PriceEvent(symbol, it.first, PriceAction.BONUS) } +
            splits.map { PriceEvent(symbol, it.first, if (it.second > 1) PriceAction.SPLIT else PriceAction.CONSOLIDATION) } +
            events.demergers.map { PriceEvent(symbol, it, PriceAction.DEMERGER) }
        return Chart(CorporateActions.scaled(sorted, steps.factors), notes.sortedBy { it.day }, marks)
    }

    /**
     * Said when the prices begin later than the range does, as after a listing or a change of name,
     * or when the longer history could not be read.
     */
    fun lateStart(bars: List<Candle>, from: LocalDate, shortfall: Shortfall = Shortfall.NONE): String? {
        if (shortfall == Shortfall.FAILED) return "The longer history could not be read."
        val first = bars.firstOrNull()?.let { day(it) }?.takeIf { it.isAfter(from.plusDays(START_SLACK_DAYS)) } ?: return null
        val why = if (shortfall == Shortfall.CUT) "the longer history could not all be read." else "none earlier were given."
        return "Prices start on ${DAY.format(first)}: $why"
    }

    private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    private const val DEMERGER_FALL = 1.03
    private const val START_SLACK_DAYS = 10L
    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
}

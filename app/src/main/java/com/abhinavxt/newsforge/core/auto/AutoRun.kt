package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Strategy
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln

/** The rules for running the live trader: which sessions are finished, when to wait, and what can be reused. */
object AutoRun {
    /** Sessions a day waits for a missing price before going on without it. */
    const val WAIT_SESSIONS = 2
    /** The engine closes a held stock after this many sessions without a bar. */
    private const val STOPPED_AFTER = 20
    /** After this many, a stock whose downloads never answer is taken to be gone. */
    private const val GIVEN_UP_AFTER = 40
    /** The overnight fall in a held stock that may be a bonus, so NSE is asked first. */
    private const val ASK_FALL = 0.05
    /** The fall for which every stock waits, up to [WAIT_SESSIONS], when nobody can say what it was. */
    const val WAIT_FALL = 0.08
    /** A past close this far from the one remembered has been restated, as [AutoTrader.rescale] reads it. */
    private const val MOVED = 0.04

    /** The latest finished session (epoch day) by the calendar. */
    fun lastFinished(nowMillis: Long): Long = MarketClock.lastFinal(nowMillis).first.toEpochDay()

    /** Trading days after [after] up to and including [through]. */
    fun tradingDays(after: Long, through: Long): List<Long> =
        (after + 1..through).filter { MarketClock.isTradingDay(LocalDate.ofEpochDay(it)) }

    /**
     * The last session that may be worked through. A day waits while a held stock lacks its bar, or
     * under 90% of the [list] have one: until every missing stock has been [asked] for, and then for
     * [WAIT_SESSIONS] more sessions. A held stock whose download did not answer is not left to be
     * closed as stopped trading.
     */
    fun readyThrough(
        market: Market, list: List<String>, held: Collection<String>, after: Long, due: Long,
        asked: Set<String>, unanswered: Set<String>,
    ): Long {
        var ready = after
        for (day in tradingDays(after, due)) {
            val lacking = (list + held).distinct().filter { market.bar(it, day) == null }
            val heldLacking = held.filter { it in lacking }
            if (heldLacking.isNotEmpty() || list.count { it !in lacking } * 10 < list.size * 9) {
                if (lacking.any { it !in asked }) break
                if (tradingDays(day, due).size < WAIT_SESSIONS) break
                val failing = heldLacking.any { symbol ->
                    // With no bars at all, count from the last session worked through.
                    val last = market.lastBarDay(symbol, day) ?: after
                    symbol in unanswered && market.sessionsSince(last, day) >= STOPPED_AFTER && tradingDays(last, due).size < GIVEN_UP_AFTER
                }
                if (failing) break
            }
            ready = day
        }
        return ready
    }

    /** How many times over a held stock's history has been divided since its [seen] closes were read; null when it stands. */
    fun moved(bars: List<Candle>, seen: List<Pair<Long, Double>>): Double? {
        val (day, close) = remembered(bars, seen) ?: return null
        val now = closeOn(bars, day)!!
        return (close / now).takeIf { abs(now / close - 1) > MOVED }
    }

    /**
     * The first day after [after] on which [bars], oldest first, opened [by] or more down for a reason
     * not yet known. [explained] is given the first day the reason can lie on, and the day itself.
     * Without [splits], gaps that [CorporateActions] takes as a split by themselves are passed over.
     */
    fun fall(bars: List<Candle>, after: Long, by: Double = ASK_FALL, splits: Boolean = true, explained: (Long, Long) -> Boolean): Long? =
        bars.zipWithNext().firstOrNull { (before, bar) ->
            val day = ScanDigest.dayOf(bar.openTimeMillis)
            day > after && bar.open <= before.close * (1 - by) && (splits || before.close < bar.open * CorporateActions.MIN_GAP) &&
                !explained(ScanDigest.dayOf(before.openTimeMillis) + 1, day)
        }?.let { ScanDigest.dayOf(it.second.openTimeMillis) }

    /**
     * Whether an ex-date, [day], still shows in [bars] as a fall: too narrow to be taken for a split, and
     * not among the [known] factors that are applied.
     */
    fun skewed(bars: List<Candle>, day: Long, known: List<Pair<Long, Double>>): Boolean {
        val at = bars.indexOfFirst { ScanDigest.dayOf(it.openTimeMillis) >= day }
        return at > 0 && known.none { it.first == day } &&
            fall(bars.subList(at - 1, at + 1), Long.MIN_VALUE, splits = false) { _, _ -> false } != null
    }

    /** The newest of the [seen] closes whose day the history still has. */
    fun remembered(bars: List<Candle>, seen: List<Pair<Long, Double>>): Pair<Long, Double>? =
        seen.lastOrNull { (day, _) -> (closeOn(bars, day) ?: 0.0) > 0 }

    private fun closeOn(bars: List<Candle>, day: Long): Double? = bars.lastOrNull { ScanDigest.dayOf(it.openTimeMillis) == day }?.close

    /** Bars that say no more of a withheld stock than the trader already knows: no fill, exit or decision comes of them. */
    fun rememberedOnly(seen: List<Pair<Long, Double>>): List<Candle> = seen.map { (day, close) ->
        Candle(LocalDate.ofEpochDay(day).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), close, close, close, close, 0.0)
    }

    /**
     * One stock's bars as the engine and the learner both read them: the [small] bonuses NSE told of
     * applied first, where the prices still lack them, then every split and large bonus.
     *
     * [traded] holds, by a factor's day, an earlier session and its close as traded. The stored close of
     * that session says whether the source had already adjusted the bars; a real move on the day cannot
     * be mistaken for it. When it says neither, the older bars are left out, or, for a factor after
     * [seen], which the trades have yet to meet, nothing is returned at all.
     */
    fun restate(
        bars: List<Candle>, small: List<Pair<Long, Double>> = emptyList(),
        traded: Map<Long, Pair<Long, Double>> = emptyMap(), seen: Long = Long.MAX_VALUE,
    ): List<Candle> {
        var out = bars.sortedBy { it.openTimeMillis }
        // Factors told of together share a close. Newest first: a later one restates every older bar.
        var later = 1.0
        for (group in small.sortedByDescending { it.first }.groupBy { traded[it.first] ?: it }.values) {
            val all = group.fold(1.0) { product, (_, factor) -> product * factor }
            val first = group.last().first
            val at = out.indexOfFirst { ScanDigest.dayOf(it.openTimeMillis) >= first }
            val anchor = traded[first]
            if (anchor == null) {
                // Saved by an older version, which kept no close to compare with.
                out = byGap(out, at, all)
                later *= all
                continue
            }
            // Every bar is older than the event: they are on one scale, whichever it is.
            if (at == 0) {
                later *= all
                continue
            }
            val (day, close) = anchor
            val stored = (closeOn(out, day) ?: 0.0) * later
            val from = if (at > 0) out[at].openTimeMillis else Long.MAX_VALUE
            fun timed(factors: List<Pair<Long, Double>>) =
                factors.mapNotNull { (on, factor) -> out.firstOrNull { ScanDigest.dayOf(it.openTimeMillis) >= on }?.let { it.openTimeMillis to factor } }
            // NSE's history is divided by the overnight gaps wide enough to be seen, and by no others.
            val (taken, left) = group.partition { gapGone(out, it.first, it.second) }
            when {
                near(stored, close, all) -> {
                    val due = timed(group)
                    if (due.isNotEmpty()) out = CorporateActions.scaled(out, due + (from to stored / close))
                    later *= due.fold(1.0) { product, (_, factor) -> product * factor }
                }
                near(stored, close / all, all) -> {
                    // Already adjusted, but by rounded prices: brought to the exact ratio.
                    out = CorporateActions.scaled(out, listOf(from to stored * all / close))
                    later *= all
                }
                taken.isNotEmpty() && stored > 0 && close / stored >= CorporateActions.MIN_GAP -> {
                    val exact = taken.fold(1.0) { product, (_, factor) -> product * factor }
                    val due = timed(left)
                    out = CorporateActions.scaled(out, due + timed(taken.takeLast(1)).map { (time, _) -> time to stored * exact / close })
                    later *= due.fold(exact) { product, (_, factor) -> product * factor }
                }
                first > seen -> return emptyList()
                else -> {
                    out = if (at > 0) out.drop(at) else out
                    later *= all
                }
            }
        }
        return CorporateActions.scaled(out, CorporateActions.actions(out))
    }

    /** Within 1%, or a price tick if that is wider, but always far nearer than the other side of [factor]. */
    private fun near(stored: Double, close: Double, factor: Double) =
        abs(stored / close - 1) <= minOf(abs(factor - 1) / 4, maxOf(0.01, 0.05 / close))

    /**
     * Whether the bars before [day] are already divided there: by the overnight gap itself, or, for a ratio wide
     * enough for NSE's history to take out, by the announced one, which leaves the open's own move.
     */
    private fun gapGone(bars: List<Candle>, day: Long, factor: Double): Boolean {
        val at = bars.indexOfFirst { ScanDigest.dayOf(it.openTimeMillis) >= day }
        if (CorporateActions.gapScaled(bars, at)) return true
        if (at <= 0 || bars[at].open <= 0 || factor < CorporateActions.MIN_ANNOUNCED) return false
        val gap = bars[at - 1].close / bars[at].open
        return abs(ln(gap)) < abs(ln(gap / factor))
    }

    private fun byGap(bars: List<Candle>, at: Int, factor: Double): List<Candle> {
        if (at <= 0 || bars[at].open <= 0) return bars
        val gap = bars[at - 1].close / bars[at].open
        return if (abs(gap - factor) < abs(gap - 1)) CorporateActions.scaled(bars, listOf(bars[at].openTimeMillis to factor)) else bars
    }

    /** The saved units that were tuned on exactly these inputs, and the strategies still to tune. */
    fun units(saved: (Strategy) -> String?, market: Market, windows: List<Window>, exits: Exits): Pair<List<Tuned>, List<Strategy>> {
        val fit = Strategy.entries.mapNotNull { s ->
            Tuned.decode(saved(s))?.takeIf { it.strategy == s && AutoLearner.fits(it, market, windows, exits) }
        }
        return fit to Strategy.entries - fit.map { it.strategy }.toSet()
    }

    /** A backup's trader goes only where none has been started: two pots cannot be merged without inventing money. */
    fun restorable(current: String?, backup: String): Boolean = AutoState.decode(current) == null && AutoState.decode(backup) != null
}

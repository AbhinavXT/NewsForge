package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Strategy
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.math.abs

/** The rules for running the live trader: which sessions are finished, when to wait, and what can be reused. */
object AutoRun {
    /** A session is finished this long after the close, once closing prices have settled. */
    private const val AFTER_CLOSE_MS = 30L * 60 * 1000
    /** Sessions a day waits for a missing price before going on without it. */
    const val WAIT_SESSIONS = 2
    /** The engine closes a held stock after this many sessions without a bar. */
    private const val STOPPED_AFTER = 20
    /** After this many, a stock whose downloads never answer is taken to be gone. */
    private const val GIVEN_UP_AFTER = 40

    /** The latest finished session (epoch day) by the calendar. */
    fun lastFinished(nowMillis: Long): Long {
        var day = LocalDate.ofEpochDay(ScanDigest.dayOf(nowMillis))
        fun finished(d: LocalDate) = MarketClock.isTradingDay(d) &&
            ZonedDateTime.of(d, MarketClock.CLOSE_TIME, MarketClock.ZONE).toInstant().toEpochMilli() + AFTER_CLOSE_MS <= nowMillis
        while (!finished(day)) day = day.minusDays(1)
        return day.toEpochDay()
    }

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
                    val last = market.lastBarDay(symbol, day) ?: return@any false
                    symbol in unanswered && market.sessionsSince(last, day) >= STOPPED_AFTER && tradingDays(last, due).size < GIVEN_UP_AFTER
                }
                if (failing) break
            }
            ready = day
        }
        return ready
    }

    /**
     * One stock's bars as the engine and the learner both read them: the [small] bonuses NSE told of
     * applied first, where the prices still show them, then every split and large bonus.
     */
    fun restate(bars: List<Candle>, small: List<Pair<Long, Double>> = emptyList()): List<Candle> {
        var out = bars.sortedBy { it.openTimeMillis }
        for ((day, factor) in small) {
            val at = out.indexOfFirst { ScanDigest.dayOf(it.openTimeMillis) >= day }
            if (at <= 0 || out[at].open <= 0) continue
            val gap = out[at - 1].close / out[at].open
            // A broker's history may already be adjusted; applying it again would invent a rise.
            if (abs(gap - factor) < abs(gap - 1)) out = CorporateActions.scaled(out, listOf(out[at].openTimeMillis to factor))
        }
        return CorporateActions.scaled(out, CorporateActions.actions(out))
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

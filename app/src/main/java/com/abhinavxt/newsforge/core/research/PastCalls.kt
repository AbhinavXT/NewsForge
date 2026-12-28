package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate

/** The session after a kept score. */
sealed interface NextSession {
    /** Close to close, and the opening [gapPercent] when the bar holds a sound open. */
    data class Moved(val movePercent: Double, val gapPercent: Double?) : NextSession
    data object Pending : NextSession
    data object NoPrices : NextSession
}

/** The five sessions a score is judged over. */
sealed interface FiveSessions {
    data class Judged(val call: JudgedCall) : FiveSessions
    data class Pending(val done: Int) : FiveSessions
    /** Over, but the Nifty's closes for those days are missing, so nothing to judge against. */
    data class NoNifty(val movePercent: Double) : FiveSessions
    data object NoPrices : FiveSessions
}

data class PastCall(val mark: ScoreMark, val next: NextSession, val five: FiveSessions)

/** One stock's kept scores beside what the stock did, newest first. */
data class PastCalls(val calls: List<PastCall>, val pricesRead: Boolean = true, val niftyRead: Boolean = true) {

    companion object {
        /** A mark's base close may be this far back: a weekend with holidays beside it. */
        private const val BASE_DAYS = 5L

        /**
         * Every mark in [marks] (one stock's), overlapping or not. Verdicts are
         * [PredictionReview.judge]'s, asked one mark at a time so that none is skipped.
         * Only bars that are final at [nowMillis] are read.
         */
        fun of(
            marks: List<ScoreMark>,
            bars: List<Candle>,
            nifty: List<Pair<Long, Double>>,
            stories: List<StoryFact>,
            nowMillis: Long,
        ): PastCalls {
            val series = bars.filter { MarketClock.isFinalDaily(it.openTimeMillis, nowMillis) }
            val days = series.map { PredictionReview.dayOf(it.openTimeMillis) }
            val calls = marks.filter { it.verdict != Verdict.UNKNOWN }.sortedByDescending { it.day }.mapNotNull { mark ->
                val day = runCatching { LocalDate.parse(mark.day) }.getOrNull() ?: return@mapNotNull null
                val from = days.indexOfLast { it <= day }
                if (from < 0 || days[from] < day.minusDays(BASE_DAYS)) {
                    return@mapNotNull PastCall(mark, NextSession.NoPrices, FiveSessions.NoPrices)
                }
                val base = series[from]
                // Sessions the calendar says are over, to tell a wait from a gap in the bars.
                val over = sessionsOver(day, nowMillis)
                val done = series.lastIndex - from

                val next = series.getOrNull(from + 1)
                val move = next?.let { PredictionReview.percent(base.close, it.close) }
                val nextSession = when {
                    next != null && move != null -> NextSession.Moved(move, gap(base, next))
                    next == null && over == 0 -> NextSession.Pending
                    else -> NextSession.NoPrices
                }

                val five = if (done < PredictionReview.SESSIONS) {
                    if (over < PredictionReview.SESSIONS) FiveSessions.Pending(done) else FiveSessions.NoPrices
                } else {
                    val judged = PredictionReview.judge(
                        listOf(mark), mapOf(mark.symbol to series), nifty, mapOf(mark.symbol to stories), nowMillis,
                    ).singleOrNull()
                    val moved = PredictionReview.percent(base.close, series[from + PredictionReview.SESSIONS].close)
                    when {
                        judged != null -> FiveSessions.Judged(judged)
                        moved != null -> FiveSessions.NoNifty(moved)
                        else -> FiveSessions.NoPrices
                    }
                }
                PastCall(mark, nextSession, five)
            }
            return PastCalls(calls, pricesRead = series.isNotEmpty(), niftyRead = nifty.isNotEmpty())
        }

        /** The opening gap, only from an open that lies inside its own day's range. */
        private fun gap(base: Candle, next: Candle): Double? =
            if (next.open < next.low || next.open > next.high) null else PredictionReview.percent(base.close, next.open)

        /** Trading days after [day] whose bar should be final by now, counted as far as a call needs. */
        private fun sessionsOver(day: LocalDate, nowMillis: Long): Int {
            var next = day.plusDays(1)
            var over = 0
            while (over < PredictionReview.SESSIONS && MarketClock.isFinalDaily(MarketClock.closeMillis(next), nowMillis)) {
                if (MarketClock.isTradingDay(next)) over++
                next = next.plusDays(1)
            }
            return over
        }
    }
}

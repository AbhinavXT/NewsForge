package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate

/**
 * What was left of the day a score was given on: the move the reader saw. A verdict counted from the
 * price when scored includes it; one counted from that day's close leaves it out.
 */
sealed interface RestOfDay {
    /** From [price], kept when scored, to that day's close. */
    data class FromScore(val movePercent: Double, val price: Double) : RestOfDay
    /**
     * The whole day, close on the one before, when the kept price cannot be compared with its
     * prices (a split, say). It may include moves from before the score, so is never held
     * against the call.
     */
    data class WholeDay(val movePercent: Double) : RestOfDay
    data object Pending : RestOfDay
    data object NotInYet : RestOfDay
    data object Missing : RestOfDay
}

/** The session after a kept score. */
sealed interface NextSession {
    /** Close to close, and the opening [gapPercent] when the bar holds a sound open. */
    data class Moved(val movePercent: Double, val gapPercent: Double?) : NextSession
    data object Pending : NextSession
    /** Over, but the bars do not reach it yet. */
    data object NotInYet : NextSession
    /** The bars pass over that day or the one it is counted from. */
    data object Missing : NextSession
    data object NoPrices : NextSession
}

/** The five sessions a score is judged over. */
sealed interface FiveSessions {
    /** [dayMissing] when the bars pass over a trading day among the five. */
    data class Judged(val call: JudgedCall, val dayMissing: Boolean = false) : FiveSessions
    data class Pending(val done: Int) : FiveSessions
    /** Over, but the Nifty's closes for those days are missing, so nothing to judge against. */
    data class NoNifty(val movePercent: Double, val dayMissing: Boolean = false) : FiveSessions
    data object NotInYet : FiveSessions
    data object Missing : FiveSessions
    data object NoPrices : FiveSessions
}

data class PastCall(
    val mark: ScoreMark,
    val next: NextSession,
    val five: FiveSessions,
    /** Null for a score given after the close, or on a day with no session. */
    val rest: RestOfDay? = null,
    /** [rest] went against the call by enough, and outside the verdict, that the row must not read as a plain success. */
    val restAgainst: Boolean = false,
    /** Whether [next] is counted from the close of the mark's own day. */
    val fromOwnClose: Boolean = true,
    /** Where the five sessions are counted from; null while the bars cannot say. */
    val countedFrom: CountedFrom? = null,
)

/** One stock's kept scores beside what the stock did, newest first. */
data class PastCalls(
    val calls: List<PastCall>,
    val pricesRead: Boolean = true,
    val niftyRead: Boolean = true,
    /** Scores were kept, every one on too little data to make a call. */
    val onlyUnknown: Boolean = false,
) {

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
            val held = days.toSet()
            val index = nifty.associate { PredictionReview.dayOf(it.first) to it.second }
            val indexDays = index.keys
            val indexFirst = indexDays.minOrNull()
            val indexLast = indexDays.maxOrNull()
            // A weekday the holiday list misses: neither the stock nor the Nifty has it, and the Nifty goes on.
            fun trades(d: LocalDate) = MarketClock.isTradingDay(d) &&
                !(d !in held && d !in indexDays && indexFirst != null && indexLast != null && d > indexFirst && d < indexLast)
            // Whether the bars reach the last finished session: if not, a gap at the end is a wait.
            val current = days.isNotEmpty() && days.last() >= MarketClock.lastFinal(nowMillis).first
            // Newest first: on a day with two, the one given before the close is the older.
            val newest = compareByDescending<ScoreMark> { it.day }.thenBy { ScoreLedger.givenBeforeClose(it) }
            val calls = marks.filter { it.verdict != Verdict.UNKNOWN && !it.later }.sortedWith(newest).mapNotNull { mark ->
                val day = runCatching { LocalDate.parse(mark.day) }.getOrNull() ?: return@mapNotNull null
                val dayOver = MarketClock.isFinalDaily(MarketClock.closeMillis(day), nowMillis)
                val rest = restOfDay(mark, day, dayOver, series, days, ::trades)
                val start = PredictionReview.startOf(mark, day, series, days, index)
                // Until the day's own bar is in, only a score from before the bell is sure of its start.
                val countedFrom = start?.from?.takeIf {
                    day in held || !trades(day) || (PredictionReview.takenAt(mark) ?: Long.MAX_VALUE) < MarketClock.openMillis(day)
                }
                // Any start but the day's close takes in the rest of that day.
                val against = (countedFrom == null || countedFrom == CountedFrom.DAY_CLOSE) && against(mark.verdict, rest)
                val from = days.indexOfLast { it <= day }
                if (from < 0 || days[from] < day.minusDays(BASE_DAYS)) {
                    val late = days.isNotEmpty() && from == days.lastIndex && !current
                    return@mapNotNull PastCall(
                        mark,
                        if (late) NextSession.NotInYet else NextSession.NoPrices,
                        if (late) FiveSessions.NotInYet else FiveSessions.NoPrices,
                        rest, against, countedFrom = countedFrom,
                    )
                }
                val base = series[from]
                // Sessions the calendar says are over, to tell a wait from a gap in the bars.
                // The mark's own day is the first of the five when the count starts before its close.
                val own = if (start?.early == true) 1 else 0
                val over = sessionsOver(day, nowMillis, ::trades) + own
                val done = series.lastIndex - from + own
                // The mark's own day, or for a shut one the session before it.
                val baseHeld = !dayOver || days[from] >= tradingDay(day, -1, ::trades)

                val next = series.getOrNull(from + 1)
                val move = next?.let { PredictionReview.percent(base.close, it.close) }
                val nextSession = when {
                    next == null && over == 0 -> NextSession.Pending
                    next == null -> if (current) NextSession.Missing else NextSession.NotInYet
                    // A special weekend session comes before the next trading day, and counts.
                    !baseHeld || days[from + 1] > tradingDay(day.plusDays(1), 1, ::trades) || move == null -> NextSession.Missing
                    else -> NextSession.Moved(move, gap(base, next))
                }

                val five = if (done < PredictionReview.SESSIONS) {
                    when {
                        over > done && !current -> FiveSessions.NotInYet
                        over >= PredictionReview.SESSIONS -> FiveSessions.Missing
                        else -> FiveSessions.Pending(done)
                    }
                } else {
                    val to = from + PredictionReview.SESSIONS - own
                    val judged = PredictionReview.judge(
                        listOf(mark), mapOf(mark.symbol to series), nifty, mapOf(mark.symbol to stories), nowMillis,
                    ).singleOrNull()
                    val moved = PredictionReview.percent(start?.price, series[to].close)
                    val dayMissing = generateSequence(days[from].plusDays(1)) { it.plusDays(1) }.takeWhile { it <= days[to] }
                        .any { trades(it) && it !in held }
                    when {
                        judged != null -> FiveSessions.Judged(judged, dayMissing)
                        moved != null -> FiveSessions.NoNifty(moved, dayMissing)
                        else -> FiveSessions.NoPrices
                    }
                }
                PastCall(mark, nextSession, five, rest, against, fromOwnClose = days[from] == day || !dayOver, countedFrom = countedFrom)
            }
            return PastCalls(
                calls,
                pricesRead = series.isNotEmpty(),
                niftyRead = nifty.isNotEmpty(),
                onlyUnknown = marks.isNotEmpty() && marks.all { it.verdict == Verdict.UNKNOWN },
            )
        }

        private fun restOfDay(
            mark: ScoreMark, day: LocalDate, dayOver: Boolean, series: List<Candle>, days: List<LocalDate>,
            trades: (LocalDate) -> Boolean,
        ): RestOfDay? {
            // An after-close score was given on the day's final price: nothing was left of it.
            if (mark.swept) return null
            val at = days.indexOf(day)
            if (at < 0) {
                return when {
                    !trades(day) -> null
                    !dayOver -> RestOfDay.Pending
                    days.isEmpty() -> null
                    days.last() < day -> RestOfDay.NotInYet
                    else -> RestOfDay.Missing
                }
            }
            val bar = series[at]
            val before = series.getOrNull(at - 1)?.takeIf { days[at - 1] >= tradingDay(day.minusDays(1), -1, trades) }
            if (ScoreLedger.onScale(mark.price, bar, before)) return PredictionReview.percent(mark.price, bar.close)?.let { RestOfDay.FromScore(it, mark.price) }
            return PredictionReview.percent(before?.close, bar.close)?.let { RestOfDay.WholeDay(it) } ?: RestOfDay.Missing
        }

        private fun against(verdict: Verdict, rest: RestOfDay?): Boolean {
            val move = (rest as? RestOfDay.FromScore)?.movePercent ?: return false
            return when (verdict) {
                Verdict.STRONG, Verdict.FAVOURABLE -> move <= -PredictionReview.CLOSE_PERCENT
                Verdict.WEAK, Verdict.AVOID -> move >= PredictionReview.CLOSE_PERCENT
                Verdict.NEUTRAL, Verdict.UNKNOWN -> false
            }
        }

        /** [day] if the exchange trades on it, else the nearest day that does, going [step] at a time. */
        private fun tradingDay(day: LocalDate, step: Long, trades: (LocalDate) -> Boolean): LocalDate =
            generateSequence(day) { it.plusDays(step) }.first(trades)

        /** The opening gap, only from an open that lies inside its own day's range. */
        private fun gap(base: Candle, next: Candle): Double? =
            if (next.open < next.low || next.open > next.high) null else PredictionReview.percent(base.close, next.open)

        /** Trading days after [day] whose bar should be final by now, counted as far as a call needs. */
        private fun sessionsOver(day: LocalDate, nowMillis: Long, trades: (LocalDate) -> Boolean): Int {
            var next = day.plusDays(1)
            var over = 0
            while (over < PredictionReview.SESSIONS && MarketClock.isFinalDaily(MarketClock.closeMillis(next), nowMillis)) {
                if (trades(next)) over++
                next = next.plusDays(1)
            }
            return over
        }
    }
}

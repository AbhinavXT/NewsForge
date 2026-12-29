package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.model.CategoryGroup
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/** Where the move a score is judged on starts, for the stock and the Nifty alike. */
enum class CountedFrom(val text: String) {
    SCORE("from the price when scored"),
    DAY_CLOSE("from that day's close"),
    /**
     * The last close before the score, where the kept price is not it: a pre-open price, a split
     * since, or a day with no session.
     */
    CLOSE_BEFORE("from the close before"),
}

/** One kept score, five sessions on: what it called, what happened, and the news in between. */
data class JudgedCall(
    val mark: ScoreMark,
    val movePercent: Double,
    /** The move beyond the Nifty's over the same sessions: what the call is judged on. */
    val excessPercent: Double,
    /** Tone of the company's own news that came out after the score. */
    val newsTone: Tone,
    val headline: String?,
    val countedFrom: CountedFrom = CountedFrom.DAY_CLOSE,
    /** When the counted stretch began and ended; without them, the day's close and a week on. */
    val fromMillis: Long? = null,
    val untilMillis: Long? = null,
) {
    /** +1 when the score said stronger than the market, −1 weaker, 0 no view. */
    val call: Int
        get() = when (mark.verdict) {
            Verdict.STRONG, Verdict.FAVOURABLE -> 1
            Verdict.WEAK, Verdict.AVOID -> -1
            Verdict.NEUTRAL, Verdict.UNKNOWN -> 0
        }

    /** Null when there was no view, or the stock ended too close to the market to say. */
    val correct: Boolean?
        get() = if (call == 0 || abs(excessPercent) < PredictionReview.CLOSE_PERCENT) null else excessPercent.sign.toInt() == call

    private val newsSign: Int
        get() = when (newsTone) {
            Tone.POSITIVE -> 1
            Tone.NEGATIVE -> -1
            Tone.NEUTRAL -> 0
        }

    /** Later news pointed the way the price went, so the score could not have known. */
    val newsExplains: Boolean get() = newsSign != 0 && newsSign == excessPercent.sign.toInt()

    val why: String
        get() = when (correct) {
            null -> "Too close to the Nifty to call"
            true -> if (newsExplains) "Right, helped by later news" else "Right on the evidence it had"
            false -> if (newsExplains) "Wrong: later news went against it" else "Wrong, and no later news explains it"
        }
}

/** What the judged calls say about one pillar, and how far its weight should move. */
data class PillarLesson(
    val pillar: Pillar,
    val checked: Int,
    val correlation: Double?,
    /** Applied to the pillar's weight; 1 leaves it alone. */
    val multiplier: Double,
)

data class PredictionReport(
    val calls: List<JudgedCall>,
    val lessons: List<PillarLesson>,
    /** Whether the new weights did better on later calls they never saw; null before that can be tried. */
    val passedTest: Boolean?,
    val news: List<NewsLesson>,
) {
    /** Clear calls per verdict, as right to wrong. */
    val record: Map<Verdict, Pair<Int, Int>>
        get() = calls.filter { it.correct != null }.groupBy { it.mark.verdict }
            .mapValues { (_, c) -> c.count { it.correct == true } to c.count { it.correct == false } }
    /** How many scoring days each band's clear calls came from. */
    val recordDays: Map<Verdict, Int>
        get() = calls.filter { it.correct != null }.groupBy { it.mark.verdict }
            .mapValues { (_, c) -> c.map { it.mark.day }.distinct().size }
    val right: Int get() = calls.count { it.correct == true }
    val wrong: Int get() = calls.count { it.correct == false }
    val wrongByNews: Int get() = calls.count { it.correct == false && it.newsExplains }
    val days: Int get() = calls.map { it.mark.day }.distinct().size
}

/**
 * Checks each score the app gave against what the stock did next, reads the news that came
 * out in between, and turns the record into small changes to the pillars' weights.
 */
object PredictionReview {

    const val SESSIONS = 5
    const val CLOSE_PERCENT = 1.0
    const val MIN_CHECKS = 60
    /** Different scoring days. Stocks swept together share one every [SESSIONS], so this is about two months. */
    const val MIN_DAYS = 8
    /** Bounds on a learned weight: a few months of one market must not rewrite the score. */
    private const val MIN_MULTIPLIER = 0.5
    private const val MAX_MULTIPLIER = 1.5
    private const val MIN_T = 2.0
    private const val SHRINK = 100.0
    private const val OUTLIER_PERCENT = 15.0
    private const val TRAIN_SHARE = 0.7
    private const val MIN_TEST = 20
    private const val MIN_GAIN = 0.005

    fun report(
        marks: List<ScoreMark>,
        bars: Map<String, List<Candle>>,
        nifty: List<Pair<Long, Double>>,
        stories: Map<String, List<StoryFact>>,
        nowMillis: Long,
    ): PredictionReport {
        val calls = judge(marks, bars, nifty, stories, nowMillis)
        val (lessons, passed) = tested(calls)
        return PredictionReport(calls, lessons, passed, NewsLearning.learn(stories, bars, nifty, nowMillis))
    }

    /**
     * The lessons, kept only if they earn it: learned on the older calls, they must rank
     * the newer ones better than the shipped weights do. Otherwise nothing moves.
     */
    fun tested(calls: List<JudgedCall>): Pair<List<PillarLesson>, Boolean?> {
        val all = learn(calls)
        val unmoved = all.map { it.copy(multiplier = 1.0) }
        val usable = calls.filter { it.mark.pillars.isNotEmpty() }
        val days = usable.map { LocalDate.parse(it.mark.day) }.distinct().sorted()
        if (days.isEmpty()) return unmoved to null
        val cut = days[(days.size * TRAIN_SHARE).toInt()]
        val test = usable.filter { LocalDate.parse(it.mark.day) >= cut }
        // A training window has to be over before the first test window starts: they share no session.
        fun from(c: JudgedCall) = c.fromMillis ?: closeOf(LocalDate.parse(c.mark.day))
        fun until(c: JudgedCall) = c.untilMillis ?: closeOf(LocalDate.parse(c.mark.day).plusDays(7))
        val testFrom = test.minOf(::from)
        val train = usable.filter { LocalDate.parse(it.mark.day) < cut && until(it) <= testFrom }
        val moved = learn(train).filter { it.multiplier != 1.0 }
        if (moved.isEmpty() || test.size < MIN_TEST) return unmoved to null
        val excess = test.map { trim(it.excessPercent) }
        val even = test.map { 1.0 }
        fun fit(weights: Map<Pillar, Double>?) = correlation(test.map { rescore(it.mark.pillars, weights) }, excess, even)
        val before = fit(null) ?: return unmoved to null
        val after = fit(moved.associate { it.pillar to it.pillar.weight * it.multiplier }) ?: return unmoved to null
        return if (after > before + MIN_GAIN) all to true else unmoved to false
    }

    private fun rescore(scores: Map<Pillar, Int>, weights: Map<Pillar, Double>?): Double {
        val pillars = Pillar.entries.map { PillarScore(it, scores[it], emptyList(), if (it in scores) 1.0 else 0.0) }
        return BuyStrengthScorer.blend(
            BuyStrengthScorer.layer(pillars, StrengthLayer.TRADE, weights),
            BuyStrengthScorer.layer(pillars, StrengthLayer.INVEST, weights),
            BuyStrengthScorer.tradeShare(Horizon.SWING),
        )
    }

    /** The stock's price and the Nifty's level a mark is counted from, both of one moment. */
    internal data class Start(
        val price: Double,
        val market: Double?,
        val from: CountedFrom,
        /** When the counted stretch begins. */
        val atMillis: Long,
        /** Before the close of the mark's own day, which is then the first session counted. */
        val early: Boolean = false,
    )

    /**
     * Where [mark], given on [day], is counted from: the price it was given at where the Nifty's level
     * of the same moment is known, else a close of both. Null when the bars do not reach back to it.
     * One given before the open starts at the last close, so it is also credited with the overnight gap.
     */
    internal fun startOf(
        mark: ScoreMark,
        day: LocalDate,
        series: List<Candle>,
        days: List<LocalDate>,
        index: Map<LocalDate, Double>,
    ): Start? {
        val at = days.indexOfLast { it <= day }
        if (at < 0) return null
        val bar = series[at]
        val taken = takenAt(mark)
        val open = MarketClock.openMillis(day)
        val close = closeOf(day)
        fun closing(from: CountedFrom) = Start(bar.close, index[days[at]], from, closeOf(days[at]))
        // No session that day: the close before is the price the score was given on.
        if (days[at] != day) {
            val during = MarketClock.isTradingDay(day) && taken != null && taken >= open && taken < close
            val kept = !during && ScoreLedger.near(mark.price, bar.close)
            return closing(if (kept) CountedFrom.SCORE else CountedFrom.CLOSE_BEFORE)
        }
        val dayClose = closing(CountedFrom.DAY_CLOSE)
        if (mark.swept || taken == null || taken >= close || mark.givenAtMillis >= close) return dayClose
        val before = series.getOrNull(at - 1)
        if (taken < open) {
            // The close just before, not one from the far side of a hole in the bars.
            val last = days.getOrNull(at - 1) ?: return dayClose
            val level = index[last]
            if (before == null || level == null || last < day.minusDays(5) || index.keys.any { it > last && it < day }) return dayClose
            val from = if (ScoreLedger.near(mark.price, before.close)) CountedFrom.SCORE else CountedFrom.CLOSE_BEFORE
            return Start(before.close, level, from, closeOf(last), early = true)
        }
        val level = mark.nifty ?: return dayClose
        if (!ScoreLedger.onScale(mark.price, bar, before)) return dayClose
        return Start(mark.price, level, CountedFrom.SCORE, taken, early = true)
    }

    /**
     * Where the window of a mark ends, as a place in the bars: the fifth session, the mark's own day
     * counting as the first when the start is before its close.
     */
    internal fun endOf(at: Int, start: Start): Int = at + SESSIONS - if (start.early) 1 else 0

    /**
     * Every mark whose five sessions are over, newest first. Per stock the windows do not
     * overlap: a stock scored daily would otherwise count one move five times. The scores given
     * before a day's close are placed first; the others fill what room is left.
     *
     * A window starts where [startOf] says and ends at the close [endOf] says. A kept price is used
     * only while it is on the bars' scale, so a split (which restates the bars) is not read as a crash.
     */
    fun judge(
        marks: List<ScoreMark>,
        bars: Map<String, List<Candle>>,
        nifty: List<Pair<Long, Double>>,
        stories: Map<String, List<StoryFact>>,
        nowMillis: Long,
    ): List<JudgedCall> {
        val index = nifty.associate { dayOf(it.first) to it.second }
        return marks.filter { it.verdict != Verdict.UNKNOWN && !it.later }.groupBy { it.symbol }.flatMap { (symbol, own) ->
            val series = bars[symbol].orEmpty()
            val days = series.map { dayOf(it.openTimeMillis) }
            val taken = ArrayList<LongRange>()
            val (given, others) = own.sortedBy { it.day }.partition { ScoreLedger.givenBeforeClose(it) }
            (given + others).mapNotNull { mark ->
                val day = runCatching { LocalDate.parse(mark.day) }.getOrNull() ?: return@mapNotNull null
                val from = days.indexOfLast { it <= day }
                // The bars must reach back to the mark.
                if (from < 0 || days[from] < day.minusDays(5)) return@mapNotNull null
                val start = startOf(mark, day, series, days, index) ?: return@mapNotNull null
                val to = endOf(from, start)
                val end = if (to > days.lastIndex) Long.MAX_VALUE else closeOf(days[to])
                // The last bar is half formed until it is final.
                val over = to <= days.lastIndex && MarketClock.isFinalDaily(series[to].openTimeMillis, nowMillis)
                if (taken.any { start.atMillis < it.last && it.first < end }) return@mapNotNull null
                // Not over: a given score holds its place, so that nothing judged now gives way to it later.
                val given = ScoreLedger.givenBeforeClose(mark)
                if (!over) {
                    if (given) taken += start.atMillis..Long.MAX_VALUE
                    return@mapNotNull null
                }
                // Before the closes are asked for: one still to arrive must not let another call in first.
                if (given) taken += start.atMillis..end
                val move = percent(start.price, series[to].close) ?: return@mapNotNull null
                val market = percent(start.market, index[days[to]]) ?: return@mapNotNull null
                if (!given) taken += start.atMillis..end
                // News from before the counted stretch moved nothing that is counted.
                val (tone, headline) = newsBetween(stories[symbol].orEmpty(), maxOf(givenAt(mark, day), start.atMillis), end)
                JudgedCall(mark, move, move - market, tone, headline, start.from, start.atMillis, end)
            }
        }.sortedByDescending { it.mark.day }
    }

    /** When the mark's price was taken; one read off the daily bars has only the time it was given. */
    internal fun takenAt(mark: ScoreMark): Long? = mark.pricedAtMillis.takeIf { it > 0 } ?: mark.givenAtMillis.takeIf { it > 0 }

    /** When the score was given, as far as is known: what came out later it could not have seen. */
    private fun givenAt(mark: ScoreMark, day: LocalDate): Long {
        if (mark.givenAtMillis > 0) return mark.givenAtMillis
        val taken = mark.pricedAtMillis.takeIf { it > 0 } ?: return closeOf(day)
        return if (mark.swept) maxOf(taken, closeOf(day)) else taken
    }

    /**
     * The net tone of the company's own events. General stories and broker calls are left
     * out: "shares surge 5%" repeats the price move rather than explaining it.
     */
    private fun newsBetween(stories: List<StoryFact>, after: Long, until: Long): Pair<Tone, String?> {
        val toned = stories
            .filter { it.publishedAt in (after + 1)..until && isCompanyEvent(it) }
            .map { it to Tones.of(it.title, it.category) }
        val good = toned.count { it.second == Tone.POSITIVE }
        val bad = toned.count { it.second == Tone.NEGATIVE }
        val net = if (good > bad) Tone.POSITIVE else if (bad > good) Tone.NEGATIVE else Tone.NEUTRAL
        val headline = if (net == Tone.NEUTRAL) null else toned.filter { it.second == net }.maxByOrNull { it.first.outlets }?.first?.title
        return net to headline
    }

    /**
     * Per pillar, whether its score lined up with what the stocks did. A weight moves only
     * after [MIN_CHECKS] checks over [MIN_DAYS] days, and only when the link is unlikely to
     * be luck. A window with fresh news either way counts half: the news, which the score
     * had not seen, moved the price as much as the evidence did.
     */
    fun learn(calls: List<JudgedCall>): List<PillarLesson> = Pillar.entries.map { p ->
        val rows = calls.filter { p in it.mark.pillars }
        val w = rows.map { if (it.newsTone == Tone.NEUTRAL) 1.0 else 0.5 }
        val r = correlation(
            rows.map { it.mark.pillars.getValue(p).toDouble() },
            rows.map { trim(it.excessPercent) },
            w,
        )
        val enough = rows.size >= MIN_CHECKS && rows.map { it.mark.day }.distinct().size >= MIN_DAYS
        val multiplier = if (r == null || !enough) 1.0 else {
            val n = w.sum() * w.sum() / w.sumOf { it * it }
            val t = r * sqrt((n - 2) / (1 - r * r).coerceAtLeast(1e-9))
            if (abs(t) < MIN_T) 1.0 else (1 + 2 * r * n / (n + SHRINK)).coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)
        }
        PillarLesson(p, rows.size, r, multiplier)
    }

    private fun correlation(x: List<Double>, y: List<Double>, w: List<Double>): Double? {
        if (x.size < 3) return null
        val total = w.sum()
        val mx = x.indices.sumOf { w[it] * x[it] } / total
        val my = y.indices.sumOf { w[it] * y[it] } / total
        val xx = x.indices.sumOf { w[it] * (x[it] - mx) * (x[it] - mx) }
        val yy = y.indices.sumOf { w[it] * (y[it] - my) * (y[it] - my) }
        if (xx <= 1e-9 || yy <= 1e-9) return null
        return x.indices.sumOf { w[it] * (x[it] - mx) * (y[it] - my) } / sqrt(xx * yy)
    }

    internal fun isCompanyEvent(s: StoryFact): Boolean =
        s.category.group == CategoryGroup.MOVERS || s.category.group == CategoryGroup.RESULTS

    /** One freak move must not decide a lesson. */
    internal fun trim(percent: Double): Double = percent.coerceIn(-OUTLIER_PERCENT, OUTLIER_PERCENT)

    internal fun percent(from: Double?, to: Double?): Double? =
        if (from == null || to == null || from <= 0 || to <= 0) null else (to / from - 1) * 100

    internal fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    internal fun closeOf(day: LocalDate): Long = day.atTime(MarketClock.CLOSE_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
}

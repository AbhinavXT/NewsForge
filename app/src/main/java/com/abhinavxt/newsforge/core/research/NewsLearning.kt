package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import java.time.LocalDate
import kotlin.math.sqrt

/** What one kind of news went on to do, and how far the News pillar should trust it. */
data class NewsLesson(
    val category: Category,
    val events: Int,
    /** Mean move beyond the Nifty in the news's own direction, points; below zero means it reversed. */
    val follow: Double,
    /** Share of events where the stock kept going the way the news pointed. */
    val followRate: Double,
    /** Applied to this kind's say in the News pillar; 1 leaves it alone. */
    val multiplier: Double,
)

/**
 * Learns which kinds of news are still worth something once they are public.
 *
 * Measured from the first close after the story to five sessions later, because that is
 * when the score speaks: good news the market has fully paid for by that close earns
 * nothing here, however big the day itself was.
 */
object NewsLearning {
    const val MIN_EVENTS = 30
    private const val MIN_DAYS = 8

    private class Event(val entry: LocalDate, val follow: Double)

    fun learn(
        stories: Map<String, List<StoryFact>>,
        bars: Map<String, List<Candle>>,
        nifty: List<Pair<Long, Double>>,
        nowMillis: Long,
    ): List<NewsLesson> {
        val index = nifty.associate { PredictionReview.dayOf(it.first) to it.second }
        val events = HashMap<Category, MutableList<Event>>()
        for ((symbol, own) in stories) {
            val series = bars[symbol].orEmpty()
            val days = series.map { PredictionReview.dayOf(it.openTimeMillis) }
            val closes = days.map(PredictionReview::closeOf)
            for ((category, kind) in own.filter { PredictionReview.isCompanyEvent(it) }.groupBy { it.category }) {
                // One event per five sessions: a week of follow-ups on one order is one order.
                var freeFrom = 0
                for (story in kind.sortedBy { it.publishedAt }) {
                    val sign = when (Tones.of(story.title, category)) {
                        Tone.POSITIVE -> 1
                        Tone.NEGATIVE -> -1
                        Tone.NEUTRAL -> continue
                    }
                    val from = closes.indexOfFirst { it >= story.publishedAt }
                    val to = from + PredictionReview.SESSIONS
                    // Older than the bars, or its sessions are not over yet.
                    if (from < 1 || from < freeFrom || to > days.lastIndex || closes[to] > nowMillis) continue
                    val move = PredictionReview.percent(series[from].close, series[to].close) ?: continue
                    val market = PredictionReview.percent(index[days[from]], index[days[to]]) ?: continue
                    freeFrom = to
                    events.getOrPut(category) { ArrayList() } +=
                        Event(days[from], sign * PredictionReview.trim(move - market))
                }
            }
        }
        return events.map { (category, list) -> lesson(category, list) }.sortedByDescending { it.events }
    }

    private fun lesson(category: Category, events: List<Event>): NewsLesson {
        val mean = events.map { it.follow }.average()
        val sd = sqrt(events.sumOf { (it.follow - mean) * (it.follow - mean) } / (events.size - 1).coerceAtLeast(1))
        val enough = events.size >= MIN_EVENTS && events.map { it.entry }.distinct().size >= MIN_DAYS && sd > 1e-9
        val t = if (enough) mean / (sd / sqrt(events.size.toDouble())) else 0.0
        return NewsLesson(
            category, events.size, mean, events.count { it.follow > 0 }.toDouble() / events.size,
            // Two standard errors move the trust by a quarter, four or more by the full half.
            if (t < 2 && t > -2) 1.0 else (1 + t / 8).coerceIn(0.5, 1.5),
        )
    }
}

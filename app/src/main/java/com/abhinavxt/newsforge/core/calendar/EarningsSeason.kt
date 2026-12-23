package com.abhinavxt.newsforge.core.calendar

import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.tag.Tone
import kotlin.math.abs

/** How a stock has usually taken its numbers, over the results the phone holds. */
data class ReactionStats(
    val quarters: Int,
    /** Mean size of the first session's move, either way: the gap to budget for. */
    val averageAbsDayMove: Double,
    val averageDayMove: Double,
    /** Share of results the stock rose on. */
    val upShare: Double,
    /** Share where the week's move kept the day's direction: whether reactions stick. */
    val heldShare: Double?,
)

/** One company due to report. */
data class UpcomingResult(
    val symbol: String,
    val dateMillis: Long,
    val followed: Boolean,
    val reaction: ReactionStats?,
)

/** One company that has just reported. */
data class ReportedResult(
    val symbol: String,
    val headline: String,
    val source: String,
    val publishedAt: Long,
    val tone: Tone,
    val stories: Int,
    val followed: Boolean,
    /** Today's move, where a quote is held. */
    val movePercent: Double?,
    val link: String,
) {
    /**
     * Whether the price agrees with the headline. A beat sold off is the most informative
     * reaction there is: the number was expected, or the detail under it is worse.
     */
    val disagreement: Boolean
        get() = movePercent != null && abs(movePercent) >= 1.0 &&
            ((tone == Tone.POSITIVE && movePercent < 0) || (tone == Tone.NEGATIVE && movePercent > 0))
}

object EarningsSeason {

    fun reaction(events: List<ResultsEvent>): ReactionStats? {
        val days = events.mapNotNull { it.dayMovePercent }
        if (days.isEmpty()) return null
        val held = events.filter { it.dayMovePercent != null && it.weekMovePercent != null && abs(it.dayMovePercent) > 0.1 }
        return ReactionStats(
            quarters = days.size,
            averageAbsDayMove = days.map { abs(it) }.average(),
            averageDayMove = days.average(),
            upShare = days.count { it > 0 }.toDouble() / days.size,
            heldShare = held.takeIf { it.isNotEmpty() }?.let { list ->
                list.count { (it.dayMovePercent!! > 0) == (it.weekMovePercent!! > 0) }.toDouble() / list.size
            },
        )
    }

    /** Followed names first, then by date. */
    fun order(rows: List<UpcomingResult>): List<UpcomingResult> =
        rows.sortedWith(compareByDescending<UpcomingResult> { it.followed }.thenBy { it.dateMillis })
}

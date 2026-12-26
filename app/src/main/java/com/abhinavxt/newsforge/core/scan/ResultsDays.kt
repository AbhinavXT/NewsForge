package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** A board meeting for results as the calendar keeps it. [seenAt] is when NSE's list last held the notice. */
data class ResultsMeeting(val dateMillis: Long, val seenAt: Long, val title: String = "")

/** `resultsin` and `resultsago`: calendar days in India, 0 on the day, absent when no such meeting is kept. */
object ResultsDays {
    /** Notices this close are of one quarter's meeting, which moved. */
    private const val SAME_MEETING_DAYS = 30
    private val CALLED_OFF = Regex("meeting.{0,30}cancel|cancel.{0,30}meeting", RegexOption.IGNORE_CASE)

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    // shortcut: a moved date is told only by the old notice leaving NSE's list, as the calendar keeps no
    // notice date. If NSE lists both, both count; keeping the notice's date needs a schema change.
    fun of(meetings: List<ResultsMeeting>, nowMillis: Long): Map<Formula.Fact, Double> {
        val off = meetings.filter { CALLED_OFF.containsMatchIn(it.title) }.mapTo(HashSet()) { day(it.dateMillis) }
        val dates = meetings.filter { old ->
            val date = day(old.dateMillis)
            // Gone from the list before its day, while a notice for another day near it was still there.
            val moved = day(old.seenAt) < date && meetings.any { it.seenAt > old.seenAt && abs(ChronoUnit.DAYS.between(date, day(it.dateMillis))) <= SAME_MEETING_DAYS }
            date !in off && !moved
        }.map { day(it.dateMillis) }
        val today = day(nowMillis)
        return buildMap {
            dates.filter { it >= today }.minOrNull()?.let { put(Formula.Fact.RESULTS_IN, ChronoUnit.DAYS.between(today, it).toDouble()) }
            dates.filter { it <= today }.maxOrNull()?.let { put(Formula.Fact.RESULTS_AGO, ChronoUnit.DAYS.between(it, today).toDouble()) }
        }
    }
}

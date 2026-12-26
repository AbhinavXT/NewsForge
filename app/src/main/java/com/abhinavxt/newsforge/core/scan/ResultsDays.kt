package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** A board meeting for results as the calendar keeps it. [seenAt] is when its notice was first seen. */
data class ResultsMeeting(val dateMillis: Long, val seenAt: Long, val title: String = "")

/** `resultsin` and `resultsago`: calendar days in India, 0 on the day, absent when no such meeting is kept. */
object ResultsDays {
    /** Dates this close are of one quarter's meeting, which moved. */
    private const val SAME_MEETING_DAYS = 45
    private val CALLED_OFF = Regex("meeting.{0,30}cancel|cancel.{0,30}meeting", RegexOption.IGNORE_CASE)

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /**
     * Whether [new] gives another date for the meeting of [old]: seen later, while [old]'s day had not
     * passed, so that a held meeting is never dropped. Of two first seen together, the earlier date stands.
     */
    private fun replaces(new: ResultsMeeting, old: ResultsMeeting): Boolean {
        val was = day(old.dateMillis)
        val now = day(new.dateMillis)
        return was != now && abs(ChronoUnit.DAYS.between(was, now)) <= SAME_MEETING_DAYS && was >= day(new.seenAt) &&
            (new.seenAt > old.seenAt || new.seenAt == old.seenAt && now < was && now >= day(new.seenAt))
    }

    // shortcut: a meeting moved and then moved back keeps the middle date, as the first notice is the
    // same row again. Telling that needs both first and last sight of each notice, a schema change.
    fun of(meetings: List<ResultsMeeting>, nowMillis: Long): Map<Formula.Fact, Double> {
        val off = meetings.filter { CALLED_OFF.containsMatchIn(it.title) }.mapTo(HashSet()) { day(it.dateMillis) }
        val standing = meetings.filter { day(it.dateMillis) !in off }
        val dates = standing.filter { old -> standing.none { replaces(it, old) } }.map { day(it.dateMillis) }
        val today = day(nowMillis)
        return buildMap {
            dates.filter { it >= today }.minOrNull()?.let { put(Formula.Fact.RESULTS_IN, ChronoUnit.DAYS.between(today, it).toDouble()) }
            dates.filter { it <= today }.maxOrNull()?.let { put(Formula.Fact.RESULTS_AGO, ChronoUnit.DAYS.between(it, today).toDouble()) }
        }
    }
}

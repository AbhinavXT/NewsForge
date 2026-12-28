package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import java.time.Instant
import java.time.LocalTime

/** Which companies to ask NSE about for a new quarter's figures, and when. */
object ResultsSchedule {
    /** Asked about from the day before its results meeting to this many days after. */
    private const val DAYS_BEFORE = 1
    private const val DAYS_AFTER = 3
    const val ASK_GAP_MS = 60L * 60 * 1000
    const val SLOW_GAP_MS = 4 * ASK_GAP_MS

    /** How long after a meeting or a story it is asked about every [ASK_GAP_MS]. */
    private const val FRESH_MS = 6 * ASK_GAP_MS

    /** Meetings are mostly listed by day alone, at midnight; results come from about this hour. */
    private val USUAL_TIME: LocalTime = LocalTime.of(14, 0)
    const val PER_RUN = 6
    private const val NIGHT_FROM = 22
    private const val NIGHT_UNTIL = 8

    private fun meetingDue(meetings: List<ResultsMeeting>, nowMillis: Long): Boolean {
        val days = ResultsDays.of(meetings, nowMillis)
        val ahead = days[Formula.Fact.RESULTS_IN]
        val ago = days[Formula.Fact.RESULTS_AGO]
        return ahead != null && ahead <= DAYS_BEFORE || ago != null && ago <= DAYS_AFTER
    }

    private fun justMet(meetings: List<ResultsMeeting>, nowMillis: Long): Boolean {
        if (ResultsDays.of(meetings, nowMillis)[Formula.Fact.RESULTS_AGO] != 0.0) return false
        val today = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate()
        return meetings.any {
            val at = Instant.ofEpochMilli(it.dateMillis).atZone(MarketClock.ZONE)
            val time = at.toLocalTime().takeIf { t -> t != LocalTime.MIDNIGHT } ?: USUAL_TIME
            at.toLocalDate() == today && nowMillis - today.atTime(time).atZone(MarketClock.ZONE).toInstant().toEpochMilli() in 0 until FRESH_MS
        }
    }

    /** A company to ask about; [hourly] when it is in its busy hours. */
    data class Due(val symbol: String, val hourly: Boolean)

    /** Nothing but busy hours is worth asking about overnight. */
    private fun overnight(nowMillis: Long): Boolean {
        val hour = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).hour
        return hour >= NIGHT_FROM || hour < NIGHT_UNTIL
    }

    /**
     * The companies to ask about now: the busy ones first, then those waiting longest.
     *
     * Asked about every hour in the six hours after its meeting or story, else every four, and not from 22:00 to 08:00.
     *
     * @param reported companies with a results filing lately in the news, whatever the calendar says, and when.
     * @param pressing companies to ask about every hour for another reason.
     * @param asked when each was last asked about.
     * @param done companies whose figures for the last ended quarter are already in.
     */
    fun due(
        followed: Set<String>,
        meetings: Map<String, List<ResultsMeeting>>,
        reported: Map<String, Long>,
        asked: (String) -> Long,
        done: (String) -> Boolean,
        nowMillis: Long,
        pressing: (String) -> Boolean = { false },
    ): List<Due> = followed
        .filter { it in reported || meetingDue(meetings[it].orEmpty(), nowMillis) }
        .filterNot(done)
        .map {
            val hourly = pressing(it) || reported[it]?.let { at -> nowMillis - at in 0 until FRESH_MS } == true ||
                justMet(meetings[it].orEmpty(), nowMillis)
            Due(it, hourly)
        }
        .filter { it.hourly || !overnight(nowMillis) }
        // One asked in the future was asked before the clock was set back.
        .filter { nowMillis - asked(it.symbol) >= (if (it.hourly) ASK_GAP_MS else SLOW_GAP_MS) || asked(it.symbol) > nowMillis }
        .sortedWith(compareBy<Due> { !it.hourly }.thenBy { asked(it.symbol) }.thenBy { it.symbol })
        .take(PER_RUN)
}

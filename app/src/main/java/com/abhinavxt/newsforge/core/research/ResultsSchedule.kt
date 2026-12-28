package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ResultsDays
import com.abhinavxt.newsforge.core.scan.ResultsMeeting

/** Which companies to ask NSE about for a new quarter's figures, and when. */
object ResultsSchedule {
    /** Asked about from the day before its results meeting to this many days after. */
    private const val DAYS_BEFORE = 1
    private const val DAYS_AFTER = 3
    const val ASK_GAP_MS = 60L * 60 * 1000
    const val PER_RUN = 6

    private fun meetingDue(meetings: List<ResultsMeeting>, nowMillis: Long): Boolean {
        val days = ResultsDays.of(meetings, nowMillis)
        val ahead = days[Formula.Fact.RESULTS_IN]
        val ago = days[Formula.Fact.RESULTS_AGO]
        return ahead != null && ahead <= DAYS_BEFORE || ago != null && ago <= DAYS_AFTER
    }

    /**
     * The companies to ask about now, those waiting longest first.
     *
     * @param reported companies with a results filing lately in the news, whatever the calendar says.
     * @param asked when each was last asked about.
     * @param done companies whose figures for the last ended quarter are already in.
     */
    fun due(
        followed: Set<String>,
        meetings: Map<String, List<ResultsMeeting>>,
        reported: Set<String>,
        asked: (String) -> Long,
        done: (String) -> Boolean,
        nowMillis: Long,
    ): List<String> = followed
        .filter { it in reported || meetingDue(meetings[it].orEmpty(), nowMillis) }
        .filterNot(done)
        // One asked in the future was asked before the clock was set back.
        .filter { nowMillis - asked(it) >= ASK_GAP_MS || asked(it) > nowMillis }
        .sortedWith(compareBy<String> { asked(it) }.thenBy { it })
        .take(PER_RUN)
}

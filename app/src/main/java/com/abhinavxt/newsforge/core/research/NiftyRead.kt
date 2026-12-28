package com.abhinavxt.newsforge.core.research

import java.time.LocalDate

/** The Nifty's closes as last read, and the last finished session at that time. */
data class NiftyRead(val session: LocalDate, val closes: List<Pair<Long, Double>>, val atMillis: Long) {

    private val complete = closes.any { ScoreLedger.dayOf(it.first) == session.toString() }

    /** Another session has finished, or this answer lacked its close and [RETRY_MS] have gone by. */
    fun due(session: LocalDate, nowMillis: Long): Boolean =
        this.session != session || !complete && nowMillis - atMillis >= RETRY_MS

    companion object {
        const val RETRY_MS = 15L * 60 * 1000

        /** What to hold after [answer]. An empty one is a failed read: [held] stays, and no wait starts. */
        fun after(held: NiftyRead?, answer: List<Pair<Long, Double>>, session: LocalDate, nowMillis: Long): NiftyRead? =
            if (answer.isEmpty()) held else NiftyRead(session, answer, nowMillis)
    }
}

package com.abhinavxt.newsforge.core.quote

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Daily bars read as the reaction to news: from the last close before a session to a close on or after it. */
internal class SessionCloses(dailyBars: List<Candle>, zone: ZoneId) {

    private val bars = dailyBars.sortedBy { it.openTimeMillis }
    private val dates: List<LocalDate> = bars.map { Instant.ofEpochMilli(it.openTimeMillis).atZone(zone).toLocalDate() }

    /**
     * The move to the close of the [sessions]th session counting from [session], in percent.
     * Null without a bar on both sides.
     */
    fun move(session: LocalDate, sessions: Int = 1): Double? {
        val base = baseBefore(session) ?: return null
        val day = dates.indexOfFirst { it >= session }
        if (day < 0) return null
        val close = bars.getOrNull(day + sessions - 1)?.close ?: return null
        return (close - base) / base * 100.0
    }

    /** The last close before [session]. */
    fun baseBefore(session: LocalDate): Double? = bars.getOrNull(dates.indexOfLast { it < session })?.close?.takeIf { it > 0 }

    /** The close of [day] itself; no other day's stands in for a missing bar. */
    fun closeOn(day: LocalDate): Double? = bars.getOrNull(dates.indexOfLast { it == day })?.close?.takeIf { it > 0 }
}

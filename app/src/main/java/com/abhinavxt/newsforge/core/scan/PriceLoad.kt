package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** How much of NSE's daily prices to load for the scans, and what the page says about it. */
object PriceLoad {
    const val FIRST = 22
    /** A year of sessions. */
    const val ALL = 253
    val STAGES = listOf(FIRST, 64, 150, ALL)
    private const val KB_A_SESSION = 130

    /**
     * Sessions to load. None for followed stocks alone, or where Zerodha's history serves the list;
     * it cannot serve [wholeMarket]. On mobile data only the first month until [restAsked].
     */
    fun wanted(listChosen: Boolean, wholeMarket: Boolean, zerodha: Boolean, unmetered: Boolean, restAsked: Boolean): Int = when {
        !listChosen || zerodha && !wholeMarket -> 0
        unmetered || restAsked -> ALL
        else -> FIRST
    }

    fun restMegabytes(held: Int): Int = ((ALL - held).coerceAtLeast(0) * KB_A_SESSION + 999) / 1000

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)
    private val DAY_OF_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(MarketClock.ZONE)

    /** "Prices loaded back to 12 Nov. This scan needs 221 sessions; 64 are loaded." The year is named when it is not [today]'s. */
    fun note(oldest: LocalDate?, held: Int, needs: Int, today: LocalDate? = null): String {
        if (oldest == null || held == 0) return "No daily prices of the market are loaded yet."
        return "Prices loaded back to ${(if (today == null || today.year == oldest.year) DAY else DAY_OF_YEAR).format(oldest)}." + shortNote(held, needs)?.let { " $it" }.orEmpty()
    }

    /** Null when the sessions loaded are enough. */
    fun shortNote(held: Int, needs: Int): String? =
        if (needs > held) "This scan needs $needs sessions; $held ${if (held == 1) "is" else "are"} loaded." else null

    /** Why loading stands still and when it goes on. */
    fun holdNote(untilMillis: Long, refused: Boolean): String =
        (if (refused) "NSE turned the last request away" else "The last prices asked for did not come") +
            ", so loading waits until ${TIME.format(Instant.ofEpochMilli(untilMillis))}."
}

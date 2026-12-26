package com.abhinavxt.newsforge.core.scan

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

    /** "Prices loaded back to 12 Nov. This scan needs 221 sessions; 64 are loaded." */
    fun note(oldest: LocalDate?, held: Int, needs: Int): String {
        if (oldest == null || held == 0) return "No daily prices of the market are loaded yet."
        val short = if (needs > held) " This scan needs $needs sessions; $held ${if (held == 1) "is" else "are"} loaded." else ""
        return "Prices loaded back to ${DAY.format(oldest)}.$short"
    }
}

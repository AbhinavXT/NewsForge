package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryRefreshTest {
    @Test
    fun aRecentAskStandsOnlyUntilASessionCloses() {
        // Friday 26 Dec 2025: 15:20 and 15:40 IST, either side of the close.
        val before = 1_766_742_600_000L
        val after = before + 20 * 60_000L
        assertFalse(askedRecently(before, after, 30 * 60_000L))
        assertTrue(askedRecently(after, after + 60_000, 30 * 60_000L))
        assertFalse(askedRecently(after, after + 31 * 60_000L, 30 * 60_000L))
    }


    private fun days(from: Int, to: Int) = (from..to).map { Candle(it * 86_400_000L, 1.0, 1.0, 1.0, 1.0, 1.0) }

    @Test
    fun aShorterButNewerHistoryReplacesAnOldOne() {
        // Five rolling years: one day further on, and two holidays fewer.
        assertTrue(replacesHistory(days(1, 1000), days(4, 1001)))
        assertTrue(replacesHistory(emptyList(), days(1, 5)))
    }

    @Test
    fun aTruncatedOrStaleHistoryDoesNot() {
        assertFalse(replacesHistory(days(1, 1000), days(800, 1001)))
        assertFalse(replacesHistory(days(1, 1000), days(1, 999)))
        assertFalse(replacesHistory(days(1, 1000), emptyList()))
    }
}

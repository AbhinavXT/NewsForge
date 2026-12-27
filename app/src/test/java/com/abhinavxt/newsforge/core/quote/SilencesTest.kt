package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SilencesTest {
    private val at = LocalDate.of(2026, 12, 24).atTime(10, 5, 7).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun `a failed retry is told with its own time, and an answer clears it`() {
        val first = Silences.note(emptyMap(), "A", answered = false, now = at)
        val again = Silences.note(first, "A", answered = false, now = at + 2_000)
        assertEquals(at + 2_000, again["A"])
        assertTrue(Silences.line(first.getValue("A"), retried = false).startsWith("NSE did not answer at 10:05:07, "))
        assertTrue(Silences.line(again.getValue("A"), retried = true).startsWith("NSE did not answer again at 10:05:09, "))
        assertEquals(emptyMap<String, Long>(), Silences.note(again, "A", answered = true, now = at))
    }
}

package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaySwingsTest {

    private fun bar(low: Double, high: Double, close: Double) = Candle(0L, close, high, low, close, 1000.0)

    @Test
    fun `a fall shared with the market bounces more often than a lone one`() {
        val shared = DaySwings.bounceChance(indexChange = -2.0, averageRange = 3.0, volumeRatio = 1.5, closeInRange = 0.4)
        val alone = DaySwings.bounceChance(indexChange = 0.5, averageRange = 3.0, volumeRatio = 1.5, closeInRange = 0.4)
        assertTrue("$shared vs $alone", shared > alone * 2)
        assertTrue(shared in 0.0..1.0)
    }

    @Test
    fun `no input pushes a run past even odds`() {
        assertTrue(DaySwings.runChance(averageRange = 12.0, todayRange = 60.0) <= 0.3)
        assertTrue(DaySwings.runChance(4.5, 10.0) > DaySwings.runChance(1.5, 1.5) * 10)
    }

    @Test
    fun `paytm's 1528 to 1633 is a run, a fade from the high is not`() {
        assertTrue(DaySwings.isRun(bar(low = 1528.0, high = 1633.0, close = 1620.0)))
        assertFalse(DaySwings.isRun(bar(low = 1528.0, high = 1633.0, close = 1535.0)))
        assertFalse(DaySwings.isRun(bar(low = 1528.0, high = 1560.0, close = 1559.0)))
    }

    @Test
    fun `own record counts only falls whose next session is known`() {
        val bars = listOf(
            bar(99.0, 101.0, 100.0), bar(94.0, 100.0, 95.0), // fell 5%
            bar(95.0, 98.5, 98.0), // bounced
            bar(92.0, 98.0, 93.0), // fell 5%
            bar(92.0, 94.0, 93.0), // did not
            bar(85.0, 93.0, 86.0), // fell, nothing after it
        )
        assertEquals(1 to 2, DaySwings.ownBounces(bars))
        assertEquals(0 to 0, DaySwings.ownBounces(emptyList()))
    }

    @Test
    fun `friday's reason is still found on monday morning`() {
        val at = { day: Int, hour: Int -> java.time.ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toInstant().toEpochMilli() }
        val story = FallStory("Acme shares fall 8% after weak results", null, "x", at(18, 11))
        assertEquals(listOf(story), DaySwings.explain(listOf(story), at(21, 14)))
        assertEquals(listOf(story), DaySwings.explain(listOf(story), at(21, 8)))
    }

    @Test
    fun `the story that gives a reason comes first, good and stale news are left out`() {
        val now = 10L * 24 * 60 * 60 * 1000
        fun story(title: String, daysAgo: Long) = FallStory(title, null, title, now - daysAgo * 24 * 60 * 60 * 1000)
        val picked = DaySwings.explain(
            listOf(
                story("Paytm wins approval for payments licence", 0),
                story("Paytm faces penalty in old case", 0),
                story("Paytm shares fall 6% after RBI order: what to know", 1),
                story("Paytm shares fall 9% after weak results", 6),
            ),
            now,
        )
        assertEquals(listOf("Paytm shares fall 6% after RBI order: what to know", "Paytm faces penalty in old case"), picked.map { it.title })
    }
}

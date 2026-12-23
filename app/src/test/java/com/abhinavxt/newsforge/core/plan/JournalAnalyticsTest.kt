package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.scan.LiveRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JournalAnalyticsTest {

    private var id = 0L

    /** A long from 100 with a stop at 98: one R is ₹2 a share. */
    private fun trade(exit: Double, closedAt: Long, setup: String = "Breakout") = JournalEntry(
        id = id++, symbol = "X", setup = setup, long = true, entry = 100.0, stop = 98.0, quantity = 10,
        openedAtMillis = closedAt - 3_600_000, exit = exit, closedAtMillis = closedAt,
    )

    @Test
    fun `report covers expectancy, drawdown and streaks`() {
        val entries = listOf(
            trade(104.0, 1_000_000_000L), // +2R, +40
            trade(98.0, 1_000_100_000L), // -1R, -20
            trade(98.0, 1_000_200_000L), // -1R, -20
            trade(106.0, 1_000_300_000L), // +3R, +60
        )
        val r = JournalAnalytics.report(entries)!!
        assertEquals(4, r.closed)
        assertEquals(0.5, r.winRate, 1e-9)
        assertEquals(0.75, r.expectancyR, 1e-9)
        assertEquals(100.0 / 40.0, r.profitFactor!!, 1e-9)
        assertEquals(60.0, r.totalRupees, 1e-9)
        assertEquals(40.0, r.maxDrawdownRupees, 1e-9)
        assertEquals(2, r.longestLossStreak)
        assertEquals(1, r.currentStreak)
        assertEquals(1.0, r.averageHoldHours!!, 1e-9)
        assertEquals(listOf(40.0, 20.0, 0.0, 60.0), r.curve.map { it.rupees })
    }

    @Test
    fun `no closed trades means no report`() {
        assertNull(JournalAnalytics.report(emptyList()))
    }

    @Test
    fun `setups pair with the scan of the same name`() {
        val stats = listOf(SetupStats("52-week high", 4, 0.25, -0.2, -500.0), SetupStats("Gut feel", 3, 0.6, 0.5, 900.0))
        val records = listOf(LiveRecord("hi52", "52 Week High", 30, mapOf(5 to (1.2 to 0.6))))
        val out = JournalAnalytics.compare(stats, records)
        assertEquals(1, out.size)
        assertEquals(0.6, out.single().paperHitRate, 1e-9)
        assertEquals(5, out.single().horizon)
    }
}

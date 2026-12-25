package com.abhinavxt.newsforge.core.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRiskTest {
    private fun trade(symbol: String, entry: Double, stop: Double, shares: Int, long: Boolean = true, exit: Double? = null) =
        JournalEntry(1, symbol, "", long, entry, stop, shares, 0L, exit)

    private val sector = { s: String -> if (s in setOf("HDFCBANK", "ICICIBANK")) "Banks" else null }

    @Test
    fun `adds up what every stop would cost, long and short`() {
        val r = OpenRisk.of(
            listOf(
                trade("HDFCBANK", 100.0, 95.0, 100), trade("INFY", 200.0, 210.0, 10, long = false),
                trade("TCS", 100.0, 90.0, 100, exit = 90.0),
            ),
            capital = 10_000.0, sectorOf = sector,
        )!!
        assertEquals(600.0, r.total, 1e-9)
        assertEquals(6.0, r.capitalPercent!!, 1e-9)
        assertEquals("HDFCBANK" to 500.0, r.stocks.first())
        assertTrue(r.warnings.isEmpty())
    }

    @Test
    fun `a stop past the entry counts as no risk, not as a credit`() {
        val r = OpenRisk.of(listOf(trade("A", 100.0, 110.0, 100), trade("B", 100.0, 99.0, 100)), 0.0, sector)!!
        assertEquals(100.0, r.total, 1e-9)
        assertNull(r.capitalPercent)
    }

    @Test
    fun `warns on heat, a crowded sector and stocks that move together`() {
        val banks = listOf(trade("HDFCBANK", 100.0, 90.0, 50), trade("ICICIBANK", 100.0, 90.0, 50))
        val pair = listOf(Triple("HDFCBANK", "ICICIBANK", 0.82))
        assertEquals(3, OpenRisk.of(banks, 10_000.0, sector, pair)!!.warnings.size)
        // One long and one short offset each other.
        val hedged = listOf(banks[0], trade("ICICIBANK", 100.0, 110.0, 50, long = false))
        assertTrue(OpenRisk.of(hedged, 100_000.0, sector, pair)!!.warnings.none { "move together" in it })
    }

    @Test
    fun `nothing open is nothing to show`() = assertNull(OpenRisk.of(emptyList(), 1.0, sector))
}

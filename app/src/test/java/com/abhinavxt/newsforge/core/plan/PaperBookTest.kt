package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperBookTest {
    private val opened = 1_766_550_000_000L // 24 Dec 2025, ~09:50 IST
    private val trade = PaperTrade(1, "INFY", true, 10, 100.0, stop = 95.0, target = 110.0, openedAtMillis = opened)

    private fun quote(ltp: Double, low: Double, high: Double, at: Long) =
        DeskPayload(symbol = "INFY", kind = "quote", timestampMillis = at, ltp = ltp, dayLow = low, dayHigh = high)

    @Test
    fun sameDayUsesOnlyTheLastPrice() {
        // The day's low of 90 may have come before the entry, so it must not stop the trade out.
        val none = PaperBook.exits(listOf(trade), mapOf("INFY" to quote(101.0, 90.0, 102.0, opened + 60_000)), opened + 60_000)
        assertTrue(none.isEmpty())
        val hit = PaperBook.exits(listOf(trade), mapOf("INFY" to quote(94.0, 90.0, 102.0, opened + 60_000)), opened + 60_000).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(94.0, hit.exit!!, 1e-9)
    }

    @Test
    fun laterDaysUseTheRangeAndAssumeTheStopFirst() {
        val nextDay = opened + 86_400_000L
        val hit = PaperBook.exits(listOf(trade), mapOf("INFY" to quote(105.0, 94.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(95.0, hit.exit!!, 1e-9)
        val target = PaperBook.exits(listOf(trade), mapOf("INFY" to quote(109.0, 99.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Target", target.exitReason)
        assertEquals(110.0, target.exit!!, 1e-9)
    }

    @Test
    fun aGapPastTheStopFillsAtTheOpen() {
        val nextDay = opened + 86_400_000L
        val long = PaperBook.exits(listOf(trade), mapOf("INFY" to quote(91.0, 89.0, 92.0, nextDay).copy(dayOpen = 90.0)), nextDay).single()
        assertEquals(90.0, long.exit!!, 1e-9)
        val short = trade.copy(long = false, stop = 105.0, target = 90.0)
        val covered = PaperBook.exits(listOf(short), mapOf("INFY" to quote(111.0, 109.0, 112.0, nextDay).copy(dayOpen = 110.0)), nextDay).single()
        assertEquals(110.0, covered.exit!!, 1e-9)
    }

    @Test
    fun statsCountCashEquityAndR() {
        val closed = trade.copy(exit = 110.0, closedAtMillis = opened + 1)
        val open = trade.copy(id = 2, symbol = "TCS", entry = 200.0, stop = null)
        val s = PaperBook.stats(10_000.0, listOf(closed, open), mapOf("TCS" to 210.0))
        assertEquals(100.0, s.realised, 1e-9)
        assertEquals(100.0, s.unrealised, 1e-9)
        assertEquals(10_200.0, s.equity, 1e-9)
        assertEquals(2.0, s.averageR!!, 1e-9)
        assertEquals(1.0, s.winRate!!, 1e-9)
    }

    @Test
    fun sizesByRiskCappedByCash() {
        assertEquals(400, PaperBook.sizeFor(100.0, 95.0, 2000.0, 1_000_000.0))
        assertEquals(100, PaperBook.sizeFor(100.0, 95.0, 2000.0, 10_000.0))
    }

    @Test
    fun storageRoundTrips() {
        val trades = listOf(trade, trade.copy(id = 2, long = false, stop = null, exit = 90.0, closedAtMillis = 5, exitReason = "Target", setup = "a|b"))
        val (cash, back) = PaperBook.decode(PaperBook.encode(500_000.0, trades))
        assertEquals(500_000.0, cash, 1e-9)
        assertEquals(trades.map { it.copy(setup = it.setup.replace('|', '/')) }, back)
    }
}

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
        val none = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(101.0, 90.0, 102.0, opened + 60_000)), opened + 60_000)
        assertTrue(none.single().open)
        val hit = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(94.0, 90.0, 102.0, opened + 60_000)), opened + 60_000).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(PaperBook.slipped(94.0, buying = false), hit.exit!!, 1e-9)
    }

    @Test
    fun laterDaysUseTheRangeAndAssumeTheStopFirst() {
        val nextDay = opened + 86_400_000L
        val hit = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(105.0, 94.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Stop", hit.exitReason)
        assertEquals(PaperBook.slipped(95.0, buying = false), hit.exit!!, 1e-9)
        val target = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(109.0, 99.0, 111.0, nextDay)), nextDay).single()
        assertEquals("Target", target.exitReason)
        assertEquals(110.0, target.exit!!, 1e-9)
    }

    @Test
    fun aGapPastTheStopFillsAtTheOpen() {
        val nextDay = opened + 86_400_000L
        val long = PaperBook.advance(listOf(trade), mapOf("INFY" to quote(91.0, 89.0, 92.0, nextDay).copy(dayOpen = 90.0)), nextDay).single()
        assertEquals(PaperBook.slipped(90.0, buying = false), long.exit!!, 1e-9)
        val short = trade.copy(long = false, stop = 105.0, target = 90.0)
        val covered = PaperBook.advance(listOf(short), mapOf("INFY" to quote(111.0, 109.0, 112.0, nextDay).copy(dayOpen = 110.0)), nextDay).single()
        assertEquals(PaperBook.slipped(110.0, buying = true), covered.exit!!, 1e-9)
    }

    @Test
    fun statsCountCashEquityAndR() {
        val closed = trade.copy(exit = 110.0, closedAtMillis = opened + 1)
        val open = trade.copy(id = 2, symbol = "TCS", entry = 200.0, stop = null)
        val s = PaperBook.stats(10_000.0, listOf(closed, open), mapOf("TCS" to 210.0))
        assertEquals(100.0 - closed.charges, s.realised, 1e-9)
        assertEquals(100.0, s.unrealised, 1e-9)
        assertEquals(10_200.0 - closed.charges, s.equity, 1e-9)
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

    @Test
    fun aLimitFillsOnlyWhenThePriceTradesThroughIt() {
        val order = trade.copy(entry = 98.0, limit = 98.0, pending = true)
        val at = opened + 60_000
        fun after(ltp: Double) = PaperBook.advance(listOf(order), mapOf("INFY" to quote(ltp, 90.0, 102.0, at)), at).single()
        // The day's low of 90 came before the order, and a touch of 98 is not a fill.
        assertTrue(after(99.0).pending)
        assertTrue(after(98.0).pending)
        val filled = after(97.9)
        assertEquals(false, filled.pending)
        assertEquals(98.0, filled.entry, 1e-9)
    }

    @Test
    fun anOrderPlacedOvernightFillsAtTheNextOpen() {
        val placed = opened + 8 * 3_600_000L
        val order = trade.copy(openedAtMillis = placed, pending = true)
        val evening = PaperBook.advance(listOf(order), mapOf("INFY" to quote(101.0, 99.0, 103.0, placed + 60_000)), placed + 60_000).single()
        assertTrue(evening.pending)
        val morning = opened + 86_400_000L
        val filled = PaperBook.advance(listOf(order), mapOf("INFY" to quote(104.0, 101.0, 105.0, morning).copy(dayOpen = 102.0)), morning).single()
        assertEquals(PaperBook.slipped(102.0, buying = true), filled.entry, 1e-9)
    }

    @Test
    fun aTrailingStopFollowsUpAndNeverDown() {
        val trailing = trade.copy(target = null, trail = 5.0)
        fun step(t: PaperTrade, ltp: Double, minute: Int) =
            PaperBook.advance(listOf(t), mapOf("INFY" to quote(ltp, ltp, ltp, opened + minute * 60_000)), opened + minute * 60_000).single()
        val up = step(trailing, 108.0, 1)
        assertEquals(103.0, up.stop!!, 1e-9)
        val dip = step(up, 104.0, 2)
        assertEquals(103.0, dip.stop!!, 1e-9)
        val out = step(dip, 102.0, 3)
        assertEquals("Trailing stop", out.exitReason)
        // R stays counted against the first stop, five rupees away.
        assertEquals((PaperBook.slipped(102.0, buying = false) - 100) / 5, out.rMultiple!!, 1e-9)
        assertEquals(1.6, out.bestR!!, 1e-9)
    }

    @Test
    fun intradaySquaresOffAtTwentyPastThree() {
        val at = opened + (5 * 60 + 31) * 60_000L // 15:21
        val out = PaperBook.advance(listOf(trade.copy(intraday = true)), mapOf("INFY" to quote(101.0, 99.0, 102.0, at)), at).single()
        assertEquals("Square-off", out.exitReason)
    }

    @Test
    fun closingPartLeavesTheRestOpen() {
        val after = PaperBook.close(listOf(trade), 1, 4, 105.0, opened + 60_000)
        assertEquals(6, after.single { it.open }.quantity)
        assertEquals(4, after.single { !it.open }.quantity)
        assertEquals(2, after.map { it.id }.distinct().size)
    }

    @Test
    fun chargesMatchTheBrokersArithmetic() {
        // ₹1,00,000 bought and ₹1,10,000 sold on a later day: no brokerage, STT 210, stamp 15, fees 6.657, GST 1.198, DP 15.34.
        val held = trade.copy(quantity = 1000, exit = 110.0, closedAtMillis = opened + 2 * 86_400_000L)
        assertEquals(210 + 15 + 6.657 + 1.19826 + 15.34, held.charges, 1e-6)
        // The same in a day: brokerage 20 a side, STT 27.5, stamp 3, GST on brokerage and fees.
        val day = held.copy(closedAtMillis = opened + 60_000)
        assertEquals(40 + 27.5 + 3 + 6.657 + (40 + 6.657) * 0.18, day.charges, 1e-6)
    }

    @Test
    fun aBookSavedBeforeLimitOrdersStillOpens() {
        val new = PaperBook.encode(500_000.0, listOf(trade))
        val old = new.lines().joinToString("\n") { line -> if (line.count { it == '|' } > 11) line.split("|").take(12).joinToString("|") else line }
        assertEquals(500_000.0 to listOf(trade), PaperBook.decode(old))
        val full = trade.copy(pending = true, limit = 98.0, trail = 2.0, intraday = true, best = 104.0, worst = 97.0, note = "early", stop = 99.0, firstStop = 95.0)
        assertEquals(listOf(full), PaperBook.decode(PaperBook.encode(1.0, listOf(full))).second)
    }
    @Test
    fun wholeDayChecksTheEntryDaysLow() {
        val order = trade.copy(openedAtMillis = opened + 8 * 3_600_000L, pending = true, target = null)
        val morning = opened + 86_400_000L
        val quotes = mapOf("INFY" to quote(101.0, 90.0, 105.0, morning).copy(dayOpen = 100.0))
        assertTrue(PaperBook.advance(listOf(order), quotes, morning).single().open)
        val stopped = PaperBook.advance(listOf(order), quotes, morning, wholeDay = true).single()
        assertEquals("Stop", stopped.exitReason)
        assertEquals(PaperBook.slipped(95.0, buying = false), stopped.exit!!, 1e-9)
    }

    @Test
    fun aRescaledTradeKeepsItsCost() {
        val split = PaperBook.rescaled(trade.copy(trail = 5.0, best = 104.0), 5.0)
        assertEquals(50, split.quantity)
        assertEquals(20.0, split.entry, 1e-9)
        assertEquals(19.0, split.stop!!, 1e-9)
        assertEquals(22.0, split.target!!, 1e-9)
        assertEquals(1.0, split.trail!!, 1e-9)
        assertEquals(20.8, split.best!!, 1e-9)
        assertEquals(1000.0, split.cost, 1e-9)
        // 1 bonus for 2 on 25 shares is 37.5: 37 are kept and the money stays.
        val bonus = PaperBook.rescaled(trade.copy(quantity = 25), 1.5)
        assertEquals(37, bonus.quantity)
        assertEquals(2500.0, bonus.cost, 1e-9)
    }

    @Test
    fun chargePartsAddUpToTheTotal() {
        val held = trade.copy(quantity = 1000, exit = 110.0, closedAtMillis = opened + 2 * 86_400_000L)
        val parts = PaperCosts.parts(held).toMap()
        assertEquals(210.0, parts.getValue("Securities transaction tax"), 1e-6)
        assertEquals(15.34, parts.getValue("Depository fee"), 1e-9)
        assertEquals(held.charges, parts.values.sum(), 1e-9)
        assertTrue(PaperCosts.parts(trade).isEmpty())
    }

    @Test
    fun toCloseMatchesTheChargeOfTheClosedTrade() {
        val closed = trade.copy(exit = 110.0, closedAtMillis = opened + 86_400_000L)
        assertEquals(closed.charges, PaperCosts.toClose(trade, 110.0), 1e-9)
        // ₹1,25,000 each way: STT 250, stamp 18.75, fees 7.925, GST 1.4265, DP 15.34, halved, plus 5 bp of slippage.
        assertEquals((250 + 18.75 + 7.925 + 1.4265 + 15.34) / 2 / 125_000 * 10_000 + 5, PaperCosts.sideBps(125_000.0), 1e-6)
    }

}

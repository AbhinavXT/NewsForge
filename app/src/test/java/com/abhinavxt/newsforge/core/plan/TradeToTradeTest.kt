package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TradeToTradeTest {
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDate.of(2026, 9, day).atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    // 8 September 2026 is a Tuesday.
    private val bought = at(8, 11)
    private val trade = PaperTrade(1, "XYZ", true, 10, 100.0, 95.0, 110.0, bought)
    private val be = setOf("XYZ")

    private fun quote(ltp: Double, stamp: Long, low: Double = ltp, high: Double = ltp) =
        DeskPayload("XYZ", "quote", stamp, ltp = ltp, dayOpen = 100.0, dayHigh = high, dayLow = low, previousClose = 100.0)

    private fun advance(t: PaperTrade, q: DeskPayload, stocks: Set<String> = be, wholeDay: Boolean = false) = PaperBook.advance(
        listOf(t), mapOf("XYZ" to q), q.timestampMillis!!, wholeDay, mapOf("XYZ" to emptyList()), tradeToTrade = stocks,
    ).single()

    @Test
    fun `a BE stock cannot be sold the day it was bought`() {
        assertTrue(TradeToTrade.locked(trade, be, at(8, 15)))
        assertEquals(listOf(trade), PaperBook.close(listOf(trade), 1, 10, 101.0, at(8, 15), be))
    }

    @Test
    fun `it can be sold from the next session`() {
        assertTrue(TradeToTrade.locked(trade, be, at(9, 9, 0)))
        assertFalse(TradeToTrade.locked(trade, be, at(9, 9, 30)))
        assertFalse(PaperBook.close(listOf(trade), 1, 10, 101.0, at(9, 10), be).single().open)
        // Bought on Friday: the weekend is no session.
        val friday = trade.copy(openedAtMillis = at(11, 11))
        assertTrue(TradeToTrade.locked(friday, be, at(12, 11)))
    }

    @Test
    fun `other stocks, unknown series and shorts are not held back`() {
        assertFalse(PaperBook.close(listOf(trade), 1, 10, 101.0, at(8, 15), setOf("OTHER")).single().open)
        assertFalse(PaperBook.close(listOf(trade), 1, 10, 101.0, at(8, 15)).single().open)
        assertFalse(TradeToTrade.locked(trade.copy(long = false), be, at(8, 15)))
        assertFalse(advance(trade, quote(94.0, at(8, 12)), emptySet()).open)
    }

    @Test
    fun `an older lot can be sold while today's cannot`() {
        val older = trade.copy(id = 2, openedAtMillis = at(7, 11))
        val after = PaperBook.close(listOf(older, trade), 2, 10, 101.0, at(8, 15), be)
        assertFalse(after.first { it.id == 2L }.open)
        assertEquals(trade, PaperBook.close(after, 1, 10, 101.0, at(8, 15), be).first { it.id == 1L })
    }

    @Test
    fun `stop and target wait for the next session`() {
        assertNull(advance(trade, quote(94.0, at(8, 12))).exit)
        assertNull(advance(trade, quote(111.0, at(8, 12))).exit)
        assertEquals("Stop", advance(trade, quote(94.0, at(9, 12))).exitReason)
        assertEquals("Target", advance(trade, quote(111.0, at(9, 12))).exitReason)
    }

    @Test
    fun `the buying day's range is not acted on for a filled order`() {
        val order = trade.copy(pending = true, openedAtMillis = at(7, 20))
        val after = advance(order, quote(100.0, at(8, 15, 30), low = 90.0, high = 115.0), wholeDay = true)
        assertTrue(after.open)
        assertFalse(after.pending)
    }

    @Test
    fun `a trailing stop moves but does not sell the same day`() {
        val trailing = trade.copy(stop = 95.0, target = null, trail = 2.0, best = 108.0)
        val after = advance(trailing, quote(101.0, at(8, 12)))
        assertNull(after.exit)
        assertEquals(106.0, after.stop!!, 1e-9)
    }

    @Test
    fun `an intraday buy still open the next session is held for delivery`() {
        val intraday = trade.copy(intraday = true)
        assertNull(advance(intraday, quote(101.0, at(8, 15, 25))).exit)
        // Pre-open quote the next morning: still locked, so no square-off at the buying day's close.
        assertNull(advance(intraday, quote(101.0, at(9, 9, 10))).exit)
        val carried = advance(intraday, quote(101.0, at(9, 15, 25)))
        assertNull(carried.exit)
        assertFalse(carried.intraday)
        // Sold by hand before any price check, it is still charged as delivery.
        assertFalse(PaperBook.close(listOf(intraday), 1, 10, 101.0, at(9, 10), be).single().intraday)
    }

    @Test
    fun `intraday and short orders are refused`() {
        fun place(long: Boolean, intraday: Boolean, inBe: Boolean = true) = PaperOrders.place(
            PaperAsk("XYZ", long, 100.0, 1, null, null, null, null, intraday, tradeToTrade = inBe), 1000.0, 100.0, true, bought,
        )
        val refused = PaperOrder.Bad("${TradeToTrade.DELIVERY_ONLY}.")
        assertEquals(refused, place(long = true, intraday = true))
        assertEquals(refused, place(long = false, intraday = false))
        assertTrue(place(long = true, intraday = false) is PaperOrder.Ok)
        assertTrue(place(long = false, intraday = true, inBe = false) is PaperOrder.Ok)
    }

    @Test
    fun `the newest source says the series`() {
        val day = LocalDate.of(2026, 9, 8)
        assertTrue(TradeToTrade.inBe(null, day to "EQ", day.plusDays(1)))
        assertFalse(TradeToTrade.inBe(null, day to "EQ", day.minusDays(1)))
        assertFalse(TradeToTrade.inBe(null, day to "EQ", null))
        assertTrue(TradeToTrade.inBe(null, day to "BE", day.minusDays(1)))
        assertTrue(TradeToTrade.inBe(null, null, day))
        assertFalse(TradeToTrade.inBe("EQ", day to "BE", day))
        assertTrue(TradeToTrade.inBe("BE", day to "EQ", null))
        assertFalse(TradeToTrade.inBe(null, null, null))
    }
}

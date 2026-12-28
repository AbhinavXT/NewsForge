package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.research.Holding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSummaryTest {
    private val e = 1e-6

    private fun held(symbol: String, qty: Int, avg: Double, last: Double) = KitePosition(symbol, qty, avg, last, pnl = qty * (last - avg))

    private fun trade(symbol: String, long: Boolean, qty: Int, entry: Double, pending: Boolean = false, exit: Double? = null) =
        PaperTrade(1, symbol, long, qty, entry, null, null, 0L, exit = exit, pending = pending)

    @Test
    fun zerodha() {
        val s = AccountSummary.zerodha(listOf(held("A", 10, 100.0, 90.0), held("B", 2, 500.0, 600.0)), emptyList(), 1234.5)
        val h = s.holdings!!
        assertEquals(AccountSource.ZERODHA, h.source)
        assertEquals(2000.0, h.invested!!, e)
        assertEquals(2100.0, h.current!!, e)
        assertEquals(100.0, h.pnl!!, e)
        assertEquals(5.0, h.percent!!, e)
        assertFalse(h.partial)
        assertEquals(1234.5, s.funds!!, e)
        assertNull(s.positions)
    }

    @Test
    fun zerodhaRepricesAndLosses() {
        val s = AccountSummary.zerodha(listOf(held("A", 10, 100.0, 110.0)), emptyList(), null, mapOf("A" to HomePrice(80.0)))
        assertEquals(-200.0, s.holdings!!.pnl!!, e)
        assertEquals(-20.0, s.holdings.percent!!, e)
        assertEquals("−₹200", PaperBook.rupees(s.holdings.pnl!!))
        assertNull(s.funds)
    }

    @Test
    fun shortPositionGainsWhenThePriceFalls() {
        val short = KitePosition("A", -10, 100.0, 95.0, "MIS", pnl = 50.0)
        val long = KitePosition("B", 5, 100.0, 90.0, "CNC", pnl = -50.0)
        val asRead = AccountSummary.zerodha(emptyList(), listOf(short, long), null).positions!!
        assertEquals(0.0, asRead.openPnl!!, e)
        assertEquals(2, asRead.count)
        val moved = AccountSummary.zerodha(emptyList(), listOf(short, long), null, mapOf("A" to HomePrice(90.0))).positions!!
        assertEquals(50.0, moved.openPnl!!, e)
        assertNull(AccountSummary.zerodha(emptyList(), listOf(short), null).holdings)
    }

    @Test
    fun noAveragePriceIsLeftOutOfPnl() {
        val h = AccountSummary.zerodha(listOf(held("GIFT", 10, 0.0, 50.0)), emptyList(), null).holdings!!
        assertEquals(500.0, h.current!!, e)
        assertNull(h.invested)
        assertNull(h.pnl)
        assertNull(h.percent)
        assertTrue(h.partial)
    }

    @Test
    fun uncostedSharesAreInCurrentAndNotInPnl() {
        val h = AccountSummary.zerodha(listOf(held("A", 10, 100.0, 110.0), held("B", 5, 0.0, 200.0)), emptyList(), null).holdings!!
        assertEquals(1000.0, h.invested!!, e)
        assertEquals(2100.0, h.current!!, e)
        assertEquals(100.0, h.pnl!!, e)
        assertEquals(10.0, h.percent!!, e)
        assertEquals(1, h.uncostedCount)
        assertEquals(listOf("B"), h.uncostedSymbols)
        assertEquals(5.0, h.uncostedShares, e)
        assertEquals(1000.0, h.uncostedValue, e)
        assertEquals(0, h.stalePrices)
        assertEquals(0, h.unpriced)
        assertTrue(h.partial)
    }

    @Test
    fun staleIsNotUncosted() {
        val h = AccountSummary.zerodha(listOf(held("A", 10, 100.0, 110.0)), emptyList(), null, mapOf("A" to HomePrice(90.0, live = false))).holdings!!
        assertEquals(1, h.stalePrices)
        assertEquals(0, h.uncostedCount)
        assertEquals(0.0, h.uncostedValue, e)
        assertTrue(h.partial)
    }

    @Test
    fun zeroInvestedHasNoPercent() {
        val h = AccountSummary.phone(listOf(Holding("A", 0.0, 100.0)), emptyList(), mapOf("A" to HomePrice(120.0))).holdings!!
        assertEquals(0.0, h.invested!!, e)
        assertNull(h.percent)
    }

    @Test
    fun phoneWithPartialPrices() {
        val held = listOf(Holding("A", 10.0, 100.0), Holding("B", 1.0, 50.0), Holding("C"))
        val stale = AccountSummary.phone(held.take(2), emptyList(), mapOf("A" to HomePrice(110.0), "B" to HomePrice(40.0, live = false))).holdings!!
        assertEquals(AccountSource.PHONE, stale.source)
        assertEquals(1140.0, stale.current!!, e)
        assertEquals(90.0, stale.pnl!!, e)
        assertTrue(stale.partial)
        val missing = AccountSummary.phone(held, emptyList(), mapOf("A" to HomePrice(110.0))).holdings!!
        assertEquals(1000.0, missing.invested!!, e)
        assertEquals(1100.0, missing.current!!, e)
        assertTrue(missing.partial)
        val none = AccountSummary.phone(held, emptyList(), emptyMap()).holdings!!
        assertNull(none.current)
        assertNull(none.pnl)
    }

    @Test
    fun nothingOnThePhone() {
        val s = AccountSummary.phone(emptyList(), listOf(trade("A", true, 1, 10.0, pending = true), trade("B", true, 1, 10.0, exit = 12.0)), emptyMap())
        assertNull(s.holdings)
        assertNull(s.positions)
        assertNull(s.funds)
    }

    @Test
    fun paperLongAndShort() {
        val trades = listOf(trade("A", true, 10, 100.0), trade("B", false, 5, 200.0), trade("C", true, 9, 1.0, pending = true))
        val prices = mapOf("A" to HomePrice(90.0), "B" to HomePrice(190.0))
        val h = AccountSummary.paper(trades, prices)!!
        assertEquals(2000.0, h.invested!!, e)
        assertEquals(1950.0, h.current!!, e)
        assertEquals(-50.0, h.pnl!!, e)
        assertEquals(-2.5, h.percent!!, e)
        assertFalse(h.partial)
        val card = AccountSummary.phone(emptyList(), trades, prices).positions!!
        assertEquals(AccountSource.PAPER, card.source)
        assertEquals(2, card.count)
        assertEquals(-50.0, card.openPnl!!, e)
        assertTrue(AccountSummary.paper(trades, mapOf("A" to HomePrice(90.0)))!!.partial)
    }

    @Test
    fun paiseAddUpAtDisplayPrecision() {
        val held = List(1000) { Holding("S$it", 3.0, 0.1) }
        val h = AccountSummary.phone(held, emptyList(), held.associate { it.symbol to HomePrice(0.2) }).holdings!!
        assertEquals("₹300", PaperBook.rupees(h.invested!!))
        assertEquals("₹600", PaperBook.rupees(h.current!!))
        assertEquals("₹300", PaperBook.rupees(h.pnl!!))
        assertEquals("+100.0%", "%+.1f%%".format(java.util.Locale.US, h.percent!!))
    }
}

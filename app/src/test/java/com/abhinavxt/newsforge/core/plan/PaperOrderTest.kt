package com.abhinavxt.newsforge.core.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperOrderTest {
    private val ask = PaperAsk("BEL", long = true, price = 400.0, quantity = null, stop = 390.0, target = null, limit = null, trail = null, intraday = false)

    private fun place(a: PaperAsk, cash: Double = 100_000.0, open: Boolean = true) = PaperOrders.place(a, cash, 2000.0, open, 7L)
    private fun trade(a: PaperAsk, cash: Double = 100_000.0, open: Boolean = true) = (place(a, cash, open) as PaperOrder.Ok).trade
    private fun why(a: PaperAsk, cash: Double = 100_000.0) = (place(a, cash) as PaperOrder.Bad).why

    @Test fun `a market order pays slippage and is sized from the risk`() {
        val t = trade(ask)
        assertEquals(400.2, t.entry, 1e-9)
        assertEquals(196, t.quantity) // 2000 / 10.2
        assertEquals(false, t.pending)
        assertEquals(t.entry, t.best)
        assertEquals(390.0, t.firstStop)
    }

    @Test fun `a short sells lower and is always intraday`() {
        val t = trade(ask.copy(long = false, stop = 410.0))
        assertEquals(399.8, t.entry, 1e-9)
        assertTrue(t.intraday)
    }

    @Test fun `a limit or a shut market waits`() {
        val limit = trade(ask.copy(limit = 395.0, stop = 385.0, quantity = 10))
        assertTrue(limit.pending)
        assertEquals(395.0, limit.entry, 0.0)
        assertNull(limit.best)
        val shut = trade(ask.copy(quantity = 10), open = false)
        assertTrue(shut.pending)
        assertNull(shut.limit)
    }

    @Test fun `each refusal`() {
        assertTrue("share" in why(ask.copy(quantity = 0)))
        assertTrue("cash" in why(ask.copy(quantity = 1000)))
        assertTrue("trail" in why(ask.copy(trail = 0.0)))
        assertTrue("stop must be below" in why(ask.copy(stop = 405.0)))
        assertTrue("stop must be above" in why(ask.copy(long = false, stop = 390.0)))
        assertTrue("target must be above" in why(ask.copy(target = 399.0)))
        assertTrue("target must be below" in why(ask.copy(long = false, stop = 410.0, target = 401.0)))
    }
}

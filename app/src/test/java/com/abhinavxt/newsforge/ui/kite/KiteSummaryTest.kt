package com.abhinavxt.newsforge.ui.kite

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSummary
import com.abhinavxt.newsforge.core.home.HomePrice
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.data.KiteAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KiteSummaryTest {
    private val held = listOf(
        KitePosition("A", 10, 100.0, 105.0, pnl = 50.0),
        KitePosition("GIFT", 5, 0.0, 200.0, pnl = 1000.0),
    )
    private val account = KiteAccount(holdings = held, free = 1.0, atMillis = 1_000)

    private fun quote(symbol: String, at: Long, ltp: Double) = symbol to DeskPayload(symbol, "quote", at, ltp = ltp)

    @Test
    fun totalsAreTheHomeCardsWithAnUncostedHolding() {
        val prices = kitePrices(account, mapOf(quote("A", 2_000, 110.0), quote("GIFT", 500, 1.0)), nowMillis = 3_000)
        // The older quote is not taken.
        assertEquals(mapOf("A" to HomePrice(110.0, live = true, atMillis = 2_000)), prices)
        val totals = kiteSummary(account, prices).holdings!!
        assertEquals(AccountSummary.zerodha(held, emptyList(), 1.0, prices).holdings, totals)
        assertEquals(100.0, totals.pnl!!, 1e-9)
        assertEquals(2100.0, totals.current!!, 1e-9)
        assertEquals("P&L leaves out 1 holding with no buy price: GIFT", totals.uncostedNote)
    }

    @Test
    fun aQuoteFromBeforeTheLastSessionIsStaleAsOnHome() {
        val days = 7L * 24 * 60 * 60 * 1000
        val prices = kitePrices(account, mapOf(quote("A", 2_000, 110.0)), nowMillis = days)
        assertEquals(1, kiteSummary(account, prices, days).holdings!!.stalePrices)
    }

    @Test
    fun noNoteWhenEveryHoldingHasABuyPrice() {
        assertNull(kiteSummary(account.copy(holdings = held.take(1)), emptyMap()).holdings!!.uncostedNote)
    }
}

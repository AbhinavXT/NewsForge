package com.abhinavxt.newsforge.ui.home

import com.abhinavxt.newsforge.core.home.AccountSource
import com.abhinavxt.newsforge.core.home.HeldTotals
import com.abhinavxt.newsforge.data.HomePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTextTest {
    @Test fun `amounts are written and spoken the Indian way`() {
        assertEquals("₹7.71 L", money(771_000.0))
        assertEquals("−₹67,140", money(-67_140.0, signed = true))
        assertEquals("+₹114", money(114.0, signed = true))
        assertEquals("₹0", money(-0.2, signed = true))
        assertEquals("minus 1.20 crore rupees", spokenMoney(-1.2e7))
        assertEquals("unchanged", spokenMove(-0.001))
        assertEquals("down 1.50 percent", spokenMove(-1.5))
    }

    @Test fun `an index's points come from its move`() {
        assertEquals(20.0, points(1020.0, 2.0), 1e-9)
    }

    @Test fun `what is left out of the totals is said`() {
        val held = HeldTotals(
            AccountSource.PHONE, 1.0, 1.0, 0.0, 0.0,
            uncostedSymbols = listOf("B"), uncostedShares = 5.0, unpriced = 1, stalePrices = 2,
        )
        assertEquals(
            listOf("5 shares of B have no buy price, not in P&L", "1 holding without a price, not in Current", "2 holdings at an old price"),
            captions(held),
        )
    }

    @Test fun `the chart button is for stocks only`() {
        assertFalse(chartable("NIFTY 50", HomePreferences.HEADER_INDICES))
        assertTrue(chartable("M&M", HomePreferences.HEADER_INDICES))
    }

    @Test fun `choosing the other header index swaps the two`() {
        assertEquals(listOf("B", "A"), chooseIndex(listOf("A", "B"), 0, "B"))
        assertEquals(listOf("C", "B"), chooseIndex(listOf("A", "B"), 0, "C"))
        assertEquals(listOf("A", "B"), chooseIndex(listOf("A"), 1, "B"))
    }
}

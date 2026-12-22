package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OptionChainTest {

    private fun row(strike: Int, expiry: String, ce: Int, pe: Int) = mapOf(
        "strikePrice" to "$strike", "expiryDate" to expiry,
        "CE.openInterest" to "$ce", "PE.openInterest" to "$pe",
        "CE.changeinOpenInterest" to "0", "PE.changeinOpenInterest" to "0",
    )

    @Test
    fun summarisesTheNearestExpiry() {
        val rows = listOf(
            row(100, "30-Dec-2026", 10, 50),
            row(110, "30-Dec-2026", 30, 30),
            row(120, "30-Dec-2026", 60, 5),
            row(110, "27-Jan-2027", 999, 999),
        )
        val s = OptionChains.summarise("NIFTY", rows, 112.0, 0L)!!
        assertEquals("30-Dec-2026", s.expiry)
        assertEquals(85.0 / 100.0, s.putCallRatio!!, 1e-9)
        assertEquals(120.0, s.callWalls.first().strike, 1e-9)
        assertEquals(100.0, s.putWalls.first().strike, 1e-9)
        assertEquals(110.0, s.maxPain!!, 1e-9)
    }

    @Test
    fun parsesNseExpiriesInEitherCase() {
        assertEquals(OptionChains.parseExpiry("30-Dec-2026"), OptionChains.parseExpiry("30-DEC-2026"))
        assertNull(OptionChains.parseExpiry("soon"))
    }

    @Test
    fun historyReadsBothSchemasAndSortsByDay() {
        val rows = listOf(
            mapOf("chTimestamp" to "2026-12-21", "chOpeningPrice" to "10", "chTradeHighPrice" to "12",
                "chTradeLowPrice" to "9", "chClosingPrice" to "11", "chTotTradedQty" to "1,000"),
            mapOf("CH_TIMESTAMP" to "2026-12-18", "CH_OPENING_PRICE" to "9", "CH_TRADE_HIGH_PRICE" to "10",
                "CH_TRADE_LOW_PRICE" to "8", "CH_CLOSING_PRICE" to "9.5", "CH_TOT_TRADED_QTY" to "500"),
            mapOf("CH_TIMESTAMP" to "bad"),
        )
        val bars = NseHistory.parse(rows)
        assertEquals(2, bars.size)
        assertEquals(9.5, bars[0].close, 1e-9)
        assertEquals(1000.0, bars[1].volume, 1e-9)
    }

    @Test
    fun historyWindowsTileTheYearWithoutOverlap() {
        val today = java.time.LocalDate.of(2026, 12, 22)
        val ends = NseHistory.windowEnds(today)
        assertEquals(4, ends.size)
        assertEquals(today.minusDays(91), ends[1])
        // Each window reaches back 90 days, ending the day before the next one starts.
        assertEquals(ends[1].plusDays(1), ends[0].minusDays(NseHistory.WINDOW_DAYS))
    }
}

package com.abhinavxt.newsforge.core.scan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntradayFreshTest {

    @Test
    fun aBreakRingsForTwentyMinutesAfterItsBarClosed() {
        val hit = RangeBreak("BEL", up = true, price = 101.0, level = 100.0, volumeMultiple = null, barMillis = 0L)
        val closed = 5L * 60 * 1000
        assertTrue(Intraday.isFresh(hit, closed + Intraday.BREAK_FRESH_MS))
        assertFalse(Intraday.isFresh(hit, closed + Intraday.BREAK_FRESH_MS + 1))
    }
}

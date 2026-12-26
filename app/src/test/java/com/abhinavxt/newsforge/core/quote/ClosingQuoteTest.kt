package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class ClosingQuoteTest {
    private val monday = LocalDate.of(2026, 3, 2)

    private fun at(day: LocalDate, hour: Int) = ZonedDateTime.of(day, LocalTime.of(hour, 0), MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(day: LocalDate, close: Double) = Candle(at(day, 0), close, close, close, close, 1.0)

    private val quote = DeskPayload("CGCL", "quote", at(monday, 15), ltp = 213.80, previousClose = 225.76)

    @Test
    fun `the day's final bar gives the price, against the same previous close`() {
        val closed = atClose(quote, listOf(bar(monday.minusDays(3), 225.0), bar(monday, 216.10)))!!
        assertEquals(216.10, closed.ltp!!, 0.0)
        assertEquals(-4.28, closed.changePercent!!, 0.005)
    }

    @Test
    fun `without a previous close it comes from the bar before`() {
        val closed = atClose(quote.copy(previousClose = null), listOf(bar(monday.minusDays(3), 225.75), bar(monday, 216.10)))!!
        assertEquals(225.75, closed.previousClose!!, 0.0)
    }

    @Test
    fun `bars restated for a split since the quote leave it`() {
        for (factor in listOf(2.0, 1.25, 0.1)) {
            assertEquals(quote, atClose(quote, listOf(bar(monday.minusDays(3), 225.75 / factor), bar(monday, 216.10 / factor))))
        }
    }

    @Test
    fun `an older day's bar or none leaves the quote`() {
        assertEquals(quote, atClose(quote, listOf(bar(monday.minusDays(3), 225.75))))
        assertEquals(quote, atClose(quote, emptyList()))
        assertEquals(null, atClose(null, listOf(bar(monday, 216.10))))
    }
}

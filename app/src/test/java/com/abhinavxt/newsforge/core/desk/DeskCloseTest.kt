package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class DeskCloseTest {

    private val monday = LocalDate.of(2026, 1, 19)

    private fun at(day: LocalDate, hour: Int) = ZonedDateTime.of(day, java.time.LocalTime.of(hour, 0), MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(day: LocalDate, close: Double) = Candle(at(day, 9), close, close, close, close, 1.0)

    @Test
    fun `a forming bar is not a close, and the time is the closing bell`() {
        val friday = monday.minusDays(3)
        val bars = listOf(bar(friday, 100.0), bar(monday, 105.0))
        assertEquals(100.0 to MarketClock.closeMillis(friday), lastClose(bars, at(monday, 11)))
        assertEquals(105.0 to MarketClock.closeMillis(monday), lastClose(bars, at(monday, 17)))
        assertNull(lastClose(listOf(bar(monday, 105.0)), at(monday, 11)))
    }
}

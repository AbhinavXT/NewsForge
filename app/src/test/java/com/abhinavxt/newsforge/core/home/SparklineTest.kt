package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class SparklineTest {

    private val day = LocalDate.of(2026, 12, 24)

    private fun bar(date: LocalDate, close: Double) = Candle(MarketClock.closeMillis(date), close, close, close, close, 1.0)

    /** One bar a day, the last of them the day before [day]. */
    private fun of(closes: List<Double>, live: Double?) =
        Sparkline.of(closes.mapIndexed { i, close -> bar(day.minusDays((closes.size - i).toLong()), close) }, live, day)

    @Test
    fun `bars of the row's day or later are not drawn`() {
        val bars = listOf(bar(day.plusDays(1), 9.0), bar(day.minusDays(1), 101.0), bar(day, 102.0), bar(day.minusDays(2), 100.0))
        val line = Sparkline.of(bars, 102.0, day)!!
        assertEquals(listOf(100.0, 101.0, 102.0), line.points)
        assertEquals(1, line.previousCloseIndex)
    }

    @Test
    fun `a move too small to say is flat in both`() {
        val line = of(listOf(100.0), 100.04)!!
        assertEquals(SparkDirection.FLAT, line.direction)
        assertEquals("Today flat", line.description)
        assertEquals(SparkDirection.UP, of(listOf(100.0), 100.06)!!.direction)
    }

    @Test
    fun `five closes and today's price`() {
        val line = of(listOf(200.0, 103.3, 101.0, 99.0, 98.0, 96.4), 96.8)!!
        assertEquals(listOf(103.3, 101.0, 99.0, 98.0, 96.4, 96.8), line.points)
        assertEquals(4, line.previousCloseIndex)
        assertEquals(SparkDirection.UP, line.direction)
        assertEquals("Five-day trend: down 6.3%, today up 0.4%", line.description)
    }

    @Test
    fun `fewer days are counted as they are`() {
        assertEquals("Two-day trend: up 10.0%, today down 8.3%", of(listOf(100.0, 120.0), 110.0)!!.description)
        val one = of(listOf(100.0), 101.0)!!
        assertEquals("Today up 1.0%", one.description)
        assertEquals(0, one.previousCloseIndex)
    }

    @Test
    fun `without a price today the dot is on the last close`() {
        val line = of(listOf(100.0, 110.0, 99.0), null)!!
        assertEquals(2, line.previousCloseIndex)
        assertEquals(SparkDirection.DOWN, line.direction)
        assertEquals("Two-day trend: down 1.0%", line.description)
    }

    @Test
    fun `an unchanged price is flat`() {
        val line = of(listOf(100.0, 100.0), 100.0)!!
        assertEquals(SparkDirection.FLAT, line.direction)
        assertEquals("Two-day trend: flat, today flat", line.description)
    }

    @Test
    fun `nothing to join gives no line`() {
        assertNull(of(emptyList(), 100.0))
        assertNull(of(listOf(100.0), null))
        assertNull(of(listOf(0.0, Double.NaN), 100.0))
    }
}

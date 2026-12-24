package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ChartBarsTest {

    private fun at(text: String) = LocalDateTime.parse(text).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(time: String, o: Double, h: Double, l: Double, c: Double, v: Double = 10.0) = Candle(at(time), o, h, l, c, v)

    @Test
    fun `hourly bars count from the open and never cross a day`() {
        val bars = listOf(
            bar("2026-12-22T15:25", 1.0, 2.0, 1.0, 2.0),
            bar("2026-12-23T09:15", 10.0, 12.0, 9.0, 11.0),
            bar("2026-12-23T10:10", 11.0, 15.0, 8.0, 14.0),
            bar("2026-12-23T10:15", 14.0, 16.0, 13.0, 15.0),
        )
        val hours = ChartBars.resample(bars, Timeframe.H1)
        assertEquals(3, hours.size)
        assertEquals(Candle(at("2026-12-23T09:15"), 10.0, 15.0, 8.0, 14.0, 20.0), hours[1])
        assertEquals(at("2026-12-23T10:15"), hours[2].openTimeMillis)
    }

    @Test
    fun `weeks split on Monday and span the new year`() {
        val bars = listOf("2026-12-25", "2026-12-28", "2026-12-31", "2027-01-01", "2027-01-04")
            .map { bar("${it}T00:00", 1.0, 2.0, 0.5, 1.5) }
        assertEquals(listOf(10.0, 30.0, 10.0), ChartBars.resample(bars, Timeframe.WEEK).map { it.volume })
        assertEquals(listOf(30.0, 20.0), ChartBars.resample(bars, Timeframe.MONTH).map { it.volume })
    }

    @Test
    fun `a quote moves today's bar, starts a new one, or is ignored when old`() {
        val bars = listOf(bar("2026-12-22T00:00", 1.0, 2.0, 1.0, 2.0), bar("2026-12-23T00:00", 10.0, 12.0, 9.0, 11.0))
        val same = ChartBars.withSession(bars, bar("2026-12-23T14:00", 10.0, 13.0, 9.5, 12.5, 40.0))
        assertEquals(Candle(at("2026-12-23T00:00"), 10.0, 13.0, 9.0, 12.5, 40.0), same.last())
        val next = ChartBars.withSession(bars, bar("2026-12-24T14:00", 11.0, 13.0, 11.0, 12.5))
        assertEquals(3, next.size)
        assertEquals(at("2026-12-24T00:00"), next.last().openTimeMillis)
        assertEquals(bars, ChartBars.withSession(bars, bar("2026-12-22T14:00", 5.0, 5.0, 5.0, 5.0)))
    }

    @Test
    fun `heikin ashi averages the bar and opens at the last body's middle`() {
        val ha = ChartBars.heikinAshi(listOf(bar("2026-12-22T00:00", 10.0, 14.0, 8.0, 12.0), bar("2026-12-23T00:00", 20.0, 24.0, 18.0, 22.0)))
        assertEquals(11.0, ha[0].open, 1e-9)
        assertEquals(11.0, ha[0].close, 1e-9)
        assertEquals(11.0, ha[1].open, 1e-9)
        assertEquals(21.0, ha[1].close, 1e-9)
        assertEquals(11.0, ha[1].low, 1e-9)
    }

    @Test
    fun `a line older than the bars is cut at the first one or left out`() {
        val line = ChartDrawing(ChartPoint(100, 20.0), ChartPoint(0, 10.0))
        assertEquals(ChartDrawing(ChartPoint(50, 15.0), ChartPoint(100, 20.0)), line.from(50))
        assertEquals(null, line.from(100))
        assertEquals(line, line.from(0))
        assertEquals(ChartDrawing(ChartPoint(0, 10.0)), ChartDrawing(ChartPoint(0, 10.0)).from(50))
    }

    @Test
    fun `drawings survive saving and damaged ones are dropped`() {
        val lines = listOf(ChartDrawing(ChartPoint(5, 101.25)), ChartDrawing(ChartPoint(1, 2.5), ChartPoint(9, 3.0)))
        assertEquals(lines, ChartDrawing.decode(ChartDrawing.encode(lines)))
        assertTrue(ChartDrawing.decode(null).isEmpty())
        assertEquals(1, ChartDrawing.decode("x,1;5;7,2.0;1,2,3;F9,1.0").size)
    }

    @Test
    fun `a retracement measures back from the end of the move and is saved as one`() {
        val fib = ChartDrawing(ChartPoint(1, 100.0), ChartPoint(9, 200.0), fib = true)
        assertEquals(listOf(fib), ChartDrawing.decode(ChartDrawing.encode(listOf(fib))))
        val levels = fib.fibLevels().toMap()
        assertEquals(200.0, levels.getValue(0.0), 1e-9)
        assertEquals(138.2, levels.getValue(0.618), 1e-9)
        assertEquals(100.0, levels.getValue(1.0), 1e-9)
    }
}

package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.Comparison
import com.abhinavxt.newsforge.core.quote.LongHistory
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `a running session is added to daily bars that end before it`() {
        // Monday, after a Friday holiday: the exchange's history still ends on Thursday.
        val bars = listOf(bar("2026-12-23T00:00", 1086.3, 1091.8, 1078.0, 1091.8), bar("2026-12-24T00:00", 1091.7, 1096.0, 1085.3, 1092.0))
        fun quote(time: String) = DeskPayload("SBIN", kind = "quote", ltp = 1094.0, dayOpen = 1090.0, dayHigh = 1097.8, dayLow = 1083.0, volume = 3_975_000L, timestampMillis = at(time))
        val live = ChartBars.withQuote(bars, quote("2026-12-28T13:00"))
        assertEquals(Candle(at("2026-12-28T00:00"), 1090.0, 1097.8, 1083.0, 1094.0, 3_975_000.0), live.last())
        assertEquals(bars, live.dropLast(1))
        // Before the open, or on a shut day, there is no session to draw.
        assertEquals(bars, ChartBars.withQuote(bars, quote("2026-12-28T09:05")))
        assertEquals(bars, ChartBars.withQuote(bars, quote("2026-12-26T13:00")))
        assertEquals(bars, ChartBars.withQuote(bars, null))
    }

    private fun quoteAt(time: String, open: Double? = 104.0, low: Double? = 102.0) = DeskPayload(
        "SBIN", kind = "quote", ltp = 103.0, dayOpen = open, dayHigh = 105.0, dayLow = low, volume = 50L, timestampMillis = at(time),
    )

    @Test
    fun `a zero open or low is not drawn as a price`() {
        val bars = listOf(bar("2026-12-24T00:00", 99.0, 101.0, 98.0, 100.0))
        val live = ChartBars.withQuote(bars, quoteAt("2026-12-28T11:00", open = 0.0, low = 0.0)).last()
        assertEquals(Candle(at("2026-12-28T00:00"), 103.0, 105.0, 103.0, 103.0, 50.0), live)
        val partial = bars + bar("2026-12-28T00:00", 101.0, 102.0, 100.5, 101.5)
        val merged = ChartBars.withQuote(partial, quoteAt("2026-12-28T11:00", open = 0.0, low = 0.0)).last()
        assertEquals(101.0, merged.open, 0.0)
        assertEquals(100.5, merged.low, 0.0)
    }

    @Test
    fun `a stored part of today takes the quote and is not yet closed`() {
        val bars = listOf(bar("2026-12-24T00:00", 99.0, 101.0, 98.0, 100.0), bar("2026-12-28T00:00", 101.0, 102.0, 100.5, 101.5))
        val live = ChartBars.withQuote(bars, quoteAt("2026-12-28T11:00"))
        assertEquals(Candle(at("2026-12-28T00:00"), 101.0, 105.0, 100.5, 103.0, 50.0), live.last())
        assertEquals(2, live.size)
        assertEquals(bars.take(1), ChartBars.closed(bars, at("2026-12-28T11:00")))
        assertEquals(bars, ChartBars.closed(bars, at("2026-12-29T09:00")))
    }

    @Test
    fun `the last session's quote does not repeat a stored bar`() {
        val bars = listOf(bar("2026-12-24T00:00", 104.0, 105.0, 102.0, 103.0, 50.0))
        assertEquals(bars, ChartBars.withQuote(bars, quoteAt("2026-12-24T15:30")))
    }

    @Test
    fun `today joins the current week of the long history`() {
        val long = listOf(bar("2026-12-28T00:00", 100.0, 102.0, 99.0, 101.0), bar("2026-12-29T00:00", 101.0, 103.0, 100.0, 102.0))
        val daily = ChartBars.withQuote(long, quoteAt("2026-12-30T11:00"))
        val today = java.time.LocalDate.of(2026, 12, 30)
        val week = ChartBars.resample(LongHistory.withToday(long, daily, today), Timeframe.WEEK)
        assertEquals(listOf(Candle(at("2026-12-28T00:00"), 100.0, 105.0, 99.0, 103.0, 70.0)), week)
        val closed = ChartBars.closed(daily, at("2026-12-30T11:00"))
        assertEquals(102.0, ChartBars.resample(LongHistory.withToday(long, closed, today), Timeframe.WEEK).single().close, 0.0)
    }

    @Test
    fun `a comparison ends on the last session both stocks have`() {
        val main = listOf("2026-12-23", "2026-12-24", "2026-12-28").map { bar("${it}T00:00", 1.0, 2.0, 0.5, 1.5) }
        assertEquals(main.take(2), Comparison.shared(main, main.take(2)))
        assertEquals(main, Comparison.shared(main, main))
        assertTrue(Comparison.shared(main, emptyList()).isEmpty())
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
        val fib = ChartDrawing(ChartPoint(1, 100.0), ChartPoint(9, 200.0), DrawingShape.FIB)
        assertEquals(listOf(fib), ChartDrawing.decode(ChartDrawing.encode(listOf(fib))))
        val levels = fib.fibLevels().toMap()
        assertEquals(200.0, levels.getValue(0.0), 1e-9)
        assertEquals(138.2, levels.getValue(0.618), 1e-9)
        assertEquals(100.0, levels.getValue(1.0), 1e-9)
    }

    @Test
    fun `a ray runs on into bars after its points, a box does not, and both are saved`() {
        val ray = ChartDrawing(ChartPoint(0, 10.0), ChartPoint(100, 20.0), DrawingShape.RAY)
        assertEquals(ChartDrawing(ChartPoint(200, 30.0), ChartPoint(300, 40.0), DrawingShape.RAY), ray.from(200))
        val box = ChartDrawing(ChartPoint(0, 10.0), ChartPoint(100, 20.0), DrawingShape.BOX)
        assertEquals(box.copy(a = ChartPoint(50, 10.0)), box.from(50))
        assertNull(box.from(100))
        assertEquals(listOf(ray, box), ChartDrawing.decode(ChartDrawing.encode(listOf(ray, box))))
        assertTrue(ChartDrawing.decode("B5,1.0;R5,1.0").isEmpty())
    }

    @Test
    fun `layouts survive storage`() {
        val layout = ChartLayout("Day trade", Timeframe.M3, ChartType.BASELINE, listOf(StudyInstance(1, "cpr", emptyList())))
        assertEquals(listOf(layout), ChartLayout.decode(ChartLayout.encode(listOf(layout))))
        assertTrue(ChartLayout.decode("broken\tM3").isEmpty())
    }

    @Test
    fun `a session follows only the bar before it, at the same time of day`() {
        // Friday 2 January 2026, midnight in India, then Monday's quote at the close.
        val friday = java.time.ZonedDateTime.of(2026, 1, 2, 0, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
        val last = Candle(friday, 100.0, 101.0, 99.0, 100.0, 5.0)
        val quote = com.abhinavxt.newsforge.core.desk.DeskPayload(
            symbol = "A", kind = "exchange", timestampMillis = friday + 3 * 86_400_000L + 16 * 3_600_000L, ltp = 104.0, previousClose = 100.1, dayOpen = 101.0, dayHigh = 105.0, dayLow = 100.5, volume = 9,
        )
        assertEquals(Candle(friday + 3 * 86_400_000L, 101.0, 105.0, 100.5, 104.0, 9.0), ChartBars.nextSession(last, quote))
        assertNull("a split", ChartBars.nextSession(last, quote.copy(previousClose = 50.0)))
        assertNull("a missed day", ChartBars.nextSession(last, quote.copy(timestampMillis = quote.timestampMillis!! + 86_400_000L)))
    }

    @Test
    fun `a turn in the trend is marked once each way`() {
        val closes = List(80) { 100.0 + it } + List(80) { 180.0 - 2 * it }
        val bars = closes.mapIndexed { i, c -> Candle(i * 86_400_000L, c, c + 1, c - 1, c, 1.0) }
        val events = ChartEvents.of(bars, intraday = false)
        assertEquals(listOf(false), events.filter { it.label == "ST" }.map { it.up })
        assertEquals(listOf(false), events.filter { it.label == "EMA" }.map { it.up })
    }

    @Test
    fun `the central range is the middle of the session, lower edge first`() {
        val cpr = Studies.pivots(Candle(0, 100.0, 110.0, 90.0, 97.0, 1.0)).cpr
        assertEquals(98.0, cpr.first, 1e-9)
        assertEquals(100.0, cpr.second, 1e-9)
    }
}

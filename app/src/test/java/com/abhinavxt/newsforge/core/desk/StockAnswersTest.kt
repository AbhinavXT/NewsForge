package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StockAnswersTest {

    private fun at(date: String, hour: Int, minute: Int = 0) =
        LocalDate.parse(date).atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    /** Thursday 24 Dec 2026, mid-session. */
    private val now = at("2026-12-24", 11, 45)

    /** [count] rising daily bars, the last on 23 Dec, closing at 100 + count - 1. */
    private fun daily(count: Int): List<Candle> = (0 until count).map { i ->
        val close = 100.0 + i
        Candle(at("2026-12-23", 9, 15) - (count - 1 - i) * 86_400_000L, close - 1, close + 2, close - 2, close, 1000.0)
    }

    private val nse = Seen(400.0, "NSE", at("2026-12-24", 11, 42))

    private fun quote(vwap: Double?) = DeskPayload(
        "BEL", DeskPayload.KIND_EXCHANGE, nse.atMillis, ltp = 400.0, previousClose = 396.0, vwap = vwap,
        dayLow = 394.0, dayHigh = 402.0, relativeVolume = 1.8,
    )

    @Test
    fun `price from a quote, with and without VWAP`() {
        val text = StockAnswers.price("BEL", nse, quote(398.0), daily(30), now).text
        assertTrue(text, text.startsWith("BEL ₹400.00, +1.01% (NSE, 11:42)"))
        assertTrue(text, "price above it" in text)
        assertTrue(text, "1.8× normal" in text)
        assertTrue(text, "Range since" in text)
        assertTrue("VWAP not known." in StockAnswers.price("BEL", nse, quote(null), daily(30), now).text)
    }

    @Test
    fun `an old price says when it was`() {
        val close = Seen(129.0, "last close", at("2026-12-23", 15, 30))
        val text = StockAnswers.price("BEL", close, null, daily(30), now).text
        assertTrue(text, "(last close, 23 Dec)" in text)
        assertTrue(text, "Day range ₹127.00 to ₹131.00" in text)
        assertEquals("NSE, 23 Dec 15:20", StockAnswers.stamp(Seen(1.0, "NSE", at("2026-12-23", 15, 20)), now))
        assertEquals("NSE, fetched 11:42", StockAnswers.stamp(nse.copy(timeKnown = false), now))
    }

    @Test
    fun `levels without a session or intraday bars`() {
        assertThrows(DeskProblem::class.java) { StockAnswers.levels("BEL", emptyList(), emptyList(), null, now) }
        val text = StockAnswers.levels("BEL", daily(2), emptyList(), nse, now).text
        assertTrue(text, "above R3" in text)
        assertTrue(text, "Session of 23 Dec" in text)
        assertTrue(text, "Opening range: no intraday bars." in text)
    }

    @Test
    fun `the opening range needs bars from the open`() {
        fun bar(minute: Int) = Candle(at("2026-12-24", 9, minute), 399.0, 401.0, 398.0, 400.0, 10.0)
        val whole = StockAnswers.levels("BEL", daily(2), listOf(bar(15), bar(20), bar(25)), nse, now).text
        assertTrue(whole, "₹398.00 to ₹401.00: price inside it" in whole)
        val late = StockAnswers.levels("BEL", daily(2), listOf(bar(30), bar(35), bar(40)), nse, now).text
        assertTrue(late, "no intraday bars" in late)
    }

    @Test
    fun `indicators refuse too few bars and name what is missing`() {
        val short = assertThrows(DeskProblem::class.java) {
            StockAnswers.indicators("BEL", Timeframe.H1, daily(12), "", " Longer intraday history needs Zerodha.")
        }
        assertEquals("Only 12 finished 1h bars for BEL; 35 are needed. Longer intraday history needs Zerodha.", short.message)
        val text = StockAnswers.indicators("BEL", Timeframe.DAY, daily(60), "to the close of 23 Dec").text
        assertTrue(text, text.startsWith("BEL daily: close ₹159.00, to the close of 23 Dec"))
        assertTrue(text, "200 SMA: needs 200 bars" in text)
        assertTrue(text, "Supertrend up" in text)
        assertEquals(Timeframe.H1, StockAnswers.frame("1H"))
        assertEquals(Timeframe.DAY, StockAnswers.frame("day"))
        assertEquals(null, StockAnswers.frame("3h"))
    }

    @Test
    fun `daily bars take the live price only when there is one`() {
        val (live, liveNote) = StockAnswers.dayBars(daily(3), nse, quote(null), now)
        assertEquals(400.0, live.last().close, 0.0)
        assertEquals("with the price from NSE, 11:42", liveNote)
        val (_, closeNote) = StockAnswers.dayBars(daily(3), null, null, now)
        assertEquals("to the close of 23 Dec", closeNote)
    }

    @Test
    fun `confluence says when only daily answered`() {
        val text = StockAnswers.confluence("BEL", emptyList(), daily(60), "to the close of 23 Dec").text
        assertTrue(text, "Only the daily bars were enough" in text)
        assertThrows(DeskProblem::class.java) { StockAnswers.confluence("BEL", emptyList(), daily(10), "") }
    }

    private fun logged(long: Boolean, stop: Double, exit: Double? = null) =
        JournalEntry(1, "BEL", "", long, entry = 150.0, stop = stop, quantity = 10, openedAtMillis = now, exit = exit)

    private fun paper(long: Boolean, stop: Double?, pending: Boolean = false) =
        PaperTrade(2, "BEL", long, 5, entry = 150.0, stop = stop, target = null, openedAtMillis = now, pending = pending)

    private val last = Seen(159.0, "NSE", nse.atMillis)

    @Test
    fun `exit for buys, with and without a stop`() {
        val text = StockAnswers.exit("BEL", daily(60), last, listOf(logged(true, 140.0), logged(true, 150.0)), listOf(paper(true, null)), now).text
        assertTrue(text, text.startsWith("BEL trailing stop ₹"))
        assertTrue(text, "stop ₹140.00, now +0.9R" in text)
        assertTrue(text, "Logged: bought 10 at ₹150.00, no stop\n" in text)
        assertTrue(text, "Paper: bought 5 at ₹150.00, no stop\n" in text)
        assertTrue(text, "`alert BEL trail`" in text)
    }

    @Test
    fun `exit for a short gives no trailing stop`() {
        val text = StockAnswers.exit("BEL", daily(60), last, listOf(logged(false, 155.0)), emptyList(), now).text
        assertTrue(text, text.startsWith("The trailing stop is for buys only."))
        assertTrue(text, "short 10" in text && "now −1.8R" in text && "price is past this stop" in text)
        assertFalse(text, "alert BEL trail" in text)
    }

    @Test
    fun `exit mixed, closed, waiting and too few bars`() {
        val mixed = StockAnswers.exit("BEL", daily(60), last, listOf(logged(true, 140.0)), listOf(paper(false, 170.0)), now).text
        assertTrue(mixed, "the trailing stop does not apply" in mixed)
        val none = StockAnswers.exit("BEL", daily(20), last, listOf(logged(true, 140.0, exit = 150.0)), listOf(paper(true, 1.0, pending = true)), now).text
        assertTrue(none, "BEL needs 45 daily bars for a trailing stop; the phone has 20." in none)
        assertTrue(none, "No open logged or paper trade in BEL." in none)
    }

    private fun on(date: String, close: Double = 100.0) = Candle(at(date, 9, 15), close, close + 2, close - 2, close, 1000.0)

    private fun live(date: String) = quote(null).copy(timestampMillis = at(date, 11, 42))

    private fun dayNote(bars: List<Candle>, date: String): Pair<Int, String> {
        val (read, note) = StockAnswers.dayBars(bars, nse.copy(atMillis = at(date, 11, 42)), live(date), at(date, 11, 45))
        return read.size to note
    }

    @Test
    fun `missing sessions keep the quote off the series`() {
        val (size, note) = dayNote(listOf(on("2026-12-18"), on("2026-12-21")), "2026-12-24")
        assertEquals(2, size)
        assertEquals("to the close of 21 Dec (later sessions could not be read)", note)
    }

    @Test
    fun `a weekend or a holiday is not a missing session`() {
        // Friday to Monday.
        assertEquals(2, dayNote(listOf(on("2026-12-18")), "2026-12-21").first)
        val holidays = MarketClock.holidays
        try {
            MarketClock.holidays = setOf(LocalDate.parse("2026-12-23"))
            assertEquals(2, dayNote(listOf(on("2026-12-22")), "2026-12-24").first)
        } finally {
            MarketClock.holidays = holidays
        }
    }

    @Test
    fun `stored bars give the 52-week range only once a year is held`() {
        val exchange = quote(398.0).copy(yearHigh = 500.0, yearLow = 50.0)
        assertTrue("52-week range ₹50.00 to ₹500.00" in StockAnswers.price("BEL", nse, exchange, daily(30), now).text)
        val held = StockAnswers.price("BEL", nse, exchange, daily(360), now).text
        assertTrue(held, "52-week range ₹98.00 to ₹461.00" in held)
    }

    @Test
    fun `a quote without a range or previous close is filled from the day's bars`() {
        val bare = quote(398.0).copy(previousClose = null, dayLow = null, dayHigh = null)
        val whole = StockAnswers.price("BEL", nse, bare, listOf(on("2026-12-23", 320.0), on("2026-12-24", 399.0)), now).text
        assertTrue(whole, "+25.00%" in whole)
        assertTrue(whole, "Day range ₹397.00 to ₹401.00" in whole)
        val hole = StockAnswers.price("BEL", nse, bare, listOf(on("2026-12-18", 320.0), on("2026-12-24", 399.0)), now).text
        assertTrue(hole, hole.startsWith("BEL ₹400.00 (NSE"))
        val stale = StockAnswers.price("BEL", nse, bare, listOf(on("2026-12-23", 320.0)), now).text
        assertTrue(stale, "Day range not known." in stale)
    }

    @Test
    fun `chart offers the chart even with no price`() {
        val answer = StockAnswers.chart("BEL", null, now)
        assertEquals("BEL", answer.chart)
        assertEquals("BEL: no price on the phone.", answer.text)
    }
}

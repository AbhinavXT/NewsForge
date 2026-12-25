package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.Flip
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyTradesTest {
    private val watch = Watched(Strategy.PRICE_SMA, listOf(50.0))
    // Monday 5 January 2026, 17:00 in India.
    private val evening = java.time.ZonedDateTime.of(2026, 1, 5, 17, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val day = 86_400_000L
    private fun flip(buy: Boolean, close: Double = 100.0) = Flip("ABC", watch, buy, close)
    private fun quote(open: Double, at: Long) = mapOf("ABC" to DeskPayload(symbol = "ABC", kind = "quote", timestampMillis = at, ltp = open + 5, dayOpen = open, dayHigh = open + 6, dayLow = open - 6))
    /** Ten in the morning, [days] after the evening. */
    private fun morning(days: Int) = evening + days * day - 7 * 3_600_000L

    @Test
    fun `a buy fills at the next open and a sell leaves at the one after it`() {
        val ordered = StrategyTrades.apply(emptyList(), 1_000_000.0, listOf(flip(true)), evening)
        assertEquals(250, ordered.single().quantity)
        assertTrue("told twice, bought once", StrategyTrades.apply(ordered, 1_000_000.0, listOf(flip(true)), evening).size == 1)
        val held = PaperBook.advance(ordered, quote(102.0, morning(1)), morning(1), shares = mapOf("ABC" to emptyList()))
        assertEquals(PaperBook.slipped(102.0, buying = true), held.single().entry, 1e-9)

        val leaving = StrategyTrades.apply(held, 1_000_000.0, listOf(flip(false)), evening + day)
        assertEquals(leaving, PaperBook.decode(PaperBook.encode(1.0, leaving)).second)
        // Still the evening it was told: nothing trades until the next session opens.
        assertTrue(PaperBook.advance(leaving, quote(110.0, evening + day), evening + day).single().open)
        val sold = PaperBook.advance(leaving, quote(110.0, morning(2)), morning(2)).single()
        assertEquals(PaperBook.slipped(110.0, buying = false), sold.exit!!, 1e-9)
        assertEquals("Strategy sold", sold.exitReason)
    }

    @Test
    fun `a sell before the order fills cancels it, and no order outspends the cash`() {
        val ordered = StrategyTrades.apply(emptyList(), 1_000_000.0, listOf(flip(true)), evening)
        assertTrue(StrategyTrades.apply(ordered, 1_000_000.0, listOf(flip(false)), evening + day).isEmpty())
        assertTrue(StrategyTrades.apply(emptyList(), 10_000.0, listOf(flip(true)), evening).isEmpty())
    }

    @Test
    fun `the three records sit side by side and wait for enough paper trades`() {
        val bars = List(200) { i -> (100 + 20 * kotlin.math.sin(i / 10.0)).let { Candle(i * day, it, it, it, it, 1.0) } }
        val lost = PaperTrade(1, "ABC", true, 10, 100.0, null, null, 0L, setup = watch.title, exit = 90.0, closedAtMillis = 1L)
        val own = JournalEntry(1, "ABC", watch.title.uppercase(), true, 100.0, 95.0, 1, 0L, exit = 110.0)
        val early = StrategyRecord.of(listOf(watch), listOf(bars), listOf(lost), listOf(own)).single()
        assertTrue(early.backtest!!.trades > 1)
        assertEquals(10.0, early.live!!.averagePercent, 1e-9)
        assertTrue(early.paper!!.averagePercent < -10)
        assertTrue(early.verdict.startsWith("Too early"))
        val full = early.copy(backtest = TradeRecord(50, 60.0, 2.0), paper = TradeRecord(30, 30.0, -1.0))
        assertTrue(full.verdict.contains("Don't trust"))
        // One no longer watched keeps its paper record.
        assertNull(StrategyRecord.of(emptyList(), listOf(bars), listOf(lost), emptyList()).single().backtest)
    }
    @Test
    fun theTesterPaysTheNextOpen() {
        // Flat at 100, a close of 110 says buy, a close of 90 says sell; the opens after them are 120 and 80.
        val prices = List(60) { 100.0 to 100.0 } + listOf(100.0 to 110.0, 120.0 to 120.0, 120.0 to 90.0, 80.0 to 80.0)
        val bars = prices.mapIndexed { i, (o, c) -> Candle(i * day, o, maxOf(o, c), minOf(o, c), c, 1.0) }
        // ₹25,000 each way: STT 50, stamp 3.75, fees 1.585, GST 0.2853, DP 15.34, halved, plus 5 bp of slippage.
        val side = (50 + 3.75 + 1.585 + 0.2853 + 15.34) / 2 / 25_000 + 0.0005
        val tested = StrategyRecord.of(listOf(watch), listOf(bars), emptyList(), emptyList()).single().backtest!!
        assertEquals((80.0 / 120.0 * (1 - side) * (1 - side) - 1) * 100, tested.averagePercent, 1e-9)
    }

}

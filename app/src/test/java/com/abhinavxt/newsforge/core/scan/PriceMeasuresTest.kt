package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import kotlin.math.sqrt

class PriceMeasuresTest {

    /** Mon 7 to Thu 24 December 2026, weekends left out. */
    private val dates = listOf(7, 8, 9, 10, 11, 14, 15, 16, 17, 18, 21, 22, 23, 24).map { LocalDate.of(2026, 12, it) }

    private fun bar(day: LocalDate, close: Double, volume: Double = 100.0) =
        Candle(MarketClock.closeMillis(day), close, close, close, close, volume)

    private fun bars(vararg close: Double) = close.indices.map { bar(dates[it], close[it]) }

    private fun row(day: LocalDate, percent: Double) = DeliveryDay(day, 1.0, percent, 1.0, 1.0)

    private val published = dates.take(5).toSet()
    private val rows = dates.take(5).mapIndexed { i, d -> row(d, 10.0 * (i + 1)) }
    private val flatBars = dates.take(5).map { bar(it, 100.0) }

    @Test
    fun `delivery is the mean of the last n published sessions`() {
        // Days 3 to 5: (30 + 40 + 50) / 3.
        assertEquals(Delivery(40.0, dates[4]), PriceMeasures.delivery(rows, published, flatBars, 3))
        // Across the weekend: 9, 10, 11 and 14 December.
        assertEquals(Delivery(45.0, dates[5]), PriceMeasures.delivery(rows + row(dates[5], 60.0), published + dates[5], flatBars, 4))
        assertNull(PriceMeasures.delivery(rows, published, flatBars, 6))
        assertNull(PriceMeasures.delivery(rows, emptySet(), flatBars, 1))
    }

    @Test
    fun `today's file not out yet ends the window at the last published session`() {
        val today = flatBars + bar(dates[5], 100.0)
        assertEquals(Delivery(45.0, dates[4]), PriceMeasures.delivery(rows, published, today, 2))
    }

    @Test
    fun `a missing file or a traded day without a row is unknown`() {
        assertNull(PriceMeasures.delivery(rows, published - dates[2], flatBars, 4))
        val gone = rows.filter { it.day != dates[2] }
        assertNull(PriceMeasures.delivery(gone, published, flatBars, 3))
        // Outside the window it does not matter.
        assertEquals(45.0, PriceMeasures.delivery(gone, published, flatBars, 2)!!.percent, 1e-9)
    }

    @Test
    fun `a day without trade is not counted as zero`() {
        val gone = rows.filter { it.day != dates[2] }
        val idle = flatBars.filterIndexed { i, _ -> i != 2 }
        // (40 + 50) / 2.
        assertEquals(45.0, PriceMeasures.delivery(gone, published, idle, 3)!!.percent, 1e-9)
        // Suspended to the end: nothing says the bars are not merely stale.
        assertNull(PriceMeasures.delivery(rows.take(3), published, flatBars.take(3), 3))
    }

    @Test
    fun `delivery needs trade on half of the sessions`() {
        val idle = dates.take(5).mapIndexed { i, d -> bar(d, 100.0, if (i == 0 || i == 4) 100.0 else 0.0) }
        val ends = listOf(rows[0], rows[4])
        // Two traded days of five is under half; one of two is half.
        assertNull(PriceMeasures.delivery(ends, published, idle, 5))
        assertEquals(50.0, PriceMeasures.delivery(ends, published, idle, 2)!!.percent, 1e-9)
    }

    @Test
    fun `delivery is dated by the newest session in the mean`() {
        val saturday = LocalDate.of(2026, 12, 12)
        val got = PriceMeasures.delivery(rows + row(saturday, 90.0), published + saturday, flatBars, 2)
        assertEquals(Delivery(45.0, dates[4]), got)
    }

    @Test
    fun `turnover is typical price times volume in crore`() {
        // (110 + 90 + 100) / 3 = 100, times 5 lakh shares = 5 crore.
        assertEquals(5.0, PriceMeasures.turnover(Candle(0, 100.0, 110.0, 90.0, 100.0, 500_000.0))!!, 1e-9)
        assertNull(PriceMeasures.turnover(bar(dates[0], 100.0, 0.0)))
        assertNull(PriceMeasures.turnover(bar(dates[0], Double.NaN)))
        assertNull(PriceMeasures.turnover(bar(dates[0], 100.0, Double.POSITIVE_INFINITY)))
        for ((high, low, close) in listOf(Triple(0.0, 90.0, 100.0), Triple(110.0, -1.0, 100.0), Triple(110.0, 90.0, 0.0))) {
            assertNull(PriceMeasures.turnover(Candle(0, 100.0, high, low, close, 500_000.0)))
        }
    }

    @Test
    fun `volatility is the yearly spread of daily changes`() {
        // Changes +10% and -10%: mean 0, sample variance 0.02.
        assertEquals(sqrt(0.02 * 252) * 100, PriceMeasures.volatility(bars(100.0, 110.0, 99.0), 2)!!, 1e-9)
        assertEquals(0.0, PriceMeasures.volatility(bars(50.0, 50.0, 50.0), 2)!!, 0.0)
        assertNull(PriceMeasures.volatility(bars(100.0, 110.0), 2))
        assertNull(PriceMeasures.volatility(bars(100.0, 0.0, 99.0), 2))
    }

    @Test
    fun `a break inside the volatility window is unknown`() {
        val b = bars(100.0, 100.0, 110.0, 99.0)
        assertNull(PriceMeasures.volatility(b, 2, setOf(dates[2])))
        assertNull(PriceMeasures.volatility(b, 2, setOf(dates[3])))
        // The move into the window's first close is not part of it.
        assertEquals(sqrt(0.02 * 252) * 100, PriceMeasures.volatility(b, 2, setOf(dates[1]))!!, 1e-9)
    }

    /** Index closes moving +1, -2, +3, -1 per cent and so on. */
    private val moves = listOf(0.01, -0.02, 0.03, -0.01, 0.02, -0.03, 0.01, 0.02, -0.01, 0.03, -0.02, 0.01, -0.01)
    private fun path(times: Double) = moves.runningFold(100.0) { p, m -> p * (1 + times * m) }
    private val nifty = dates.zip(path(1.0)).toMap()
    private fun stock(times: Double) = bars(*path(times).toDoubleArray())

    @Test
    fun `beta is the stock's move for each of the index's`() {
        assertEquals(1.0, PriceMeasures.beta(stock(1.0), nifty, 13)!!, 1e-9)
        assertEquals(2.0, PriceMeasures.beta(stock(2.0), nifty, 13)!!, 1e-9)
        assertEquals(-1.0, PriceMeasures.beta(stock(-1.0), nifty, 13)!!, 1e-9)
        assertEquals(0.0, PriceMeasures.beta(stock(0.0), nifty, 13)!!, 0.0)
    }

    @Test
    fun `beta pairs by date and a missing day joins the changes on both sides`() {
        // The stock is the index itself, so any pairing by position would miss 1.
        assertEquals(1.0, PriceMeasures.beta(stock(1.0).filterIndexed { i, _ -> i != 4 }, nifty, 13)!!, 1e-9)
        assertEquals(1.0, PriceMeasures.beta(stock(1.0), nifty - dates[4], 12)!!, 1e-9)
    }

    @Test
    fun `too little to go on is unknown`() {
        // 11 of 13 pairs is under 90%.
        assertNull(PriceMeasures.beta(stock(1.0).filterIndexed { i, _ -> i != 4 && i != 7 }, nifty, 13))
        // Suspended for the last three sessions.
        assertNull(PriceMeasures.beta(stock(1.0).dropLast(3), nifty, 13))
        assertNull(PriceMeasures.beta(stock(1.0).takeLast(4), nifty, 13))
        assertNull(PriceMeasures.beta(stock(1.0), nifty, 14))
        assertNull(PriceMeasures.beta(stock(1.0), dates.associateWith { 100.0 }, 13))
        assertNull(PriceMeasures.beta(stock(1.0), dates.indices.associate { dates[it] to 100.0 * Math.pow(1.01, it.toDouble()) }, 13))
    }

    @Test
    fun `a break inside the beta window is unknown`() {
        assertNull(PriceMeasures.beta(stock(1.0), nifty, 4, setOf(dates[10])))
        assertNull(PriceMeasures.beta(stock(1.0), nifty, 4, setOf(dates[13])))
        assertEquals(1.0, PriceMeasures.beta(stock(1.0), nifty, 4, setOf(dates[9]))!!, 1e-9)
    }
}

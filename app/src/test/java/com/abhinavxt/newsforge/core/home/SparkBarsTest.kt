package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class SparkBarsTest {
    // Monday to Friday of a week without a holiday; the row is of the Friday.
    private val day = LocalDate.of(2026, 3, 13)

    private fun bar(date: Int, close: Double, open: Double = close) =
        Candle(LocalDate.of(2026, 3, date).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), open, close, open, close, 1.0)

    private fun row(previous: Double, last: Double) = DeskPayload("A", DeskPayload.KIND_EXCHANGE, 0L, ltp = last, previousClose = previous, dayOpen = last)

    private fun split(exDate: Int, factor: Double?) = listOf(PriceEvent("A", LocalDate.of(2026, 3, exDate), PriceAction.SPLIT, factor))

    private val split = listOf(bar(9, 100.0), bar(10, 102.0), bar(11, 51.0), bar(12, 52.0))

    @Test fun `a listed split is taken out of bars as traded`() {
        val out = SparkBars.of(split, true, row(52.0, 53.0), day) { _, _ -> split(11, 0.5) }!!
        assertEquals(listOf(50.0, 51.0, 51.0, 52.0), out.map { it.close })
    }

    @Test fun `stored bars with a listed event may be adjusted already, so are refused`() {
        assertNull(SparkBars.of(split, false, row(52.0, 53.0), day) { _, _ -> split(11, 0.5) })
    }

    @Test fun `no line without the ratio or with an unexplained halving`() {
        assertNull(SparkBars.of(split, true, row(52.0, 53.0), day) { _, _ -> split(11, null) })
        assertNull(SparkBars.of(split, true, row(52.0, 53.0), day) { _, _ -> emptyList() })
    }

    @Test fun `an ex-date today restates every bar`() {
        val bars = listOf(bar(11, 100.0), bar(12, 102.0))
        val out = SparkBars.of(bars, true, row(51.0, 50.0), day) { _, _ -> split(13, 0.5) }!!
        assertEquals(listOf(50.0, 51.0), out.map { it.close })
        assertNull(SparkBars.of(bars, true, row(51.0, 50.0), day) { _, _ -> null })
    }

    @Test fun `a fall a small bonus would make is doubted only when the ex-dates are not known`() {
        val bars = listOf(bar(11, 100.0), bar(12, 91.0, open = 91.0))
        assertNull(SparkBars.of(bars, true, row(91.0, 92.0), day) { _, _ -> null })
        assertEquals(2, SparkBars.of(bars, true, row(91.0, 92.0), day) { _, _ -> emptyList() }!!.size)
    }

    @Test fun `bars that stop before the last session are not drawn`() {
        assertNull(SparkBars.of(listOf(bar(9, 100.0), bar(10, 101.0)), true, row(101.0, 102.0), day) { _, _ -> emptyList() })
    }

    @Test fun `the day's own bar is left out`() {
        val bars = listOf(bar(12, 100.0), bar(13, 101.0))
        assertEquals(listOf(100.0), SparkBars.of(bars, true, row(100.0, 101.0), day) { _, _ -> emptyList() }!!.map { it.close })
    }
}

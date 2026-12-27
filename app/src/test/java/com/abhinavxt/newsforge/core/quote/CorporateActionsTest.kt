package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CorporateActionsTest {

    private fun bar(t: Long, o: Double, c: Double, v: Double = 100.0) = Candle(t, o, maxOf(o, c), minOf(o, c), c, v)

    @Test
    fun `a split halves everything before it and doubles its volume`() {
        val raw = listOf(bar(1, 1000.0, 1010.0), bar(2, 1010.0, 1000.0), bar(3, 502.0, 505.0), bar(4, 505.0, 510.0))
        val adj = CorporateActions.adjust(raw)
        assertEquals(505.0, adj[2].close, 1e-9)
        assertEquals(1000.0 * 502.0 / 1000.0, adj[1].close, 1e-9)
        assertEquals(100.0 * 1000.0 / 502.0, adj[0].volume, 1e-9)
        assertEquals(510.0, adj[3].close, 1e-9)
    }

    @Test
    fun `ordinary moves, even limit moves, are left alone`() {
        val raw = listOf(bar(1, 100.0, 100.0), bar(2, 80.0, 81.0), bar(3, 81.0, 97.0))
        assertEquals(raw, CorporateActions.adjust(raw))
    }

    @Test
    fun `two actions compound`() {
        val raw = listOf(bar(1, 400.0, 400.0), bar(2, 200.0, 200.0), bar(3, 100.0, 100.0))
        val adj = CorporateActions.adjust(raw)
        assertEquals(100.0, adj[0].close, 1e-9)
        assertEquals(100.0, adj[1].close, 1e-9)
        assertEquals(400.0, adj[0].volume, 1e-9)
    }

    private val exDay = LocalDate.of(2026, 12, 23)
    private fun split(factor: Double?, action: PriceAction = PriceAction.SPLIT) = PriceEvent("X", exDay, action, factor)

    /** The close of the day before the gap, as restated: the announced ratio or the gap itself. */
    private fun before(open: Double, vararg listed: PriceEvent) =
        CorporateActions.adjust(listOf(bar(1, 36_000.0, 36_000.0), bar(2, open, 2_151.0)), listed = { _, _ -> listed.toList() })[0].close

    @Test
    fun `the announced ratio is used where it fits the price`() {
        assertEquals(1_800.0, before(1_851.0, split(0.05)), 1e-9)
        // A bonus and a split on one day count together.
        assertEquals(1_800.0, before(1_851.0, split(0.1), split(0.5, PriceAction.BONUS)), 1e-9)
        // A dividend in the same notice changes nothing about the ratio.
        val rows = listOf(mapOf("symbol" to "X", "exDate" to "23-Dec-2026", "subject" to "Face Value Split From Rs 100 To Rs 5/Dividend - Rs 50 Per Share"))
        assertEquals(1_800.0, before(1_851.0, *Dividends.priceEvents(rows).toTypedArray()), 1e-9)
    }

    @Test
    fun `the gap is used where the announcement cannot be`() {
        assertEquals(1_851.0, before(1_851.0), 1e-9)
        // Ten does not fit a fall to a twentieth.
        assertEquals(1_851.0, before(1_851.0, split(0.1)), 1e-9)
        // A demerger's share of the fall is not known, so neither is the whole.
        assertEquals(1_851.0, before(1_851.0, split(0.05), split(null, PriceAction.DEMERGER)), 1e-9)
    }

    @Test
    fun `an ex-date is looked up for the sessions of the gap alone`() {
        fun day(d: LocalDate, open: Double, close: Double) = NseHistory.Day(d, bar(d.atTime(9, 15).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toInstant().toEpochMilli(), open, close), null, "EQ")
        val days = listOf(day(exDay.minusDays(1), 36_000.0, 36_000.0), day(exDay, 1_851.0, 2_151.0))
        val asked = ArrayList<Pair<LocalDate, LocalDate>>()
        val adjusted = CorporateActions.adjustDays(days) { after, through -> asked += after to through; listOf(split(0.05)) }
        assertEquals(1_800.0, adjusted[0].close, 1e-9)
        assertEquals(listOf(exDay to exDay), asked)
    }

    @Test
    fun `bars divided by a gap that came out whole keep whole volumes but not the ratio's`() {
        val raw = listOf(Candle(1, 980.05, 995.0, 975.5, 990.0, 12_345.0), Candle(2, 990.0, 1001.2, 985.0, 997.35, 54_321.0))
        val byGap = CorporateActions.scaled(raw, listOf(3L to 11.0))
        assertTrue(CorporateActions.asSent(raw))
        assertTrue(byGap.all { it.volume == Math.rint(it.volume) })
        assertFalse(CorporateActions.asSent(byGap))
        assertFalse(CorporateActions.sizedBy(byGap, 10.0))
        assertTrue(CorporateActions.sizedBy(CorporateActions.scaled(raw, listOf(3L to 10.0)), 10.0))
        // A ratio that is not whole leaves volumes that are not, and still tells.
        assertTrue(CorporateActions.sizedBy(CorporateActions.scaled(raw, listOf(3L to 1.5)), 1.5))
        assertFalse(CorporateActions.sizedBy(CorporateActions.scaled(raw, listOf(3L to 1.5 * 1.03)), 1.5))
    }
}

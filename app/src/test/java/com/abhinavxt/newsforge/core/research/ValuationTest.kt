package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValuationTest {

    private fun page(name: String) = javaClass.getResource("/research/screener-$name.html")!!.readText()
    private val tcs = ScreenerParser.parse("TCS", page("tcs"), 0L)!!

    @Test
    fun `the yearly accounts are read by line and period`() {
        assertEquals(142.64, tcs.statements.getValue("EPS in Rs").values.last(), 0.0)
        assertEquals("Mar 2026", tcs.yearly("EPS in Rs").keys.last())
        // The September balance sheet has no full year beside it.
        assertEquals(106_878.0, tcs.yearly("Reserves").values.last(), 0.0)
        assertEquals(11_283.0 / (362 + 106_878), tcs.debtToEquity!!, 1e-9)
    }

    @Test
    fun `fair value is the middle of the models and moves with growth`() {
        val v = Valuations.of(tcs)!!
        assertTrue(v.models.size >= 4)
        assertTrue(v.fair in v.models.minOf { it.second }..v.models.maxOf { it.second })
        assertTrue(v.bear!! < v.fair && v.fair < v.bull!!)
        assertEquals(v.fair, v.grid.fair[v.grid.growths.indexOf(v.growth)][v.grid.requireds.indexOf(v.required)]!!, 1e-9)
    }

    @Test
    fun `growth read back from a discounted value is the growth put in`() {
        assertEquals(0.12, Valuations.impliedGrowth(10.0, Valuations.dcf(10.0, 0.12, 0.13)!!, 0.13)!!, 1e-6)
        assertNull(Valuations.impliedGrowth(10.0, 1e9, 0.13))
        assertNull(Valuations.dcf(-1.0, 0.1, 0.13))
    }

    @Test
    fun `quality is scored for a company and withheld for a bank`() {
        val q = Valuations.quality(tcs)!!
        assertEquals(7, q.fChecked)
        // Borrowings rose and the margin slipped... only what the accounts say counts.
        assertEquals("safe", q.zone)
        assertTrue(q.roicPercent!! in 30.0..60.0)
        assertNull(Valuations.quality(ScreenerParser.parse("SBIN", page("sbin"), 0L)!!))
    }

    @Test
    fun `past valuation needs three years of prices`() {
        val closes = tcs.yearly("EPS in Rs").mapValues { it.value * 25 }
        val r = Valuations.peRange(tcs, closes)!!
        assertEquals(25.0, r.median, 1e-9)
        assertEquals(if (tcs.pe!! < 21.25) "cheap for itself" else if (tcs.pe!! > 28.75) "dear for itself" else "near its usual", r.read)
        assertNull(Valuations.peRange(tcs, closes.entries.take(2).associate { it.toPair() }))
        assertNotNull(tcs.pe)
    }
}

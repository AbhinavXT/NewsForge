package com.abhinavxt.newsforge.core.plan

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperPrefillTest {
    private fun plan(entry: Double, stop: Double) = TradePlans.plan(PlanInputs(entry, stop, riskRupees = 1000.0))!!

    @Test
    fun `a long plan carries its levels and shares`() {
        val p = PaperPrefill.from("TCS", plan(100.05, 95.05), target = 112.5, setup = "ORB")
        assertEquals(PaperPrefill("TCS", true, 100.05, 95.05, 112.5, 200, "ORB"), p)
        assertFalse(p.intraday)
    }

    @Test
    fun `a short plan is intraday and has no target unless one was typed`() {
        val p = PaperPrefill.from("M&M", plan(100.0, 104.0), target = null, setup = "")
        assertFalse(p.long)
        assertTrue(p.intraday)
        assertNull(p.target)
        assertEquals(250, p.quantity)
        assertNull(PaperPrefill.from("M&M", plan(100.0, 104.0), target = 0.0, setup = "").target)
    }

    @Test
    fun `a limit is needed only when the entry differs from the live price by a paisa or more`() {
        val p = PaperPrefill("TCS", true, 100.05, 95.0, null, 1)
        assertFalse(p.needsLimit(100.05))
        assertFalse(p.needsLimit(100.0500001))
        assertTrue(p.needsLimit(100.10))
        assertTrue(p.needsLimit(100.04))
    }

    @Test
    fun `fields hold the number exactly, whatever the locale`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("100.00", PaperPrefill.field(100.0))
            assertEquals("95.50", PaperPrefill.field(95.5))
            assertEquals("1234567.85", PaperPrefill.field(1234567.85))
            assertEquals("100.005", PaperPrefill.field(100.005))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the saved form reads back, long and short`() {
        val long = PaperPrefill("BAJAJ-AUTO", true, 100.005, 95.0, 120.0, 7, "a|b: c")
        val short = PaperPrefill("M&M", false, 100.0, 104.0, null, 3)
        for (p in listOf(long, short)) assertEquals(p, PaperPrefill.decode(p.encode()))
        // What an earlier version saved for the paper screen: a symbol alone, or nothing.
        assertNull(PaperPrefill.decode("TCS"))
        assertNull(PaperPrefill.decode(""))
    }

    @Test
    fun `a limit past the live price is called out`() {
        assertNull(PaperPrefill.atOnce(long = true, limit = 100.0, live = 101.0, marketOpen = true))
        assertNull(PaperPrefill.atOnce(long = true, limit = 100.0, live = 100.0, marketOpen = true))
        assertNull(PaperPrefill.atOnce(long = false, limit = 100.0, live = 99.0, marketOpen = true))
        assertTrue("below your limit" in PaperPrefill.atOnce(long = true, limit = 100.0, live = 99.0, marketOpen = true)!!)
        assertTrue("next open" in PaperPrefill.atOnce(long = false, limit = 100.0, live = 101.0, marketOpen = false)!!)
    }

    @Test
    fun `the first price picks market or limit unless the reader already has`() {
        val p = PaperPrefill("TCS", true, 100.0, 95.0, null, 1)
        assertEquals(false to "100.00", p.onFirstPrice(100.0, tapped = false, limitOrder = false, typed = ""))
        assertEquals(true to "100.00", p.onFirstPrice(101.0, tapped = false, limitOrder = false, typed = ""))
        // Tapped while the price was on its way: Market stays Market, Limit stays Limit.
        assertEquals(false to "100.00", p.onFirstPrice(101.0, tapped = true, limitOrder = false, typed = ""))
        assertEquals(true to "100.00", p.onFirstPrice(100.0, tapped = true, limitOrder = true, typed = ""))
        assertEquals(true to "99.5", p.onFirstPrice(101.0, tapped = true, limitOrder = true, typed = "99.5"))
    }

    @Test
    fun `figures are read with separators, and others are called unreadable`() {
        assertEquals(1250.0, PaperPrefill.figure("1,250")!!, 0.0)
        assertEquals(123456.5, PaperPrefill.figure(" 1,23,456.5 ")!!, 0.0)
        for (bad in listOf("112,5", "abc", "0", "-5")) assertTrue(bad, PaperPrefill.unreadable(bad))
        assertFalse(PaperPrefill.unreadable(""))
        assertFalse(PaperPrefill.unreadable("412"))
    }

    @Test
    fun `a saved paper screen comes back, with a plan or as an earlier version left it`() {
        val plan = PaperPrefill("TCS", false, 100.0, 104.0, 90.0, 5, "ORB")
        assertEquals("TCS" to plan, PaperPrefill.fromRoute(PaperPrefill.route("TCS", plan)))
        assertEquals("TCS" to null, PaperPrefill.fromRoute(PaperPrefill.route("TCS", null)))
        assertEquals(null to null, PaperPrefill.fromRoute(PaperPrefill.route(null, null)))
        // Saved before plans were carried: the symbol alone, or nothing.
        assertEquals("M&M" to null, PaperPrefill.fromRoute("M&M"))
        assertEquals(null to null, PaperPrefill.fromRoute(""))
    }
}

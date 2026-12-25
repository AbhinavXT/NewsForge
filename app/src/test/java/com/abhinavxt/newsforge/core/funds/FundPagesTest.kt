package com.abhinavxt.newsforge.core.funds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FundPagesTest {

    /** The page as it was on 25 Dec 2026, cut to a few holdings. */
    private val page = javaClass.classLoader!!.getResource("funds/groww-fund.html")!!.readText()

    @Test
    fun `a fund page gives holdings, costs and people`() {
        val f = FundPages.read(page)!!
        assertEquals(122639, f.code)
        assertEquals("2026-11-30", f.asOf.toString())
        assertEquals("HDFC Bank Ltd", f.holdings.first().name)
        assertEquals(8.59, f.holdings.first().percent, 0.01)
        assertEquals(listOf("HDFC Bank Ltd", "ICICI Bank Ltd", "ITC Ltd"), f.shares.map { it.name })
        assertEquals("Financial", f.bySector().first().first)
        assertEquals(setOf("Shares", "Futures and options", "Bonds and deposits", "Cash"), f.byKind().map { it.first }.toSet())
        assertEquals(0.68, f.yearlyCost!!, 1e-9)
        assertEquals(2, f.managers.size)
        assertNull(FundPages.read("<html>busy</html>"))
    }

    @Test
    fun `only the same fund is accepted, whichever plan`() {
        val f = FundPages.read(page)!!
        assertTrue(FundPages.isFor(f, 122640, "Parag Parikh Flexi Cap Fund - Regular Plan - Growth"))
        assertFalse(FundPages.isFor(f, 1, "Parag Parikh Large Cap Fund - Direct Plan - Growth"))
        assertFalse(FundPages.isFor(f.copy(code = 1, name = "Edelweiss Mid Cap Fund"), 2, "Edelweiss Large & Mid Cap Fund - Direct Plan"))
    }

    @Test
    fun `the page is found by the current name, or the nearest address`() {
        assertEquals("https://groww.in/mutual-funds/amc/aditya-birla-sun-life-mutual-funds", FundPages.houseUrl("Aditya Birla Sun Life Mutual Fund"))
        val house = """<td class="a"><a class="b" href="/mutual-funds/hdfc-equity-fund-direct-growth">HDFC Flexi Cap Fund</a></td><td><a href="/mutual-funds/hdfc-large-and-mid-cap-fund-direct-growth">HDFC Large &amp; Mid Cap Fund</a></td>"""
        assertEquals(listOf("hdfc-equity-fund-direct-growth"), FundPages.inHouse(house, "HDFC Flexi Cap Fund - Direct Plan - Growth Option"))
        assertEquals(listOf("hdfc-large-and-mid-cap-fund-direct-growth"), FundPages.inHouse(house, "HDFC Large and Mid Cap Fund - Growth"))
        val all = "<loc>https://groww.in/mutual-funds</loc><loc>https://groww.in/mutual-funds/axis-small-cap-fund-direct-growth</loc><loc>https://groww.in/mutual-funds/axis-gold-fund-direct-growth</loc>"
        assertEquals("axis-small-cap-fund-direct-growth", FundPages.closest(all, "Axis Small Cap Fund - Regular Plan - Growth").first())
    }

    @Test
    fun `a fund from its page still overlaps with one from a file`() {
        val file = FundPortfolio("A", listOf(FundStake("HDFC Bank Limited", "INE040A01034", 8.0)), 0)
        val web = FundPortfolio("B", listOf(FundStake("HDFC Bank Ltd", null, 5.0)), 0)
        assertEquals(5.0, FundHoldings.overlap(file, web).percent, 1e-9)
        assertEquals(5.0, FundHoldings.overlap(web, file).percent, 1e-9)
    }
}

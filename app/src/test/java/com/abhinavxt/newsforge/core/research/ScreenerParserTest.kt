package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.feed.FeedParser
import com.abhinavxt.newsforge.data.ResearchRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Against Screener.in and Google News pages as they were fetched on 2026-12-22. */
class ScreenerParserTest {

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/research/$name")) { "missing fixture $name" }
            .use { it.readBytes().decodeToString() }

    @Test
    fun readsABanksPage() {
        val f = requireNotNull(ScreenerParser.parse("sbin", resource("screener-sbin.html"), 1L))
        assertEquals("SBIN", f.symbol)
        assertEquals("State Bank of India", f.name)
        assertEquals(1_002_646.0, f.marketCapCrore!!, 0.5)
        assertEquals(1_086.0, f.price!!, 0.01)
        assertEquals(1_235.0, f.yearHigh!!, 0.01)
        assertEquals(934.0, f.yearLow!!, 0.01)
        assertEquals(11.8, f.pe!!, 0.001)
        assertEquals(728.0, f.bookValue!!, 0.01)
        assertEquals(1.60, f.dividendYield!!, 0.001)
        assertEquals(6.13, f.roce!!, 0.001)
        assertEquals(15.4, f.roe!!, 0.001)
        assertEquals("Banks", f.broadIndustry)
        assertEquals("Public Sector Bank", f.industry)
        assertTrue(f.about!!.startsWith("State Bank of India is a Fortune 500 company"))
        // The citation marker is dropped from the text.
        assertTrue("[1]" !in f.about!!)
        assertEquals(14.0, f.salesGrowth["3 Years"]!!, 0.001)
        assertEquals(30.0, f.profitGrowth["5 Years"]!!, 0.001)
        assertEquals(11.0, f.priceCagr["1 Year"]!!, 0.001)
        assertEquals(15.0, f.roeHistory["Last Year"]!!, 0.001)
        assertEquals(55.45, f.promoterHolding!!, 0.001)
        // 55.45 now against 55.50 four quarters back.
        assertEquals(-0.05, f.promoterChange!!, 0.001)
        assertEquals(11.07, f.fiiHolding!!, 0.001)
        assertEquals(26.21, f.diiHolding!!, 0.001)
        assertEquals(listOf("Company has been maintaining a healthy dividend payout of 18.6%"), f.pros)
        assertEquals(4, f.cons.size)
    }

    @Test
    fun aBankHasRevenueRatherThanSales() {
        val f = requireNotNull(ScreenerParser.parse("SBIN", resource("screener-sbin.html"), 1L))
        assertEquals(ScreenerParser.QUARTERS, f.quarters.size)
        val last = f.quarters.last()
        assertEquals("Sep 2026", last.period)
        assertNotNull(last.sales)
        assertNotNull(last.netProfit)
    }

    @Test
    fun readsAnITCompanysQuarters() {
        val f = requireNotNull(ScreenerParser.parse("TCS", resource("screener-tcs.html"), 1L))
        assertEquals("IT - Software", f.broadIndustry)
        assertEquals("Computers - Software & Consulting", f.industry)
        assertEquals(51.8, f.roe!!, 0.001)
        assertEquals(63.0, f.roce!!, 0.001)
        assertEquals(8.0, f.profitGrowth["3 Years"]!!, 0.001)
        assertEquals(71.77, f.promoterHolding!!, 0.001)
        val last = f.quarters.last()
        assertEquals("Sep 2026", last.period)
        assertEquals(73_188.0, last.sales!!, 0.5)
        assertEquals(13_934.0, last.netProfit!!, 0.5)
        // Sep 2026 against Sep 2025: 13,934 on 12,131.
        assertEquals((13_934.0 - 12_131.0) / 12_131.0 * 100, f.profitYoY!!, 0.01)
        assertEquals((73_188.0 - 65_799.0) / 65_799.0 * 100, f.salesYoY!!, 0.01)
        assertEquals(2_533.0 / 329.0, f.priceToBook!!, 0.001)
    }

    @Test
    fun aMissingCompanyIsNull() {
        assertNull(ScreenerParser.parse("NOSUCHCO", resource("screener-404.html"), 1L))
        assertNull(ScreenerParser.parse("X", "<html><body>Login</body></html>", 1L))
    }

    @Test
    fun readsSearchAndDropsBseOnlyCodes() {
        val matches = ScreenerParser.parseSearch(resource("screener-search.json"))
        assertEquals(listOf("TMCV", "TMPV", "TATAMTRDVR"), matches.map { it.symbol })
        assertEquals("Tata Motors Ltd", matches.first().name)
        assertNull(ScreenerParser.symbolFromUrl("/company/500570/"))
        assertEquals(emptyList<CompanyMatch>(), ScreenerParser.parseSearch("not json"))
    }

    @Test
    fun readsIndianNumbers() {
        assertEquals(1_002_646.0, ScreenerParser.number("10,02,646")!!, 0.0)
        assertEquals(27.0, ScreenerParser.number("+27%")!!, 0.0)
        assertEquals(-2_273.0, ScreenerParser.number("-2,273")!!, 0.0)
        assertNull(ScreenerParser.number(""))
    }

    @Test
    fun googleNewsSearchParses() {
        val items = FeedParser.parse(resource("gnews-sbin.xml").toByteArray()).items
        assertTrue(items.size > 10)
        assertTrue(items.all { it.link.startsWith("https://news.google.com/") })
        assertTrue(items.any { it.publishedAtMillis != null })
    }

    @Test
    fun companyNamesLoseTheirSuffix() {
        assertEquals("State Bank of India", ResearchRepository.shortName("State Bank of India Ltd."))
        assertEquals("Tata Motors", ResearchRepository.shortName("Tata Motors Limited"))
        assertEquals("Infosys", ResearchRepository.shortName("Infosys"))
    }
}

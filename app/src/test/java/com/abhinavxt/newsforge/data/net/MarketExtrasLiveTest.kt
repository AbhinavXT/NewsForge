package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.filings.Insiders
import com.abhinavxt.newsforge.core.funds.Funds
import com.abhinavxt.newsforge.core.market.CueGroup
import com.abhinavxt.newsforge.core.market.GlobalCues
import com.abhinavxt.newsforge.core.quote.OptionLadders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** CNBC, NSE and mfapi.in responses as they were on 23 Dec 2026. */
class MarketExtrasLiveTest {
    @Test
    fun anErrorAnswerIsNotAnEmptyList() {
        org.junit.Assert.assertThrows(com.abhinavxt.newsforge.core.feed.FeedParseException::class.java) {
            ExtraJson.nseList("""{"error":true,"msg":"Resource not found"}""".toByteArray())
        }
        assertEquals(0, ExtraJson.nseList("""{"data":[]}""".toByteArray()).size)
    }


    /** NSE's real answers of 25 Dec 2026: a stock with no events gets an empty list, which is "none", not "unread". */
    @Test
    fun aStockWithNoShareEventsReadsAsNone() {
        val none = com.abhinavxt.newsforge.core.portfolio.Dividends.parse(ExtraJson.nseList(fixture("nse/corporate-actions-none.json")))
        assertEquals(0, none.factors.size)
        assertTrue(ExtraJson.nseList(fixture("nse/corporate-actions-itc.json")).any { it["subject"] == "Demerger" })
    }

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { "missing fixture $name" }.readBytes()

    @Test
    fun `cnbc quotes parse with formatted numbers and groups`() {
        val cues = GlobalCues.parse(ExtraJson.cnbcQuotes(fixture("global/cnbc-quotes.json")))
        val spx = cues.first { it.code == "@SP.1" }
        assertEquals(CueGroup.US, spx.group)
        assertEquals(7385.50, spx.last, 1e-9)
        assertEquals(0.03, spx.changePercent!!, 1e-9)
        assertNotNull(spx.atMillis)
        val inr = cues.first { it.code == "INR=" }
        assertEquals(CueGroup.MACRO, inr.group)
        assertTrue(inr.last > 80)
        assertNotNull(GlobalCues.read(cues))
    }

    @Test
    fun `option chain v3 becomes a ladder with inferred lot`() {
        val (rows, underlying) = NseJson.optionChain(fixture("nse/option-chain-v3.json"))
        val expiries = NseJson.expiries(fixture("nse/option-contract-info.json"))
        val ladder = OptionLadders.from("NIFTY", rows, underlying, expiries, 0L)!!
        assertEquals("29-Dec-2026", ladder.expiry)
        assertEquals(30, ladder.rows.size)
        assertEquals(65, ladder.lotSize)
        assertEquals(25526.0, ladder.underlying!!, 1e-9)
        assertEquals(25550.0, ladder.atmStrike!!, 50.0)
        assertTrue(ladder.rows.any { it.call.lastPrice != null && it.put.iv != null })
        assertNotNull(ladder.summary?.putCallRatio)
        assertEquals("29-Dec-2026", ladder.expiries.first())
    }

    @Test
    fun `etf list reads price, nav and premium`() {
        val etfs = Funds.etfs(ExtraJson.nseList(fixture("nse/etf.json")))
        val bees = etfs.first { it.symbol == "NIFTYBEES" }
        assertEquals(290.21, bees.price, 1e-9)
        assertEquals(290.6375, bees.nav!!, 1e-9)
        assertEquals((290.21 - 290.6375) / 290.6375 * 100, bees.premiumPercent!!, 1e-9)
        assertEquals("22-Dec-2026", ExtraJson.nseMeta(fixture("nse/etf.json"))["navDate"])
    }

    @Test
    fun `fund search puts direct growth first and history gives returns`() {
        val matches = Funds.search(ExtraJson.fundSearch(fixture("funds/search.json")))
        assertTrue(matches.isNotEmpty())
        assertTrue(matches.first().direct && matches.first().growth)
        val (meta, rows) = ExtraJson.fundHistory(fixture("funds/history.json"))
        val record = Funds.record(meta, rows)!!
        assertEquals(122639, record.code)
        assertEquals(LocalDate.of(2026, 12, 22), record.navDate)
        assertTrue(record.returns.any { it.label == "1Y" && !it.annualised })
        assertTrue(record.returns.any { it.label == "3Y" && it.annualised })
        assertTrue(record.maxDrawdownPercent!! < 0)
    }

    @Test
    fun `insider filings and their xbrl detail`() {
        val filings = Insiders.filings(ExtraJson.nseList(fixture("nse/pit-filings.json")))
        val pranav = filings.first { it.symbol == "PRANAV" }
        assertNotNull(pranav.filedAtMillis)
        assertNotNull(pranav.xmlUrl)
        val trades = Insiders.disclosure(fixture("nse/pit-disclosure.xml").decodeToString(), pranav)
        assertEquals(1, trades.size)
        val t = trades.single()
        assertEquals("Nine Realms Advisory LLP", t.person)
        assertEquals(true, t.buy)
        assertEquals(60000L, t.shares)
        assertEquals(4938083.0, t.valueRupees!!, 1e-6)
        assertEquals(0.86, t.holdingAfterPercent!!, 1e-9)
        assertTrue(t.promoter)
        assertEquals(LocalDate.of(2026, 12, 23), t.tradeDate)
    }

    @Test
    fun `sast and pledge rows`() {
        val sast = Insiders.sast(ExtraJson.nseList(fixture("nse/sast-reg29.json")))
        assertTrue(sast.isNotEmpty())
        val first = sast.first { it.symbol == "SSWL" }
        assertTrue(first.acquisition)
        assertTrue(first.promoter)
        assertEquals(3.72, first.afterPercent!!, 1e-9)
        val pledge = Insiders.pledge(ExtraJson.nseList(fixture("nse/pledge.json")))!!
        assertEquals("Adani Enterprises Limited", pledge.company)
        assertNotNull(pledge.pledgedPercent)
    }
}

package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuyStrengthTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 400 * day

    private fun bars(n: Int, price: (Int) -> Double): List<Candle> = (0 until n).map { i ->
        val c = price(i)
        Candle(now - (n - i) * day, c * 0.995, c * 1.01, c * 0.99, c, if (i >= n - 5) 3_000.0 else 1_000.0)
    }

    private fun snapshot(ltp: Double, prev: Double, vwap: Double) = SymbolSnapshot(
        symbol = "X", ltp = ltp, previousClose = prev, open = null, high = null, low = null, vwap = vwap,
        volume = null, yearHigh = null, yearLow = null, totalBuyQuantity = 600, totalSellQuantity = 400,
        deliveryPercent = 65.0, bandLow = ltp * 0.8, bandHigh = ltp * 1.2, dailyVolatility = null,
        sectorIndex = null, pe = 18.0, sectorPe = 28.0, updatedAtMillis = null,
    )

    private fun fundamentals(roe: Double = 24.0, promoterChange: Double = 1.5) = Fundamentals(
        symbol = "X", name = "X Ltd", about = null, broadIndustry = "Industrials", industry = null,
        marketCapCrore = 10_000.0, price = 500.0, yearHigh = null, yearLow = null, pe = 18.0, bookValue = 150.0,
        dividendYield = 1.0, roce = 26.0, roe = roe,
        salesGrowth = mapOf("TTM" to 18.0), profitGrowth = mapOf("TTM" to 25.0),
        roeHistory = mapOf("3 Years" to 22.0, "5 Years" to 20.0),
        promoterHolding = 55.0, promoterChange = promoterChange, fiiHolding = 20.0, diiHolding = 18.0,
        fetchedAtMillis = now,
    )

    private val upMarket = MarketBreadth("NIFTY 500", 0.8, 350, 140, 10, now)

    /** A stock rising steadily, up today on volume, above VWAP, in a rising market. */
    private fun strong(): StrengthInputs {
        val b = bars(260) { 100.0 + it * 0.6 + if (it % 3 == 0) -1.0 else 0.0 }
        val last = b.last().close
        return StrengthInputs(
            symbol = "X",
            nowMillis = now,
            bars = b,
            technicals = Technicals.from(b, last * 1.02),
            snapshot = snapshot(last * 1.02, last, last * 1.01),
            fundamentals = fundamentals(),
            stories = listOf(StoryFact(now - day / 2, "X bags ₹900 crore order win", Category.ORDER_WIN, outlets = 3)),
            futures = FuturesOi("X", last * 1.02, 2.0, 1_000_000, 80_000, 5e9, index = false),
            market = upMarket,
            results = listOf(ResultsEvent(now - 30 * day, "Q2 profit jumps", "NSE", 2, 5.0, 7.0)),
        )
    }

    @Test
    fun evidenceLinedUpScoresStrong() {
        val s = BuyStrengthScorer.score(strong(), Horizon.SWING)
        assertTrue("score ${s.score}: ${s.factors.map { it.label to it.points }}", s.score >= 65)
        assertTrue(s.verdict == Verdict.STRONG || s.verdict == Verdict.FAVOURABLE)
        assertNotNull(s.trade)
        assertNotNull(s.invest)
        assertTrue(s.redFlags.isEmpty())
        assertEquals(s.rawScore, s.score)
        assertTrue(s.reasonsFor.any { it.label == "Futures OI" })
        assertTrue(s.reasonsFor.any { it.label == "Last results" })
    }

    @Test
    fun alignmentCountsTheFourChecks() {
        val a = requireNotNull(BuyStrengthScorer.alignment(strong()))
        assertEquals(true, a.aboveVwap)
        assertEquals(true, a.marketSameWay)
        // No sector breadth given.
        assertNull(a.sectorSameWay)
        assertEquals(3, a.known)
    }

    @Test
    fun surveillanceMultipliesAndCaps() {
        val clean = BuyStrengthScorer.score(strong())
        val flagged = BuyStrengthScorer.score(strong().copy(surveillance = "LTASM Stage I"))
        assertTrue(flagged.score <= 40)
        assertEquals(clean.rawScore, flagged.rawScore)
        assertEquals("Surveillance", flagged.redFlags.single().label)
    }

    @Test
    fun flagsNeverTakeMoreThanHalf() {
        val all = strong().copy(
            surveillance = null,
            fnoBan = true,
            pledge = PledgeReading("X", 55.0, 30.0, null),
            priceBand = 5.0,
            events = listOf(UpcomingEvent("e", "X", EventType.RESULTS, "Results", now + day, "f")),
        )
        val s = BuyStrengthScorer.score(all)
        assertTrue(s.redFlags.size >= 4)
        assertTrue("score ${s.score} raw ${s.rawScore}", s.score >= (s.rawScore * BuyStrengthScorer.FLOOR).toInt())
    }

    @Test
    fun theHorizonMovesTheBlend() {
        // Strong chart, poor business: a day trade likes it more than a long hold.
        val inputs = strong().copy(fundamentals = fundamentals(roe = 4.0, promoterChange = -4.0).copy(pe = 90.0, roce = 5.0))
        val intraday = BuyStrengthScorer.score(inputs, Horizon.INTRADAY)
        val long = BuyStrengthScorer.score(inputs, Horizon.LONG_TERM)
        assertTrue("intraday ${intraday.score} long ${long.score}", intraday.score > long.score)
        assertEquals(intraday.trade, long.trade)
    }

    @Test
    fun missingDataIsNeutralNotNegative() {
        val bare = StrengthInputs(symbol = "Y", nowMillis = now)
        val s = BuyStrengthScorer.score(bare)
        assertEquals(Verdict.UNKNOWN, s.verdict)
        assertNull(s.trade)
        assertNull(s.invest)
        assertEquals(50, s.score)
    }

    @Test
    fun goodNewsSoldCountsAgainst() {
        val b = bars(260) { 200.0 }
        val inputs = StrengthInputs(
            symbol = "Z",
            nowMillis = now,
            bars = b,
            technicals = Technicals.from(b, 194.0),
            snapshot = snapshot(194.0, 200.0, 197.0),
            stories = listOf(StoryFact(now - day / 4, "Z profit rises 40%, beats estimates", Category.RESULTS)),
        )
        val news = requireNotNull(BuyStrengthScorer.score(inputs).pillar(Pillar.NEWS))
        val reaction = news.factors.first { it.label == "News and price" }
        assertTrue(reaction.points < 0)
    }

    @Test
    fun promoterOpenMarketBuyingLifts() {
        val trade = InsiderTrade(
            symbol = "X", company = "X Ltd", person = "A Promoter", category = "Promoter", buy = true,
            transaction = "Buy", shares = 10_000, valueRupees = 5e7, holdingAfterPercent = 55.2,
            mode = "Market Purchase", tradeDate = null, filedAtMillis = now - 10 * day, link = null,
        )
        val owners = requireNotNull(BuyStrengthScorer.score(strong().copy(insiderTrades = listOf(trade))).pillar(Pillar.OWNERSHIP))
        assertEquals(1.0, owners.factors.first { it.label == "Insider trades" }.points, 1e-9)
    }

    @Test
    fun deliveryCountsForNothingInTradeToTrade() {
        val quote = snapshot(105.0, 100.0, 102.0)
        fun scored(series: String) = BuyStrengthScorer.score(strong().copy(snapshot = quote.copy(series = series), deliveryPercent = 100.0)).factors.any { it.label == "Delivery" }
        assertTrue(scored("EQ"))
        assertTrue(!scored("BE"))
    }

    @Test
    fun `results due follows the meeting that still stands`() {
        val day = 86_400_000L
        fun flag(vararg meetings: ResultsMeeting): String? {
            val events = meetings.mapIndexed { n, m -> UpcomingEvent("$n", "X", EventType.RESULTS, m.title, m.dateMillis, "f") }
            return BuyStrengthScorer.redFlags(StrengthInputs("X", now, events = events, meetings = meetings.toList()))
                .singleOrNull { it.label == "Results due" }?.detail
        }
        fun meeting(inDays: Int, seenDaysAgo: Int, title: String = "Board meeting for results") =
            ResultsMeeting(now + inDays * day, now - seenDaysAgo * day, title)

        assertNull(flag())
        assertNull("called off", flag(meeting(1, 5), meeting(1, 1, "Board meeting cancelled")))
        assertNull("moved later", flag(meeting(1, 5), meeting(20, 1)))
        assertNotNull("moved earlier", flag(meeting(20, 5), meeting(1, 1, "Revised date")))
        assertTrue(flag(meeting(20, 5), meeting(1, 1, "Revised date"))!!.startsWith("Revised date:"))
        assertNotNull("today", flag(meeting(0, 5)))
        assertNotNull(flag(meeting(2, 5)))
        assertNull(flag(meeting(3, 5)))
    }
}

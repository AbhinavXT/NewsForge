package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StockScorerTest {

    private val day = 24L * 60 * 60 * 1000

    /** [n] daily bars whose close follows [price]; volume rises over the last week when [surge]. */
    private fun bars(n: Int, surge: Boolean = false, price: (Int) -> Double): List<Candle> = (0 until n).map { i ->
        val c = price(i)
        Candle(i * day, c * 0.995, c * 1.01, c * 0.99, c, if (surge && i >= n - 5) 3_000.0 else 1_000.0)
    }

    private fun snapshot(ltp: Double, vwap: Double, buy: Long, sell: Long, bandHigh: Double = ltp * 1.2) = SymbolSnapshot(
        symbol = "X", ltp = ltp, previousClose = ltp / 1.02, open = null, high = null, low = null, vwap = vwap,
        volume = null, yearHigh = null, yearLow = null, totalBuyQuantity = buy, totalSellQuantity = sell,
        deliveryPercent = null, bandLow = ltp * 0.8, bandHigh = bandHigh, dailyVolatility = null,
        sectorIndex = null, pe = 20.0, sectorPe = 30.0, updatedAtMillis = null,
    )

    @Test
    fun technicalsReadTheBars() {
        val t = requireNotNull(Technicals.from(bars(260) { 100.0 + it }))
        assertEquals(359.0, t.last, 1e-9)
        // 21 sessions back the close was 338.
        assertEquals((359.0 - 338.0) / 338.0 * 100, t.returns["1M"]!!, 1e-9)
        assertNotNull(t.sma200)
        assertTrue(t.rsi!! > 70)
        assertTrue(t.belowHighPercent!! < 1.5)
        assertNull(Technicals.from(bars(1) { 100.0 }))
    }

    @Test
    fun aLivePriceReplacesTodaysClose() {
        val t = requireNotNull(Technicals.from(bars(30) { 100.0 }, live = 110.0))
        assertEquals(110.0, t.last, 1e-9)
        assertEquals(10.0, t.returns["1W"]!!, 1e-9)
    }

    @Test
    fun aSteadyUptrendOnVolumeScoresWellForASwing() {
        // Rising, with a pause so RSI sits in the bullish zone rather than pinned at 100.
        val t = Technicals.from(bars(260, surge = true) { 100.0 + it * 0.5 + if (it % 3 == 0) -1.2 else 0.0 })
        val score = StockScorer.score(ScoreInputs("UP", t), Horizon.SWING)
        assertTrue("score ${score.score}: ${score.factors}", score.score >= 60)
        assertTrue(score.verdict == Verdict.STRONG || score.verdict == Verdict.FAVOURABLE)
        assertTrue(score.reasonsFor.any { it.label == "Trend" })
    }

    @Test
    fun aDowntrendScoresBadly() {
        val t = Technicals.from(bars(260, surge = true) { 400.0 - it })
        val score = StockScorer.score(ScoreInputs("DOWN", t), Horizon.SWING)
        assertTrue("score ${score.score}", score.score <= 40)
        assertTrue(score.reasonsAgainst.any { it.label == "Trend" })
        assertTrue(score.reasonsAgainst.any { it.label == "Volume" })
    }

    @Test
    fun withoutDataTheVerdictSaysSo() {
        val score = StockScorer.score(ScoreInputs("NONE", null), Horizon.LONG_TERM)
        assertEquals(Verdict.UNKNOWN, score.verdict)
        assertEquals(50, score.score)
        assertEquals(0.0, score.coverage, 0.0)
    }

    @Test
    fun intradayReadsVwapAndTheBook() {
        val t = Technicals.from(bars(60) { 100.0 + it * 0.2 })
        val bullish = StockScorer.score(ScoreInputs("X", t, snapshot(ltp = 112.0, vwap = 110.0, buy = 800, sell = 200)), Horizon.INTRADAY)
        val bearish = StockScorer.score(ScoreInputs("X", t, snapshot(ltp = 108.0, vwap = 110.0, buy = 200, sell = 800)), Horizon.INTRADAY)
        assertTrue(bullish.score > bearish.score)
        assertTrue(bullish.reasonsFor.any { it.label == "VWAP" })
        assertTrue(bearish.reasonsAgainst.any { it.label == "Order book" })
    }

    @Test
    fun nearTheUpperCircuitIsAWarning() {
        val snap = snapshot(ltp = 119.0, vwap = 110.0, buy = 800, sell = 200, bandHigh = 120.0)
        val score = StockScorer.score(ScoreInputs("X", null, snap), Horizon.INTRADAY)
        assertTrue(score.reasonsAgainst.any { it.label == "Circuit" })
    }

    @Test
    fun longTermReadsFundamentals() {
        val strong = Fundamentals(
            symbol = "Q", name = "Quality", about = null, broadIndustry = "IT - Software", industry = null,
            marketCapCrore = 50_000.0, price = 1_000.0, yearHigh = null, yearLow = null, pe = 22.0, bookValue = 200.0,
            dividendYield = 1.0, roce = 30.0, roe = 25.0,
            salesGrowth = mapOf("3 Years" to 18.0), profitGrowth = mapOf("3 Years" to 24.0),
            promoterHolding = 60.0, promoterChange = 0.0, fiiHolding = null, diiHolding = null, fetchedAtMillis = 0,
        )
        val weak = strong.copy(roe = 6.0, roce = 7.0, salesGrowth = mapOf("3 Years" to -3.0), profitGrowth = mapOf("3 Years" to -12.0), promoterChange = -4.0)
        val good = StockScorer.score(ScoreInputs("Q", null, fundamentals = strong), Horizon.LONG_TERM)
        val bad = StockScorer.score(ScoreInputs("Q", null, fundamentals = weak), Horizon.LONG_TERM)
        assertTrue("good ${good.score}", good.score >= 70)
        assertTrue("bad ${bad.score}", bad.score <= 30)
        assertTrue(bad.reasonsAgainst.any { it.label == "Promoters" })
    }

    @Test
    fun aLendersRoceIsNotHeldAgainstIt() {
        val bank = Fundamentals(
            symbol = "B", name = null, about = null, broadIndustry = "Banks", industry = null, marketCapCrore = null,
            price = null, yearHigh = null, yearLow = null, pe = null, bookValue = null, dividendYield = null,
            roce = 6.0, roe = 16.0, promoterHolding = null, promoterChange = null, fiiHolding = null,
            diiHolding = null, fetchedAtMillis = 0,
        )
        val score = StockScorer.score(ScoreInputs("B", null, fundamentals = bank), Horizon.LONG_TERM)
        assertTrue(score.factors.none { it.label == "ROCE" })
    }

    @Test
    fun verdictBands() {
        assertEquals(Verdict.STRONG, StockScorer.verdict(80, 1.0))
        assertEquals(Verdict.FAVOURABLE, StockScorer.verdict(60, 1.0))
        assertEquals(Verdict.NEUTRAL, StockScorer.verdict(50, 1.0))
        assertEquals(Verdict.WEAK, StockScorer.verdict(30, 1.0))
        assertEquals(Verdict.AVOID, StockScorer.verdict(10, 1.0))
        assertEquals(Verdict.UNKNOWN, StockScorer.verdict(90, 0.3))
    }
}

package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.filings.SastDeal
import com.abhinavxt.newsforge.core.market.BulkDeal
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.ResultsEvent
import com.abhinavxt.newsforge.core.tag.Sector
import com.abhinavxt.newsforge.core.quote.SectorBreadth
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Scores of many made-up stocks, recorded from the scorer as it was before its second half was
 * split off. A change to any line means a score moved.
 */
class ScoreUnchangedTest {

    private val day = 24L * 60 * 60 * 1000
    private val now = 400 * day

    private fun <T> Random.maybe(value: () -> T): T? = if (nextInt(4) == 0) null else value()

    private fun Random.between(a: Double, b: Double) = nextDouble(a, b)

    private fun inputs(r: Random): StrengthInputs {
        val n = listOf(0, 20, 45, 260)[r.nextInt(4)]
        var price = r.between(50.0, 2000.0)
        val drift = r.between(-0.008, 0.008)
        val bars = (0 until n).map { i ->
            price *= 1 + drift + r.between(-0.02, 0.02)
            Candle(now - (n - i) * day, price * 0.997, price * 1.012, price * 0.988, price, r.between(500.0, 4000.0))
        }
        val last = if (n > 0) price else r.between(50.0, 2000.0)
        val ltp = last * r.between(0.94, 1.06)
        val snapshot = r.maybe {
            SymbolSnapshot(
                symbol = "X", ltp = ltp, previousClose = last, open = null, high = null, low = null, vwap = r.maybe { ltp * r.between(0.98, 1.02) },
                volume = null, yearHigh = null, yearLow = null, totalBuyQuantity = r.nextLong(1, 1000), totalSellQuantity = r.nextLong(1, 1000),
                deliveryPercent = r.maybe { r.between(10.0, 90.0) }, bandLow = ltp * 0.8, bandHigh = ltp * r.between(1.005, 1.2), dailyVolatility = null,
                sectorIndex = null, pe = r.maybe { r.between(-10.0, 90.0) }, sectorPe = r.maybe { r.between(10.0, 40.0) }, updatedAtMillis = null,
            )
        }
        val fundamentals = r.maybe {
            Fundamentals(
                symbol = "X", name = "X Ltd", about = null, broadIndustry = r.maybe { listOf("Industrials", "Banks")[r.nextInt(2)] }, industry = null,
                marketCapCrore = r.between(500.0, 500_000.0), price = ltp, yearHigh = null, yearLow = null,
                pe = r.maybe { r.between(-5.0, 90.0) }, bookValue = r.maybe { r.between(10.0, 900.0) }, dividendYield = r.maybe { r.between(0.0, 5.0) },
                roce = r.maybe { r.between(-5.0, 40.0) }, roe = r.maybe { r.between(-5.0, 40.0) },
                salesGrowth = r.maybe { mapOf("TTM" to r.between(-30.0, 40.0)) }.orEmpty(),
                profitGrowth = r.maybe { mapOf("TTM" to r.between(-50.0, 60.0)) }.orEmpty(),
                roeHistory = r.maybe { mapOf("3 Years" to r.between(0.0, 30.0), "5 Years" to r.between(0.0, 30.0)) }.orEmpty(),
                promoterHolding = r.maybe { r.between(0.0, 75.0) }, promoterChange = r.maybe { r.between(-8.0, 4.0) },
                fiiHolding = r.maybe { r.between(0.0, 40.0) }, diiHolding = r.maybe { r.between(0.0, 30.0) },
                fetchedAtMillis = now - r.nextInt(3) * day,
            )
        }
        val stories = (0 until r.nextInt(5)).map {
            val title = listOf("X bags ₹900 crore order win", "X profit rises 40%, beats estimates", "SEBI penalty on X", "X shares in focus")[r.nextInt(4)]
            StoryFact(now - r.nextLong(9 * day), title, Category.entries[r.nextInt(Category.entries.size)], outlets = 1 + r.nextInt(6))
        }
        return StrengthInputs(
            symbol = "X",
            nowMillis = now,
            bars = bars,
            technicals = if (n > 0) Technicals.from(bars, ltp) else null,
            snapshot = snapshot,
            fundamentals = fundamentals,
            stories = stories,
            results = r.maybe { listOf(ResultsEvent(now - r.nextInt(100) * day, "Results", "NSE", 1, r.between(-8.0, 8.0), r.maybe { r.between(-10.0, 10.0) })) }.orEmpty(),
            futures = r.maybe { FuturesOi("X", ltp, r.between(-3.0, 3.0), 1_000_000, r.nextLong(-90_000, 90_000), 5e9, index = false) },
            deliveryPercent = r.maybe { r.between(10.0, 90.0) },
            market = r.maybe { MarketBreadth("NIFTY 500", r.between(-2.0, 2.0), 250, 240, 10, now) },
            indexChangePercent = r.maybe { r.between(-2.0, 2.0) },
            indexEarlierReturn = r.maybe { r.between(-15.0, 20.0) },
            sector = r.maybe { SectorBreadth(Sector.entries[0], r.between(-2.0, 2.0), 5, 5, 0, 10, now) },
            insiderTrades = (0 until r.nextInt(3)).map {
                InsiderTrade(
                    symbol = "X", company = "X Ltd", person = "P", category = "Promoter", buy = r.maybe { r.nextBoolean() },
                    transaction = "Trade", shares = 10_000, valueRupees = r.between(1e6, 9e8), holdingAfterPercent = null,
                    mode = "Market Purchase", tradeDate = null, filedAtMillis = now - r.nextInt(120) * day, link = null,
                )
            },
            sast = (0 until r.nextInt(3)).map { SastDeal("X", "X Ltd", "A", r.nextBoolean(), null, null, null, "Market", false, null, null) },
            pledge = r.maybe { PledgeReading("X", 50.0, r.maybe { r.between(0.0, 80.0) }, null) },
            insidersRead = r.nextBoolean(),
            bulkDeals = (0 until r.nextInt(3)).map { BulkDeal("d", "X", "X Ltd", "C", r.nextBoolean(), r.nextLong(1_000, 900_000), ltp, false) },
            events = r.maybe { listOf(UpcomingEvent("e", "X", EventType.RESULTS, "Results", now + r.nextInt(10) * day, "f")) }.orEmpty(),
            fnoBan = r.nextInt(8) == 0,
            limitUse = r.maybe { r.between(20.0, 99.0) },
            surveillance = if (r.nextInt(8) == 0) "LTASM Stage I" else null,
            priceBand = r.maybe { listOf(2.0, 5.0, 10.0, 20.0)[r.nextInt(4)] },
        )
    }

    private fun lines(): List<String> {
        val r = Random(20261227)
        return (0 until 500).flatMap { n ->
            val i = inputs(r)
            // Every third stock under weights of its own, some pillars switched off.
            val weights = if (n % 3 == 0) Pillar.entries.filter { r.nextBoolean() }.associateWith { if (r.nextInt(5) == 0) 0.0 else r.between(1.0, 40.0) } else null
            Horizon.entries.map { h ->
                val s = BuyStrengthScorer.score(i, h, weights)
                "$n ${h.name} ${s.score} ${s.verdict} ${s.rawScore} ${s.trade} ${s.invest} ${s.coverage} " +
                    s.pillars.joinToString(",") { "${it.score}" } + " " + s.redFlags.joinToString(",") { it.label }
            }
        }
    }

    @Test
    fun theScoreHasNotMoved() {
        val kept = javaClass.getResource("/score_unchanged.txt")!!.readText().trimEnd().lines()
        val now = lines()
        assertEquals(kept.size, now.size)
        kept.indices.forEach { assertEquals(kept[it], now[it]) }
    }
}

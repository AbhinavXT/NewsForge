package com.abhinavxt.newsforge.core.portfolio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PortfolioTest {
    private val zerodha = """
        symbol,isin,trade_date,exchange,segment,series,trade_type,auction,quantity,price,trade_id,order_id,order_execution_time
        INFY,INE009A01021,2023-01-10,NSE,EQ,EQ,buy,false,10.000000,1500.00,1,1,2023-01-10T10:00:00
        INFY,INE009A01021,2023-06-10,NSE,EQ,EQ,buy,false,10.000000,1300.00,2,2,2023-06-10T10:00:00
        NIFTY24JANFUT,,2023-06-11,NFO,FO,,buy,false,50,20000,3,3,2023-06-11T10:00:00
        INFY,INE009A01021,2024-03-01,NSE,EQ,EQ,sell,false,15.000000,1600.00,4,4,2024-03-01T10:00:00
    """.trimIndent()

    @Test
    fun readsZerodhaTradebookAndSkipsDerivatives() {
        val trades = Portfolio.parseTradebook(zerodha)
        assertEquals(3, trades.size)
        assertEquals(LocalDate.of(2023, 1, 10), trades[0].date)
        assertTrue(trades[0].buy)
        assertEquals(false, trades[2].buy)
    }

    @Test
    fun readsOtherBrokersColumns() {
        val csv = "Stock name,Date,Type,Qty,Rate\n\"TCS\",15/02/2024,BUY,\"1,000\",3500.5\n"
        val t = Portfolio.parseTradebook(csv).single()
        assertEquals("TCS", t.symbol)
        assertEquals(1000.0, t.quantity, 1e-9)
        assertEquals(LocalDate.of(2024, 2, 15), t.date)
    }

    @Test
    fun dropsTheSeriesButKeepsAHyphenInTheSymbol() {
        val csv = "symbol,date,type,qty,price\nBAJAJ-AUTO,2025-01-10,buy,1,9000\nINFY-EQ,2025-01-10,buy,1,1500\n"
        assertEquals(setOf("BAJAJ-AUTO", "INFY"), Portfolio.parseTradebook(csv).map { it.symbol }.toSet())
    }

    @Test
    fun yearsWithSalesUnderTheOldRatesAreMarked() {
        fun sale(on: LocalDate) = Realised("A", on.minusDays(30), on, 1.0, 100.0, 200.0)
        val years = Portfolio.taxYears(listOf(sale(LocalDate.of(2024, 5, 1)), sale(LocalDate.of(2025, 5, 1))))
        assertEquals(listOf(false, true), years.map { it.currentRates })
    }

    @Test
    fun matchesFirstInFirstOut() {
        val (lots, realised) = Portfolio.match(Portfolio.parseTradebook(zerodha))
        // Sold 15: all 10 of the first lot (long-term, held > 1 year) and 5 of the second (short-term).
        assertEquals(2, realised.size)
        assertEquals(10.0, realised[0].quantity, 1e-9)
        assertTrue(realised[0].longTerm)
        assertEquals(5.0, realised[1].quantity, 1e-9)
        assertTrue(!realised[1].longTerm)
        assertEquals(5.0, lots.single().quantity, 1e-9)
        assertEquals(1300.0, lots.single().price, 1e-9)
    }

    @Test
    fun taxSetsShortLossOffAgainstLongGainAndExempts() {
        // 2 lakh long-term gain, 50k short-term loss: 1.5 lakh long-term left, 25k above the exemption.
        val y = Portfolio.tax("x", -50_000.0, 200_000.0)
        assertEquals(0.0, y.shortTermTax, 1e-6)
        assertEquals(25_000.0 * 0.125, y.longTermTax, 1e-6)
        val z = Portfolio.tax("x", 100_000.0, -40_000.0)
        assertEquals(20_000.0, z.shortTermTax, 1e-6) // a long-term loss can't offset short-term gains
    }

    @Test
    fun financialYearStartsInApril() {
        assertEquals(2023, Portfolio.fyOf(LocalDate.of(2024, 3, 31)))
        assertEquals(2024, Portfolio.fyOf(LocalDate.of(2024, 4, 1)))
        assertEquals("FY 2024-25", Portfolio.fyLabel(2024))
    }

    @Test
    fun harvestingSavesShortTermTax() {
        val today = LocalDate.of(2024, 12, 1)
        val lots = listOf(Lot("A", LocalDate.of(2024, 6, 1), 100.0, 500.0), Lot("B", LocalDate.of(2024, 6, 1), 10.0, 100.0))
        val year = Portfolio.tax("FY", 30_000.0, 0.0)
        val h = Portfolio.harvest(lots, mapOf("A" to 400.0, "B" to 120.0), year, today)
        assertEquals(1, h.size)
        assertEquals(-10_000.0, h[0].loss, 1e-6)
        assertEquals(2_000.0, h[0].taxSaved, 1e-6)
    }

    @Test
    fun xirrOfADoublingInOneYearIsAHundredPercent() {
        val r = Portfolio.xirr(listOf(LocalDate.of(2023, 1, 1) to -100.0, LocalDate.of(2024, 1, 1) to 200.0))
        assertNotNull(r)
        assertEquals(1.0, r!!, 1e-3)
        assertNull(Portfolio.xirr(listOf(LocalDate.of(2023, 1, 1) to -100.0)))
    }

    @Test
    fun benchmarkBuysTheIndexWithTheSameMoney() {
        val trades = listOf(Trade("X", LocalDate.of(2024, 1, 1), true, 10.0, 100.0))
        val v = Portfolio.benchmarkValue(trades, { 1000.0 }, 1100.0)
        assertEquals(1100.0, v!!, 1e-9)
    }

    @Test
    fun weightsAndEffectivePositions() {
        val w = Portfolio.weights(mapOf("A" to 50.0, "B" to 50.0))
        assertEquals(2.0, Portfolio.effectivePositions(w)!!, 1e-9)
    }

    @Test
    fun betaOfAStockThatMovesTwiceTheIndexIsTwo() {
        val nifty = ArrayList<Pair<Long, Double>>()
        val stock = ArrayList<Pair<Long, Double>>()
        var n = 100.0
        var s = 100.0
        val rnd = java.util.Random(7)
        for (d in 0L until 200L) {
            val r = rnd.nextGaussian() * 0.01
            n *= 1 + r
            s *= 1 + 2 * r
            nifty += d to n
            stock += d to s
        }
        val risk = Portfolio.risk(mapOf("S" to stock), mapOf("S" to 1.0), nifty)
        assertEquals(2.0, risk.beta!!, 1e-6)
    }

    @Test
    fun storageRoundTrips() {
        val t = Portfolio.parseTradebook(zerodha)
        assertEquals(t, Portfolio.decode(Portfolio.encode(t)))
    }
}

class PortfolioActionsTest {
    @Test
    fun bonusRestatesEarlierFillsAtTheSameCost() {
        val t = listOf(
            Trade("HDFCBANK", LocalDate.of(2024, 5, 20), true, 40.0, 1450.0),
            Trade("HDFCBANK", LocalDate.of(2025, 9, 1), true, 10.0, 950.0),
        )
        val a = Portfolio.adjust(t, mapOf("HDFCBANK" to listOf(LocalDate.of(2025, 8, 26) to 2.0)))
        assertEquals(80.0, a[0].quantity, 1e-9)
        assertEquals(725.0, a[0].price, 1e-9)
        assertEquals(t[1], a[1])
    }

    @Test
    fun gapsSnapToUsualRatios() {
        val day = 86_400_000L
        val bars = listOf(
            com.abhinavxt.newsforge.core.quote.Candle(0, 1900.0, 1910.0, 1890.0, 1900.0, 1.0),
            com.abhinavxt.newsforge.core.quote.Candle(day, 965.0, 970.0, 950.0, 960.0, 1.0),
            com.abhinavxt.newsforge.core.quote.Candle(2 * day, 960.0, 1000.0, 950.0, 990.0, 1.0),
        )
        val acts = com.abhinavxt.newsforge.core.quote.CorporateActions.actions(bars)
        assertEquals(listOf(day to 2.0), acts)
    }
}

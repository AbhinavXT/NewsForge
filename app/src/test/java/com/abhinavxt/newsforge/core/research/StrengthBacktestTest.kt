package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.tag.Sector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random

class StrengthBacktestTest {

    private val zone = ZoneId.of("Asia/Kolkata")

    /** Weekday sessions from a fixed start, as stored: midnight IST. */
    private fun sessions(n: Int): List<Long> {
        val out = ArrayList<Long>()
        var d = LocalDate.of(2024, 1, 1)
        while (out.size < n) {
            if (d.dayOfWeek.value <= 5) out += d.atStartOfDay(zone).toInstant().toEpochMilli()
            d = d.plusDays(1)
        }
        return out
    }

    /**
     * A universe where trends persist: each stock's drift changes rarely, so a score that
     * reads trend and momentum should rank the next weeks' winners above the losers.
     */
    private fun trending(symbols: Int = 16, bars: Int = 360, seed: Int = 7): Map<String, List<Candle>> {
        val r = Random(seed)
        val times = sessions(bars)
        return (0 until symbols).associate { s ->
            var price = 100.0 + s * 5
            var drift = (r.nextDouble() - 0.5) * 0.006
            val candles = times.map { t ->
                if (r.nextDouble() < 0.01) drift = (r.nextDouble() - 0.5) * 0.006
                val change = drift + (r.nextDouble() - 0.5) * 0.02
                val open = price
                price *= 1 + change
                val high = maxOf(open, price) * (1 + r.nextDouble() * 0.006)
                val low = minOf(open, price) * (1 - r.nextDouble() * 0.006)
                Candle(t, open, high, low, price, 100_000.0 * (1 + r.nextDouble()))
            }
            "S$s" to candles
        }
    }

    @Test
    fun `replays every stock and reads the cross-section`() {
        val data = trending()
        val sectors = data.keys.associateWith { if (it.removePrefix("S").toInt() % 2 == 0) Sector.IT else Sector.BANKING }
        val report = StrengthBacktest.run(data, BacktestConfig(sectors = sectors))
        assertEquals(16, report.symbols)
        // From the 120th bar on, every session, every stock.
        assertEquals(16 * (360 - 119), report.observations)
        assertTrue(Pillar.TREND in report.pillarsReplayed)
        assertTrue(Pillar.ALIGNMENT in report.pillarsReplayed)
        assertTrue(Pillar.ZONE in report.pillarsReplayed)
        assertFalse(Pillar.NEWS in report.pillarsReplayed)
        assertEquals(5, report.quintiles.size)
        assertEquals(StrengthBacktest.HORIZONS.size, report.ic.size)
        assertTrue(report.coverage > 0.2)
        assertNotNull(report.portfolio)
        assertNotNull(report.benchmark)
        assertTrue(report.equity.size > 200)
        assertTrue(report.summary.isNotBlank())
    }

    @Test
    fun `a trend-following score finds persistent trends`() {
        val report = StrengthBacktest.run(trending(symbols = 20, bars = 420))
        val ic = report.ic.first { it.horizon == 10 }
        assertTrue("rank IC ${ic.mean}", ic.mean > 0)
        val q = report.quintiles
        assertTrue("top ${q.last().excess[2]} vs bottom ${q.first().excess[2]}", q.last().excess[2]!! > q.first().excess[2]!!)
    }

    @Test
    fun `forward returns are close to close and excess nets the day`() {
        val report = StrengthBacktest.run(trending(symbols = 6, bars = 200))
        // Excess across one day sums to about zero by construction.
        val all = report.all
        assertEquals(0.0, all.excess[0]!!, 1e-9)
        assertTrue(all.count > 0)
    }

    @Test
    fun `the lead over the Nifty is replayed only when its closes are given`() {
        val data = trending(symbols = 6, bars = 200)
        val nifty = data.values.first().associate {
            java.time.Instant.ofEpochMilli(it.openTimeMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate() to 100.0
        }
        fun replayed(c: BacktestConfig) = StrengthBacktest.run(data, c).rules.any { "Lead over the Nifty" in it.toString() }
        assertFalse(replayed(BacktestConfig()))
        assertTrue(replayed(BacktestConfig(indexCloses = nifty)))
    }

    @Test
    fun `too little history scores nothing and says so`() {
        val report = StrengthBacktest.run(trending(symbols = 4, bars = 60))
        assertEquals(0, report.observations)
        assertNull(report.portfolio)
        assertTrue(report.summary.contains("history"))
    }

    @Test
    fun `trades exit on the stop, the score or time, after costs`() {
        val report = StrengthBacktest.run(trending(symbols = 12, bars = 360), BacktestConfig(entryScore = 60, costBps = 20.0))
        assertTrue(report.trades.isNotEmpty())
        for (t in report.trades) {
            val gross = (t.exit - t.entry) / t.entry * 100
            assertEquals(gross - 0.4, t.returnPercent, 1e-9)
            assertTrue(t.sessions >= 1 || t.reason == ExitReason.END)
            if (t.reason == ExitReason.TIME) assertEquals(20, t.sessions)
        }
        // One position per stock at a time.
        report.trades.groupBy { it.symbol }.values.forEach { list ->
            list.zipWithNext().forEach { (a, b) -> assertTrue(b.entryDay > a.exitDay) }
        }
        assertEquals(report.trades.count { it.reason != ExitReason.END }, report.tradeStats.trades)
    }

    @Test
    fun `tuned weights keep the layer's total and report out-of-sample`() {
        val report = StrengthBacktest.run(trending(symbols = 16, bars = 420))
        val tuned = assertNotNull(report.tuned).let { report.tuned!! }
        val trade = report.pillarsReplayed.filter { it.layer == StrengthLayer.TRADE }
        assertEquals(trade.sumOf { it.weight }, trade.sumOf { tuned.weights.getValue(it) }, 0.5)
        assertNotNull(tuned.outOfSampleIcShipped)
        assertNotNull(tuned.outOfSampleIcTuned)
        assertTrue(tuned.trainDays > tuned.testDays)
    }

    @Test
    fun `scorer honours weights handed to it`() {
        val pillars = listOf(
            PillarScore(Pillar.TREND, 90, emptyList(), 1.0),
            PillarScore(Pillar.ZONE, 10, emptyList(), 1.0),
        ) + Pillar.entries.filter { it != Pillar.TREND && it != Pillar.ZONE }.map { PillarScore(it, null, emptyList(), 0.0) }
        // Trend 20 + zone 15 = 35 of 100: below the layer's 40 % floor with shipped weights.
        assertNull(BuyStrengthScorer.layer(pillars, StrengthLayer.TRADE))
        val loud = mapOf(Pillar.TREND to 60.0, Pillar.ZONE to 20.0)
        val v = BuyStrengthScorer.layer(pillars, StrengthLayer.TRADE, loud)!!
        assertEquals((90 * 60 + 10 * 20) / 80, v)
    }

    @Test
    fun `spearman handles ties and direction`() {
        assertEquals(1.0, StrengthBacktest.spearman(listOf(1.0, 2.0, 3.0, 4.0), listOf(10.0, 20.0, 30.0, 40.0))!!, 1e-9)
        assertEquals(-1.0, StrengthBacktest.spearman(listOf(1.0, 2.0, 3.0, 4.0), listOf(4.0, 3.0, 2.0, 1.0))!!, 1e-9)
        val r = StrengthBacktest.ranks(listOf(5.0, 1.0, 5.0, 3.0))
        assertEquals(listOf(2.5, 0.0, 2.5, 1.0), r.toList())
        assertNull(StrengthBacktest.spearman(listOf(1.0, 1.0, 1.0), listOf(1.0, 2.0, 3.0)))
    }

    @Test
    fun `runs a realistic universe in reasonable time`() {
        val data = trending(symbols = 50, bars = 500)
        val start = System.nanoTime()
        val report = StrengthBacktest.run(data)
        val ms = (System.nanoTime() - start) / 1_000_000
        println("50 x 500 backtest: ${report.observations} scores in $ms ms")
        assertTrue(report.observations > 15_000)
    }
}

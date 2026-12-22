package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Studies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanEngineTest {

    private val day = 24L * 60 * 60 * 1000

    private fun bar(i: Int, close: Double, volume: Double = 1000.0, spread: Double = 1.0) =
        Candle(i * day, close, close + spread, close - spread, close, volume)

    /** Flat base around 100, then one bar through the top on heavy volume. */
    private fun breakoutSeries(): List<Candle> =
        (0 until 25).map { bar(it, 100.0 + (it % 3) * 0.5) } + bar(25, 106.0, volume = 3000.0)

    @Test
    fun breakoutFiresOnTheBreakBarAndIsFresh() {
        val hits = ScanEngine.run("ABC", breakoutSeries(), listOf(ScanRule.single(Scan.BREAKOUT)))
        assertEquals(1, hits.size)
        assertTrue(hits.single().fresh)
    }

    @Test
    fun volumeBreakoutPipeNeedsBothSteps() {
        val pipe = ScanRule.PRESETS.first { it.id.endsWith("volume-breakout") }
        assertEquals(1, ScanEngine.run("ABC", breakoutSeries(), listOf(pipe)).size)
        val quiet = breakoutSeries().dropLast(1) + bar(25, 106.0, volume = 1600.0)
        assertTrue(ScanEngine.run("ABC", quiet, listOf(pipe)).isEmpty())
        assertEquals(ScanSide.BULL, pipe.side)
    }

    @Test
    fun staleSeriesReportsNothing() {
        val hits = ScanEngine.run(
            "ABC", breakoutSeries(), listOf(ScanRule.single(Scan.BREAKOUT)),
            newerThanMillis = 30 * day,
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun streakCountsConsecutiveSessions() {
        val bars = (0 until 30).map { bar(it, 100.0) }
        val input = ScanInput(bars)
        // Defined from bar 19 onward, so bars 19..29 are an eleven-session run.
        assertEquals(11, ScanEngine.streak(ScanRule.single(Scan.CONSOLIDATING), input))
    }

    @Test
    fun backtestMeasuresForwardReturnsFromFreshEntries() {
        val bars = breakoutSeries() + (26 until 50).map { bar(it, 106.0 + (it - 25)) }
        val result = ScanEngine.backtest(ScanRule.single(Scan.BREAKOUT), mapOf("ABC" to bars))
        assertTrue(result.signals >= 1)
        val five = result.at(5)
        assertNotNull(five)
        five!!
        assertTrue(five.averagePercent > 0.0)
        assertEquals(1.0, five.hitRate, 1e-9)
    }

    @Test
    fun customPipesRoundTripAndDropUnknownSteps() {
        val rule = ScanRule("custom:1", "Mine", listOf(Scan.NR7, Scan.UPTREND), custom = true)
        assertEquals(listOf(rule), ScanEngine.decodeCustom(ScanEngine.encodeCustom(listOf(rule))))
        assertTrue(ScanEngine.decodeCustom("custom:2|Gone|NOT_A_SCAN").isEmpty())
    }

    @Test
    fun anchoredVwapStartsAtTheAnchorBar() {
        val bars = listOf(bar(0, 10.0), bar(1, 20.0), bar(2, 30.0))
        val vwap = Studies.anchoredVwap(bars, 1 * day + 5)!!
        assertEquals(25.0, vwap.value, 1e-9)
        assertEquals(2, vwap.bars)
        assertNull(Studies.anchoredVwap(bars, -1))
    }

    @Test
    fun narrowRangeNeedsTheSmallestBar() {
        val bars = (0 until 6).map { bar(it, 100.0, spread = 2.0) } + bar(6, 100.0, spread = 0.5)
        val input = ScanInput(bars)
        assertTrue(ScanEngine.fires(ScanRule.single(Scan.NR7), input, 6))
        assertFalse(ScanEngine.fires(ScanRule.single(Scan.NR7), input, 5))
    }
}

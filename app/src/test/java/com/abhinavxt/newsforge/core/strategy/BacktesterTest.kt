package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class BacktesterTest {

    private fun bar(i: Int, open: Double, high: Double, low: Double, close: Double, volume: Double = 1000.0) = Candle(i * DAY, open, high, low, close, volume)
    private fun flat(vararg closes: Double) = closes.mapIndexed { i, c -> bar(i, c, c, c, c) }

    private fun waves(n: Int, seed: Int = 1): List<Candle> {
        val r = Random(seed)
        var last = 100.0
        return List(n) { i ->
            val close = 100 + i * 0.05 + 15 * sin(i / 12.0) + r.nextDouble(-1.5, 1.5)
            val b = bar(i, last, maxOf(last, close) + 1, minOf(last, close) - 1, close, if (i % 6 == 0) 4000.0 else 1000.0)
            last = close
            b
        }
    }

    @Test
    fun `a signal earns the bar after it, less both costs`() {
        val r = Backtester.simulate(flat(100.0, 110.0, 121.0, 60.0), booleanArrayOf(false, true, false, false), Exits(costBps = 100.0))
        assertEquals(1.1 * 0.99 * 0.99, r.equity.last(), 1e-9)
        assertEquals((1.1 * 0.99 * 0.99 - 1) * 100, r.closed.single().netPercent, 1e-9)
        assertEquals("signal", r.closed.single().reason)
    }

    @Test
    fun `a gap through the stop fills at the open and waits for a fresh signal`() {
        val bars = listOf(bar(0, 100.0, 100.0, 100.0, 100.0), bar(1, 90.0, 95.0, 89.0, 95.0), bar(2, 95.0, 99.0, 95.0, 99.0), bar(3, 99.0, 99.0, 99.0, 99.0))
        val r = Backtester.simulate(bars, booleanArrayOf(true, true, true, true), Exits(stopPercent = 5.0, costBps = 0.0))
        assertEquals("stop (gap)", r.trades.single().reason)
        assertEquals(0.9, r.equity.last(), 1e-9)
    }

    @Test
    fun `when a bar touches both, the stop is taken`() {
        val bars = listOf(bar(0, 100.0, 100.0, 100.0, 100.0), bar(1, 100.0, 120.0, 90.0, 118.0), bar(2, 118.0, 118.0, 118.0, 118.0))
        val r = Backtester.simulate(bars, booleanArrayOf(true, true, true), Exits(stopPercent = 5.0, targetPercent = 10.0, costBps = 0.0))
        assertEquals("stop", r.trades.single().reason)
        assertEquals(-5.0, r.trades.single().netPercent, 1e-9)
    }

    @Test
    fun `an open trade is listed but does not count`() {
        val r = Backtester.simulate(flat(100.0, 110.0, 120.0), booleanArrayOf(true, true, true))
        assertTrue(r.trades.single().open)
        assertEquals(0, r.stats.trades)
        assertNull(r.stats.winPercent)
    }

    @Test
    fun `every strategy trades on waves and never looks ahead`() {
        val bars = waves(700)
        for (s in Strategy.entries) {
            val full = s.positions(bars)
            assertTrue("$s never traded", full.any { it } && full.any { !it })
            assertEquals("$s changed the past", full.take(500), s.positions(bars.take(500)).toList())
            assertNotNull(Backtester.run(bars, s))
        }
    }

    @Test
    fun `bad settings are refused`() {
        assertNotNull(Strategy.SMA_CROSS.problem(listOf(50.0, 20.0)))
        assertNotNull(Strategy.PRICE_SMA.problem(listOf(0.0)))
        assertNull(Strategy.CCI_REVERT.problem(Strategy.CCI_REVERT.defaults))
    }

    @Test
    fun `shuffling needs five trades and brackets the real drawdown`() {
        assertNull(MonteCarlo.run(listOf(1.0, 2.0)))
        // Every loss came together, the worst order there is.
        val mc = MonteCarlo.run(List(10) { 5.0 } + List(5) { -8.0 } + List(10) { 5.0 })!!
        assertTrue(mc.actualDrawdown < mc.medianDrawdown)
        assertTrue(mc.luckPercent > 75)
        assertEquals(0.0, MonteCarlo.run(List(6) { 2.0 })!!.lossChancePercent, 0.0)
    }

    @Test
    fun `one hot cell is called luck and a broad area steady`() {
        val axis = listOf(1.0, 2.0, 3.0)
        fun cells(score: (Double, Double) -> Double) = axis.flatMap { y -> axis.map { x -> HeatCell(x, y, score(x, y), 30) } }
        assertTrue(Heatmap.verdict(axis, axis, cells { x, y -> if (x == 2.0 && y == 2.0) 2.0 else 0.1 }).startsWith("One lucky"))
        assertTrue(Heatmap.verdict(axis, axis, cells { _, _ -> 1.0 }).startsWith("Steady"))
        assertTrue(Heatmap.verdict(axis, axis, cells { _, _ -> -1.0 }).startsWith("No setting"))
    }

    @Test
    fun `walk-forward stitches only the unseen bars`() {
        val bars = waves(620)
        val wf = WalkForward.run(bars, Strategy.SMA_CROSS, listOf(10.0, 30.0), Exits())!!
        assertEquals((620 - WalkForward.TRAIN) / WalkForward.TEST * WalkForward.TEST + 1, wf.equity.size)
        assertEquals(bars[WalkForward.TRAIN].openTimeMillis, wf.windows.first().fromMillis)
        assertNull(WalkForward.run(bars.take(200), Strategy.SMA_CROSS, listOf(10.0, 30.0), Exits()))
    }

    @Test
    fun `a steady climb is trending up`() {
        val types = MarketTypes.of(List(120) { i -> bar(i, 100.0 + i, 101.5 + i, 99.5 + i, 101.0 + i) })
        assertNull(types.first())
        assertFalse(types.takeLast(20).any { it == MarketType.DOWN || it == MarketType.CHOPPY })
    }

    @Test
    fun nextOpenPaysTheOpenNotTheSignalClose() {
        val bars = listOf(bar(0, 100.0, 100.0, 100.0, 100.0), bar(1, 105.0, 111.0, 104.0, 110.0), bar(2, 120.0, 122.0, 108.0, 109.0))
        val r = Backtester.simulate(bars, booleanArrayOf(true, false, false), Exits(costBps = 0.0, nextOpen = true))
        val trade = r.closed.single()
        assertEquals(105.0, trade.entry, 1e-9)
        assertEquals(120.0, trade.exit, 1e-9)
        assertEquals(DAY, trade.entryMillis)
        assertEquals(1, trade.bars)
        assertEquals(120.0 / 105.0, r.equity.last(), 1e-9)
        assertEquals(110.0 / 105.0, r.equity[1], 1e-9)
    }

    @Test
    fun nextOpenStillHonoursTheStopOnTheEntryDay() {
        val bars = listOf(bar(0, 100.0, 100.0, 100.0, 100.0), bar(1, 105.0, 106.0, 90.0, 104.0), bar(2, 104.0, 104.0, 104.0, 104.0))
        val r = Backtester.simulate(bars, booleanArrayOf(true, true, true), Exits(stopPercent = 8.0, costBps = 0.0, nextOpen = true))
        val trade = r.closed.single()
        assertEquals("stop", trade.reason)
        assertEquals(105.0 * 0.92, trade.exit, 1e-9)
        assertEquals(0.92, r.equity.last(), 1e-9)
    }

    private companion object { const val DAY = 86_400_000L }

    @Test
    fun `risk sizing loses the chosen share at the stop and counts it as one R`() {
        val bars = listOf(bar(0, 100.0, 100.0, 100.0, 100.0), bar(1, 100.0, 100.0, 90.0, 92.0), bar(2, 92.0, 92.0, 92.0, 92.0))
        val want = booleanArrayOf(true, true, true)
        val r = Backtester.simulate(bars, want, Exits(stopPercent = 5.0, costBps = 0.0, riskPercent = 1.0))
        assertEquals(0.99, r.equity.last(), 1e-9)
        assertEquals("what the shuffle reorders", -1.0, r.trades.single().accountPercent, 1e-9)
        assertEquals(-1.0, r.trades.single().r!!, 1e-9)
        assertEquals(-1.0, r.stats.expectancyR!!, 1e-9)
        // A tight stop would ask for more than the account holds; it never borrows.
        assertEquals(0.95, Backtester.simulate(bars, want, Exits(stopPercent = 5.0, costBps = 0.0, riskPercent = 50.0)).equity.last(), 1e-9)
        assertTrue("no stop, no size", Backtester.simulate(bars, want, Exits(riskPercent = 1.0)).trades.isEmpty())
    }

    @Test
    fun `the market filter reads the session before and stays out while its average forms`() {
        val index = List(202) { Candle(it * DAY, 0.0, 0.0, 0.0, if (it == 201) 1.0 else 100.0 + it, 0.0) }
        val ok = MarketFilter.of(index)
        assertFalse(ok(199 * DAY))
        assertTrue(ok(200 * DAY))
        assertTrue("the fall on day 201 is not known that day", ok(201 * DAY))
        assertFalse(ok(202 * DAY))
        assertFalse(MarketFilter.of(emptyList())(5 * DAY))
        val r = Backtester.simulate(flat(100.0, 110.0, 120.0, 130.0), BooleanArray(4) { true }, Exits(costBps = 0.0, allowed = { it != 2 * DAY }))
        assertEquals("signal", r.trades.first().reason)
        assertEquals(1.2, r.equity.last(), 1e-9)
    }

    @Test
    fun `typed formulas trade like a strategy`() {
        fun q(text: String) = (com.abhinavxt.newsforge.core.scan.Formula.parse(text) as com.abhinavxt.newsforge.core.scan.Formula.Parsed.Ok).query
        val bars = flat(10.0, 12.0, 11.0, 9.0, 8.0, 12.0)
        assertEquals(listOf(false, true, true, false, false, true), FormulaStrategy.positions(bars, q("close > 10.5"), null).toList())
        assertEquals(listOf(false, true, true, true, false, true), FormulaStrategy.positions(bars, q("close crosses above 11.5"), q("close < 8.5")).toList())
        assertNotNull(FormulaStrategy.problem(q("pe < 20 and close > 5")))
        assertNotNull(FormulaStrategy.problem(q("close > 5 sort by volume top 3")))
    }

    @Test
    fun `the grid takes the reader's own values`() {
        val p = Strategy.SMA_CROSS.params
        assertEquals(listOf(5.0, 10.0, 20.0), Heatmap.values("10, 5,20 10", p[0]))
        for (bad in listOf("5", "a, b", "5.5, 6", (1..9).joinToString())) assertNull(bad, Heatmap.values(bad, p[0]))
        val h = Heatmap.run(waves(400), Strategy.SMA_CROSS, listOf(10.0, 30.0), Exits(), listOf(5.0, 40.0), listOf(30.0, 60.0))!!
        assertEquals(4, h.cells.size)
        assertNull("fast slower than slow", h.at(40.0, 30.0)!!.score)
    }
}

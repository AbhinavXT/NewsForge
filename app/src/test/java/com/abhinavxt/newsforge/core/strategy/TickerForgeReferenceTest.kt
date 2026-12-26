package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Expected figures come from TickerForge's batch.py, walkforward.py, heatmap.py and montecarlo.py
 * run on the same inputs. Its backtest fills and charges differently, so the comparison is of what
 * is worked out from a test's results, not of the test itself.
 */
class TickerForgeReferenceTest {

    private fun row(symbol: String, expectancy: Double?, trades: Int = 40) = BatchRow(
        symbol,
        BtStats((expectancy ?: 0.0) * trades, 0.0, -12.0, 0, 0.0, null, null, null, if (expectancy == null) 0 else trades, null, null, expectancy, 0.0),
        holdPercent = 0.0, owns = false,
    )

    private fun batch(vararg rows: Pair<String, Double?>, trades: Int = 40) = Batch(rows.map { row(it.first, it.second, trades) }, emptyMap())

    private fun same(n: String, value: Double) = n.map { it.toString() to value }.toTypedArray()

    @Test
    fun `breadth over many stocks`() {
        val mixed = batch("A" to 5.0, "B" to 4.0, "C" to 3.0, "D" to 0.2, "E" to -1.0, "F" to -1.0, "G" to -1.0, "H" to -1.0, "I" to -1.0, "N" to null)
        assertEquals(-1.0, mixed.medianExpectancy!!, 1e-9)
        assertEquals(4, mixed.profitable)
        assertEquals(9, mixed.scoredCount)
        assertEquals(44.4, mixed.profitablePercent!!, 0.05)
        assertTrue(mixed.verdict.startsWith("Coin flip"))

        val lone = batch("LUCKY" to 40.0, *same("ABCDEFG", -1.0))
        assertTrue(lone.verdict.startsWith("Negative"))
        assertTrue(lone.notes.single().startsWith("LUCKY does best per trade"))

        val outlier = batch("BIG" to 12.0, *same("ABCDEFG", 1.0))
        assertTrue(outlier.verdict.startsWith("Broad"))
        assertTrue(outlier.notes.single().startsWith("BIG's average trade is far above"))

        assertEquals(emptyList<String>(), batch(*same("ABCDEFGH", 1.5)).notes)

        val coin = batch("A" to 1.0, "B" to 1.0, "C" to -1.2, "D" to -1.2, "E" to -0.1, trades = 6)
        assertEquals(-0.1, coin.medianExpectancy!!, 1e-9)
        assertEquals(40.0, coin.profitablePercent!!, 1e-9)
        assertTrue(coin.verdict.startsWith("Coin flip"))
        assertEquals(2, coin.notes.size)

        val even = batch("A" to 1.0, "B" to 2.0, "C" to 4.0, "D" to 8.0)
        assertEquals(3.0, even.medianExpectancy!!, 1e-9)
        assertTrue(even.notes.single().startsWith("Only 4 stocks"))
    }

    /** TickerForge counts a stock as profitable on its average trade; here it is the total after charges, which is what "made money" says. */
    @Test
    fun `made money is the total, over the stocks that traded`() {
        fun stock(symbol: String, total: Double, average: Double?) = row(symbol, average).let { it.copy(stats = it.stats.copy(totalPercent = total), holdPercent = -1.0) }
        // A: a good average, but the big loss compounds to a loss. N never traded.
        val b = Batch(listOf(stock("A", -5.0, 2.0), stock("B", 10.0, 1.0), stock("N", 0.0, null)), emptyMap())
        assertEquals(1, b.profitable)
        assertEquals(50.0, b.profitablePercent!!, 1e-9)
        assertEquals(2.5, b.medianTotal!!, 1e-9)
        assertEquals(1, b.beatHolding)
    }

    @Test
    fun `stocks with no trade have no result and sort last`() {
        val none = batch("A" to null)
        assertNull(none.medianExpectancy)
        assertNull(none.profitablePercent)
        assertTrue(none.verdict.startsWith("No stock"))
        val rows = listOf(row("N", null), row("LOW", 0.5), row("HIGH", 3.0))
        assertEquals(listOf("HIGH", "LOW", "N"), BatchSort.EXPECTANCY.sort(rows).map { it.symbol })
        assertEquals(listOf("HIGH", "LOW", "N"), BatchSort.SYMBOL.sort(rows).map { it.symbol })
    }

    @Test
    fun `a run says what it skipped and stops when told to`() {
        val bars = List(60) { Candle(it * 86_400_000L, 100.0 + it, 101.0 + it, 99.0 + it, 100.0 + it, 1000.0) }
        val series = mapOf("A" to bars, "B" to emptyList(), "C" to bars.take(10))
        val result = Batch.run(series, Exits(), { BooleanArray(it.size) { true } })
        assertEquals(listOf("A"), result.rows.map { it.symbol })
        assertEquals(mapOf(Batch.NO_HISTORY to listOf("B"), Batch.SHORT_HISTORY to listOf("C")), result.skipped)
        assertThrows(IllegalStateException::class.java) {
            Batch.run(series, Exits(), { BooleanArray(it.size) }, step = { done, _ -> check(done < 1) })
        }
    }

    private fun walk(trained: List<Double>, tested: List<Double>) = WalkForward(
        trained.zip(tested).map { (a, b) -> WalkWindow(0, 0, listOf(1.0), a, 0.0, b) },
        listOf(1.0), Backtester.stats(listOf(1.0), listOf(0.0), emptyList()), 0.0, "",
    )

    @Test
    fun `how much of the trained result survives`() {
        fun expect(w: WalkForward, survived: Double?, positive: Double, verdict: String) {
            if (survived == null) assertNull(w.survived) else assertEquals(survived, w.survived!!, 0.00051)
            assertEquals(positive, w.positivePercent!!, 0.05)
            assertTrue(w.verdict, w.verdict.startsWith(verdict))
        }
        expect(walk(listOf(1.0, 1.2, 0.8, 1.0), listOf(0.9, 0.7, 0.5, 0.8)), 0.725, 100.0, "Holds up")
        expect(walk(List(4) { 1.0 }, listOf(0.5, 0.4, -0.1, 0.6)), 0.35, 75.0, "Weaker")
        expect(walk(List(4) { 2.0 }, listOf(0.3, 0.2, -0.1, 0.1)), 0.062, 75.0, "Curve-fit")
        expect(walk(listOf(1.0, 1.0), listOf(-0.5, 0.1)), -0.2, 50.0, "Fails")
        expect(walk(listOf(-0.5, -0.1), listOf(0.4, 0.6)), null, 100.0, "Unclear")
        assertTrue(walk(listOf(1.0), listOf(1.0)).verdict.endsWith("too few to conclude much."))
        assertNull(walk(emptyList(), emptyList()).survived)
    }

    /** TickerForge scores 1, 0.654 and 0.12 for these, with the same cut-offs; NewsForge takes the worst setting, not the mean. */
    @Test
    fun `whether the chosen settings held from window to window`() {
        fun read(vararg v: Int) = WalkForward.stability(v.map { listOf(it.toDouble()) })
        assertTrue(read(20, 20, 20, 20).contains("about the same"))
        assertTrue(read(10, 14, 20, 26).contains("drifted"))
        assertTrue(read(5, 60, 8, 90).contains("jumped"))
    }

    private val axis = listOf(1.0, 2.0, 3.0)
    private fun grid(score: (Double, Double) -> Double, trades: Int = 20) =
        Heatmap("x", "y", axis, axis, axis.flatMap { y -> axis.map { x -> HeatCell(x, y, score(x, y), trades) } }, "")

    @Test
    fun `a position carried into an unseen window pays to get in`() {
        // One crash early on gives training a completed trade; the rule is in from then to the end.
        val bars = List(WalkForward.TRAIN + WalkForward.TEST) {
            val c = (100.0 + it) * if (it in 100..102) 0.5 else 1.0
            Candle(it * 86_400_000L, c, c + 1, c - 1, c, 1000.0)
        }
        fun growth(bps: Double) = 1 + WalkForward.run(bars, Strategy.PRICE_SMA, listOf(50.0), Exits(costBps = bps, nextOpen = true))!!.stats.totalPercent / 100
        assertEquals(0.99, growth(100.0) / growth(0.0), 1e-9)
    }

    private val flat = List(WalkForward.TRAIN + WalkForward.TEST) { Candle(it * 86_400_000L, 100.0, 101.0, 99.0, 100.0, 1000.0) }
    private val costly = Exits(costBps = 100.0, nextOpen = true)

    /** A window's run in which the rule wants the stock on the bars [from] up to [to]. */
    private fun unseen(from: Int, to: Int, before: Double?) =
        WalkForward.unseen(Backtester.simulate(flat, BooleanArray(flat.size) { it in from until to }, costly), costly, before)

    @Test
    fun `a window that stayed out has no Sharpe, though it pays to leave`() {
        val out = unseen(0, 0, before = 1.0)
        assertEquals(-0.01, out.returns[0], 1e-12)
        assertNull(out.sharpe)
        assertNull(out.held)
        val w = walk(listOf(1.0, 1.0), listOf(0.5, 0.5))
        val withFlat = w.copy(windows = w.windows + WalkWindow(0, 0, listOf(1.0), 1.0, -1.0, out.sharpe))
        assertEquals(w.tested!!, withFlat.tested!!, 0.0)
        assertEquals(100.0, withFlat.positivePercent!!, 0.0)
    }

    @Test
    fun `a position held over a window's start is paid for once`() {
        val split = WalkForward.TRAIN
        // Carried in: pays to get in only when the window before was out, and to leave when sold inside.
        assertEquals(-0.01, unseen(100, flat.size, before = null).returns[0], 1e-12)
        assertEquals(0.0, unseen(100, flat.size, before = 1.0).returns[0], 1e-12)
        val sold = unseen(100, split + 10, before = 1.0)
        assertEquals(0.99, sold.returns.fold(1.0) { a, r -> a * (1 + r) }, 1e-12)
        assertNull(sold.held)
        // Bought again at the first open while already in: nothing was really bought.
        val again = unseen(split - 1, flat.size, before = 1.0)
        assertEquals(0.0, again.returns[0], 1e-12)
        assertEquals(1.0, again.held!!, 0.0)
        assertEquals(-0.01, unseen(split - 1, flat.size, before = null).returns[0], 1e-12)
    }

    @Test
    fun `the figure shown is the one the list is ordered by`() {
        fun stock(symbol: String, average: Double?, total: Double, hold: Double, fall: Double, trades: Int) =
            row(symbol, average, trades).let { it.copy(stats = it.stats.copy(totalPercent = total, drawdownPercent = fall, trades = trades), holdPercent = hold) }
        val rows = listOf(stock("A", 1.0, 30.0, 50.0, -10.0, 3), stock("B", 2.0, -5.0, -40.0, -30.0, 9), stock("C", null, 10.0, 0.0, -20.0, 0))
        for (sort in BatchSort.entries - BatchSort.SYMBOL) {
            val shown = sort.sort(rows).mapNotNull { sort.figure(it) }
            assertEquals(sort.label, shown.sortedDescending(), shown)
        }
        assertEquals(35.0, BatchSort.AGAINST_HOLDING.figure(rows[1])!!, 1e-9)
    }

    @Test
    fun `plateau or lucky peak`() {
        val peak = grid({ x, y -> if (x == 2.0 && y == 2.0) 2.0 else 0.1 })
        val flat = grid({ _, _ -> 1.0 })
        val ridge = grid({ x, y -> if (x == 2.0 && y == 2.0) 2.0 else 1.0 })
        fun verdict(h: Heatmap) = Heatmap.verdict(axis, axis, h.cells)
        assertTrue(verdict(peak).startsWith("One lucky"))
        assertTrue(verdict(flat).startsWith("Steady"))
        assertTrue(verdict(ridge).startsWith("Partly"))
        assertTrue(verdict(grid({ _, _ -> -1.0 })).startsWith("No setting here made money"))
        assertTrue(verdict(grid({ _, _ -> 1.0 }, trades = 3)).contains("too few"))

        assertTrue(peak.chosen(2.0, 2.0).contains("lucky peak"))
        assertTrue(flat.chosen(2.0, 2.0).contains("plateau"))
        assertTrue(ridge.chosen(2.0, 2.0).contains("lucky peak").not())
        assertTrue(peak.chosen(1.0, 1.0).contains("clearly worse"))
        assertTrue(flat.chosen(9.0, 1.0).contains("not among"))
    }

    @Test
    fun `ranges of settings, as TickerForge reads them`() {
        val whole = Param("Fast", 10.0)
        assertEquals(listOf(5.0, 10.0, 15.0), Heatmap.values("5:15:5", whole))
        assertEquals(listOf(1.0, 1.5, 2.0), Heatmap.values("1:2:0.5", Param("Factor", 3.0, whole = false)))
        for (bad in listOf("1:10:0", "30:5:5", "5:10", "a:b:c", "1:100:1", "1:2:0.5")) assertNull(bad, Heatmap.values(bad, whole))
    }

    @Test
    fun `reshuffled trades`() {
        val nets = listOf(5, 5, 5, 5, 5, -8, -8, -8, 5, 5, -3, 12).map { it.toDouble() }
        val m = MonteCarlo.run(nets, runs = 20_000)!!
        assertEquals(-22.13, m.actualDrawdown, 0.005)
        // Drawn with another generator, so only close.
        assertEquals(-22.13, m.badDrawdown, 1.0)
        assertEquals(-15.36, m.medianDrawdown, 1.0)
        assertEquals(-18.74, m.lowReturn, 3.0)
        assertEquals(19.04, m.medianReturn, 3.0)
        assertEquals(67.84, m.highReturn, 5.0)
        assertEquals(22.0, m.lossChancePercent, 2.0)
        // Drawing again can repeat the losers, so its bad case is the deeper one.
        assertTrue(m.redrawnBadDrawdown < m.badDrawdown)
        assertEquals(m.redrawnBadDrawdown, m.worstDrawdown, 0.0)
    }
}

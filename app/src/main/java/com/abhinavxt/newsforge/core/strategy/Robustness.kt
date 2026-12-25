package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.Series
import com.abhinavxt.newsforge.core.ta.StudyContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/** The same trades in other orders: how much of the result was luck. Percentages; drawdowns negative. */
data class MonteCarlo(
    val medianDrawdown: Double,
    /** Nineteen shuffles in twenty stayed above this. */
    val badDrawdown: Double,
    val actualDrawdown: Double,
    /** Share of shuffles with a shallower drawdown than the real one. */
    val luckPercent: Double,
    /** Share of redrawn histories that ended in a loss. */
    val lossChancePercent: Double,
    val verdict: String,
) {
    companion object {
        const val MIN_TRADES = 5

        fun run(netPercents: List<Double>, runs: Int = 2000, seed: Int = 7): MonteCarlo? {
            if (netPercents.size < MIN_TRADES) return null
            val random = Random(seed)
            fun path(nets: List<Double>) = nets.runningFold(1.0) { worth, p -> worth * (1 + p / 100) }
            val actual = Backtester.drawdown(path(netPercents)).first
            val drawdowns = List(runs) { Backtester.drawdown(path(netPercents.shuffled(random))).first }.sorted()
            val losses = (0 until runs).count { path(List(netPercents.size) { netPercents.random(random) }).last() < 1 }
            val shallower = drawdowns.count { it > actual } * 100.0 / runs
            return MonteCarlo(
                medianDrawdown = drawdowns[runs / 2],
                badDrawdown = drawdowns[runs / 20],
                actualDrawdown = actual,
                luckPercent = shallower,
                lossChancePercent = losses * 100.0 / runs,
                verdict = when {
                    shallower <= 25 -> "The order of trades was kind. Plan for the deeper fall."
                    shallower >= 75 -> "The order of trades was unkind. The rule itself falls less than this most of the time."
                    else -> "The drawdown is about what these trades usually give."
                },
            )
        }
    }
}

data class HeatCell(val x: Double, val y: Double, val score: Double?, val trades: Int)

/** One result per pair of settings: a broad warm area is a real edge, one hot cell is luck. */
data class Heatmap(val xName: String, val yName: String, val xs: List<Double>, val ys: List<Double>, val cells: List<HeatCell>, val verdict: String) {

    fun at(x: Double, y: Double): HeatCell? = cells.firstOrNull { it.x == x && it.y == y }

    companion object {
        private val STEPS = listOf(0.5, 0.7, 0.85, 1.0, 1.2, 1.5, 2.0)

        /** The settings tried for one parameter, spread around [value]. */
        fun around(p: Param, value: Double): List<Double> =
            STEPS.map { k -> (value * k).let { if (p.whole) Math.round(it).toDouble().let { v -> if (value > 0) maxOf(v, 2.0) else v } else Math.round(it * 100) / 100.0 } }.distinct().sorted()

        /** The most values one side of the grid takes: 64 tests is a few seconds on a phone. */
        const val MAX_SIDE = 8

        /** "5, 10, 20" as settings to try, or null when it is not a list of numbers. */
        fun values(text: String, p: Param): List<Double>? =
            text.split(',', ' ').filter { it.isNotBlank() }.map { raw -> raw.toDoubleOrNull()?.takeIf { it.isFinite() && (!p.whole || it % 1.0 == 0.0) } ?: return null }
                .distinct().sorted().takeIf { it.size in 2..MAX_SIDE }

        /** Varies the first two settings; null for a rule with only one. */
        fun run(
            bars: List<Candle>, strategy: Strategy, params: List<Double>, exits: Exits,
            xs: List<Double> = around(strategy.params[0], params[0]),
            ys: List<Double> = strategy.params.getOrNull(1)?.let { around(it, params[1]) }.orEmpty(),
        ): Heatmap? {
            if (strategy.params.size < 2) return null
            val cells = ys.flatMap { y ->
                xs.map { x ->
                    val stats = Backtester.run(bars, strategy, listOf(x, y) + params.drop(2), exits)?.stats
                    HeatCell(x, y, stats?.sharpe.takeIf { stats != null && stats.trades > 0 }, stats?.trades ?: 0)
                }
            }
            return Heatmap(strategy.params[0].name, strategy.params[1].name, xs, ys, cells, verdict(xs, ys, cells))
        }

        internal fun verdict(xs: List<Double>, ys: List<Double>, cells: List<HeatCell>): String {
            val best = cells.filter { it.score != null }.maxByOrNull { it.score!! } ?: return "No setting traded."
            val top = best.score!!
            if (top <= 0) return "No setting here made money for its risk."
            val bx = xs.indexOf(best.x)
            val by = ys.indexOf(best.y)
            val near = cells.filter { it !== best && it.score != null && abs(xs.indexOf(it.x) - bx) <= 1 && abs(ys.indexOf(it.y) - by) <= 1 }
            val neighbours = if (near.isEmpty()) 0.0 else near.map { it.score!! }.average() / top
            val plateau = cells.count { (it.score ?: 0.0) >= top * 0.7 }.toDouble() / cells.count { it.score != null }
            val shape = when {
                neighbours >= 0.7 && plateau >= 0.25 -> "Steady: nearby settings work about as well, so the rule matters more than the number."
                neighbours >= 0.4 -> "Partly steady: it works along a line of settings, not everywhere near the best."
                else -> "One lucky spot: the settings next to the best do much worse. Don't trust it."
            }
            return shape + if (best.trades < 10) " Only ${best.trades} trades at the best setting." else ""
        }
    }
}

data class WalkWindow(val fromMillis: Long, val toMillis: Long, val params: List<Double>, val trainedSharpe: Double, val testedPercent: Double)

/** Settings picked on the past, then judged only on the bars that followed. */
data class WalkForward(val windows: List<WalkWindow>, val equity: List<Double>, val stats: BtStats, val holdPercent: Double, val stability: String) {

    companion object {
        const val TRAIN = 250
        const val TEST = 60

        fun run(bars: List<Candle>, strategy: Strategy, params: List<Double>, exits: Exits): WalkForward? {
            if (bars.size < TRAIN + TEST) return null
            val tries = tries(strategy, params)
            val windows = ArrayList<WalkWindow>()
            val returns = ArrayList<Double>()
            var start = 0
            while (start + TRAIN + TEST <= bars.size) {
                val split = start + TRAIN
                val train = bars.subList(start, split)
                val best = tries.mapNotNull { p -> Backtester.run(train, strategy, p, exits)?.stats?.takeIf { it.trades > 0 }?.sharpe?.let { p to it } }.maxByOrNull { it.second }
                if (best == null) returns += List(TEST) { 0.0 } else {
                    // Run across the training bars too, so averages are warm; keep only what came after.
                    val tested = Backtester.run(bars.subList(start, split + TEST), strategy, best.first, exits)!!.returns.takeLast(TEST)
                    returns += tested
                    windows += WalkWindow(bars[split].openTimeMillis, bars[split + TEST - 1].openTimeMillis, best.first, best.second, (tested.fold(1.0) { a, r -> a * (1 + r) } - 1) * 100)
                }
                start += TEST
            }
            if (windows.isEmpty()) return null
            val equity = returns.runningFold(1.0) { a, r -> a * (1 + r) }
            val hold = (bars[TRAIN + returns.size - 1].close / bars[TRAIN - 1].close - 1) * 100
            return WalkForward(windows, equity, Backtester.stats(equity, returns, emptyList()), hold, stability(windows.map { it.params }))
        }

        /** The settings searched around [params]. */
        fun tries(strategy: Strategy, params: List<Double>): List<List<Double>> {
            // Every other step: the search runs once per window, on a phone.
            val axes = strategy.params.zip(params).mapIndexed { i, (p, v) -> if (i < 2) Heatmap.around(p, v).filterIndexed { n, _ -> n % 2 == 1 || n == 0 } else listOf(v) }
            return axes.fold(listOf(emptyList<Double>())) { all, axis -> all.flatMap { head -> axis.map { head + it } } }.filter { strategy.problem(it) == null }
        }

        private fun stability(picks: List<List<Double>>): String {
            if (picks.size < 2) return "Only one window, so nothing says whether the settings hold."
            val steady = picks.first().indices.map { i ->
                val v = picks.map { it[i] }
                val mean = v.average()
                1 - if (mean == 0.0) 0.0 else sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size) / abs(mean)
            }.min()
            return when {
                steady >= 0.75 -> "The best settings stayed about the same from window to window."
                steady >= 0.4 -> "The best settings drifted from window to window."
                else -> "The best settings jumped around, a sign of fitting noise."
            }
        }
    }
}

/** Stay in only while the Nifty closed above its 200-day average on the session before. */
object MarketFilter {
    private const val LENGTH = 200

    /** Out while the average is still forming, and for good when there is no [index] at all. */
    fun of(index: List<Candle>): (Long) -> Boolean {
        val average = Series.sma(DoubleArray(index.size) { index[it].close }, LENGTH)
        return { at ->
            var i = index.binarySearchBy(at) { it.openTimeMillis }
            i = (if (i >= 0) i else -i - 1) - 1
            i >= 0 && index[i].close > average[i]
        }
    }
}

/** What kind of market a bar was in. */
enum class MarketType(val label: String) { UP("Trending up"), DOWN("Trending down"), CHOPPY("Choppy"), WILD("Unusually volatile") }

object MarketTypes {

    private const val YEAR = 252

    /** One per bar; null until there is enough history to say. */
    fun of(bars: List<Candle>): List<MarketType?> {
        val c = StudyContext(bars, intraday = false)
        val moves = DoubleArray(bars.size) { if (it == 0) Double.NaN else ln(c.close[it] / c.close[it - 1]) }
        val vol = Series.stdev(moves, 20)
        val adx = ChartStudies.dmi(c, 14, 14).third
        val average = Series.sma(c.close, 50)
        return bars.indices.map { i ->
            if (adx[i].isNaN() || average[i].isNaN()) return@map null
            val year = (maxOf(0, i - YEAR + 1)..i).map { vol[it] }.filterNot(Double::isNaN)
            when {
                // Checked first: a violent market hurts trend and dip rules alike.
                year.size >= 60 && year.count { it < vol[i] } * 100.0 / year.size >= 80 -> MarketType.WILD
                adx[i] >= 20 -> if (c.close[i] >= average[i]) MarketType.UP else MarketType.DOWN
                else -> MarketType.CHOPPY
            }
        }
    }

    data class Slice(val type: MarketType, val trades: Int, val winPercent: Double, val averagePercent: Double)

    /** The closed trades by the index's type on the session before each entry, which is all a trader knew. */
    fun split(result: BtResult, index: List<Candle>): List<Slice> {
        val types = of(index)
        return result.closed.mapNotNull { t ->
            val at = index.indexOfLast { it.openTimeMillis < t.entryMillis }
            types.getOrNull(at)?.let { it to t.netPercent }
        }.groupBy({ it.first }, { it.second }).toSortedMap().map { (type, nets) ->
            Slice(type, nets.size, nets.count { it > 0 } * 100.0 / nets.size, nets.average())
        }
    }
}

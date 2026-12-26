package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.Series
import com.abhinavxt.newsforge.core.ta.StudyContext
import java.util.Locale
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
    /** Total return of the redrawn histories: one in twenty was worse than [lowReturn], half worse than [medianReturn]. */
    val lowReturn: Double = 0.0,
    val medianReturn: Double = 0.0,
    val highReturn: Double = 0.0,
    /** [badDrawdown] for the redrawn histories rather than the reshuffled ones. */
    val redrawnBadDrawdown: Double = 0.0,
) {
    /** The deeper of the two falls that one history in twenty passed. */
    val worstDrawdown: Double get() = minOf(badDrawdown, redrawnBadDrawdown)

    companion object {
        const val MIN_TRADES = 5

        fun run(netPercents: List<Double>, runs: Int = 2000, seed: Int = 7): MonteCarlo? {
            if (netPercents.size < MIN_TRADES) return null
            val random = Random(seed)
            fun path(nets: List<Double>) = nets.runningFold(1.0) { worth, p -> worth * (1 + p / 100) }
            val actual = Backtester.drawdown(path(netPercents)).first
            val drawdowns = List(runs) { Backtester.drawdown(path(netPercents.shuffled(random))).first }.sorted()
            val paths = List(runs) { path(List(netPercents.size) { netPercents.random(random) }) }
            val redrawn = paths.map { (it.last() - 1) * 100 }.sorted()
            val losses = redrawn.count { it < 0 }
            val shallower = drawdowns.count { it > actual } * 100.0 / runs
            return MonteCarlo(
                medianDrawdown = drawdowns[runs / 2],
                badDrawdown = drawdowns[runs / 20],
                actualDrawdown = actual,
                luckPercent = shallower,
                lossChancePercent = losses * 100.0 / runs,
                lowReturn = redrawn[runs / 20],
                medianReturn = redrawn[runs / 2],
                highReturn = redrawn[runs - 1 - runs / 20],
                redrawnBadDrawdown = paths.map { Backtester.drawdown(it).first }.sorted()[runs / 20],
                verdict = when {
                    shallower <= 25 -> "The order of trades was kind. Plan for the deeper fall."
                    shallower >= 75 -> "The order of trades was unkind. The rule itself falls less than this most of the time."
                    else -> "The drawdown is about what these trades usually give."
                },
            )
        }
    }
}

/** [valid] is false for a pair the rule cannot run, such as a fast average longer than the slow one. */
data class HeatCell(val x: Double, val y: Double, val score: Double?, val trades: Int, val valid: Boolean = true) {
    /** What is written where there is no figure. */
    val mark: String get() = if (valid) "-" else "x"

    companion object {
        const val MARKS = "- no completed trade, x not a valid pair."
    }
}

/** One result per pair of settings: a broad warm area is a real edge, one hot cell is luck. */
data class Heatmap(val xName: String, val yName: String, val xs: List<Double>, val ys: List<Double>, val cells: List<HeatCell>, val verdict: String) {

    fun at(x: Double, y: Double): HeatCell? = cells.firstOrNull { it.x == x && it.y == y }

    /** Whether the setting the reader chose, rather than the best one, has good ground around it. */
    fun chosen(x: Double, y: Double): String {
        val cell = at(x, y) ?: return "Your setting is not among those tried."
        val score = cell.score ?: return "Your setting never traded here."
        val top = cells.mapNotNull { it.score }.max()
        if (score <= 0) return "Your setting did not make money for its risk."
        val around = ratio(xs, ys, cells, cell, score)
        val shape = when {
            around < 0.4 -> "Your setting is a lucky peak: the ones next to it do much worse."
            score < top * PLATEAU -> "Your setting works, but clearly worse than the best one here."
            around >= 0.7 -> "Your setting sits on a plateau: the ones next to it work about as well."
            else -> "Your setting is on a ridge: some neighbours hold up, others do not."
        }
        return shape + if (cell.trades < THIN) " It traded only ${if (cell.trades == 1) "once" else "${cell.trades} times"}." else ""
    }

    companion object {
        private val STEPS = listOf(0.5, 0.7, 0.85, 1.0, 1.2, 1.5, 2.0)

        /** The settings tried for one parameter, spread around [value]. */
        fun around(p: Param, value: Double): List<Double> =
            STEPS.map { k -> (value * k).let { if (p.whole) Math.round(it).toDouble().let { v -> if (value > 0) maxOf(v, 2.0) else v } else Math.round(it * 100) / 100.0 } }.distinct().sorted()

        /** The most values one side of the grid takes: 64 tests is a few seconds on a phone. */
        const val MAX_SIDE = 8

        /** Under this many trades a cell's figure says little; a grid with nothing over [MonteCarlo.MIN_TRADES] says nothing. */
        private const val THIN = 10
        private const val PLATEAU = 0.7

        /** "5, 10, 20", or "5:20:5" for a range, as settings to try; null when it is neither. */
        fun values(text: String, p: Param): List<Double>? {
            val listed = if (':' in text) range(text) ?: return null else {
                text.split(',', ' ').filter { it.isNotBlank() }.map { it.toDoubleOrNull() ?: return null }
            }
            return listed.takeIf { all -> all.all { it.isFinite() && (!p.whole || it % 1.0 == 0.0) } }
                ?.distinct()?.sorted()?.takeIf { it.size in 2..MAX_SIDE }
        }

        /** "start:stop:step", both ends included. */
        private fun range(text: String): List<Double>? {
            val (from, to, step) = text.split(':').map { it.trim().toDoubleOrNull() ?: return null }.takeIf { it.size == 3 } ?: return null
            if (step <= 0 || to < from) return null
            val count = (to - from) / step + 1e-9
            if (!(count < MAX_SIDE)) return null
            return List(count.toInt() + 1) { Math.round((from + it * step) * 1e6) / 1e6 }
        }

        /** Varies the first two settings; null for a rule with only one. */
        fun run(
            bars: List<Candle>, strategy: Strategy, params: List<Double>, exits: Exits,
            xs: List<Double> = around(strategy.params[0], params[0]),
            ys: List<Double> = strategy.params.getOrNull(1)?.let { around(it, params[1]) }.orEmpty(),
            /** Called before each row, with rows done and in all: the place to stop a long run. */
            step: (Int, Int) -> Unit = { _, _ -> },
        ): Heatmap? {
            if (strategy.params.size < 2) return null
            val cells = ys.withIndex().flatMap { (row, y) ->
                step(row, ys.size)
                xs.map { x ->
                    val tried = listOf(x, y) + params.drop(2)
                    val stats = Backtester.run(bars, strategy, tried, exits)?.stats
                    HeatCell(x, y, stats?.sharpe.takeIf { stats != null && stats.trades > 0 }, stats?.trades ?: 0, strategy.problem(tried) == null)
                }
            }
            return Heatmap(strategy.params[0].name, strategy.params[1].name, xs, ys, cells, verdict(xs, ys, cells))
        }

        internal fun verdict(xs: List<Double>, ys: List<Double>, cells: List<HeatCell>): String {
            val none = "The strategy completed no trade with these settings."
            val best = cells.filter { it.score != null }.maxByOrNull { it.score!! } ?: return none
            val top = best.score!!
            val most = cells.maxOf { it.trades }
            if (most == 0) return none
            if (most < MonteCarlo.MIN_TRADES) return "No setting traded more than ${if (most == 1) "once" else "$most times"}, too few to read a shape from."
            if (top <= 0) return "No setting here made money for its risk."
            val neighbours = ratio(xs, ys, cells, best, top)
            val plateau = cells.count { (it.score ?: 0.0) >= top * PLATEAU }.toDouble() / cells.count { it.score != null }
            val shape = when {
                neighbours >= 0.7 && plateau >= 0.25 -> "Steady: nearby settings work about as well, so the rule matters more than the number."
                neighbours >= 0.4 -> "Partly steady: it works along a line of settings, not everywhere near the best."
                else -> "One lucky spot: the settings next to the best do much worse. Don't trust it."
            }
            return shape + if (best.trades < THIN) " Only ${best.trades} ${if (best.trades == 1) "trade" else "trades"} at the best setting." else ""
        }

        /** The average of the settings touching [cell], as a part of [score]. */
        private fun ratio(xs: List<Double>, ys: List<Double>, cells: List<HeatCell>, cell: HeatCell, score: Double): Double {
            val cx = xs.indexOf(cell.x)
            val cy = ys.indexOf(cell.y)
            val near = cells.filter { it !== cell && it.score != null && abs(xs.indexOf(it.x) - cx) <= 1 && abs(ys.indexOf(it.y) - cy) <= 1 }
            return if (near.isEmpty()) 0.0 else near.map { it.score!! }.average() / score
        }
    }
}

/** [testedSharpe] is null when it never took a position on the bars it had not seen. */
data class WalkWindow(val fromMillis: Long, val toMillis: Long, val params: List<Double>, val trainedSharpe: Double, val testedPercent: Double, val testedSharpe: Double? = null)

/** Settings picked on the past, then judged only on the bars that followed. */
data class WalkForward(
    val windows: List<WalkWindow>, val equity: List<Double>, val stats: BtStats, val holdPercent: Double, val stability: String,
    /** Windows where no setting completed a trade in training: spent out of the market, and not in [windows]. */
    val untrained: Int = 0,
) {

    private val scored: List<WalkWindow> get() = windows.filter { it.testedSharpe != null }

    /** Average Sharpe over the windows that traded unseen bars: what was trained, and what was left of it. */
    val trained: Double? get() = scored.ifEmpty { null }?.map { it.trainedSharpe }?.average()
    val tested: Double? get() = scored.ifEmpty { null }?.map { it.testedSharpe!! }?.average()

    /** [tested] as a part of [trained]; null unless [trained] was above zero, as a ratio against a loss means nothing. */
    val survived: Double? get() = trained?.takeIf { it > 0 }?.let { tested!! / it }

    /** Per cent of the windows that traded which made money for their risk. */
    val positivePercent: Double? get() = scored.ifEmpty { null }?.let { all -> all.count { it.testedSharpe!! > 0 } * 100.0 / all.size }

    val verdict: String
        get() {
            val left = tested ?: return "It never took a position on bars it had not seen, so nothing can be said."
            val part = survived
            val kept = "%.0f%%".format(Locale.US, (part ?: 0.0) * 100)
            val read = when {
                left <= 0 -> "Fails on unseen data: the trained result did not carry over."
                part == null -> "Unclear: training was not positive, so read the unseen result alone."
                part >= 0.6 && positivePercent!! >= 60 -> "Holds up: $kept of the trained result survived."
                part >= 0.3 -> "Weaker: only $kept of the trained result survived."
                else -> "Curve-fit: only $kept of the trained result survived."
            }
            return read + if (windows.size < 4) " Only ${windows.size} ${if (windows.size == 1) "window" else "windows"}, too few to conclude much." else ""
        }

    companion object {
        const val TRAIN = 250
        const val TEST = 60

        fun run(
            bars: List<Candle>, strategy: Strategy, params: List<Double>, exits: Exits,
            /** Called before each window, with windows done and in all: the place to stop a long run. */
            step: (Int, Int) -> Unit = { _, _ -> },
        ): WalkForward? {
            if (bars.size < TRAIN + TEST) return null
            val tries = tries(strategy, params)
            val windows = ArrayList<WalkWindow>()
            val returns = ArrayList<Double>()
            var untrained = 0
            /** The share of the account in the market as the last window closed; null when out. */
            var held: Double? = null
            var start = 0
            while (start + TRAIN + TEST <= bars.size) {
                step(start / TEST, (bars.size - TRAIN) / TEST)
                val split = start + TRAIN
                val train = bars.subList(start, split)
                val best = tries.mapNotNull { p -> Backtester.run(train, strategy, p, exits)?.stats?.takeIf { it.trades > 0 }?.sharpe?.let { p to it } }.maxByOrNull { it.second }
                if (best == null) {
                    untrained++
                    returns += List(TEST) { i -> held?.takeIf { i == 0 }?.let { charged(0.0, exits, it) } ?: 0.0 }
                    held = null
                } else {
                    // Run across the training bars too, so averages are warm; keep only what came after.
                    val unseen = unseen(Backtester.run(bars.subList(start, split + TEST), strategy, best.first, exits)!!, exits, held)
                    held = unseen.held
                    returns += unseen.returns
                    val worth = unseen.returns.runningFold(1.0) { a, r -> a * (1 + r) }
                    windows += WalkWindow(bars[split].openTimeMillis, bars[split + TEST - 1].openTimeMillis, best.first, best.second, (worth.last() - 1) * 100, unseen.sharpe)
                }
                start += TEST
            }
            if (windows.isEmpty()) return null
            val equity = returns.runningFold(1.0) { a, r -> a * (1 + r) }
            val hold = (bars[TRAIN + returns.size - 1].close / bars[TRAIN - 1].close - 1) * 100
            return WalkForward(windows, equity, Backtester.stats(equity, returns, emptyList()), hold, stability(windows.map { it.params }), untrained)
        }

        /** A window's unseen part; [held] is the share of the account still in as it closed, null when out. */
        internal class Unseen(val returns: List<Double>, val sharpe: Double?, val held: Double?)

        private fun charged(r: Double, exits: Exits, share: Double) = (1 + r) * (1 - exits.costBps / 10_000 * share) - 1

        private fun sharpe(returns: List<Double>) =
            Backtester.stats(returns.runningFold(1.0) { a, r -> a * (1 + r) }, returns, emptyList()).sharpe

        /**
         * The last [TEST] returns of a window's own run, paid for as part of one unbroken record:
         * [before] is the share still in from the window before.
         */
        internal fun unseen(run: BtResult, exits: Exits, before: Double?): Unseen {
            /** The first bar whose entry charge falls inside the unseen part. */
            val first = run.bars.size - TEST - 1 + if (exits.nextOpen) 1 else 0
            val raw = run.returns.takeLast(TEST)
            val returns = raw.toMutableList()
            val across = run.trades.firstOrNull { t -> t.entryIndex <= first && run.bars.indexOfFirst { it.openTimeMillis == t.exitMillis } >= first }
            when {
                across == null -> if (before != null) returns[0] = charged(returns[0], exits, before)
                before == null -> if (across.entryIndex < first) returns[0] = charged(returns[0], exits, across.share)
                // Already in, so the run's own purchase at the first bar never happens.
                across.entryIndex == first -> returns[0] = (1 + returns[0]) / (1 - exits.costBps / 10_000 * across.share) - 1
            }
            // A window that stayed out has no Sharpe, though it may have paid to get out of the one before.
            return Unseen(returns, if (sharpe(raw) == null) null else sharpe(returns), run.trades.lastOrNull()?.takeIf { it.open }?.share)
        }

        /** The settings searched around [params]. */
        fun tries(strategy: Strategy, params: List<Double>): List<List<Double>> {
            // Every other step: the search runs once per window, on a phone.
            val axes = strategy.params.zip(params).mapIndexed { i, (p, v) -> if (i < 2) Heatmap.around(p, v).filterIndexed { n, _ -> n % 2 == 1 || n == 0 } else listOf(v) }
            return axes.fold(listOf(emptyList<Double>())) { all, axis -> all.flatMap { head -> axis.map { head + it } } }.filter { strategy.problem(it) == null }
        }

        internal fun stability(picks: List<List<Double>>): String {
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

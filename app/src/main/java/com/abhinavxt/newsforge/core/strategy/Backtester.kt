package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Series
import com.abhinavxt.newsforge.core.ta.StudyContext
import kotlin.math.pow
import kotlin.math.sqrt

/** Exits laid over a strategy, and what each side of a trade costs. Percentages; null or 0 is off. */
data class Exits(
    val stopPercent: Double? = null,
    val targetPercent: Double? = null,
    /** A stop this many ATRs under the highest price since entry. */
    val trailAtr: Double? = null,
    val maxBars: Int? = null,
    /** Per side: 10 is 0.1%, about what delivery trading costs with taxes and slippage. */
    val costBps: Double = 10.0,
)

data class BtTrade(
    val entryMillis: Long,
    val entry: Double,
    val exitMillis: Long,
    val exit: Double,
    val bars: Int,
    /** After costs. */
    val netPercent: Double,
    val reason: String,
    val entryIndex: Int,
    val open: Boolean = false,
)

data class BtStats(
    val totalPercent: Double,
    val cagrPercent: Double,
    val drawdownPercent: Double,
    val longestDrawdownBars: Int,
    val volatilityPercent: Double,
    val sharpe: Double?,
    val sortino: Double?,
    val calmar: Double?,
    val trades: Int,
    val winPercent: Double?,
    val profitFactor: Double?,
    val expectancyPercent: Double?,
    val exposurePercent: Double,
)

data class BtResult(
    val bars: List<Candle>,
    /** Starts at 1; one value per bar. */
    val equity: List<Double>,
    val returns: List<Double>,
    val trades: List<BtTrade>,
    val stats: BtStats,
    val holdPercent: Double,
    val holdDrawdownPercent: Double,
) {
    val closed: List<BtTrade> get() = trades.filterNot { it.open }
}

/**
 * Runs "want to own it" flags through the market. The flag at a bar's close earns the next bar,
 * so nothing is bought with knowledge of the day it is bought on.
 */
object Backtester {

    const val BARS_A_YEAR = 252.0
    private const val TRAIL_PERIOD = 22

    fun run(bars: List<Candle>, strategy: Strategy, params: List<Double> = strategy.defaults, exits: Exits = Exits()): BtResult? =
        if (bars.size < 30 || strategy.problem(params) != null) null else simulate(bars, strategy.positions(bars, params), exits)

    fun simulate(bars: List<Candle>, want: BooleanArray, exits: Exits = Exits()): BtResult {
        val cost = exits.costBps / 10_000
        val atr = exits.trailAtr?.let { Series.rma(StudyContext(bars, intraday = false).trueRange(), TRAIL_PERIOD) }
        val equity = ArrayList<Double>(bars.size).apply { add(1.0) }
        val returns = ArrayList<Double>(bars.size)
        val trades = ArrayList<BtTrade>()
        var worth = 1.0
        var entryAt = -1
        var stop: Double? = null
        var target: Double? = null
        var high = 0.0
        var exposed = 0
        // After a stop or target, wait for the rule to say "out" before it may buy again.
        var blocked = false

        fun trail(i: Int): Double? = atr?.get(i)?.takeIf { !it.isNaN() }?.let { high - exits.trailAtr * it }
        fun close(price: Double, i: Int, reason: String, open: Boolean = false) {
            val entry = bars[entryAt].close
            trades += BtTrade(bars[entryAt].openTimeMillis, entry, bars[i].openTimeMillis, price, i - entryAt, (price / entry * (1 - cost).pow(2) - 1) * 100, reason, entryAt, open)
            entryAt = -1
        }

        for (i in 0 until bars.size - 1) {
            val before = worth
            if (blocked && !want[i]) blocked = false
            if (entryAt >= 0 && !want[i]) {
                close(bars[i].close, i, "signal")
                worth *= 1 - cost
            }
            if (entryAt < 0 && want[i] && !blocked) {
                entryAt = i
                high = bars[i].high
                stop = listOfNotNull(exits.stopPercent?.let { bars[i].close * (1 - it / 100) }, trail(i)).maxOrNull()
                target = exits.targetPercent?.let { bars[i].close * (1 + it / 100) }
                worth *= 1 - cost
            }
            if (entryAt >= 0) {
                exposed++
                val next = bars[i + 1]
                val s = stop
                val t = target
                // A gap through the level fills at the open; inside the bar the stop is assumed to come first.
                val out = when {
                    s != null && next.open <= s -> next.open to "stop (gap)"
                    t != null && next.open >= t -> next.open to "target (gap)"
                    s != null && next.low <= s -> s to "stop"
                    t != null && next.high >= t -> t to "target"
                    exits.maxBars != null && i + 1 - entryAt >= exits.maxBars -> next.close to "time"
                    else -> null
                }
                worth *= (out?.first ?: next.close) / bars[i].close
                if (out != null) {
                    close(out.first, i + 1, out.second)
                    worth *= 1 - cost
                    blocked = true
                } else {
                    high = maxOf(high, next.high)
                    trail(i + 1)?.let { stop = maxOf(stop ?: it, it) }
                }
            }
            returns += worth / before - 1
            equity += worth
        }
        if (entryAt >= 0) close(bars.last().close, bars.lastIndex, "still open", open = true)
        val hold = bars.map { it.close / bars.first().close }
        return BtResult(bars, equity, returns, trades, stats(equity, returns, trades, exposed), (hold.last() - 1) * 100, drawdown(hold).first)
    }

    /** Deepest fall from a high in per cent (negative), and the longest spell under one. */
    fun drawdown(equity: List<Double>): Pair<Double, Int> {
        var peak = equity.firstOrNull() ?: return 0.0 to 0
        var worst = 0.0
        var run = 0
        var longest = 0
        for (v in equity) {
            if (v >= peak) { peak = v; run = 0 } else longest = maxOf(longest, ++run)
            worst = minOf(worst, v / peak - 1)
        }
        return worst * 100 to longest
    }

    /** The trade still open has no exit, so it is listed but does not count. */
    fun stats(equity: List<Double>, returns: List<Double>, trades: List<BtTrade>, exposedBars: Int = 0): BtStats {
        val growth = equity.last() / equity.first()
        val cagr = (growth.pow(BARS_A_YEAR / returns.size.coerceAtLeast(1)) - 1) * 100
        val (dd, longest) = drawdown(equity)
        val mean = returns.average()
        val sd = sqrt(returns.sumOf { (it - mean) * (it - mean) } / returns.size)
        val down = sqrt(returns.sumOf { if (it < 0) it * it else 0.0 } / returns.size)
        val nets = trades.filterNot { it.open }.map { it.netPercent }
        val won = nets.filter { it > 0 }.sum()
        val lost = -nets.filter { it <= 0 }.sum()
        return BtStats(
            totalPercent = (growth - 1) * 100,
            cagrPercent = cagr,
            drawdownPercent = dd,
            longestDrawdownBars = longest,
            volatilityPercent = sd * sqrt(BARS_A_YEAR) * 100,
            sharpe = if (sd > 1e-12) mean / sd * sqrt(BARS_A_YEAR) else null,
            sortino = if (down > 1e-12) mean / down * sqrt(BARS_A_YEAR) else null,
            calmar = if (dd < 0) cagr / -dd else null,
            trades = nets.size,
            winPercent = if (nets.isEmpty()) null else nets.count { it > 0 } * 100.0 / nets.size,
            profitFactor = if (lost > 0) won / lost else null,
            expectancyPercent = if (nets.isEmpty()) null else nets.average(),
            exposurePercent = exposedBars * 100.0 / returns.size.coerceAtLeast(1),
        )
    }
}

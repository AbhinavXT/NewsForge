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
    /** Per cent of the account lost if a trade's first stop is hit; null puts everything into each trade. Needs a stop. */
    val riskPercent: Double? = null,
    /** Whether the market allows holding on the bar at a time; false sells and stays out. */
    val allowed: ((Long) -> Boolean)? = null,
    /** Buys and sells at the open after the signal; false takes the close that gave it, which is gone by then. */
    val nextOpen: Boolean = false,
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
    /** The result in units of the first stop's distance; null without a stop. */
    val r: Double? = null,
    /** The part of the account it was bought with. */
    val share: Double = 1.0,
) {
    /** What it did to the whole account. */
    val accountPercent: Double get() = netPercent * share
}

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
    /** Average closed trade in R. */
    val expectancyR: Double? = null,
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
 * so nothing is bought with knowledge of the day it is bought on. With [Exits.nextOpen] the
 * trade itself waits for that next bar's open.
 */
object Backtester {

    const val BARS_A_YEAR = 252.0
    private const val TRAIL_PERIOD = 22

    fun run(bars: List<Candle>, strategy: Strategy, params: List<Double> = strategy.defaults, exits: Exits = Exits()): BtResult? =
        if (bars.size < 30 || strategy.problem(params) != null) null else simulate(bars, strategy.positions(bars, params), exits)

    fun simulate(bars: List<Candle>, signal: BooleanArray, exits: Exits = Exits()): BtResult {
        val want = exits.allowed?.let { ok -> BooleanArray(bars.size) { signal[it] && ok(bars[it].openTimeMillis) } } ?: signal
        val cost = exits.costBps / 10_000
        val atr = exits.trailAtr?.let { Series.rma(StudyContext(bars, intraday = false).trueRange(), TRAIL_PERIOD) }
        val equity = ArrayList<Double>(bars.size).apply { add(1.0) }
        val returns = ArrayList<Double>(bars.size)
        val trades = ArrayList<BtTrade>()
        var worth = 1.0
        /** The part of [worth] in shares; the rest is cash and earns nothing. */
        var invested = 0.0
        var risk: Double? = null
        var share = 1.0
        var entryAt = -1
        var entry = 0.0
        /** A buy at the open holds its entry bar too, which a buy at the close does not. */
        val entryBar = if (exits.nextOpen) 1 else 0
        fun openOf(c: Candle) = c.open.takeIf { it > 0 } ?: c.close
        var stop: Double? = null
        var target: Double? = null
        var high = 0.0
        var exposed = 0
        // After a stop or target, wait for the rule to say "out" before it may buy again.
        var blocked = false

        fun trail(i: Int): Double? = atr?.get(i)?.takeIf { !it.isNaN() }?.let { high - exits.trailAtr * it }
        fun close(price: Double, i: Int, reason: String, open: Boolean = false, atOpen: Boolean = false) {
            val net = (price / entry * (1 - cost).pow(2) - 1) * 100
            trades += BtTrade(bars[entryAt].openTimeMillis, entry, bars[i].openTimeMillis, price, i - entryAt + if (atOpen) 0 else entryBar, net, reason, entryAt, open, risk?.let { net / it }, share)
            entryAt = -1
        }

        for (i in 0 until bars.size - 1) {
            val before = worth
            val next = bars[i + 1]
            /** The price [invested] was last marked at. */
            var mark = bars[i].close
            if (blocked && !want[i]) blocked = false
            if (entryAt >= 0 && !want[i]) {
                if (exits.nextOpen) {
                    val moved = invested * (openOf(next) / mark)
                    worth += moved - invested
                    invested = moved
                    close(openOf(next), i + 1, "signal", atOpen = true)
                } else {
                    close(mark, i, "signal")
                }
                worth -= invested * cost
                invested = 0.0
            }
            if (entryAt < 0 && want[i] && !blocked) {
                val price = if (exits.nextOpen) openOf(next) else mark
                high = if (exits.nextOpen) price else bars[i].high
                stop = listOfNotNull(exits.stopPercent?.let { price * (1 - it / 100) }, trail(i)).maxOrNull()
                risk = stop?.let { (1 - it / price) * 100 }?.takeIf { it > 0 }
                // Sized by risk, a trade with no stop yet has no size, so it waits. Never more than the account: no borrowing.
                share = if (exits.riskPercent == null) 1.0 else risk?.let { minOf(1.0, exits.riskPercent / it) } ?: 0.0
                if (share > 0) {
                    entryAt = i + entryBar
                    entry = price
                    mark = price
                    target = exits.targetPercent?.let { price * (1 + it / 100) }
                    invested = worth * share * (1 - cost)
                    worth -= worth * share * cost
                }
            }
            if (entryAt >= 0) {
                exposed++
                val s = stop
                val t = target
                // A gap through the level fills at the open; inside the bar the stop is assumed to come first.
                val out = when {
                    s != null && next.open <= s -> next.open to "stop (gap)"
                    t != null && next.open >= t -> next.open to "target (gap)"
                    s != null && next.low <= s -> s to "stop"
                    t != null && next.high >= t -> t to "target"
                    exits.maxBars != null && i + 1 - entryAt + entryBar >= exits.maxBars -> next.close to "time"
                    else -> null
                }
                val moved = invested * ((out?.first ?: next.close) / mark)
                worth += moved - invested
                invested = moved
                if (out != null) {
                    close(out.first, i + 1, out.second)
                    worth -= invested * cost
                    invested = 0.0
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
            expectancyR = trades.filterNot { it.open }.mapNotNull { it.r }.ifEmpty { null }?.average(),
        )
    }
}

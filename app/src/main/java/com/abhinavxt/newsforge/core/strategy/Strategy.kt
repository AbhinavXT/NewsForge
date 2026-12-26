package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.Series
import com.abhinavxt.newsforge.core.ta.StudyContext
import kotlin.math.abs

data class Param(val name: String, val default: Double, val whole: Boolean = true)

/**
 * The seventeen trading rules the backtester knows. Each turns bars into "want to own it" or
 * "want to be out", decided at that bar's close. Names are stored; do not rename.
 */
enum class Strategy(val label: String, val blurb: String, val params: List<Param>, private val rule: (StudyContext, List<Double>) -> BooleanArray) {
    SMA_CROSS("SMA cross", "Own it while the fast average is above the slow one", ints("Fast" to 20, "Slow" to 50), { c, p ->
        above(Series.sma(c.close, p[0].toInt()), Series.sma(c.close, p[1].toInt()))
    }),
    EMA_CROSS("EMA cross", "The same with averages that react faster", ints("Fast" to 12, "Slow" to 26), { c, p ->
        above(Series.ema(c.close, p[0].toInt()), Series.ema(c.close, p[1].toInt()))
    }),
    PRICE_SMA("Price above average", "Own it while it trades above its average", ints("Length" to 50), { c, p -> above(c.close, Series.sma(c.close, p[0].toInt())) }),
    MOMENTUM("Momentum", "Own it while it is up over the look-back", ints("Look-back" to 126), { c, p ->
        val r = Series.roc(c.close, p[0].toInt())
        BooleanArray(c.size) { r[it] > 0 }
    }),
    RSI_REVERT("RSI dip", "Buy oversold, sell when it recovers", ints("Length" to 14, "Buy below" to 30, "Sell above" to 55), { c, p ->
        val r = ChartStudies.rsi(c.close, p[0].toInt())
        latch(c.size, { r[it] < p[1] }, { r[it] > p[2] })
    }),
    MACD_CROSS("MACD cross", "Own it while MACD is above its signal", ints("Fast" to 12, "Slow" to 26, "Signal" to 9), { c, p ->
        val (line, signal) = macd(c, p)
        above(line, signal)
    }),
    MACD_ZERO("MACD above zero", "Own it while MACD is above zero", ints("Fast" to 12, "Slow" to 26), { c, p ->
        val line = Series.map2(Series.ema(c.close, p[0].toInt()), Series.ema(c.close, p[1].toInt())) { a, b -> a - b }
        BooleanArray(c.size) { line[it] > 0 }
    }),
    SUPERTREND("Supertrend", "Own it while Supertrend points up", listOf(Param("ATR length", 10.0), Param("Factor", 3.0, whole = false)), { c, p ->
        superTrendUp(c, p)
    }),
    ST_ADX("Supertrend + ADX", "Supertrend up, entered only when the trend is strong", listOf(Param("ATR length", 10.0), Param("Factor", 3.0, whole = false), Param("ADX length", 14.0), Param("ADX at least", 20.0)), { c, p ->
        val up = superTrendUp(c, p)
        val adx = ChartStudies.dmi(c, p[2].toInt(), p[2].toInt()).third
        latch(c.size, { up[it] && adx[it] >= p[3] }, { !up[it] })
    }),
    PULLBACK("Pullback in an uptrend", "A sharp dip while above the long average", ints("Trend average" to 200, "RSI length" to 2, "Buy below" to 10, "Sell above" to 60), { c, p ->
        val trend = Series.sma(c.close, p[0].toInt())
        val r = ChartStudies.rsi(c.close, p[1].toInt())
        latch(c.size, { c.close[it] > trend[it] && r[it] < p[2] }, { r[it] > p[3] || c.close[it] < trend[it] })
    }),
    BOLLINGER_REVERT("Bollinger dip", "Buy below the lower band, sell at the middle", listOf(Param("Length", 20.0), Param("Width", 2.0, whole = false)), { c, p ->
        val (mid, _, lower) = bands(c, p)
        latch(c.size, { c.close[it] < lower[it] }, { c.close[it] > mid[it] })
    }),
    STOCH_REVERT("Stochastic dip", "Buy oversold as it turns up", ints("Length" to 14, "Smoothing" to 3, "Buy below" to 20, "Sell above" to 80), { c, p ->
        val k = ChartStudies.stoch(c.close, c.high, c.low, p[0].toInt())
        val d = Series.sma(k, p[1].toInt())
        latch(c.size, { k[it] < p[2] && k[it] > d[it] }, { k[it] > p[3] })
    }),
    CCI_REVERT("CCI dip", "Buy a stretched fall, sell a stretched rise", ints("Length" to 20, "Buy below" to -100, "Sell above" to 100), { c, p ->
        val cci = ChartStudies.cci(c, p[0].toInt())
        latch(c.size, { cci[it] < p[1] }, { cci[it] > p[2] })
    }),
    DONCHIAN("Channel breakout", "Buy a new high, sell a new low", ints("Entry high" to 20, "Exit low" to 10), { c, p ->
        val high = Series.shift(Series.highest(c.high, p[0].toInt()), 1)
        val low = Series.shift(Series.lowest(c.low, p[1].toInt()), 1)
        latch(c.size, { c.close[it] > high[it] }, { c.close[it] < low[it] })
    }),
    KELTNER("Keltner breakout", "Buy above the channel, sell under its middle", listOf(Param("Length", 20.0), Param("Width", 2.0, whole = false), Param("ATR length", 10.0)), { c, p ->
        val mid = Series.ema(c.close, p[0].toInt())
        val atr = Series.rma(c.trueRange(), p[2].toInt())
        latch(c.size, { c.close[it] > mid[it] + p[1] * atr[it] }, { c.close[it] < mid[it] })
    }),
    SQUEEZE("Squeeze breakout", "Buy the break out of an unusually quiet spell", listOf(Param("Length", 20.0), Param("Width", 2.0, whole = false), Param("Quiet look-back", 100.0)), { c, p ->
        val (mid, upper, lower) = bands(c, p)
        val width = DoubleArray(c.size) { Series.safeDiv(upper[it] - lower[it], mid[it]) }
        val back = p[2].toInt()
        var armed = 0
        var held = false
        BooleanArray(c.size) { i ->
            val seen = if (i + 1 < back) null else (i - back + 1..i).map { width[it] }.takeIf { w -> w.none(Double::isNaN) }
            if (seen != null && seen.count { it < width[i] } < back * 0.25) armed = 5 else if (armed > 0) armed--
            if (held && c.close[i] < mid[i]) held = false else if (!held && armed > 0 && c.close[i] > upper[i]) held = true
            held
        }
    }),
    VOLUME_BREAKOUT("Volume breakout", "A new high on heavy volume", listOf(Param("Entry high", 20.0), Param("Exit low", 10.0), Param("Volume times", 1.5, whole = false), Param("Volume average", 20.0)), { c, p ->
        val high = Series.shift(Series.highest(c.high, p[0].toInt()), 1)
        val low = Series.shift(Series.lowest(c.low, p[1].toInt()), 1)
        val volume = Series.shift(Series.sma(c.volume, p[3].toInt()), 1)
        latch(c.size, { c.close[it] > high[it] && c.volume[it] > p[2] * volume[it] }, { c.close[it] < low[it] })
    }),
    ;

    val defaults: List<Double> get() = params.map { it.default }

    fun positions(bars: List<Candle>, values: List<Double> = defaults): BooleanArray = rule(StudyContext(bars, intraday = false), values)

    /** Why [values] cannot be run, or null. Lengths must be positive and a fast one shorter than its slow one. */
    fun problem(values: List<Double>): String? {
        params.zip(values).firstOrNull { (p, v) -> !v.isFinite() || (!p.name.contains("below") && !p.name.contains("above") && v <= 0) || p.whole && abs(v) > 500 }?.let { return "${it.first.name} is out of range" }
        if (params.first().name == "Fast" && values[0] >= values[1]) return "Fast must be shorter than slow"
        return null
    }

    fun title(values: List<Double>): String = "$label (${values.joinToString(", ") { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }})"
}

private fun ints(vararg p: Pair<String, Int>) = p.map { Param(it.first, it.second.toDouble()) }

/** NaN compares false both ways, so the warm-up bars read as "out". */
private fun above(a: DoubleArray, b: DoubleArray) = BooleanArray(a.size) { a[it] > b[it] }

/** In from the bar [enter] is true until the bar [exit] is. */
private inline fun latch(n: Int, enter: (Int) -> Boolean, exit: (Int) -> Boolean): BooleanArray {
    var held = false
    return BooleanArray(n) { i ->
        held = if (held) !exit(i) else enter(i)
        held
    }
}

private fun macd(c: StudyContext, p: List<Double>): Pair<DoubleArray, DoubleArray> {
    val line = Series.map2(Series.ema(c.close, p[0].toInt()), Series.ema(c.close, p[1].toInt())) { a, b -> a - b }
    return line to Series.ema(line, p[2].toInt())
}

private fun superTrendUp(c: StudyContext, p: List<Double>): BooleanArray {
    val (line, dir) = ChartStudies.superTrend(c, p[0].toInt(), p[1])
    return BooleanArray(c.size) { !line[it].isNaN() && dir[it] == 1 }
}

private fun bands(c: StudyContext, p: List<Double>): Triple<DoubleArray, DoubleArray, DoubleArray> {
    val mid = Series.sma(c.close, p[0].toInt())
    val sd = Series.stdev(c.close, p[0].toInt())
    return Triple(mid, Series.map2(mid, sd) { m, s -> m + p[1] * s }, Series.map2(mid, sd) { m, s -> m - p[1] * s })
}

/**
 * Two typed formulas as a strategy: in when [buy] turns true, out when [sell] does. With no
 * [sell] it is held for as long as [buy] holds.
 */
object FormulaStrategy {
    fun problem(query: Formula.Query): String? = when {
        query.facts.isNotEmpty() -> "Company facts are today's, so testing them on old prices would be cheating"
        query.readsPage -> "Company figures are today's, so testing them on old prices would be cheating"
        query.uses(Formula.Series.DELIVERY) -> "Only about a month of delivery files is held, too little to test on old prices"
        query.uses(Formula.Series.BETA) -> "Beta needs the Nifty's prices, which the tester does not read"
        query.sort != null || query.top != null -> "Sorting and “top” rank a list; a test looks at one stock"
        else -> null
    }

    fun positions(bars: List<Candle>, buy: Formula.Query, sell: Formula.Query?): BooleanArray {
        val input = ScanInput(bars)
        fun holds(q: Formula.Query, first: Int, i: Int) = i >= first && Formula.holds(q, input, i)
        val buyFrom = Formula.minBars(buy.root) - 1
        if (sell == null) return BooleanArray(bars.size) { holds(buy, buyFrom, it) }
        val sellFrom = Formula.minBars(sell.root) - 1
        return latch(bars.size, { holds(buy, buyFrom, it) }, { holds(sell, sellFrom, it) })
    }
}

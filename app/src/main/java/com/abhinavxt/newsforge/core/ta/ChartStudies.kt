package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Series.ema
import com.abhinavxt.newsforge.core.ta.Series.highest
import com.abhinavxt.newsforge.core.ta.Series.lowest
import com.abhinavxt.newsforge.core.ta.Series.map
import com.abhinavxt.newsforge.core.ta.Series.map2
import com.abhinavxt.newsforge.core.ta.Series.nan
import com.abhinavxt.newsforge.core.ta.Series.rma
import com.abhinavxt.newsforge.core.ta.Series.sma
import com.abhinavxt.newsforge.core.ta.Series.stdev
import com.abhinavxt.newsforge.core.ta.Series.wma
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Where a study is drawn. */
enum class Placement {
    /** On the price pane, in price units. */
    OVERLAY,

    /** As bars along the foot of the price pane, on their own scale (volume). */
    PRICE_FOOT,

    /** In a pane of its own under the price. */
    PANE,
}

enum class SeriesStyle { LINE, HISTOGRAM, DOTS, STEP, CONNECT_GAPS }

enum class ValueFormat { PRICE, NUMBER, VOLUME, PERCENT }

/**
 * Colour roles, mapped to the theme by the chart. Indices 0 to 7 are the series palette;
 * the rest carry meaning.
 */
object Tone {
    const val UP = 100
    const val DOWN = 101
    const val UP_FADED = 102
    const val DOWN_FADED = 103
    const val NEUTRAL = 104
}

data class StudySeries(
    val label: String,
    val values: List<Double?>,
    val style: SeriesStyle = SeriesStyle.LINE,
    val tone: Int = 0,
    /** Per-bar tone, overriding [tone] (histogram colours, trend colours). */
    val tones: IntArray? = null,
    /** Bars to shift right: Ichimoku's leading spans are drawn into the future. */
    val offset: Int = 0,
    val width: Float = 1.5f,
    /** Kept out of the legend and the axis tags. */
    val quiet: Boolean = false,
) {
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}

/** A shaded area between two series of the same study, coloured by which is on top. */
data class StudyFill(val upper: Int, val lower: Int, val toneAbove: Int, val toneBelow: Int = toneAbove)

data class StudyLevel(val value: Double, val dashed: Boolean = true)

data class StudyResult(
    val series: List<StudySeries>,
    val fills: List<StudyFill> = emptyList(),
    val levels: List<StudyLevel> = emptyList(),
    /** Shade between two levels, as RSI's 30–70. */
    val band: Pair<Double, Double>? = null,
    /** A fixed scale for bounded oscillators; null scales to what is visible. */
    val bounds: Pair<Double, Double>? = null,
    val format: ValueFormat = ValueFormat.NUMBER,
)

data class StudyInput(
    val name: String,
    val default: Double,
    val min: Double,
    val max: Double,
    val step: Double = 1.0,
) {
    val integer: Boolean get() = step >= 1.0 && step == Math.floor(step)
}

/** What a study sees: the bars, and what the chart knows besides. */
data class StudyContext(
    val candles: List<Candle>,
    val intraday: Boolean,
    val yearHigh: Double? = null,
    val yearLow: Double? = null,
    val zone: ZoneId = ZoneId.of("Asia/Kolkata"),
) {
    val open = DoubleArray(candles.size) { candles[it].open }
    val high = DoubleArray(candles.size) { candles[it].high }
    val low = DoubleArray(candles.size) { candles[it].low }
    val close = DoubleArray(candles.size) { candles[it].close }
    val volume = DoubleArray(candles.size) { candles[it].volume }
    val size: Int get() = candles.size
    val hl2: DoubleArray get() = map2(high, low) { h, l -> (h + l) / 2 }
    val hlc3: DoubleArray get() = DoubleArray(size) { (high[it] + low[it] + close[it]) / 3 }

    fun trueRange(): DoubleArray = DoubleArray(size) { i ->
        if (i == 0) high[i] - low[i] else maxOf(high[i] - low[i], abs(high[i] - close[i - 1]), abs(low[i] - close[i - 1]))
    }

    /** A key that changes when a new session (intraday) or month (daily) begins. */
    fun periodKey(i: Int): Int {
        val d = Instant.ofEpochMilli(candles[i].openTimeMillis).atZone(zone).toLocalDate()
        return if (intraday) d.year * 400 + d.dayOfYear else d.year * 12 + d.monthValue
    }
}

/** One study the chart can draw. */
class StudyDef(
    val id: String,
    val name: String,
    /** How the legend names it, before the inputs: "EMA" for "EMA 20". */
    val short: String,
    val placement: Placement,
    val inputs: List<StudyInput> = emptyList(),
    val about: String,
    private val calc: (StudyContext, DoubleArray) -> StudyResult,
) {
    fun defaults(): List<Double> = inputs.map { it.default }

    fun compute(ctx: StudyContext, params: List<Double>): StudyResult {
        val p = DoubleArray(inputs.size) { i ->
            (params.getOrNull(i) ?: inputs[i].default).coerceIn(inputs[i].min, inputs[i].max)
        }
        return calc(ctx, p)
    }

    fun title(params: List<Double>): String {
        // An input at zero that may be zero means "off" (Volume's MA) and is not shown.
        val shown = inputs.indices.mapNotNull { i ->
            val v = params.getOrNull(i) ?: inputs[i].default
            if (v == 0.0 && inputs[i].min == 0.0) null
            else if (inputs[i].integer) v.toLong().toString() else trim(v)
        }
        return (listOf(short) + shown).joinToString(" ")
    }

    private fun trim(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
}

/** A study on the chart: which one, with which inputs. [key] tells two EMAs apart. */
data class StudyInstance(val key: Long, val id: String, val params: List<Double>) {
    companion object {
        /** `id:p,p;id:p` — compact enough for a preference string. */
        fun encode(list: List<StudyInstance>): String =
            list.joinToString(";") { s -> s.id + ":" + s.params.joinToString(",") { trim(it) } }

        fun decode(text: String?): List<StudyInstance>? {
            if (text.isNullOrBlank()) return null
            return text.split(';').mapIndexedNotNull { i, part ->
                val id = part.substringBefore(':')
                val def = ChartStudies.byId(id) ?: return@mapIndexedNotNull null
                val params = part.substringAfter(':', "").split(',').mapNotNull { it.toDoubleOrNull() }
                StudyInstance(i + 1L, id, if (params.size == def.inputs.size) params else def.defaults())
            }
        }

        private fun trim(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
    }
}

/**
 * The indicator catalogue, named as TradingView names them so a reader can find the one
 * they know. Each is the textbook formula with TradingView's default inputs; the warm-up
 * bars are left undefined rather than guessed.
 */
object ChartStudies {

    private fun len(name: String = "Length", d: Double, min: Double = 1.0, max: Double = 500.0) = StudyInput(name, d, min, max)
    private fun mult(name: String, d: Double, min: Double = 0.1, max: Double = 50.0, step: Double = 0.1) = StudyInput(name, d, min, max, step)

    private fun line(label: String, x: DoubleArray, tone: Int = 0, width: Float = 1.5f, style: SeriesStyle = SeriesStyle.LINE, offset: Int = 0) =
        StudySeries(label, Series.toList(x), style, tone, offset = offset, width = width)

    private fun overlay(vararg s: StudySeries, fills: List<StudyFill> = emptyList()) =
        StudyResult(s.toList(), fills, format = ValueFormat.PRICE)

    private fun oscillator(
        vararg s: StudySeries,
        levels: List<Double> = emptyList(),
        band: Pair<Double, Double>? = null,
        bounds: Pair<Double, Double>? = null,
        format: ValueFormat = ValueFormat.NUMBER,
        zero: Boolean = false,
    ) = StudyResult(
        s.toList(),
        levels = levels.map { StudyLevel(it) } + if (zero) listOf(StudyLevel(0.0, dashed = false)) else emptyList(),
        band = band,
        bounds = bounds,
        format = format,
    )

    private fun hist(label: String, x: DoubleArray, faded: Boolean = false): StudySeries {
        val tones = IntArray(x.size) { i ->
            val v = x[i]
            val prev = if (i > 0) x[i - 1] else Double.NaN
            when {
                !faded -> if (v >= 0) Tone.UP else Tone.DOWN
                v >= 0 -> if (prev.isNaN() || v >= prev) Tone.UP else Tone.UP_FADED
                else -> if (prev.isNaN() || v <= prev) Tone.DOWN else Tone.DOWN_FADED
            }
        }
        return StudySeries(label, Series.toList(x), SeriesStyle.HISTOGRAM, tones = tones)
    }

    // ---- moving averages ----------------------------------------------------------------

    internal fun hma(x: DoubleArray, n: Int): DoubleArray {
        val half = wma(x, max(1, n / 2))
        val full = wma(x, n)
        return wma(map2(half, full) { a, b -> 2 * a - b }, max(1, sqrt(n.toDouble()).toInt()))
    }

    internal fun vwma(ctx: StudyContext, n: Int): DoubleArray {
        val pv = Series.sum(map2(ctx.close, ctx.volume) { c, v -> c * v }, n)
        val v = Series.sum(ctx.volume, n)
        return map2(pv, v, Series::safeDiv)
    }

    internal fun dema(x: DoubleArray, n: Int): DoubleArray {
        val e1 = ema(x, n)
        val e2 = ema(e1, n)
        return map2(e1, e2) { a, b -> 2 * a - b }
    }

    internal fun tema(x: DoubleArray, n: Int): DoubleArray {
        val e1 = ema(x, n)
        val e2 = ema(e1, n)
        val e3 = ema(e2, n)
        return DoubleArray(x.size) { 3 * e1[it] - 3 * e2[it] + e3[it] }
    }

    internal fun alma(x: DoubleArray, n: Int, offset: Double, sigma: Double): DoubleArray {
        val out = nan(x.size)
        val m = offset * (n - 1)
        val s = n / sigma
        val w = DoubleArray(n) { exp(-((it - m) * (it - m)) / (2 * s * s)) }
        val norm = w.sum()
        for (i in n - 1 until x.size) {
            var sum = 0.0
            for (k in 0 until n) sum += x[i - n + 1 + k] * w[k]
            out[i] = sum / norm
        }
        return out
    }

    internal fun mcginley(x: DoubleArray, n: Int): DoubleArray {
        val out = nan(x.size)
        val seed = ema(x, n)
        for (i in x.indices) {
            val prev = if (i > 0) out[i - 1] else Double.NaN
            out[i] = if (prev.isNaN()) seed[i] else prev + (x[i] - prev) / (n * Math.pow(x[i] / prev, 4.0))
        }
        return out
    }

    internal fun kama(x: DoubleArray, n: Int, fast: Int, slow: Int): DoubleArray {
        val out = nan(x.size)
        val fastSc = 2.0 / (fast + 1)
        val slowSc = 2.0 / (slow + 1)
        for (i in n until x.size) {
            val direction = abs(x[i] - x[i - n])
            var volatility = 0.0
            for (j in i - n + 1..i) volatility += abs(x[j] - x[j - 1])
            val er = if (volatility == 0.0) 0.0 else direction / volatility
            val sc = (er * (fastSc - slowSc) + slowSc).let { it * it }
            val prev = if (out[i - 1].isNaN()) x[i - 1] else out[i - 1]
            out[i] = prev + sc * (x[i] - prev)
        }
        return out
    }

    // ---- shared studies -----------------------------------------------------------------

    internal fun rsi(x: DoubleArray, n: Int): DoubleArray {
        val ch = Series.change(x)
        val up = rma(map(ch) { if (it.isNaN()) Double.NaN else max(it, 0.0) }, n)
        val down = rma(map(ch) { if (it.isNaN()) Double.NaN else max(-it, 0.0) }, n)
        return map2(up, down) { u, d ->
            when {
                u.isNaN() || d.isNaN() -> Double.NaN
                d == 0.0 -> if (u == 0.0) 50.0 else 100.0
                else -> 100 - 100 / (1 + u / d)
            }
        }
    }

    internal fun stoch(src: DoubleArray, hi: DoubleArray, lo: DoubleArray, n: Int): DoubleArray {
        val h = highest(hi, n)
        val l = lowest(lo, n)
        return DoubleArray(src.size) { i -> Series.safeDiv(src[i] - l[i], h[i] - l[i]).let { if (it.isNaN() && h[i] == l[i] && !h[i].isNaN()) 50.0 else it * 100 } }
    }

    internal fun cci(ctx: StudyContext, n: Int): DoubleArray {
        val typical = ctx.hlc3
        val mean = Series.sma(typical, n)
        return DoubleArray(ctx.size) { i ->
            if (mean[i].isNaN()) return@DoubleArray Double.NaN
            val spread = (i - n + 1..i).sumOf { kotlin.math.abs(typical[it] - mean[i]) } / n
            if (spread == 0.0) 0.0 else (typical[i] - mean[i]) / (0.015 * spread)
        }
    }

    /** +DI, −DI and ADX with Wilder's smoothing. */
    internal fun dmi(ctx: StudyContext, diLen: Int, adxLen: Int): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val up = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else ctx.high[i] - ctx.high[i - 1] }
        val down = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else ctx.low[i - 1] - ctx.low[i] }
        val plusDm = DoubleArray(ctx.size) { i -> if (up[i].isNaN()) Double.NaN else if (up[i] > down[i] && up[i] > 0) up[i] else 0.0 }
        val minusDm = DoubleArray(ctx.size) { i -> if (down[i].isNaN()) Double.NaN else if (down[i] > up[i] && down[i] > 0) down[i] else 0.0 }
        val tr = rma(ctx.trueRange().also { it[0] = Double.NaN }, diLen)
        val plus = map2(rma(plusDm, diLen), tr) { a, b -> Series.safeDiv(a, b) * 100 }
        val minus = map2(rma(minusDm, diLen), tr) { a, b -> Series.safeDiv(a, b) * 100 }
        val dx = map2(plus, minus) { p, m -> if (p + m == 0.0) 0.0 else abs(p - m) / (p + m) * 100 }
        return Triple(plus, minus, rma(dx, adxLen))
    }

    internal fun superTrend(ctx: StudyContext, n: Int, factor: Double): Pair<DoubleArray, IntArray> {
        val atr = rma(ctx.trueRange(), n)
        val hl2 = ctx.hl2
        val line = nan(ctx.size)
        val dir = IntArray(ctx.size) { 1 }
        var upper = Double.NaN
        var lower = Double.NaN
        for (i in ctx.indices()) {
            if (atr[i].isNaN()) continue
            val basicUpper = hl2[i] + factor * atr[i]
            val basicLower = hl2[i] - factor * atr[i]
            val prevClose = if (i > 0) ctx.close[i - 1] else ctx.close[i]
            val newLower = if (lower.isNaN() || basicLower > lower || prevClose < lower) basicLower else lower
            val newUpper = if (upper.isNaN() || basicUpper < upper || prevClose > upper) basicUpper else upper
            val prevLine = if (i > 0) line[i - 1] else Double.NaN
            val d = when {
                prevLine.isNaN() -> 1
                prevLine == upper -> if (ctx.close[i] > newUpper) 1 else -1
                else -> if (ctx.close[i] < newLower) -1 else 1
            }
            lower = newLower
            upper = newUpper
            dir[i] = d
            line[i] = if (d == 1) lower else upper
        }
        return line to dir
    }

    private fun StudyContext.indices() = 0 until size

    /** Three ATRs under the highest price of the last [n] bars, never lowered until a close falls through it. */
    internal fun trailingStop(ctx: StudyContext, n: Int): DoubleArray {
        val high = Series.highest(ctx.high, n)
        val atr = rma(ctx.trueRange(), n)
        val out = nan(ctx.size)
        var stop = Double.NaN
        for (i in ctx.indices()) {
            val raw = high[i] - 3 * atr[i]
            if (raw.isNaN()) continue
            stop = if (!stop.isNaN() && ctx.close[i - 1] > stop) maxOf(stop, raw) else raw
            out[i] = stop
        }
        return out
    }

    internal fun psar(ctx: StudyContext, start: Double, inc: Double, maxAf: Double): Pair<DoubleArray, IntArray> {
        val out = nan(ctx.size)
        val dir = IntArray(ctx.size) { 1 }
        if (ctx.size < 2) return out to dir
        var long = ctx.close[1] >= ctx.close[0]
        var af = start
        var ep = if (long) ctx.high[0] else ctx.low[0]
        var sar = if (long) ctx.low[0] else ctx.high[0]
        for (i in 1 until ctx.size) {
            sar += af * (ep - sar)
            if (long) {
                sar = min(sar, min(ctx.low[i - 1], if (i > 1) ctx.low[i - 2] else ctx.low[i - 1]))
                if (ctx.low[i] < sar) {
                    long = false; sar = ep; ep = ctx.low[i]; af = start
                } else if (ctx.high[i] > ep) {
                    ep = ctx.high[i]; af = min(af + inc, maxAf)
                }
            } else {
                sar = max(sar, max(ctx.high[i - 1], if (i > 1) ctx.high[i - 2] else ctx.high[i - 1]))
                if (ctx.high[i] > sar) {
                    long = true; sar = ep; ep = ctx.high[i]; af = start
                } else if (ctx.low[i] < ep) {
                    ep = ctx.low[i]; af = min(af + inc, maxAf)
                }
            }
            out[i] = sar
            dir[i] = if (long) 1 else -1
        }
        return out to dir
    }

    private fun trendSplit(label: String, line: DoubleArray, dir: IntArray, style: SeriesStyle = SeriesStyle.LINE, width: Float = 2f): Array<StudySeries> {
        // Two series so each colour draws its own unbroken runs; the turn bar is in both
        // so the line does not gap where the trend flips.
        val up = DoubleArray(line.size) { i -> if (dir[i] == 1) line[i] else Double.NaN }
        val down = DoubleArray(line.size) { i -> if (dir[i] == -1) line[i] else Double.NaN }
        return arrayOf(
            line("$label up", up, Tone.UP, width, style),
            line("$label down", down, Tone.DOWN, width, style),
        )
    }

    private fun volumeResult(ctx: StudyContext, maLen: Int): StudyResult {
        val tones = IntArray(ctx.size) { i -> if (ctx.close[i] >= ctx.open[i]) Tone.UP_FADED else Tone.DOWN_FADED }
        val bars = StudySeries("Volume", Series.toList(ctx.volume), SeriesStyle.HISTOGRAM, tones = tones)
        val ma = if (maLen > 0) listOf(line("Vol MA", sma(ctx.volume, maLen), 4, 1f)) else emptyList()
        return StudyResult(listOf(bars) + ma, format = ValueFormat.VOLUME)
    }

    // ---- the catalogue ------------------------------------------------------------------

    val all: List<StudyDef> = listOf(
        StudyDef("hl52", "52 Week High/Low", "52W H/L", Placement.OVERLAY,
            about = "The 52-week high and low as lines across the chart.") { ctx, _ ->
            val hi = ctx.yearHigh ?: ctx.high.maxOrNull()
            val lo = ctx.yearLow ?: ctx.low.minOrNull()
            overlay(
                line("52W high", DoubleArray(ctx.size) { hi ?: Double.NaN }, Tone.UP, 1f),
                line("52W low", DoubleArray(ctx.size) { lo ?: Double.NaN }, Tone.DOWN, 1f),
            )
        },
        StudyDef("accel", "Accelerator Oscillator", "AC", Placement.PANE,
            about = "Awesome Oscillator less its 5-bar average: whether momentum is speeding up.") { ctx, _ ->
            val ao = map2(sma(ctx.hl2, 5), sma(ctx.hl2, 34)) { a, b -> a - b }
            oscillator(hist("AC", map2(ao, sma(ao, 5)) { a, b -> a - b }, faded = true), zero = true)
        },
        StudyDef("ad", "Accumulation/Distribution", "A/D", Placement.PANE,
            about = "Running total of volume weighted by where each bar closed in its range.") { ctx, _ ->
            val mfv = DoubleArray(ctx.size) { i ->
                val r = ctx.high[i] - ctx.low[i]
                if (r == 0.0) 0.0 else ((ctx.close[i] - ctx.low[i]) - (ctx.high[i] - ctx.close[i])) / r * ctx.volume[i]
            }
            oscillator(line("A/D", Series.cum(mfv)), format = ValueFormat.VOLUME)
        },
        StudyDef("alma", "Arnaud Legoux Moving Average", "ALMA", Placement.OVERLAY,
            listOf(len(d = 9.0), mult("Offset", 0.85, 0.0, 1.0, 0.05), mult("Sigma", 6.0, 0.5, 20.0, 0.5)),
            "A Gaussian-weighted average: smooth, with little lag.") { ctx, p ->
            overlay(line("ALMA", alma(ctx.close, p[0].toInt(), p[1], p[2]), 1))
        },
        StudyDef("aroon", "Aroon", "Aroon", Placement.PANE, listOf(len(d = 14.0)),
            "Bars since the highest high and lowest low, as 0–100.") { ctx, p ->
            val n = p[0].toInt()
            val up = map(Series.barsSinceExtreme(ctx.high, n, true)) { 100.0 * (n - it) / n }
            val down = map(Series.barsSinceExtreme(ctx.low, n, false)) { 100.0 * (n - it) / n }
            oscillator(line("Up", up, Tone.UP), line("Down", down, Tone.DOWN), bounds = 0.0 to 100.0)
        },
        StudyDef("adx", "Average Directional Index", "ADX", Placement.PANE,
            listOf(len("ADX smoothing", 14.0), len("DI length", 14.0)),
            "Trend strength, whichever way: above 25 is a trend.") { ctx, p ->
            val (_, _, adx) = dmi(ctx, p[1].toInt(), p[0].toInt())
            oscillator(line("ADX", adx, 3), levels = listOf(25.0))
        },
        StudyDef("avgprice", "Average Price", "OHLC4", Placement.OVERLAY,
            about = "Mean of open, high, low and close.") { ctx, _ ->
            overlay(line("OHLC4", DoubleArray(ctx.size) { (ctx.open[it] + ctx.high[it] + ctx.low[it] + ctx.close[it]) / 4 }, 5, 1f))
        },
        StudyDef("atr", "Average True Range", "ATR", Placement.PANE, listOf(len(d = 14.0)),
            "Typical bar range, gaps included: size stops with it.") { ctx, p ->
            oscillator(line("ATR", rma(ctx.trueRange(), p[0].toInt()), 2), format = ValueFormat.PRICE)
        },
        StudyDef("ao", "Awesome Oscillator", "AO", Placement.PANE,
            about = "5-bar against 34-bar average of the midpoint.") { ctx, _ ->
            oscillator(hist("AO", map2(sma(ctx.hl2, 5), sma(ctx.hl2, 34)) { a, b -> a - b }, faded = true), zero = true)
        },
        StudyDef("bop", "Balance of Power", "BOP", Placement.PANE, listOf(len("Smoothing", 14.0)),
            "Where the close sits against the open, per unit of range.") { ctx, p ->
            val raw = DoubleArray(ctx.size) { i -> val r = ctx.high[i] - ctx.low[i]; if (r == 0.0) 0.0 else (ctx.close[i] - ctx.open[i]) / r }
            oscillator(line("BOP", sma(raw, p[0].toInt()), 2), zero = true)
        },
        StudyDef("bb", "Bollinger Bands", "BB", Placement.OVERLAY,
            listOf(len(d = 20.0), mult("StdDev", 2.0)), "A 20-bar average with two standard deviations either side.") { ctx, p ->
            val n = p[0].toInt()
            val mid = sma(ctx.close, n)
            val sd = stdev(ctx.close, n)
            val up = map2(mid, sd) { m, s -> m + p[1] * s }
            val lo = map2(mid, sd) { m, s -> m - p[1] * s }
            overlay(line("Basis", mid, 1, 1f), line("Upper", up, 0, 1f), line("Lower", lo, 0, 1f), fills = listOf(StudyFill(1, 2, 0)))
        },
        StudyDef("bbpb", "Bollinger Bands %B", "%B", Placement.PANE,
            listOf(len(d = 20.0), mult("StdDev", 2.0)), "Where the close sits between the bands: 1 at the top, 0 at the bottom.") { ctx, p ->
            val n = p[0].toInt()
            val mid = sma(ctx.close, n)
            val sd = stdev(ctx.close, n)
            val pb = DoubleArray(ctx.size) { i -> Series.safeDiv(ctx.close[i] - (mid[i] - p[1] * sd[i]), 2 * p[1] * sd[i]) }
            oscillator(line("%B", pb, 0), levels = listOf(0.0, 1.0), band = 0.0 to 1.0)
        },
        StudyDef("bbw", "Bollinger Bands Width", "BBW", Placement.PANE,
            listOf(len(d = 20.0), mult("StdDev", 2.0)), "Band width over the basis: low means a squeeze.") { ctx, p ->
            val n = p[0].toInt()
            val mid = sma(ctx.close, n)
            val sd = stdev(ctx.close, n)
            oscillator(line("BBW", map2(sd, mid) { s, m -> Series.safeDiv(2 * p[1] * s, m) }, 0))
        },
        StudyDef("cpr", "Central Pivot Range", "CPR", Placement.OVERLAY,
            about = "The middle of the previous session (intraday) or month (daily). A narrow range often comes before a trending one.") { ctx, _ ->
            val p = nan(ctx.size); val low = nan(ctx.size); val high = nan(ctx.size)
            var start = 0
            var range: Studies.Pivots? = null
            for (i in ctx.indices()) {
                if (i > 0 && ctx.periodKey(i) != ctx.periodKey(i - 1)) {
                    val before = ctx.candles.subList(start, i)
                    range = Studies.pivots(before.last().copy(high = before.maxOf { it.high }, low = before.minOf { it.low }))
                    start = i
                }
                range?.let { p[i] = it.pivot; low[i] = it.cpr.first; high[i] = it.cpr.second }
            }
            overlay(line("P", p, 5, 1f, SeriesStyle.STEP), line("Top", high, 0, 1f, SeriesStyle.STEP), line("Bottom", low, 0, 1f, SeriesStyle.STEP))
        },
        StudyDef("cmf", "Chaikin Money Flow", "CMF", Placement.PANE, listOf(len(d = 20.0)),
            "Volume-weighted close location over 20 bars: buying above zero.") { ctx, p ->
            val n = p[0].toInt()
            val mfv = DoubleArray(ctx.size) { i ->
                val r = ctx.high[i] - ctx.low[i]
                if (r == 0.0) 0.0 else ((ctx.close[i] - ctx.low[i]) - (ctx.high[i] - ctx.close[i])) / r * ctx.volume[i]
            }
            oscillator(line("CMF", map2(Series.sum(mfv, n), Series.sum(ctx.volume, n), Series::safeDiv), 3), zero = true)
        },
        StudyDef("chaikinosc", "Chaikin Oscillator", "ChaikinOsc", Placement.PANE,
            listOf(len("Fast", 3.0), len("Slow", 10.0)), "Momentum of accumulation/distribution.") { ctx, p ->
            val mfv = DoubleArray(ctx.size) { i ->
                val r = ctx.high[i] - ctx.low[i]
                if (r == 0.0) 0.0 else ((ctx.close[i] - ctx.low[i]) - (ctx.high[i] - ctx.close[i])) / r * ctx.volume[i]
            }
            val ad = Series.cum(mfv)
            oscillator(line("Osc", map2(ema(ad, p[0].toInt()), ema(ad, p[1].toInt())) { a, b -> a - b }, 4), zero = true, format = ValueFormat.VOLUME)
        },
        StudyDef("chaikinvol", "Chaikin Volatility", "ChaikinVol", Placement.PANE,
            listOf(len(d = 10.0), len("ROC length", 10.0)), "Rate of change of the smoothed high–low range.") { ctx, p ->
            val e = ema(map2(ctx.high, ctx.low) { h, l -> h - l }, p[0].toInt())
            oscillator(line("CV", Series.roc(e, p[1].toInt()), 2), zero = true)
        },
        StudyDef("cmo", "Chande Momentum Oscillator", "ChandeMO", Placement.PANE, listOf(len(d = 9.0)),
            "Up moves less down moves over their sum, −100 to 100.") { ctx, p ->
            val n = p[0].toInt()
            val ch = Series.change(ctx.close)
            val up = Series.sum(map(ch) { max(it, 0.0) }, n)
            val dn = Series.sum(map(ch) { max(-it, 0.0) }, n)
            oscillator(line("CMO", map2(up, dn) { u, d -> Series.safeDiv(u - d, u + d) * 100 }, 0), levels = listOf(50.0, -50.0), zero = true)
        },
        StudyDef("chop", "Choppiness Index", "CHOP", Placement.PANE, listOf(len(d = 14.0)),
            "High means sideways chop, low means a trend.") { ctx, p ->
            val n = p[0].toInt()
            val atrSum = Series.sum(rma(ctx.trueRange(), 1), n)
            val range = map2(highest(ctx.high, n), lowest(ctx.low, n)) { h, l -> h - l }
            val chop = map2(atrSum, range) { a, r -> Series.safeDiv(a, r).let { 100 * ln(it) / ln(n.toDouble()) } }
            oscillator(line("CHOP", chop, 2), levels = listOf(61.8, 38.2), band = 38.2 to 61.8, bounds = 0.0 to 100.0)
        },
        StudyDef("cci", "Commodity Channel Index", "CCI", Placement.PANE, listOf(len(d = 20.0)),
            "Distance of the typical price from its average, in mean deviations.") { ctx, p ->
            oscillator(line("CCI", cci(ctx, p[0].toInt()), 0), levels = listOf(100.0, -100.0), band = -100.0 to 100.0)
        },
        StudyDef("crsi", "Connors RSI", "CRSI", Placement.PANE,
            listOf(len("RSI length", 3.0), len("Up/down length", 2.0), len("ROC length", 100.0)),
            "Average of a short RSI, the RSI of the streak, and the percentile of today's change.") { ctx, p ->
            val r1 = rsi(ctx.close, p[0].toInt())
            val streak = DoubleArray(ctx.size)
            for (i in 1 until ctx.size) {
                streak[i] = when {
                    ctx.close[i] > ctx.close[i - 1] -> if (streak[i - 1] > 0) streak[i - 1] + 1 else 1.0
                    ctx.close[i] < ctx.close[i - 1] -> if (streak[i - 1] < 0) streak[i - 1] - 1 else -1.0
                    else -> 0.0
                }
            }
            val r2 = rsi(streak, p[1].toInt())
            val roc = Series.roc(ctx.close, 1)
            val n = p[2].toInt()
            val rank = DoubleArray(ctx.size) { i ->
                if (i < n) Double.NaN else (i - n until i).count { roc[it] < roc[i] }.toDouble() / n * 100
            }
            oscillator(line("CRSI", DoubleArray(ctx.size) { (r1[it] + r2[it] + rank[it]) / 3 }, 0), levels = listOf(70.0, 30.0), band = 30.0 to 70.0, bounds = 0.0 to 100.0)
        },
        StudyDef("coppock", "Coppock Curve", "Coppock", Placement.PANE,
            listOf(len("WMA length", 10.0), len("Long ROC", 14.0), len("Short ROC", 11.0)),
            "A slow momentum line for long-term turns.") { ctx, p ->
            val s = map2(Series.roc(ctx.close, p[1].toInt()), Series.roc(ctx.close, p[2].toInt())) { a, b -> a + b }
            oscillator(line("Coppock", wma(s, p[0].toInt()), 0), zero = true)
        },
        StudyDef("dpo", "Detrended Price Oscillator", "DPO", Placement.PANE, listOf(len(d = 21.0)),
            "Price less a displaced average: shows cycles without the trend.") { ctx, p ->
            val n = p[0].toInt()
            val ma = sma(ctx.close, n)
            val back = n / 2 + 1
            oscillator(line("DPO", DoubleArray(ctx.size) { i -> if (i - back >= 0) ctx.close[i] - ma[i - back].let { it } else Double.NaN }, 0), zero = true)
        },
        StudyDef("dmi", "Directional Movement", "DMI", Placement.PANE,
            listOf(len("ADX smoothing", 14.0), len("DI length", 14.0)),
            "+DI against −DI for direction, ADX for strength.") { ctx, p ->
            val (plus, minus, adx) = dmi(ctx, p[1].toInt(), p[0].toInt())
            oscillator(line("+DI", plus, Tone.UP), line("−DI", minus, Tone.DOWN), line("ADX", adx, 3), levels = listOf(25.0))
        },
        StudyDef("donchian", "Donchian Channels", "DC", Placement.OVERLAY, listOf(len(d = 20.0)),
            "Highest high and lowest low of the last 20 bars.") { ctx, p ->
            val n = p[0].toInt()
            val up = highest(ctx.high, n)
            val lo = lowest(ctx.low, n)
            overlay(line("Upper", up, 1, 1f), line("Lower", lo, 1, 1f), line("Basis", map2(up, lo) { a, b -> (a + b) / 2 }, 4, 1f), fills = listOf(StudyFill(0, 1, 1)))
        },
        StudyDef("dema", "Double EMA", "DEMA", Placement.OVERLAY, listOf(len(d = 9.0)),
            "An EMA with its own lag subtracted.") { ctx, p -> overlay(line("DEMA", dema(ctx.close, p[0].toInt()), 4)) },
        StudyDef("eom", "Ease Of Movement", "EOM", Placement.PANE, listOf(len(d = 14.0)),
            "How far price moves per unit of volume.") { ctx, p ->
            val raw = DoubleArray(ctx.size) { i ->
                if (i == 0 || ctx.volume[i] == 0.0) Double.NaN
                else (ctx.hl2[i] - ctx.hl2[i - 1]) * (ctx.high[i] - ctx.low[i]) / ctx.volume[i] * 10_000
            }
            oscillator(line("EOM", sma(raw, p[0].toInt()), 3), zero = true)
        },
        StudyDef("efi", "Elder's Force Index", "EFI", Placement.PANE, listOf(len(d = 13.0)),
            "Price change times volume, smoothed: the push behind a move.") { ctx, p ->
            oscillator(line("EFI", ema(map2(Series.change(ctx.close), ctx.volume) { c, v -> c * v }, p[0].toInt()), 5), zero = true, format = ValueFormat.VOLUME)
        },
        StudyDef("emacross", "EMA Cross", "EMA Cross", Placement.OVERLAY,
            listOf(len("Short", 9.0), len("Long", 26.0)), "Two EMAs; their crossings are the signal.") { ctx, p ->
            overlay(line("Short", ema(ctx.close, p[0].toInt()), 1), line("Long", ema(ctx.close, p[1].toInt()), 2))
        },
        StudyDef("env", "Envelopes", "Env", Placement.OVERLAY,
            listOf(len(d = 20.0), mult("Percent", 2.5, 0.1, 50.0, 0.1)), "A moving average with fixed-percentage bands.") { ctx, p ->
            val mid = sma(ctx.close, p[0].toInt())
            overlay(line("Basis", mid, 1, 1f), line("Upper", map(mid) { it * (1 + p[1] / 100) }, 0, 1f), line("Lower", map(mid) { it * (1 - p[1] / 100) }, 0, 1f), fills = listOf(StudyFill(1, 2, 0)))
        },
        StudyDef("fisher", "Fisher Transform", "Fisher", Placement.PANE, listOf(len(d = 9.0)),
            "Turns prices into a near-normal curve so turns show sharply.") { ctx, p ->
            val n = p[0].toInt()
            val hl2 = ctx.hl2
            val hi = highest(hl2, n)
            val lo = lowest(hl2, n)
            val v = nan(ctx.size)
            val f = nan(ctx.size)
            for (i in ctx.indices()) {
                if (hi[i].isNaN()) continue
                val pv = if (i > 0 && !v[i - 1].isNaN()) v[i - 1] else 0.0
                val r = hi[i] - lo[i]
                val raw = if (r == 0.0) 0.0 else 0.66 * ((hl2[i] - lo[i]) / r - 0.5) + 0.67 * pv
                v[i] = raw.coerceIn(-0.999, 0.999)
                val pf = if (i > 0 && !f[i - 1].isNaN()) f[i - 1] else 0.0
                f[i] = 0.5 * ln((1 + v[i]) / (1 - v[i])) + 0.5 * pf
            }
            oscillator(line("Fisher", f, 0), line("Trigger", Series.shift(f, 1), 1, 1f), levels = listOf(1.5, -1.5), zero = true)
        },
        StudyDef("gmma", "Guppy Multiple Moving Average", "GMMA", Placement.OVERLAY,
            about = "Six short and six long EMAs: traders against investors.") { ctx, _ ->
            val short = listOf(3, 5, 8, 10, 12, 15).map { line("EMA $it", ema(ctx.close, it), 0, 1f).copy(quiet = true) }
            val long = listOf(30, 35, 40, 45, 50, 60).map { line("EMA $it", ema(ctx.close, it), 2, 1f).copy(quiet = true) }
            StudyResult(short + long, format = ValueFormat.PRICE)
        },
        StudyDef("hv", "Historical Volatility", "HV", Placement.PANE, listOf(len(d = 10.0)),
            "Annualised standard deviation of daily log returns, per cent.") { ctx, p ->
            val r = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else ln(ctx.close[i] / ctx.close[i - 1]) }
            val periods = if (ctx.intraday) 252.0 * 75 else 252.0
            oscillator(line("HV", map(stdev(r, p[0].toInt())) { it * sqrt(periods) * 100 }, 2), format = ValueFormat.PERCENT)
        },
        StudyDef("hma", "Hull Moving Average", "HMA", Placement.OVERLAY, listOf(len(d = 9.0)),
            "A fast average built from weighted averages, with little lag.") { ctx, p -> overlay(line("HMA", hma(ctx.close, p[0].toInt()), 3)) },
        StudyDef("ichimoku", "Ichimoku Cloud", "Ichimoku", Placement.OVERLAY,
            listOf(len("Conversion", 9.0), len("Base", 26.0), len("Lagging span 2", 52.0), len("Displacement", 26.0)),
            "Conversion and base lines, with the cloud drawn ahead.") { ctx, p ->
            fun donchian(n: Int) = map2(highest(ctx.high, n), lowest(ctx.low, n)) { h, l -> (h + l) / 2 }
            val conv = donchian(p[0].toInt())
            val base = donchian(p[1].toInt())
            val disp = p[3].toInt() - 1
            val a = map2(conv, base) { x, y -> (x + y) / 2 }
            val b = donchian(p[2].toInt())
            val lag = DoubleArray(ctx.size) { i -> if (i + disp < ctx.size) ctx.close[i + disp] else Double.NaN }
            overlay(
                line("Conversion", conv, 0, 1f),
                line("Base", base, 6, 1f),
                line("Lagging", lag, 3, 1f).copy(quiet = true),
                line("Span A", a, Tone.UP, 1f, offset = disp),
                line("Span B", b, Tone.DOWN, 1f, offset = disp),
                fills = listOf(StudyFill(3, 4, Tone.UP, Tone.DOWN)),
            )
        },
        StudyDef("kama", "Moving Average Adaptive", "KAMA", Placement.OVERLAY,
            listOf(len(d = 10.0), len("Fast", 2.0), len("Slow", 30.0)), "Kaufman's average: fast in trends, slow in chop.") { ctx, p ->
            overlay(line("KAMA", kama(ctx.close, p[0].toInt(), p[1].toInt(), p[2].toInt()), 5))
        },
        StudyDef("kc", "Keltner Channels", "KC", Placement.OVERLAY,
            listOf(len(d = 20.0), mult("Multiplier", 2.0)), "An EMA with ATR bands either side.") { ctx, p ->
            val n = p[0].toInt()
            val mid = ema(ctx.close, n)
            val atr = rma(ctx.trueRange(), 10)
            overlay(line("Basis", mid, 0, 1f), line("Upper", map2(mid, atr) { m, a -> m + p[1] * a }, 0, 1f), line("Lower", map2(mid, atr) { m, a -> m - p[1] * a }, 0, 1f), fills = listOf(StudyFill(1, 2, 0)))
        },
        StudyDef("kst", "Know Sure Thing", "KST", Placement.PANE,
            about = "Four smoothed rates of change, weighted towards the slow ones.") { ctx, _ ->
            fun r(roc: Int, s: Int) = sma(Series.roc(ctx.close, roc), s)
            val a = r(10, 10); val b = r(15, 10); val c = r(20, 10); val d = r(30, 15)
            val kst = DoubleArray(ctx.size) { a[it] + 2 * b[it] + 3 * c[it] + 4 * d[it] }
            oscillator(line("KST", kst, 2), line("Signal", sma(kst, 9), 1, 1f), zero = true)
        },
        StudyDef("lsma", "Least Squares Moving Average", "LSMA", Placement.OVERLAY, listOf(len(d = 25.0)),
            "The end of a straight line fitted to the last 25 closes.") { ctx, p -> overlay(line("LSMA", Series.linreg(ctx.close, p[0].toInt()), 6)) },
        StudyDef("lrslope", "Linear Regression Slope", "LRS", Placement.PANE, listOf(len(d = 14.0)),
            "Slope of the fitted line, rupees a bar.") { ctx, p -> oscillator(line("Slope", Series.linreg(ctx.close, p[0].toInt(), slopeOnly = true), 0), zero = true) },
        StudyDef("macross", "MA Cross", "MA Cross", Placement.OVERLAY,
            listOf(len("Short", 9.0), len("Long", 26.0)), "Two simple averages; their crossings are the signal.") { ctx, p ->
            overlay(line("Short", sma(ctx.close, p[0].toInt()), 1), line("Long", sma(ctx.close, p[1].toInt()), 2))
        },
        StudyDef("macd", "MACD", "MACD", Placement.PANE,
            listOf(len("Fast", 12.0), len("Slow", 26.0), len("Signal", 9.0)), "Fast EMA less slow EMA, with its signal line and histogram.") { ctx, p ->
            val m = map2(ema(ctx.close, p[0].toInt()), ema(ctx.close, p[1].toInt())) { a, b -> a - b }
            val s = ema(m, p[2].toInt())
            oscillator(hist("Histogram", map2(m, s) { a, b -> a - b }, faded = true), line("MACD", m, 0), line("Signal", s, 1), zero = true)
        },
        StudyDef("mass", "Mass Index", "Mass", Placement.PANE, listOf(len(d = 10.0)),
            "Range expansion: above 27 then below 26.5 warns of a reversal.") { ctx, p ->
            val r = map2(ctx.high, ctx.low) { h, l -> h - l }
            val e1 = ema(r, 9)
            val e2 = ema(e1, 9)
            oscillator(line("Mass", Series.sum(map2(e1, e2, Series::safeDiv), p[0].toInt()), 0), levels = listOf(27.0, 26.5))
        },
        StudyDef("mcginley", "McGinley Dynamic", "McGinley", Placement.OVERLAY, listOf(len(d = 14.0)),
            "An average that speeds up in falls and slows in rises.") { ctx, p -> overlay(line("MD", mcginley(ctx.close, p[0].toInt()), 7)) },
        StudyDef("medprice", "Median Price", "HL2", Placement.OVERLAY, about = "Midpoint of each bar's high and low.") { ctx, _ ->
            overlay(line("HL2", ctx.hl2, 5, 1f))
        },
        StudyDef("mom", "Momentum", "Mom", Placement.PANE, listOf(len(d = 10.0)),
            "Close less the close ten bars back.") { ctx, p -> oscillator(line("Mom", Series.change(ctx.close, p[0].toInt()), 0), zero = true) },
        StudyDef("mfi", "Money Flow Index", "MFI", Placement.PANE, listOf(len(d = 14.0)),
            "RSI weighted by traded value: 80 overbought, 20 oversold.") { ctx, p ->
            val n = p[0].toInt()
            val tp = ctx.hlc3
            val pos = DoubleArray(ctx.size) { i -> if (i > 0 && tp[i] > tp[i - 1]) tp[i] * ctx.volume[i] else 0.0 }.also { it[0] = Double.NaN }
            val neg = DoubleArray(ctx.size) { i -> if (i > 0 && tp[i] < tp[i - 1]) tp[i] * ctx.volume[i] else 0.0 }.also { it[0] = Double.NaN }
            val mfi = map2(Series.sum(pos, n), Series.sum(neg, n)) { u, d -> if (u.isNaN() || d.isNaN()) Double.NaN else if (d == 0.0) 100.0 else 100 - 100 / (1 + u / d) }
            oscillator(line("MFI", mfi, 2), levels = listOf(80.0, 20.0), band = 20.0 to 80.0, bounds = 0.0 to 100.0)
        },
        StudyDef("sma", "Moving Average", "MA", Placement.OVERLAY, listOf(len(d = 9.0)),
            "Simple average of the last n closes.") { ctx, p -> overlay(line("MA", sma(ctx.close, p[0].toInt()), 0)) },
        StudyDef("ema", "Moving Average Exponential", "EMA", Placement.OVERLAY, listOf(len(d = 20.0)),
            "Exponential average, weighted to recent closes.") { ctx, p -> overlay(line("EMA", ema(ctx.close, p[0].toInt()), 0)) },
        StudyDef("wma", "Moving Average Weighted", "WMA", Placement.OVERLAY, listOf(len(d = 9.0)),
            "Linearly weighted average.") { ctx, p -> overlay(line("WMA", wma(ctx.close, p[0].toInt()), 4)) },
        StudyDef("netvol", "Net Volume", "Net Vol", Placement.PANE,
            about = "Volume of up bars less volume of down bars.") { ctx, _ ->
            val nv = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else when { ctx.close[i] > ctx.close[i - 1] -> ctx.volume[i]; ctx.close[i] < ctx.close[i - 1] -> -ctx.volume[i]; else -> 0.0 } }
            oscillator(hist("Net Vol", nv), zero = true, format = ValueFormat.VOLUME)
        },
        StudyDef("obv", "On Balance Volume", "OBV", Placement.PANE,
            about = "Running total of volume, added on up closes and taken on down closes.") { ctx, _ ->
            val d = DoubleArray(ctx.size) { i -> if (i == 0) 0.0 else when { ctx.close[i] > ctx.close[i - 1] -> ctx.volume[i]; ctx.close[i] < ctx.close[i - 1] -> -ctx.volume[i]; else -> 0.0 } }
            oscillator(line("OBV", Series.cum(d), 0), format = ValueFormat.VOLUME)
        },
        StudyDef("psar", "Parabolic SAR", "SAR", Placement.OVERLAY,
            listOf(mult("Start", 0.02, 0.001, 1.0, 0.01), mult("Increment", 0.02, 0.001, 1.0, 0.01), mult("Max", 0.2, 0.01, 1.0, 0.01)),
            "Trailing dots that flip side when the trend turns.") { ctx, p ->
            val (sar, dir) = psar(ctx, p[0], p[1], p[2])
            overlay(*trendSplit("SAR", sar, dir, SeriesStyle.DOTS, 2f))
        },
        StudyDef("pivots", "Pivot Points Standard", "Pivots", Placement.OVERLAY,
            about = "Floor pivots from the previous session (intraday) or month (daily).") { ctx, _ ->
            val p = nan(ctx.size); val r1 = nan(ctx.size); val s1 = nan(ctx.size); val r2 = nan(ctx.size); val s2 = nan(ctx.size)
            var ph = Double.NaN; var pl = Double.NaN; var pc = Double.NaN
            var ch = Double.NaN; var cl = Double.NaN
            var key = Int.MIN_VALUE
            for (i in ctx.indices()) {
                val k = ctx.periodKey(i)
                if (k != key) {
                    if (key != Int.MIN_VALUE) { ph = ch; pl = cl; pc = ctx.close[i - 1] }
                    key = k; ch = ctx.high[i]; cl = ctx.low[i]
                } else { ch = max(ch, ctx.high[i]); cl = min(cl, ctx.low[i]) }
                if (!ph.isNaN()) {
                    val pp = (ph + pl + pc) / 3
                    p[i] = pp; r1[i] = 2 * pp - pl; s1[i] = 2 * pp - ph; r2[i] = pp + (ph - pl); s2[i] = pp - (ph - pl)
                }
            }
            overlay(line("P", p, 5, 1f, SeriesStyle.STEP), line("R1", r1, Tone.DOWN, 1f, SeriesStyle.STEP), line("S1", s1, Tone.UP, 1f, SeriesStyle.STEP), line("R2", r2, Tone.DOWN, 1f, SeriesStyle.STEP), line("S2", s2, Tone.UP, 1f, SeriesStyle.STEP))
        },
        StudyDef("pdohlc", "Previous Day OHLC", "PD", Placement.OVERLAY,
            about = "Yesterday's high, low and close as levels on today's bars.") { ctx, _ ->
            val h = nan(ctx.size); val l = nan(ctx.size); val c = nan(ctx.size)
            var day = Int.MIN_VALUE
            var ph = Double.NaN; var pl = Double.NaN; var pc = Double.NaN
            var ch = Double.NaN; var cl = Double.NaN
            for (i in ctx.indices()) {
                val k = if (ctx.intraday) ctx.periodKey(i) else i
                if (k != day) {
                    if (day != Int.MIN_VALUE) { ph = ch; pl = cl; pc = ctx.close[i - 1] }
                    day = k; ch = ctx.high[i]; cl = ctx.low[i]
                } else { ch = max(ch, ctx.high[i]); cl = min(cl, ctx.low[i]) }
                h[i] = ph; l[i] = pl; c[i] = pc
            }
            overlay(line("PDH", h, Tone.UP, 1f, SeriesStyle.STEP), line("PDL", l, Tone.DOWN, 1f, SeriesStyle.STEP), line("PDC", c, 5, 1f, SeriesStyle.STEP))
        },
        StudyDef("ppo", "Price Oscillator", "PPO", Placement.PANE,
            listOf(len("Short", 10.0), len("Long", 21.0)), "Gap between two EMAs, as a percentage of the slower.") { ctx, p ->
            val s = ema(ctx.close, p[0].toInt()); val l = ema(ctx.close, p[1].toInt())
            oscillator(line("PPO", map2(s, l) { a, b -> Series.safeDiv(a - b, b) * 100 }, 0), zero = true, format = ValueFormat.PERCENT)
        },
        StudyDef("pvt", "Price Volume Trend", "PVT", Placement.PANE,
            about = "Running total of volume times percentage change.") { ctx, _ ->
            val d = DoubleArray(ctx.size) { i -> if (i == 0) 0.0 else (ctx.close[i] - ctx.close[i - 1]) / ctx.close[i - 1] * ctx.volume[i] }
            oscillator(line("PVT", Series.cum(d), 0), format = ValueFormat.VOLUME)
        },
        StudyDef("roc", "Rate Of Change", "ROC", Placement.PANE, listOf(len(d = 9.0)),
            "Per cent change over n bars.") { ctx, p -> oscillator(line("ROC", Series.roc(ctx.close, p[0].toInt()), 0), zero = true, format = ValueFormat.PERCENT) },
        StudyDef("rsi", "Relative Strength Index", "RSI", Placement.PANE, listOf(len(d = 14.0)),
            "Wilder's RSI: above 70 overbought, below 30 oversold.") { ctx, p ->
            oscillator(line("RSI", rsi(ctx.close, p[0].toInt()), 2), levels = listOf(70.0, 50.0, 30.0), band = 30.0 to 70.0, bounds = 0.0 to 100.0)
        },
        StudyDef("rvgi", "Relative Vigor Index", "RVGI", Placement.PANE, listOf(len(d = 10.0)),
            "Close against open, relative to range: conviction behind a move.") { ctx, p ->
            val n = p[0].toInt()
            fun sym(x: DoubleArray) = DoubleArray(x.size) { i -> if (i < 3) Double.NaN else (x[i] + 2 * x[i - 1] + 2 * x[i - 2] + x[i - 3]) / 6 }
            val num = Series.sum(sym(map2(ctx.close, ctx.open) { c, o -> c - o }), n)
            val den = Series.sum(sym(map2(ctx.high, ctx.low) { h, l -> h - l }), n)
            val rv = map2(num, den, Series::safeDiv)
            oscillator(line("RVGI", rv, Tone.UP), line("Signal", sym(rv), Tone.DOWN, 1f), zero = true)
        },
        StudyDef("rvi", "Relative Volatility Index", "RVI", Placement.PANE,
            listOf(len("StdDev length", 10.0), len(d = 14.0)), "RSI computed on volatility instead of price.") { ctx, p ->
            val sd = stdev(ctx.close, p[0].toInt())
            val ch = Series.change(ctx.close)
            val up = ema(DoubleArray(ctx.size) { i -> if (ch[i].isNaN() || sd[i].isNaN()) Double.NaN else if (ch[i] > 0) sd[i] else 0.0 }, p[1].toInt())
            val dn = ema(DoubleArray(ctx.size) { i -> if (ch[i].isNaN() || sd[i].isNaN()) Double.NaN else if (ch[i] <= 0) sd[i] else 0.0 }, p[1].toInt())
            oscillator(line("RVI", map2(up, dn) { u, d -> Series.safeDiv(u, u + d) * 100 }, 2), levels = listOf(80.0, 20.0), band = 20.0 to 80.0, bounds = 0.0 to 100.0)
        },
        StudyDef("smma", "Smoothed Moving Average", "SMMA", Placement.OVERLAY, listOf(len(d = 7.0)),
            "Wilder's smoothed average.") { ctx, p -> overlay(line("SMMA", rma(ctx.close, p[0].toInt()), 5)) },
        StudyDef("stdev", "Standard Deviation", "StdDev", Placement.PANE, listOf(len(d = 20.0)),
            "Spread of closes around their average, in rupees.") { ctx, p -> oscillator(line("StdDev", stdev(ctx.close, p[0].toInt()), 0), format = ValueFormat.PRICE) },
        StudyDef("stoch", "Stochastic", "Stoch", Placement.PANE,
            listOf(len("%K length", 14.0), len("%K smoothing", 1.0), len("%D smoothing", 3.0)),
            "Close within the recent range: 80 overbought, 20 oversold.") { ctx, p ->
            val k = sma(stoch(ctx.close, ctx.high, ctx.low, p[0].toInt()), p[1].toInt())
            oscillator(line("%K", k, 0), line("%D", sma(k, p[2].toInt()), 1), levels = listOf(80.0, 20.0), band = 20.0 to 80.0, bounds = 0.0 to 100.0)
        },
        StudyDef("stochrsi", "Stochastic RSI", "Stoch RSI", Placement.PANE,
            listOf(len("K", 3.0), len("D", 3.0), len("RSI length", 14.0), len("Stochastic length", 14.0)),
            "The stochastic of RSI: a faster, twitchier oscillator.") { ctx, p ->
            val r = rsi(ctx.close, p[2].toInt())
            val k = sma(stoch(r, r, r, p[3].toInt()), p[0].toInt())
            oscillator(line("K", k, 0), line("D", sma(k, p[1].toInt()), 1), levels = listOf(80.0, 20.0), band = 20.0 to 80.0, bounds = 0.0 to 100.0)
        },
        StudyDef("supertrend", "SuperTrend", "SuperTrend", Placement.OVERLAY,
            listOf(len("ATR length", 10.0), mult("Factor", 3.0)), "An ATR trailing line that flips side when the trend turns.") { ctx, p ->
            val (st, dir) = superTrend(ctx, p[0].toInt(), p[1])
            overlay(*trendSplit("SuperTrend", st, dir))
        },
        StudyDef("tema", "Triple EMA", "TEMA", Placement.OVERLAY, listOf(len(d = 9.0)),
            "An EMA with two layers of lag removed.") { ctx, p -> overlay(line("TEMA", tema(ctx.close, p[0].toInt()), 6)) },
        StudyDef("trix", "TRIX", "TRIX", Placement.PANE, listOf(len(d = 18.0)),
            "Per cent change of a triple-smoothed EMA.") { ctx, p ->
            val n = p[0].toInt()
            val e = ema(ema(ema(map(ctx.close) { ln(it) }, n), n), n)
            oscillator(line("TRIX", map(Series.change(e)) { it * 10_000 }, 0), zero = true)
        },
        StudyDef("tsi", "True Strength Index", "TSI", Placement.PANE,
            listOf(len("Long", 25.0), len("Short", 13.0), len("Signal", 13.0)), "Double-smoothed momentum, −100 to 100.") { ctx, p ->
            val m = Series.change(ctx.close)
            val num = ema(ema(m, p[0].toInt()), p[1].toInt())
            val den = ema(ema(Series.absArr(m), p[0].toInt()), p[1].toInt())
            val tsi = map2(num, den) { a, b -> Series.safeDiv(a, b) * 100 }
            oscillator(line("TSI", tsi, 0), line("Signal", ema(tsi, p[2].toInt()), 1), zero = true)
        },
        StudyDef("typprice", "Typical Price", "HLC3", Placement.OVERLAY, about = "Mean of high, low and close.") { ctx, _ ->
            overlay(line("HLC3", ctx.hlc3, 5, 1f))
        },
        StudyDef("uo", "Ultimate Oscillator", "UO", Placement.PANE,
            listOf(len("Fast", 7.0), len("Middle", 14.0), len("Slow", 28.0)), "Buying pressure over three windows at once.") { ctx, p ->
            val bp = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else ctx.close[i] - min(ctx.low[i], ctx.close[i - 1]) }
            val tr = ctx.trueRange().also { it[0] = Double.NaN }
            fun avg(n: Int) = map2(Series.sum(bp, n), Series.sum(tr, n), Series::safeDiv)
            val a = avg(p[0].toInt()); val b = avg(p[1].toInt()); val c = avg(p[2].toInt())
            oscillator(line("UO", DoubleArray(ctx.size) { 100 * (4 * a[it] + 2 * b[it] + c[it]) / 7 }, 0), levels = listOf(70.0, 30.0), bounds = 0.0 to 100.0)
        },
        StudyDef("volume", "Volume", "Volume", Placement.PRICE_FOOT, listOf(StudyInput("MA length", 0.0, 0.0, 200.0)),
            "Volume bars along the foot of the price pane, coloured by the bar.") { ctx, p -> volumeResult(ctx, p[0].toInt()) },
        StudyDef("vo", "Volume Oscillator", "VO", Placement.PANE,
            listOf(len("Short", 5.0), len("Long", 10.0)), "Fast volume average against slow, per cent.") { ctx, p ->
            val s = ema(ctx.volume, p[0].toInt()); val l = ema(ctx.volume, p[1].toInt())
            oscillator(line("VO", map2(s, l) { a, b -> Series.safeDiv(a - b, b) * 100 }, 0), zero = true, format = ValueFormat.PERCENT)
        },
        StudyDef("vortex", "Vortex Indicator", "VI", Placement.PANE, listOf(len(d = 14.0)),
            "+VI above −VI is an uptrend; the cross is the turn.") { ctx, p ->
            val n = p[0].toInt()
            val vmp = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else abs(ctx.high[i] - ctx.low[i - 1]) }
            val vmm = DoubleArray(ctx.size) { i -> if (i == 0) Double.NaN else abs(ctx.low[i] - ctx.high[i - 1]) }
            val tr = Series.sum(ctx.trueRange().also { it[0] = Double.NaN }, n)
            oscillator(line("+VI", map2(Series.sum(vmp, n), tr, Series::safeDiv), Tone.UP), line("−VI", map2(Series.sum(vmm, n), tr, Series::safeDiv), Tone.DOWN), levels = listOf(1.0))
        },
        StudyDef("vwap", "VWAP", "VWAP", Placement.OVERLAY,
            about = "Volume-weighted average price, reset each session (each month on daily bars).") { ctx, _ ->
            val out = nan(ctx.size)
            var key = Int.MIN_VALUE
            var pv = 0.0; var v = 0.0
            val tp = ctx.hlc3
            for (i in ctx.indices()) {
                val k = ctx.periodKey(i)
                if (k != key) { key = k; pv = 0.0; v = 0.0 }
                pv += tp[i] * ctx.volume[i]; v += ctx.volume[i]
                out[i] = if (v > 0) pv / v else tp[i]
            }
            overlay(line("VWAP", out, 0, 1.5f))
        },
        StudyDef("vwma", "VWMA", "VWMA", Placement.OVERLAY, listOf(len(d = 20.0)),
            "Average of closes weighted by volume.") { ctx, p -> overlay(line("VWMA", vwma(ctx, p[0].toInt()), 4)) },
        StudyDef("willr", "Williams %R", "%R", Placement.PANE, listOf(len(d = 14.0)),
            "Close against the recent high, −100 to 0: above −20 overbought.") { ctx, p ->
            val n = p[0].toInt()
            val h = highest(ctx.high, n); val l = lowest(ctx.low, n)
            oscillator(line("%R", DoubleArray(ctx.size) { i -> Series.safeDiv(ctx.close[i] - h[i], h[i] - l[i]) * 100 }, 2), levels = listOf(-20.0, -50.0, -80.0), band = -80.0 to -20.0, bounds = -100.0 to 0.0)
        },
        StudyDef("alligator", "Williams Alligator", "Alligator", Placement.OVERLAY,
            about = "Three smoothed, shifted averages: jaw, teeth and lips.") { ctx, _ ->
            val m = ctx.hl2
            overlay(
                line("Jaw", rma(m, 13), 0, 1.5f, offset = 8),
                line("Teeth", rma(m, 8), Tone.DOWN, 1.5f, offset = 5),
                line("Lips", rma(m, 5), Tone.UP, 1.5f, offset = 3),
            )
        },
        StudyDef("fractal", "Williams Fractal", "Fractals", Placement.OVERLAY, listOf(len("Periods", 2.0, 1.0, 10.0)),
            "Marks a high with lower highs either side, and the reverse for lows.") { ctx, p ->
            val n = p[0].toInt()
            val up = nan(ctx.size); val dn = nan(ctx.size)
            for (i in n until ctx.size - n) {
                if ((1..n).all { ctx.high[i] > ctx.high[i - it] && ctx.high[i] > ctx.high[i + it] }) up[i] = ctx.high[i]
                if ((1..n).all { ctx.low[i] < ctx.low[i - it] && ctx.low[i] < ctx.low[i + it] }) dn[i] = ctx.low[i]
            }
            overlay(line("Up", up, Tone.DOWN, 3f, SeriesStyle.DOTS).copy(quiet = true), line("Down", dn, Tone.UP, 3f, SeriesStyle.DOTS).copy(quiet = true))
        },
        StudyDef("zigzag", "Zig Zag", "ZigZag", Placement.OVERLAY, listOf(mult("Deviation %", 5.0, 0.5, 50.0, 0.5)),
            "Joins swings bigger than the deviation, ignoring the noise between.") { ctx, p ->
            val out = nan(ctx.size)
            if (ctx.size > 1) {
                val dev = p[0] / 100
                var trend = 0
                var pivotIdx = 0
                var pivot = ctx.close[0]
                out[0] = pivot
                for (i in 1 until ctx.size) {
                    when (trend) {
                        0 -> if (ctx.high[i] >= pivot * (1 + dev)) { trend = 1; pivotIdx = i; pivot = ctx.high[i] }
                            else if (ctx.low[i] <= pivot * (1 - dev)) { trend = -1; pivotIdx = i; pivot = ctx.low[i] }
                        1 -> if (ctx.high[i] > pivot) { pivotIdx = i; pivot = ctx.high[i] }
                            else if (ctx.low[i] <= pivot * (1 - dev)) { out[pivotIdx] = pivot; trend = -1; pivotIdx = i; pivot = ctx.low[i] }
                        else -> if (ctx.low[i] < pivot) { pivotIdx = i; pivot = ctx.low[i] }
                            else if (ctx.high[i] >= pivot * (1 + dev)) { out[pivotIdx] = pivot; trend = 1; pivotIdx = i; pivot = ctx.high[i] }
                    }
                }
                out[pivotIdx] = pivot
            }
            overlay(line("ZigZag", out, 5, 1.5f, SeriesStyle.CONNECT_GAPS))
        },
    ).sortedBy { it.name.lowercase() }

    private val index = all.associateBy { it.id }

    fun byId(id: String): StudyDef? = index[id]

    /** What the chart opens with: the set a swing trader keeps on. */
    val defaults: List<StudyInstance> = listOf(
        StudyInstance(1, "volume", listOf(0.0)),
        StudyInstance(2, "hl52", emptyList()),
        StudyInstance(3, "supertrend", listOf(10.0, 3.0)),
        StudyInstance(4, "ema", listOf(50.0)),
        StudyInstance(5, "ema", listOf(20.0)),
        StudyInstance(6, "rsi", listOf(14.0)),
        StudyInstance(7, "mfi", listOf(14.0)),
        StudyInstance(8, "macd", listOf(12.0, 26.0, 9.0)),
    )

    /** Favourites that come starred. */
    val defaultFavourites: Set<String> = setOf("hl52", "ema", "rsi", "macd", "supertrend", "vwap", "bb")
}

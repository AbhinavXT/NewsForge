package com.abhinavxt.newsforge.core.ta

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Rolling arithmetic over price series, NaN meaning "not defined yet".
 *
 * The chart's studies are built from these the way Pine scripts are built from `ta.*`:
 * every function takes and returns an array the length of the bars, so studies compose
 * (an EMA of an EMA, a stdev of a ratio) without index arithmetic. A window that holds a
 * NaN yields NaN, which is how warm-up periods fall out naturally.
 */
internal object Series {

    fun nan(size: Int) = DoubleArray(size) { Double.NaN }

    fun sma(x: DoubleArray, n: Int): DoubleArray {
        val out = nan(x.size)
        if (n < 1) return out
        for (i in n - 1 until x.size) {
            var sum = 0.0
            var ok = true
            for (j in i - n + 1..i) {
                val v = x[j]
                if (v.isNaN()) { ok = false; break }
                sum += v
            }
            if (ok) out[i] = sum / n
        }
        return out
    }

    /** Exponential average seeded with the SMA of its first [n] defined values. */
    fun ema(x: DoubleArray, n: Int): DoubleArray = smooth(x, n, 2.0 / (n + 1))

    /** Wilder's running average (Pine's `ta.rma`), as used by RSI, ATR and ADX. */
    fun rma(x: DoubleArray, n: Int): DoubleArray = smooth(x, n, 1.0 / n)

    private fun smooth(x: DoubleArray, n: Int, alpha: Double): DoubleArray {
        val out = nan(x.size)
        if (n < 1) return out
        var run = 0
        var sum = 0.0
        var prev = Double.NaN
        for (i in x.indices) {
            val v = x[i]
            if (prev.isNaN()) {
                if (v.isNaN()) { run = 0; sum = 0.0; continue }
                run++
                sum += v
                if (run == n) { prev = sum / n; out[i] = prev }
            } else {
                if (!v.isNaN()) prev = alpha * v + (1 - alpha) * prev
                out[i] = prev
            }
        }
        return out
    }

    fun wma(x: DoubleArray, n: Int): DoubleArray {
        val out = nan(x.size)
        if (n < 1) return out
        val denom = n * (n + 1) / 2.0
        for (i in n - 1 until x.size) {
            var sum = 0.0
            var ok = true
            for (k in 0 until n) {
                val v = x[i - k]
                if (v.isNaN()) { ok = false; break }
                sum += v * (n - k)
            }
            if (ok) out[i] = sum / denom
        }
        return out
    }

    /** Population standard deviation over [n], as TradingView's `ta.stdev`. */
    fun stdev(x: DoubleArray, n: Int): DoubleArray {
        val mean = sma(x, n)
        val out = nan(x.size)
        for (i in x.indices) {
            val m = mean[i]
            if (m.isNaN()) continue
            var s = 0.0
            for (j in i - n + 1..i) s += (x[j] - m) * (x[j] - m)
            out[i] = sqrt(s / n)
        }
        return out
    }

    fun sum(x: DoubleArray, n: Int): DoubleArray = sma(x, n).also { for (i in it.indices) it[i] *= n }

    fun highest(x: DoubleArray, n: Int): DoubleArray = window(x, n) { a, b -> maxOf(a, b) }
    fun lowest(x: DoubleArray, n: Int): DoubleArray = window(x, n) { a, b -> minOf(a, b) }

    private inline fun window(x: DoubleArray, n: Int, pick: (Double, Double) -> Double): DoubleArray {
        val out = nan(x.size)
        if (n < 1) return out
        for (i in n - 1 until x.size) {
            var best = x[i - n + 1]
            for (j in i - n + 2..i) best = pick(best, x[j])
            out[i] = best
        }
        return out
    }

    /** Bars since the highest (or lowest) value of the window, for Aroon. */
    fun barsSinceExtreme(x: DoubleArray, n: Int, high: Boolean): DoubleArray {
        val out = nan(x.size)
        for (i in n until x.size) {
            var bestIdx = i
            for (j in i - n..i) {
                if (high && x[j] >= x[bestIdx]) bestIdx = j
                if (!high && x[j] <= x[bestIdx]) bestIdx = j
            }
            out[i] = (i - bestIdx).toDouble()
        }
        return out
    }

    fun change(x: DoubleArray, n: Int = 1): DoubleArray =
        DoubleArray(x.size) { i -> if (i >= n) x[i] - x[i - n] else Double.NaN }

    /** Per cent change over [n]. */
    fun roc(x: DoubleArray, n: Int): DoubleArray =
        DoubleArray(x.size) { i -> if (i >= n && x[i - n] != 0.0) (x[i] - x[i - n]) / x[i - n] * 100 else Double.NaN }

    fun shift(x: DoubleArray, n: Int): DoubleArray =
        DoubleArray(x.size) { i -> if (i - n in x.indices) x[i - n] else Double.NaN }

    inline fun map2(a: DoubleArray, b: DoubleArray, f: (Double, Double) -> Double): DoubleArray =
        DoubleArray(a.size) { i -> f(a[i], b[i]) }

    inline fun map(a: DoubleArray, f: (Double) -> Double): DoubleArray = DoubleArray(a.size) { f(a[it]) }

    /** Cumulative sum, NaN treated as zero. */
    fun cum(x: DoubleArray): DoubleArray {
        var s = 0.0
        return DoubleArray(x.size) { i -> if (!x[i].isNaN()) s += x[i]; s }
    }

    /** Linear regression value at the newest point of each window (Pine's `ta.linreg`, offset 0). */
    fun linreg(x: DoubleArray, n: Int, slopeOnly: Boolean = false): DoubleArray {
        val out = nan(x.size)
        if (n < 2) return out
        val sx = (0 until n).sum().toDouble()
        val sxx = (0 until n).sumOf { it.toDouble() * it }
        for (i in n - 1 until x.size) {
            var sy = 0.0
            var sxy = 0.0
            var ok = true
            for (k in 0 until n) {
                val v = x[i - n + 1 + k]
                if (v.isNaN()) { ok = false; break }
                sy += v
                sxy += k * v
            }
            if (!ok) continue
            val slope = (n * sxy - sx * sy) / (n * sxx - sx * sx)
            val intercept = (sy - slope * sx) / n
            out[i] = if (slopeOnly) slope else intercept + slope * (n - 1)
        }
        return out
    }

    fun safeDiv(a: Double, b: Double): Double = if (b == 0.0 || b.isNaN() || a.isNaN()) Double.NaN else a / b

    fun absArr(x: DoubleArray) = map(x) { abs(it) }

    fun toList(x: DoubleArray): List<Double?> = x.map { if (it.isNaN() || it.isInfinite()) null else it }
}

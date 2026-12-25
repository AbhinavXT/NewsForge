package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle

/**
 * The studies the scans are built on, beside the chart's own [Indicators].
 *
 * Same conventions: every series is the length of its input, with null where the study is
 * not yet defined, so a scan can ask "at bar i" without index arithmetic of its own.
 */
object Studies {

    /** Simple moving average over the trailing [period] values, the current one included. */
    fun sma(values: List<Double>, period: Int): List<Double?> {
        val out = arrayOfNulls<Double>(values.size)
        if (period < 1 || values.size < period) return out.toList()
        var sum = 0.0
        for (i in values.indices) {
            sum += values[i]
            if (i >= period) sum -= values[i - period]
            if (i >= period - 1) out[i] = sum / period
        }
        return out.toList()
    }

    /** Range of one bar, including any gap from the previous close. */
    fun trueRange(candles: List<Candle>, i: Int): Double {
        val bar = candles[i]
        if (i == 0) return bar.high - bar.low
        val prevClose = candles[i - 1].close
        return maxOf(bar.high - bar.low, kotlin.math.abs(bar.high - prevClose), kotlin.math.abs(bar.low - prevClose))
    }

    /** Average true range, with Wilder's smoothing seeded by the mean of the first [period]. */
    fun atr(candles: List<Candle>, period: Int = 14): List<Double?> {
        val out = arrayOfNulls<Double>(candles.size)
        if (period < 1 || candles.size < period) return out.toList()
        var sum = 0.0
        for (i in 0 until period) sum += trueRange(candles, i)
        var previous = sum / period
        out[period - 1] = previous
        for (i in period until candles.size) {
            previous = (previous * (period - 1) + trueRange(candles, i)) / period
            out[i] = previous
        }
        return out.toList()
    }

    /** A centre line with an envelope either side, aligned with the input. */
    data class Bands(
        val upper: List<Double?>,
        val middle: List<Double?>,
        val lower: List<Double?>,
    )

    /** Bollinger bands: SMA ± [k] population standard deviations. */
    fun bollinger(closes: List<Double>, period: Int = 20, k: Double = 2.0): Bands {
        val middle = sma(closes, period)
        val upper = arrayOfNulls<Double>(closes.size)
        val lower = arrayOfNulls<Double>(closes.size)
        for (i in closes.indices) {
            val mean = middle[i] ?: continue
            var squares = 0.0
            for (j in i - period + 1..i) {
                val d = closes[j] - mean
                squares += d * d
            }
            val sd = kotlin.math.sqrt(squares / period)
            upper[i] = mean + k * sd
            lower[i] = mean - k * sd
        }
        return Bands(upper.toList(), middle, lower.toList())
    }

    /** Keltner channels: EMA of closes ± [multiplier] ATRs. */
    fun keltner(candles: List<Candle>, period: Int = 20, multiplier: Double = 1.5): Bands {
        val middle = Indicators.ema(candles.map { it.close }, period)
        val range = atr(candles, period)
        val upper = candles.indices.map { i ->
            val m = middle[i]
            val a = range[i]
            if (m == null || a == null) null else m + multiplier * a
        }
        val lower = candles.indices.map { i ->
            val m = middle[i]
            val a = range[i]
            if (m == null || a == null) null else m - multiplier * a
        }
        return Bands(upper, middle, lower)
    }

    /**
     * Whether the Bollinger bands sit inside the Keltner channel: the "squeeze".
     *
     * Volatility has compressed below its own normal range, which is the coiled state a
     * move tends to start from. Null until both envelopes are defined.
     */
    fun squeeze(candles: List<Candle>, period: Int = 20): List<Boolean?> {
        val bb = bollinger(candles.map { it.close }, period)
        val kc = keltner(candles, period)
        return candles.indices.map { i ->
            val bu = bb.upper[i]
            val bl = bb.lower[i]
            val ku = kc.upper[i]
            val kl = kc.lower[i]
            if (bu == null || bl == null || ku == null || kl == null) null else bu < ku && bl > kl
        }
    }

    /** Classic floor-trader pivots, from one completed session. */
    data class Pivots(
        val pivot: Double,
        val r1: Double,
        val r2: Double,
        val r3: Double,
        val s1: Double,
        val s2: Double,
        val s3: Double,
        /** The central pivot range, lower edge first: price holding above it favours buyers, below it sellers. */
        val cpr: Pair<Double, Double>,
    ) {
        /** Resistances above and supports below, nearest first, as labelled levels. */
        fun levels(): List<Pair<String, Double>> = listOf(
            "R3" to r3, "R2" to r2, "R1" to r1, "P" to pivot, "S1" to s1, "S2" to s2, "S3" to s3,
        )
    }

    fun pivots(session: Candle): Pivots {
        val p = (session.high + session.low + session.close) / 3.0
        val range = session.high - session.low
        return Pivots(
            pivot = p,
            r1 = 2 * p - session.low,
            s1 = 2 * p - session.high,
            r2 = p + range,
            s2 = p - range,
            r3 = session.high + 2 * (p - session.low),
            s3 = session.low - 2 * (session.high - p),
            cpr = ((session.high + session.low) / 2).let { bc -> minOf(bc, 2 * p - bc) to maxOf(bc, 2 * p - bc) },
        )
    }

    /** Volume-weighted average price from an anchor to the newest bar. */
    data class AnchoredVwap(
        val value: Double,
        /** Bars that went into it, the anchor's own bar included. */
        val bars: Int,
        val anchorBarMillis: Long,
    )

    /**
     * VWAP anchored at a moment — a headline, say — rather than at the session open.
     *
     * It is the average price everyone who traded since the anchor paid. Price above it
     * means buyers since the news are in profit on average and have been in control; below
     * it, the sellers have. The bar containing the anchor is included: the reaction starts
     * inside it.
     *
     * Null when the anchor is before the first bar held (the average would silently start
     * later than asked) or when no volume traded at all.
     */
    fun anchoredVwap(candles: List<Candle>, anchorMillis: Long): AnchoredVwap? {
        if (candles.isEmpty() || anchorMillis < candles.first().openTimeMillis) return null
        val start = candles.indexOfLast { it.openTimeMillis <= anchorMillis }
        if (start < 0) return null
        var value = 0.0
        var volume = 0.0
        for (i in start until candles.size) {
            val bar = candles[i]
            value += bar.typicalPrice * bar.volume
            volume += bar.volume
        }
        if (volume <= 0.0) return null
        return AnchoredVwap(value / volume, candles.size - start, candles[start].openTimeMillis)
    }
}

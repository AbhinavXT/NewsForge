package com.abhinavxt.newsforge.core.quote

import java.time.Instant
import java.time.ZoneId

/** One line of a comparison chart: closes rebased to 100 on a shared set of sessions. */
data class CompareSeries(
    val symbol: String,
    /** Position in the reader's list, for a colour that does not change on re-sort. */
    val order: Int,
    val points: List<Double>,
    val changePercent: Double,
    /** Deepest fall from a high within the range, per cent, negative. */
    val maxDrawdownPercent: Double,
    /** Standard deviation of daily returns, per cent. */
    val volatilityPercent: Double,
)

/**
 * Several stocks on one chart.
 *
 * Aligned on the sessions they all traded, so a stock that listed mid-range or missed a day
 * does not slide its line against the others; rebased so every line starts at 100.
 */
object MultiComparison {

    private val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    fun rebase(inputs: List<Pair<String, List<Candle>>>, sessions: Int): List<CompareSeries> {
        if (inputs.isEmpty()) return emptyList()
        val byDay = inputs.map { (_, bars) -> bars.associate { day(it) to it.close } }
        val shared = byDay.map { it.keys }.reduce { a, b -> a intersect b }.sorted().takeLast(sessions + 1)
        if (shared.size < 2) return emptyList()
        return inputs.mapIndexedNotNull { index, (symbol, _) ->
            val closes = shared.map { byDay[index][it]!! }
            val base = closes.first().takeIf { it > 0 } ?: return@mapIndexedNotNull null
            val points = closes.map { it / base * 100.0 }
            var peak = points.first()
            var worst = 0.0
            for (p in points) {
                peak = maxOf(peak, p)
                worst = minOf(worst, (p - peak) / peak * 100)
            }
            val rets = closes.zipWithNext { a, b -> (b - a) / a * 100 }
            val mean = rets.average()
            val sd = kotlin.math.sqrt(rets.sumOf { (it - mean) * (it - mean) } / rets.size.coerceAtLeast(1))
            CompareSeries(symbol, index, points, points.last() - 100.0, worst, sd)
        }
    }

    private fun day(c: Candle): Long = Instant.ofEpochMilli(c.openTimeMillis).atZone(ZONE).toLocalDate().toEpochDay()
}

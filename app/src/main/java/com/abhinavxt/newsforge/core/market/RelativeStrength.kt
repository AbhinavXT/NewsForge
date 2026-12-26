package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate

/** How far a stock has beaten the Nifty, in per cent, over three windows and blended. */
data class Strength(val threeMonths: Double?, val sixMonths: Double?, val year: Double?, val blend: Double)

object RelativeStrength {

    /** The year leaves out its last month, which tends to reverse. */
    private const val SKIP = 21
    private val WINDOWS = listOf(63, 126, 252)

    /** Sessions back that the blend reaches from bar [last]: its longest window the history covers. */
    fun reach(last: Int): Int = WINDOWS.lastOrNull { it <= last } ?: WINDOWS.first()

    fun closes(points: List<Pair<Long, Double>>): Map<LocalDate, Double> = points.associate { (at, v) -> day(at) to v }

    fun of(bars: List<Candle>, nifty: Map<LocalDate, Double>): Strength? {
        val ratio = ratios(bars, nifty).map { it.second }
        return at(ratio, ratio.lastIndex)
    }

    /** The blend as it stood on each of the last [last] bars, by the bar's opening time. */
    fun history(bars: List<Candle>, nifty: Map<LocalDate, Double>, last: Int): Map<Long, Double> {
        val pairs = ratios(bars, nifty)
        val ratio = pairs.map { it.second }
        return (maxOf(0, pairs.size - last) until pairs.size).mapNotNull { i -> at(ratio, i)?.let { pairs[i].first to it.blend } }.toMap()
    }

    private fun ratios(bars: List<Candle>, nifty: Map<LocalDate, Double>) =
        bars.mapNotNull { b -> nifty[day(b.openTimeMillis)]?.takeIf { it > 0 }?.let { b.openTimeMillis to b.close / it } }

    private fun at(ratio: List<Double>, end: Int): Strength? {
        fun lead(sessions: Int, skip: Int = 0): Double? = if (end < sessions) null else (ratio[end - skip] / ratio[end - sessions] - 1) * 100
        val parts = listOf(0.4 to lead(WINDOWS[0]), 0.3 to lead(WINDOWS[1]), 0.3 to lead(WINDOWS[2], SKIP))
        val known = parts.filter { it.second != null }
        if (known.isEmpty()) return null
        return Strength(parts[0].second, parts[1].second, parts[2].second, known.sumOf { it.first * it.second!! } / known.sumOf { it.first })
    }

    /** Each stock's place among the others, 0 to 100; ties share the middle. */
    fun rank(leads: Map<String, Double>): Map<String, Double> = leads.mapValues { (_, v) ->
        if (leads.size == 1) 50.0 else (leads.values.count { it < v } + (leads.values.count { it == v } - 1) / 2.0) / (leads.size - 1) * 100
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
}

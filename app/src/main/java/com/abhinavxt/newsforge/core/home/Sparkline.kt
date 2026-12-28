package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.quote.Candle
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

enum class SparkDirection { UP, DOWN, FLAT }

/**
 * The small price line beside a stock: the last few closes and today's price.
 *
 * [points] are oldest first. [previousCloseIndex] is where the dot goes; the segment after it, if
 * any, is today. [direction] is today's move, or the last session's without a price for today.
 */
data class Sparkline(
    val points: List<Double>,
    val previousCloseIndex: Int,
    val direction: SparkDirection,
    /** What TalkBack says in place of the drawing. */
    val description: String,
) {
    companion object {
        const val CLOSES = 5

        /**
         * @param bars daily bars as stored, in any order; pass up to [CLOSES] + 1, as one may be of [day].
         * @param live the row's price, or null without one.
         * @param day the trading day [live] is of, not the clock's today: at a weekend it is still
         *   Friday. Bars dated on or after it are dropped, so its close is never drawn twice.
         * @return null when there are not two points to join.
         */
        fun of(bars: List<Candle>, live: Double?, day: LocalDate): Sparkline? {
            val past = bars.filter { it.day() < day && it.close > 0 && it.close.isFinite() }
                .sortedBy { it.openTimeMillis }
                .map { it.close }
                .takeLast(CLOSES)
            val now = live?.takeIf { it > 0 && it.isFinite() }
            val points = past + listOfNotNull(now)
            if (past.isEmpty() || points.size < 2) return null
            // Without today's price the last point is the previous close, and the move is the one into it.
            val direction = direction(points[points.lastIndex - 1], points.last())
            val sessions = points.size - 1
            val trend = "${WORDS[sessions - 1]}-day trend: ${said(points.first(), points.last())}"
            val description = when {
                now == null -> trend
                sessions == 1 -> "Today ${said(past.last(), now)}"
                else -> "$trend, today ${said(past.last(), now)}"
            }
            return Sparkline(points, past.lastIndex, direction, description)
        }

        private val WORDS = listOf("One", "Two", "Three", "Four", "Five")

        /** The size of a move, to a tenth of a per cent. */
        private fun tenths(from: Double, to: Double): String = String.format(Locale.US, "%.1f", abs(to - from) / from * 100.0)

        private fun said(from: Double, to: Double): String {
            val size = tenths(from, to)
            return when (direction(from, to)) {
                SparkDirection.UP -> "up $size%"
                SparkDirection.DOWN -> "down $size%"
                SparkDirection.FLAT -> "flat"
            }
        }

        /** Flat is a move too small to show to a tenth, so the words and the colour agree. */
        private fun direction(from: Double, to: Double) = when {
            tenths(from, to) == "0.0" -> SparkDirection.FLAT
            to > from -> SparkDirection.UP
            else -> SparkDirection.DOWN
        }
    }
}

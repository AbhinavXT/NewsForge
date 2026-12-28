package com.abhinavxt.newsforge.core.home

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
         * @param closes daily closes, oldest first, of sessions before the one [live] is from.
         * @return null when there are not two points to join.
         */
        fun of(closes: List<Double>, live: Double?): Sparkline? {
            val past = closes.filter { it > 0 && it.isFinite() }.takeLast(CLOSES)
            val now = live?.takeIf { it > 0 && it.isFinite() }
            val points = past + listOfNotNull(now)
            if (past.isEmpty() || points.size < 2) return null
            // Without today's price the last point is the previous close, and the move is the one into it.
            val direction = direction(points.last(), points[points.lastIndex - 1])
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
            return if (size == "0.0") "flat" else "${if (to > from) "up" else "down"} $size%"
        }

        private fun direction(to: Double, from: Double) = when {
            to > from -> SparkDirection.UP
            to < from -> SparkDirection.DOWN
            else -> SparkDirection.FLAT
        }
    }
}

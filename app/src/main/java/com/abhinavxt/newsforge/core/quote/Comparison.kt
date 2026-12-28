package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant

/**
 * A second company's price, redrawn on the first one's chart.
 *
 * Rebased rather than drawn on a second axis. Two axes invite reading the lines' heights
 * against each other, which means nothing when one stock is ₹90 and the other ₹9,000;
 * starting both at the same point makes the only thing on screen the thing being asked
 * about — which one did better from here.
 */
object Comparison {

    /**
     * [other]'s own closes, one per bar of [main], unscaled: each [main] bar takes the
     * latest [other] bar that opened at or before it. The chart scales this itself, to the
     * first bar on screen, so the two start together wherever the reader has scrolled.
     *
     * Null before [other]'s first bar; a session it missed holds its last price.
     */
    fun aligned(main: List<Candle>, other: List<Candle>): List<Double?> {
        if (main.isEmpty() || other.isEmpty()) return main.map { null }
        val sorted = other.sortedBy { it.openTimeMillis }
        var cursor = -1
        return main.map { bar ->
            while (cursor + 1 < sorted.size && sorted[cursor + 1].openTimeMillis <= bar.openTimeMillis) {
                cursor++
            }
            if (cursor >= 0) sorted[cursor].close else null
        }
    }

    /**
     * The sessions of the daily [main] that [other] has closed too, so that both per cent
     * figures end on the same day.
     */
    fun shared(main: List<Candle>, other: List<Candle>): List<Candle> {
        val end = other.maxOfOrNull { it.openTimeMillis }?.let(::dayOf) ?: return emptyList()
        return main.filter { dayOf(it.openTimeMillis) <= end }
    }

    private fun dayOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** First to last close over [candles], in per cent; null with fewer than two. */
    fun changePercent(candles: List<Candle>): Double? {
        if (candles.size < 2) return null
        val first = candles.first().close.takeIf { it > 0 } ?: return null
        return (candles.last().close - first) / first * 100.0
    }

    /** The same figure for an aligned line, which starts where its first value is. */
    fun lineChangePercent(line: List<Double?>): Double? {
        val values = line.filterNotNull()
        if (values.size < 2) return null
        val first = values.first().takeIf { it > 0 } ?: return null
        return (values.last() - first) / first * 100.0
    }
}

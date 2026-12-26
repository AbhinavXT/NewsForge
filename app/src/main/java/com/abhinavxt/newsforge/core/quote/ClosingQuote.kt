package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import kotlin.math.abs

// shortcut: a bonus smaller than about 1 for 9 moves the price less than this and still shows.
private const val MAX_CLOSE_GAP = 0.1

/**
 * [quote] at the day's close once its own day has a bar in [finalBars] (final daily bars,
 * oldest first): the last trade after the bell is not the close the chart and scans show.
 */
fun atClose(quote: DeskPayload?, finalBars: List<Candle>): DeskPayload? {
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val bar = finalBars.lastOrNull() ?: return quote
    val at = quote?.timestampMillis ?: return quote
    val ltp = quote?.ltp ?: return quote
    if (day(bar.openTimeMillis) != day(at)) return quote
    // A close this far from the last trade is in other shares: bars restated for a split or bonus
    // since the quote, whose previous close is as traded.
    if (abs(bar.close - ltp) > ltp * MAX_CLOSE_GAP) return quote
    return quote.copy(ltp = bar.close, previousClose = quote.previousClose ?: finalBars.getOrNull(finalBars.lastIndex - 1)?.close)
}

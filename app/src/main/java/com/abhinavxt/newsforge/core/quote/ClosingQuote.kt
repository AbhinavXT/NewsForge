package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant

/**
 * [quote] at the day's close once its own day has a bar in [finalBars] (final daily bars,
 * oldest first): the last trade after the bell is not the close the chart and scans show.
 */
fun atClose(quote: DeskPayload?, finalBars: List<Candle>): DeskPayload? {
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val bar = finalBars.lastOrNull() ?: return quote
    val at = quote?.timestampMillis ?: return quote
    if (quote.ltp == null || day(bar.openTimeMillis) != day(at)) return quote
    return quote.copy(ltp = bar.close, previousClose = quote.previousClose ?: finalBars.getOrNull(finalBars.lastIndex - 1)?.close)
}

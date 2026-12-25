package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant

/**
 * The last finished session's close and when it closed. A stored bar says nothing about when it
 * was fetched, so pass final bars only (`dailyBars(upToLastClose = true)`): a mid-session copy
 * still held in memory would otherwise pass for the close once the day is over.
 */
fun lastClose(daily: List<Candle>, nowMillis: Long): Pair<Double, Long>? {
    val bar = daily.lastOrNull { MarketClock.isFinalDaily(it.openTimeMillis, nowMillis) } ?: return null
    val day = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    return bar.close to MarketClock.closeMillis(day)
}

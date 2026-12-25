package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.SymbolSignalsBuilder
import java.time.Instant

/** The last finished session's close and when it closed; today's forming bar is not one. */
fun lastClose(daily: List<Candle>, nowMillis: Long): Pair<Double, Long>? {
    val bar = SymbolSignalsBuilder.completedSession(daily, nowMillis) ?: return null
    val day = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    return bar.close to MarketClock.closeMillis(day)
}

package com.abhinavxt.newsforge.core.quote

/**
 * One bar of price history.
 *
 * Deliberately a plain value with no source attached, unlike [com.abhinavxt.newsforge.core.desk.DeskPayload].
 * A quote is a claim about *now* and its age decides whether it is worth rendering; a
 * closed bar is a fact about a past interval and does not go stale. The only bar that can
 * change is the one still forming, and that is handled by writing over it rather than by
 * labelling every bar with when it was fetched.
 */
data class Candle(
    /** Start of the interval, epoch millis. */
    val openTimeMillis: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
) {
    /** (H + L + C) / 3 — the input money-flow and several other indicators are built on. */
    val typicalPrice: Double get() = (high + low + close) / 3.0
}

/**
 * Bar sizes the research screen asks for.
 *
 * Named with Kite's own strings rather than ours. The desk passes this value straight
 * through to `historical_data`, so inventing a vocabulary here would mean a translation
 * table on both sides that exists only to be kept in sync.
 */
enum class CandleInterval(val wireName: String) {
    DAY("day"),
    FIVE_MINUTE("5minute"),
    MINUTE("minute");

    /** Bars this size are intraday, so they are kept for days rather than for years. */
    val isIntraday: Boolean get() = this != DAY

    companion object {
        fun parse(raw: String?): CandleInterval? {
            val text = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireName == text }
        }
    }
}

/** A run of bars for one symbol at one size, as it arrived. */
data class CandleBatch(
    val symbol: String,
    val interval: CandleInterval,
    val candles: List<Candle>,
)

/**
 * Whether a [fresh] daily history should replace the [held] one: it reaches at least as late
 * and has not come back cut short. A few bars fewer is only holidays leaving a fixed span.
 */
fun replacesHistory(held: List<Candle>, fresh: List<Candle>): Boolean {
    if (fresh.isEmpty()) return false
    if (held.isEmpty()) return true
    fun day(c: Candle) = java.time.Instant.ofEpochMilli(c.openTimeMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
    return day(fresh.last()) >= day(held.last()) && fresh.size >= held.size * 9 / 10
}

/** Whether a history asked for at [askedAt] need not be asked for again: within [gapMillis], and no session has closed since. */
fun askedRecently(askedAt: Long, nowMillis: Long, gapMillis: Long): Boolean =
    nowMillis - askedAt < gapMillis && askedAt >= com.abhinavxt.newsforge.core.rank.MarketClock.lastCloseMillis(nowMillis)

/** By this long after a session's bar became final, an exchange or broker that has it has published it. */
private const val PUBLISHED_BY_MS = 6L * 60 * 60 * 1000

/**
 * Whether a stored daily history, whose last bar opens at [lastBarAt] and which was written at
 * [writtenAt], has nothing new to fetch: it reaches the last final session, or was read so long
 * after it that the stock evidently did not trade.
 */
fun historyCurrent(lastBarAt: Long, writtenAt: Long, nowMillis: Long): Boolean {
    val (day, finalAt) = com.abhinavxt.newsforge.core.rank.MarketClock.lastFinal(nowMillis)
    val last = java.time.Instant.ofEpochMilli(lastBarAt).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
    return last >= day || writtenAt >= finalAt + PUBLISHED_BY_MS
}

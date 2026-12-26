package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate

/** The high and low of a session's first minutes. */
data class OpeningRange(val high: Double, val low: Double, val endMillis: Long)

/** A five-minute bar closing outside the opening range on volume. */
data class RangeBreak(
    val symbol: String,
    val up: Boolean,
    val price: Double,
    val level: Double,
    val volumeMultiple: Double?,
    val barMillis: Long,
)

/**
 * The opening-range breakout, and scans run on today's live bar.
 *
 * The first fifteen minutes set the day's early battle lines; a five-minute close
 * through either side on heavier volume is the classic intraday entry. Only closed bars
 * count — a bar still forming has pierced the level, not closed through it.
 */
object Intraday {

    const val RANGE_MINUTES = 15
    const val BAR_MINUTES = 5
    const val VOLUME_CONFIRM = 1.5

    /** A break older than this when first seen is logged, not rung for. */
    const val BREAK_FRESH_MS = 20L * 60 * 1000

    /** When the breaking bar closed. */
    fun brokeAt(hit: RangeBreak): Long = hit.barMillis + BAR_MINUTES * 60_000L

    fun isFresh(hit: RangeBreak, nowMillis: Long): Boolean = nowMillis - brokeAt(hit) <= BREAK_FRESH_MS

    /** Today's bars for one session, oldest first. */
    fun session(bars: List<Candle>, day: LocalDate): List<Candle> = bars.filter {
        Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() == day
    }.sortedBy { it.openTimeMillis }

    fun openingRange(today: List<Candle>, minutes: Int = RANGE_MINUTES): OpeningRange? {
        val first = today.firstOrNull() ?: return null
        val end = first.openTimeMillis + minutes * 60_000L
        val inside = today.filter { it.openTimeMillis < end }
        // A range needs the whole window, or the first bar alone would set it.
        if (inside.size < minutes / BAR_MINUTES) return null
        return OpeningRange(inside.maxOf { it.high }, inside.minOf { it.low }, end)
    }

    /**
     * The first closed bar after the range that closed through it, if any.
     *
     * @param nowMillis bars whose interval has not ended are still forming and ignored.
     */
    fun rangeBreak(symbol: String, today: List<Candle>, nowMillis: Long): RangeBreak? {
        val range = openingRange(today) ?: return null
        val closed = today.filter {
            it.openTimeMillis >= range.endMillis && it.openTimeMillis + BAR_MINUTES * 60_000L <= nowMillis
        }
        for (bar in closed) {
            val up = bar.close > range.high
            val down = bar.close < range.low
            if (!up && !down) continue
            val before = today.filter { it.openTimeMillis < bar.openTimeMillis }
            val average = before.map { it.volume }.average().takeIf { it > 0 }
            val multiple = average?.let { bar.volume / it }
            if (multiple != null && multiple < VOLUME_CONFIRM) continue
            return RangeBreak(symbol, up, bar.close, if (up) range.high else range.low, multiple, bar.openTimeMillis)
        }
        return null
    }

    /**
     * Daily bars with today's replaced by one built from the live quote.
     *
     * Lets every daily scan run on the session as it stands at 11:00 rather than on
     * yesterday's close. The quote's open, high, low and last are the day so far; its
     * volume is the day so far, which makes volume scans conservative until the close.
     */
    fun withLiveBar(daily: List<Candle>, quote: DeskPayload?, nowMillis: Long): List<Candle> {
        if (quote == null) return daily
        val last = quote.ltp?.takeIf { it > 0 } ?: return daily
        val today = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate()
        val open = quote.dayOpen?.takeIf { it > 0 } ?: return daily
        val start = today.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        val bar = Candle(
            openTimeMillis = start,
            open = open,
            high = maxOf(quote.dayHigh ?: last, last),
            low = minOf(quote.dayLow ?: last, last),
            close = last,
            volume = (quote.volume ?: 0L).toDouble(),
        )
        val kept = daily.filter {
            Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() != today
        }
        return kept + bar
    }

    /** Notified-table key, once per symbol, rule and day. */
    fun scanAlertKey(day: LocalDate, symbol: String, ruleId: String): String = "scanlive:$day:$symbol:$ruleId"

    /**
     * Whether [rule] matches [live] on the same lead over the Nifty that it was announced for in the
     * session before: with no live Nifty today, the lead is still yesterday's.
     */
    fun rangYesterday(symbol: String, live: List<Candle>, rule: ScanRule, facts: Map<Formula.Fact, Double>, notified: Set<String>): Boolean {
        if (rule.formula?.facts.orEmpty().none { it == Formula.Fact.LEAD } || live.size < 2) return false
        val now = live.last().openTimeMillis
        val behind = (facts as? DatedFacts)?.leadSpans?.get(now)?.let { it.last < now } == true
        return behind && scanAlertKey(Instant.ofEpochMilli(live[live.size - 2].openTimeMillis).atZone(MarketClock.ZONE).toLocalDate(), symbol, rule.id) in notified
    }

    fun rangeAlertKey(day: LocalDate, symbol: String, up: Boolean): String =
        "orb:$day:$symbol:${if (up) "up" else "down"}"
}

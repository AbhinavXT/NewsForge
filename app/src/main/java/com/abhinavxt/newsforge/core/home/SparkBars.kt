package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import kotlin.math.abs

/**
 * The closes a [Sparkline] may be drawn from: none rather than a line with a false fall or rise in it.
 */
object SparkBars {

    /** A move from one bar to the next open beyond the price band can only be a corporate action. */
    private const val BAND = 1.205
    /** The smallest overnight fall a bonus is taken to make when the ex-dates for the span are not known. */
    private const val DOUBT = 1.07
    /** How far the row's previous close may be from the last bar's close. */
    private const val SAME_CLOSE = 0.01

    /**
     * The bars before [day], on the scale of today's price; null when they cannot be trusted or do
     * not reach the session before [day].
     *
     * @param asTraded true for NSE's daily files, to which the listed ratios are applied here. Other
     *   stored bars may or may not have them taken out already, so with one listed they are refused.
     * @param row today's price line, for the step from the last bar into [day].
     * @param events the symbol's ex-dates after the first bar up to [day]; empty for none, null when not known.
     */
    fun of(
        bars: List<Candle>,
        asTraded: Boolean,
        row: DeskPayload?,
        day: LocalDate,
        events: (from: LocalDate, to: LocalDate) -> List<PriceEvent>?,
    ): List<Candle>? {
        var past = bars.filter { it.day() < day && it.close > 0 }.sortedBy { it.openTimeMillis }.takeLast(Sparkline.CLOSES)
        if (past.isEmpty()) return null
        val session = generateSequence(day.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay)
        if (past.last().day() != session) return null
        val listed = events(past.first().day().plusDays(1), day)
        if (!listed.isNullOrEmpty()) {
            if (!asTraded) return null
            val factors = listed.groupBy { it.exDate }.map { (ex, own) ->
                ex.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli() to (CorporateActions.announced(own) ?: return null)
            }
            past = CorporateActions.scaled(past, factors)
        }
        val limit = if (listed == null) DOUBT else BAND
        fun jumps(before: Double, after: Double) = after > 0 && (before / after >= limit || after / before >= BAND)
        if (past.zipWithNext().any { (a, b) -> jumps(a.close, b.open.takeIf { it > 0 } ?: b.close) }) return null
        val last = past.last().close
        row?.previousClose?.takeIf { it > 0 }?.let { if (abs(it / last - 1) > SAME_CLOSE) return null }
        (row?.dayOpen?.takeIf { it > 0 } ?: row?.ltp)?.let { if (jumps(last, it)) return null }
        return past
    }
}

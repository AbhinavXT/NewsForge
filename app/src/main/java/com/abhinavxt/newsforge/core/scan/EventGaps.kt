package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

/** A stock's listed ex-dates between two days, both included; null when they are not known. */
typealias EventLookup = (symbol: String, from: LocalDate, to: LocalDate) -> List<PriceEvent>?

/** A stock a scan could not judge, since [event] and not trading moved its price. */
data class LeftOut(val symbol: String, val event: PriceEvent) {
    companion object {
        private const val NAMED = 5

        /** "Left out: BEL, bonus on 12 Aug."; null when none was. */
        fun note(all: List<LeftOut>): String? {
            if (all.isEmpty()) return null
            val named = all.take(NAMED).joinToString("; ") { "${it.symbol}, ${EventGaps.word(it.event)} on ${ScanResults.date(it.event.exDate.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli())}" }
            return "Left out: $named" + (if (all.size > NAMED) " and ${all.size - NAMED} more" else "") + "."
        }
    }
}

/**
 * The overnight moves still in one stock's bars that a bonus, split or the like made ([known]), or may
 * have made on a day the list does not cover ([doubtful]). Each is held by the first bar after it.
 * Bars already restated for an event show no move, so they have none.
 */
class EventGaps private constructor(val known: Map<Int, PriceEvent>, val doubtful: Set<Int>) {

    companion object {
        const val UNCHECKED = "not checked for a bonus"
        val NONE = EventGaps(emptyMap(), emptySet())

        private const val LISTED_MOVE = 0.04
        private const val DOUBTFUL_FALL = 0.05
        private const val ROUNDING = 1e-9

        /** A top-up restates one window of NSE's history, about 90 days, and leaves the bars before it as traded. */
        private const val RESTATED_DAYS = 100L

        fun word(event: PriceEvent): String = if (event.action == PriceAction.RIGHTS) "rights issue" else event.action.name.lowercase()

        fun all(bars: Map<String, List<Candle>>, events: EventLookup?): Map<String, EventGaps> = bars.mapValues { (symbol, own) -> of(symbol, own, events) }

        /** [events] is null when there is no list at all. */
        fun of(symbol: String, bars: List<Candle>, events: EventLookup?): EventGaps {
            val known = LinkedHashMap<Int, PriceEvent>()
            val doubtful = LinkedHashSet<Int>()
            for (i in 1..bars.lastIndex) {
                val before = bars[i - 1].close
                val open = bars[i].open.takeIf { it > 0 } ?: bars[i].close
                if (before <= 0 || open <= 0) continue
                val ratio = open / before
                if (abs(ratio - 1) < LISTED_MOVE - ROUNDING) continue
                // From the day after the last bar, so that an ex-date on a holiday counts for the next session.
                val from = day(bars[i - 1]).plusDays(1)
                val on = day(bars[i])
                if (from > on) continue
                val listed = events?.invoke(symbol, from, on)
                val huge = maxOf(ratio, 1 / ratio) >= CorporateActions.MIN_GAP
                val event = listed?.firstOrNull()
                    ?: if (huge) events?.invoke(symbol, on, minOf(day(bars.last()), on.plusDays(RESTATED_DAYS)))?.firstOrNull() else null
                // Only a consolidation lifts a price, and never by a little.
                if (event != null) known[i] = event
                else if (listed == null && (ratio <= 1 - DOUBTFUL_FALL + ROUNDING || ratio > 1 && huge)) doubtful += i
            }
            return if (known.isEmpty() && doubtful.isEmpty()) NONE else EventGaps(known, doubtful)
        }

        /** For an alert that rings whatever the reason: "Today is the ex-date of a bonus."; null when none is listed. */
        fun exDateNote(symbol: String, on: LocalDate, events: EventLookup?): String? =
            events?.invoke(symbol, on, on)?.firstOrNull()?.let { "Today is the ex-date of a ${word(it)}." }

        private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    }
}

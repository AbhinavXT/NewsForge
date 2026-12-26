package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ln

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

        /** What counts as a move for an event whose size is not listed. */
        private const val LISTED_MOVE = 0.04
        private const val DOUBTFUL_FALL = 0.05
        private const val ROUNDING = 1e-9

        /** Zerodha's top-up starts the day before the newest bar held: two sessions, over a long weekend a week. */
        private const val TOP_UP_DAYS = 7L

        /** NSE's history restates large events as far back as was asked for: at most its four windows, 363 days. */
        private const val NSE_DAYS = NseHistory.YEAR_WINDOWS * (NseHistory.WINDOW_DAYS + 1) - 1

        /** NSE's bars are restated only for gaps of [CorporateActions.MIN_GAP], which this can just open at. */
        private const val NSE_FACTOR = 0.75

        /** The widest price band stops a day's fall here, so further back only a larger step can be a restatement. */
        private const val BAND_FLOOR = 0.8

        fun word(event: PriceEvent): String = if (event.action == PriceAction.RIGHTS) "rights issue" else event.action.name.lowercase()

        fun all(bars: Map<String, List<Candle>>, events: EventLookup?): Map<String, EventGaps> = bars.mapValues { (symbol, own) -> of(symbol, own, events) }

        /** [events] is null when there is no list at all. */
        fun of(symbol: String, bars: List<Candle>, events: EventLookup?): EventGaps {
            if (bars.size < 2) return NONE
            val known = LinkedHashMap<Int, PriceEvent>()
            val listed = events?.invoke(symbol, day(bars.first()).plusDays(1), day(bars.last())).orEmpty()
            if (listed.isNotEmpty()) {
                val days = bars.map(::day)
                // The first session from the ex-date on, so that one on a holiday counts for the next session.
                for ((at, own) in listed.groupBy { event -> days.indexOfFirst { it >= event.exDate } }) step(bars, days, at, own)?.let { known[it] = own.first() }
            }
            val doubtful = LinkedHashSet<Int>()
            for (i in 1..bars.lastIndex) {
                val before = bars[i - 1].close
                val open = bars[i].open.takeIf { it > 0 } ?: bars[i].close
                if (i in known || before <= 0 || open <= 0) continue
                val ratio = open / before
                // Only a consolidation lifts a price, and never by a little.
                if (ratio > 1 - DOUBTFUL_FALL + ROUNDING && ratio < CorporateActions.MIN_GAP) continue
                val from = day(bars[i - 1]).plusDays(1)
                val on = day(bars[i])
                if (from <= on && events?.invoke(symbol, from, on) == null) doubtful += i
            }
            return if (known.isEmpty() && doubtful.isEmpty()) NONE else EventGaps(known, doubtful)
        }

        /** The bar at which [own], all due on bar [at], still show; null when the bars are restated for them. */
        private fun step(bars: List<Candle>, days: List<LocalDate>, at: Int, own: List<PriceEvent>): Int? {
            val sized = own.filter { it.factor != null }.associate { it.action to it.factor!! }
            val factor = sized.values.takeIf { it.isNotEmpty() }?.reduce(Double::times)
            val here = moves(bars, days, at)
            if (factor != null && here.any { nearer(it, factor) }) return at
            if (own.any { event -> event.action !in sized && here.any { unsized(event.action, it) } }) return at
            // A top-up can restate some sessions before the ex-date and leave the older ones as traded.
            factor ?: return null
            val ex = own.minOf { it.exDate }
            return (at - 1 downTo 1).asSequence().takeWhile { days[it] >= ex.minusDays(NSE_DAYS) }
                .filter { days[it] > days[it - 1] }
                .mapNotNull { i -> moves(bars, days, i).filter { nearer(it, factor) }.minByOrNull { off(it, factor) }?.let { i to it } }
                .filter { (i, move) -> days[i] >= ex.minusDays(TOP_UP_DAYS) || factor <= NSE_FACTOR && move < BAND_FLOOR }
                .minByOrNull { (_, move) -> off(move, factor) }?.first
        }

        /** The session of bar [i] against the last close before it: at its open, and at its close. */
        private fun moves(bars: List<Candle>, days: List<LocalDate>, i: Int): List<Double> {
            val before = bars[i - 1].close
            if (before <= 0) return emptyList()
            var last = i
            while (last < bars.lastIndex && days[last + 1] == days[i]) last++
            return listOf(bars[i].open, bars[last].close).filter { it > 0 }.map { it / before }
        }

        private fun off(move: Double, factor: Double) = abs(ln(move / factor))

        /** Whether [move] is nearer to the event's [factor] than to no change at all. */
        private fun nearer(move: Double, factor: Double) = off(move, factor) < abs(ln(move))

        /** Only a consolidation lifts a price. */
        private fun unsized(action: PriceAction, move: Double) =
            if (action == PriceAction.CONSOLIDATION) move >= 1 + LISTED_MOVE - ROUNDING else move <= 1 - LISTED_MOVE + ROUNDING

        /** For an alert that rings whatever the reason: "Today is the ex-date of a bonus."; null when none is listed. */
        fun exDateNote(symbol: String, on: LocalDate, events: EventLookup?): String? =
            events?.invoke(symbol, on, on)?.firstOrNull()?.let { "Today is the ex-date of a ${word(it)}." }

        private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
    }
}

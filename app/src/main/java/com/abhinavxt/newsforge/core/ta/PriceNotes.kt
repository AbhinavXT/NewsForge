package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** The bar a chart marks for one ex-date, and what happened to the company's shares on it. */
data class PriceNote(val index: Int, val exDate: LocalDate, val actions: List<PriceAction>) {
    /** Short enough to stand beside the bar. */
    val mark: String get() = actions.joinToString(" + ") { it.name.lowercase().replaceFirstChar(Char::uppercase) }

    /** In plain words; the year is said only when it is not [today]'s. */
    fun text(today: LocalDate): String {
        val what = actions.joinToString(" and ") { NAMES.getValue(it) }.replaceFirstChar(Char::uppercase)
        val date = (if (exDate.year == today.year) DAY else DAY_YEAR).format(exDate)
        // Some stored prices are already adjusted and show no jump, so it is only a possible cause.
        return "$what, $date: a price jump that day may come from this, not from trading"
    }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        val DAY_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        val NAMES = mapOf(
            PriceAction.BONUS to "bonus issue",
            PriceAction.SPLIT to "stock split",
            PriceAction.CONSOLIDATION to "share consolidation",
            PriceAction.DEMERGER to "demerger",
            PriceAction.RIGHTS to "rights issue",
        )
    }
}

object PriceNotes {

    /**
     * Where [events], all of one stock, fall on [bars] of size [frame]: on the bar holding the
     * ex-date's session, or the next one traded. An ex-date before the first bar or after the
     * last gets no note.
     */
    fun place(bars: List<Candle>, events: List<PriceEvent>, frame: Timeframe): List<PriceNote> {
        if (bars.isEmpty()) return emptyList()
        fun period(day: LocalDate) = when (frame) {
            Timeframe.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            Timeframe.MONTH -> day.withDayOfMonth(1)
            else -> day
        }
        val periods = bars.map { period(dayOf(it)) }
        return events.groupBy { it.exDate }.toSortedMap().mapNotNull { (exDate, same) ->
            val session = period(generateSequence(exDate) { it.plusDays(1) }.first(MarketClock::isTradingDay))
            val index = periods.indexOfFirst { it >= session }
            if (session < periods.first() || index < 0) null else PriceNote(index, exDate, same.map { it.action }.distinct().sorted())
        }
    }

    fun dayOf(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
}

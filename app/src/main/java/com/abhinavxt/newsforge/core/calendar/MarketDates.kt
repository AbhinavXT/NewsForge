package com.abhinavxt.newsforge.core.calendar

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/**
 * Market-wide dates that follow a published rule, so they can be worked out, not fetched.
 *
 * The OpenBB idea of an economic calendar beside the company one, kept to the dates a
 * rule actually fixes: NSE's monthly F&O expiry (the last Tuesday since September 2025),
 * India's CPI print (the 12th, at 16:00), quarterly GDP (the last working day of February,
 * May, August and November) and the first-of-the-month data — auto sales, GST collections
 * and the manufacturing PMI. Exchange holidays are not known here, so every date is
 * labelled as expected; a holiday moves the real one, and the label says so.
 */
object MarketDates {

    const val SOURCE_ID: String = "market-dates"

    /** The symbol slot of these events, which belong to no company. */
    const val MARKET: String = "MARKET"

    fun upcoming(nowMillis: Long, horizonDays: Long = CalendarGrouping.HORIZON_DAYS): List<UpcomingEvent> {
        val today = MarketClock.ZONE.let { java.time.Instant.ofEpochMilli(nowMillis).atZone(it).toLocalDate() }
        val end = today.plusDays(horizonDays)
        val out = ArrayList<UpcomingEvent>()
        var month = today.withDayOfMonth(1)
        while (!month.isAfter(end)) {
            out += event(
                "expiry", lastWeekday(month, DayOfWeek.TUESDAY), EventType.EXPIRY,
                "Monthly F&O expiry (expected)", LocalTime.of(15, 30),
            )
            out += event("cpi", nextWorkingDay(month.withDayOfMonth(12)), EventType.ECONOMY, "India CPI inflation (expected)", LocalTime.of(16, 0))
            out += event("auto", month, EventType.ECONOMY, "Monthly auto sales and GST collections (expected)", LocalTime.of(9, 0))
            out += event("pmi", nextWorkingDay(month), EventType.ECONOMY, "India manufacturing PMI (expected)", LocalTime.of(10, 30))
            if (month.monthValue in GDP_MONTHS) {
                out += event("gdp", lastWorkingDay(month), EventType.ECONOMY, "India quarterly GDP (expected)", LocalTime.of(16, 0))
            }
            month = month.plusMonths(1)
        }
        return out.filter { e ->
            val date = java.time.Instant.ofEpochMilli(e.dateMillis).atZone(MarketClock.ZONE).toLocalDate()
            !date.isBefore(today) && !date.isAfter(end)
        }.sortedBy { it.dateMillis }
    }

    private val GDP_MONTHS = setOf(2, 5, 8, 11)

    private fun event(kind: String, date: LocalDate, type: EventType, title: String, time: LocalTime) =
        UpcomingEvent(
            id = "$SOURCE_ID:$kind:$date",
            symbol = MARKET,
            type = type,
            title = title,
            dateMillis = date.atTime(time).atZone(MarketClock.ZONE).toInstant().toEpochMilli(),
            sourceFeedId = SOURCE_ID,
        )

    internal fun lastWeekday(month: LocalDate, day: DayOfWeek): LocalDate =
        month.with(TemporalAdjusters.lastInMonth(day))

    internal fun nextWorkingDay(date: LocalDate): LocalDate {
        var d = date
        while (d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY) d = d.plusDays(1)
        return d
    }

    internal fun lastWorkingDay(month: LocalDate): LocalDate {
        var d = month.with(TemporalAdjusters.lastDayOfMonth())
        while (d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY) d = d.minusDays(1)
        return d
    }
}

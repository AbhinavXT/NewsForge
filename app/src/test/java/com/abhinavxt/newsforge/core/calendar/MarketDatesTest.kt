package com.abhinavxt.newsforge.core.calendar

import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

class MarketDatesTest {

    @Test
    fun expiryIsTheLastTuesday() {
        assertEquals(LocalDate.of(2026, 12, 29), MarketDates.lastWeekday(LocalDate.of(2026, 12, 1), DayOfWeek.TUESDAY))
        assertEquals(LocalDate.of(2027, 1, 26), MarketDates.lastWeekday(LocalDate.of(2027, 1, 1), DayOfWeek.TUESDAY))
    }

    @Test
    fun weekendReleasesMoveToMonday() {
        // 12 June 2027 is a Saturday.
        assertEquals(LocalDate.of(2027, 6, 14), MarketDates.nextWorkingDay(LocalDate.of(2027, 6, 12)))
        // 28 February 2027 is a Sunday; the last working day is the 26th.
        assertEquals(LocalDate.of(2027, 2, 26), MarketDates.lastWorkingDay(LocalDate.of(2027, 2, 1)))
    }

    @Test
    fun upcomingCoversTheHorizonAndNothingPast() {
        val now = LocalDateTime.of(2026, 12, 22, 12, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val events = MarketDates.upcoming(now)
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.dateMillis >= now - 12L * 60 * 60 * 1000 })
        assertTrue(events.any { it.type == EventType.EXPIRY && it.id.endsWith("2026-12-29") })
        assertTrue(events.any { it.id == "market-dates:cpi:2027-01-12" })
        assertEquals(events.size, events.map { it.id }.distinct().size)
    }
}

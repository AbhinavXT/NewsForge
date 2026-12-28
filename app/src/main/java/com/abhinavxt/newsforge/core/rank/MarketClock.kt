package com.abhinavxt.newsforge.core.rank

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Where the trading day currently is. Drives both ranking decay and the feed's mode. */
enum class MarketPhase {
    /** Weekday before the 09:15 open — the window the overnight brief covers. */
    PRE_OPEN,

    /** 09:15 to 15:30 on a trading day. */
    OPEN,

    /** After 15:30 on a weekday. */
    POST_CLOSE,

    /** Saturday, Sunday or an exchange holiday. */
    WEEKEND,
}

/**
 * Session times for NSE/BSE cash equity, in IST.
 *
 * Holidays come from the exchange's own list, fetched weekly into [holidays]; until the
 * first fetch a holiday reads as a session, which is the safer way to be wrong.
 */
object MarketClock {

    val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    val OPEN_TIME: LocalTime = LocalTime.of(9, 15)
    val CLOSE_TIME: LocalTime = LocalTime.of(15, 30)

    /** Days the exchange is shut besides weekends. Set once a list has been read. */
    @Volatile
    var holidays: Set<LocalDate> = emptySet()

    fun isTradingDay(day: LocalDate): Boolean =
        day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY && day !in holidays

    /** The day whose session is trading, or that last traded: before the open, or on a shut day, an earlier one. */
    fun lastSession(nowMillis: Long): LocalDate {
        val now = Instant.ofEpochMilli(nowMillis).atZone(ZONE)
        val day = now.toLocalDate()
        return if (now.toLocalTime() >= OPEN_TIME && isTradingDay(day)) day else sessionBefore(day)
    }

    /** The last trading day before [day]. */
    fun sessionBefore(day: LocalDate): LocalDate {
        var before = day.minusDays(1)
        while (!isTradingDay(before)) before = before.minusDays(1)
        return before
    }

    fun phase(nowMillis: Long, zone: ZoneId = ZONE): MarketPhase {
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
        if (!isTradingDay(now.toLocalDate())) {
            return MarketPhase.WEEKEND
        }
        val time = now.toLocalTime()
        return when {
            time < OPEN_TIME -> MarketPhase.PRE_OPEN
            time < CLOSE_TIME -> MarketPhase.OPEN
            else -> MarketPhase.POST_CLOSE
        }
    }

    /**
     * How fast a headline's rank should decay, in minutes.
     *
     * During the session, relevance really does halve in under an hour — a 10:00 order
     * win is not a 14:00 trade. Overnight the opposite holds: news from 23:00 has to
     * still be near the top when the pre-market brief is read at 08:30, so the half-life
     * is long enough to survive the gap.
     */
    fun halfLifeMinutes(phase: MarketPhase): Double = when (phase) {
        MarketPhase.OPEN -> 45.0
        MarketPhase.PRE_OPEN -> 240.0
        MarketPhase.POST_CLOSE -> 180.0
        MarketPhase.WEEKEND -> 720.0
    }

    /**
     * The most recent session close at or before [nowMillis]; the start of the window the
     * overnight brief covers.
     */
    fun lastCloseMillis(nowMillis: Long, zone: ZoneId = ZONE): Long {
        var day = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis), zone)
        repeat(MAX_LOOKBACK_DAYS) {
            val close = day.with(CLOSE_TIME)
            if (isTradingDay(day.toLocalDate()) && close.toInstant().toEpochMilli() <= nowMillis) {
                return close.toInstant().toEpochMilli()
            }
            day = day.minusDays(1)
        }
        return nowMillis - MAX_LOOKBACK_DAYS * 24L * 60 * 60 * 1000
    }

    /** Closing prices are settled this long after the bell; a day's bar saved sooner may be half formed. */
    const val SETTLE_MS = 30L * 60 * 1000

    fun openMillis(day: LocalDate): Long = ZonedDateTime.of(day, OPEN_TIME, ZONE).toInstant().toEpochMilli()

    fun closeMillis(day: LocalDate): Long = ZonedDateTime.of(day, CLOSE_TIME, ZONE).toInstant().toEpochMilli()

    private fun finalMillis(day: LocalDate): Long = closeMillis(day) + SETTLE_MS

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZONE).toLocalDate()

    /** Whether the daily bar opening at [openMillis] was final at [atMillis]: the one rule for what may be stored as history. */
    fun isFinalDaily(openMillis: Long, atMillis: Long): Boolean = atMillis >= finalMillis(dayOf(openMillis))

    /** After today's close and once today's bar is final: when work done once a day on closing prices may run. */
    fun isClosedAndSettled(nowMillis: Long): Boolean =
        phase(nowMillis) == MarketPhase.POST_CLOSE && isFinalDaily(lastCloseMillis(nowMillis), nowMillis)

    /** The latest session (by the calendar) whose bar is final at [nowMillis], and when it became so. */
    fun lastFinal(nowMillis: Long): Pair<LocalDate, Long> {
        var day = dayOf(nowMillis)
        while (!isTradingDay(day) || finalMillis(day) > nowMillis) day = day.minusDays(1)
        return day to finalMillis(day)
    }

    private const val MAX_LOOKBACK_DAYS = 7
}

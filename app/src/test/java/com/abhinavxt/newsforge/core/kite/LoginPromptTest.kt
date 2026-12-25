package com.abhinavxt.newsforge.core.kite

import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginPromptTest {

    // 2026-12-24 is a Thursday, the 25th a holiday, the 26th a Saturday.
    private val before = MarketClock.holidays.also { MarketClock.holidays = setOf(LocalDate.of(2026, 12, 25)) }

    @After
    fun restore() {
        MarketClock.holidays = before
    }

    private fun at(time: String, day: Int = 24) =
        LocalDateTime.parse("2026-12-${day}T$time").atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private val alerts = AlertSettings().copy(enabled = true, quietFrom = LocalTime.of(22, 0), quietUntil = LocalTime.of(6, 30))

    private fun card(now: Long = at("07:00"), hasKeys: Boolean = true, loggedIn: Boolean = false, dismissed: Long = 0L) =
        LoginPrompt.showCard(hasKeys, loggedIn, dismissed, now)

    private fun due(
        now: Long = at("08:30"),
        hasKeys: Boolean = true,
        loggedIn: Boolean = false,
        wanted: Boolean = true,
        settings: AlertSettings = alerts,
        reminded: Long = 0L,
    ) = LoginPrompt.reminderDue(hasKeys, loggedIn, wanted, settings, reminded, now)

    @Test
    fun cardShowsOnATradingDayWithKeysAndNoLogin() {
        assertTrue(card())
        assertTrue(card(at("20:00")))
        assertFalse(card(at("05:59")))
        assertFalse(card(hasKeys = false))
        assertFalse(card(loggedIn = true))
    }

    @Test
    fun cardDismissalLastsOneDay() {
        assertFalse(card(dismissed = LoginPrompt.day(at("07:00"))))
        assertTrue(card(dismissed = LoginPrompt.day(at("07:00", day = 23))))
    }

    @Test
    fun nothingOnAHolidayOrWeekend() {
        for (day in listOf(25, 26, 27)) {
            assertFalse(card(at("08:30", day)))
            assertFalse(due(at("08:30", day)))
        }
    }

    @Test
    fun reminderKeepsToTheMorningWindow() {
        assertFalse(due(at("07:59")))
        assertTrue(due(at("08:00")))
        assertTrue(due(at("10:59")))
        assertFalse(due(at("11:00")))
    }

    @Test
    fun reminderGoesOnceADayAndOnlyWhenWanted() {
        assertFalse(due(reminded = LoginPrompt.day(at("08:30"))))
        assertTrue(due(reminded = LoginPrompt.day(at("08:30", day = 23))))
        assertFalse(due(hasKeys = false))
        assertFalse(due(loggedIn = true))
        assertFalse(due(wanted = false))
        assertFalse(due(settings = alerts.copy(enabled = false)))
        assertFalse(due(settings = alerts.copy(quietUntil = LocalTime.of(9, 0))))
    }

    @Test
    fun `a login lasts until six the next morning`() {
        val evening = LoginPrompt.loginDay(at("23:00", 23))
        assertTrue(evening == LoginPrompt.loginDay(at("05:59")))
        assertFalse(evening == LoginPrompt.loginDay(at("06:00")))
        // One made just after midnight is over by the morning too.
        assertFalse(LoginPrompt.loginDay(at("00:30")) == LoginPrompt.loginDay(at("08:00")))
        assertTrue(LoginPrompt.loginDay(at("08:00")) == LoginPrompt.loginDay(at("15:30")))
    }

    @Test
    fun `the login address carries its state as one encoded value`() {
        val url = LoginPrompt.url("key", "abc-1")
        assertTrue(url.startsWith("https://kite.zerodha.com/connect/login?"))
        assertTrue(url.endsWith("&redirect_params=nf_state%3Dabc-1"))
    }
}

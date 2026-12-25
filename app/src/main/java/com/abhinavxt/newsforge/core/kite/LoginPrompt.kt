package com.abhinavxt.newsforge.core.kite

import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/** When to ask the reader for the day's Zerodha login. Days are epoch days in IST. */
object LoginPrompt {

    /** Zerodha ends the previous day's login about now, so asking earlier would be for one about to lapse. */
    private val CARD_FROM: LocalTime = LocalTime.of(6, 0)
    private val REMIND_FROM: LocalTime = LocalTime.of(8, 0)

    /** Background work can run late; from here a morning reminder is no longer of use. */
    private val REMIND_UNTIL: LocalTime = LocalTime.of(11, 0)

    /** The day a login made now belongs to: Zerodha ends one at about 06:00 the next morning, not at midnight. */
    fun loginDay(nowMillis: Long): Long = at(nowMillis).minusHours(6).toLocalDate().toEpochDay()

    /** Zerodha sends [state] back beside the one-time token, which shows the token came from this login. */
    fun url(apiKey: String, state: String): String =
        "https://kite.zerodha.com/connect/login?v=3&api_key=$apiKey&redirect_params=$STATE%3D$state"

    const val STATE = "nf_state"

    fun day(nowMillis: Long): Long = at(nowMillis).toLocalDate().toEpochDay()

    fun showCard(hasKeys: Boolean, loggedIn: Boolean, dismissedDay: Long, nowMillis: Long): Boolean {
        val now = at(nowMillis)
        return hasKeys && !loggedIn && dismissedDay != day(nowMillis) &&
            MarketClock.isTradingDay(now.toLocalDate()) && now.toLocalTime() >= CARD_FROM
    }

    fun reminderDue(
        hasKeys: Boolean,
        loggedIn: Boolean,
        wanted: Boolean,
        alerts: AlertSettings,
        remindedDay: Long,
        nowMillis: Long,
    ): Boolean {
        val now = at(nowMillis)
        val time = now.toLocalTime()
        return hasKeys && !loggedIn && wanted && alerts.enabled && remindedDay != day(nowMillis) &&
            MarketClock.isTradingDay(now.toLocalDate()) && time >= REMIND_FROM && time < REMIND_UNTIL &&
            !NotificationPolicy.isQuiet(nowMillis, alerts)
    }

    private fun at(nowMillis: Long): ZonedDateTime = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE)
}

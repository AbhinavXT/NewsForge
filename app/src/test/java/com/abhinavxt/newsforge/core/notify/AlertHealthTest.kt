package com.abhinavxt.newsforge.core.notify

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertHealthTest {

    private fun of(canPost: Boolean = true, alertsOn: Boolean = true, watchOn: Boolean = true, refused: Boolean = false, exempt: Boolean = true, session: Boolean = true) =
        AlertHealth.of(canPost, alertsOn, watchOn, refused, exempt, session)

    @Test
    fun theWorstProblemIsTheOneNamed() {
        assertEquals(null, of())
        assertEquals(AlertHealth.BLOCKED, of(canPost = false, watchOn = false))
        assertEquals(AlertHealth.BLOCKED, of(canPost = false, alertsOn = false))
        assertEquals(AlertHealth.ALERTS_OFF, of(alertsOn = false, watchOn = false, refused = true, exempt = false))
        assertEquals(AlertHealth.WATCH_OFF, of(watchOn = false, refused = true, exempt = false))
        assertEquals(AlertHealth.REFUSED, of(refused = true, exempt = false))
        assertEquals(AlertHealth.BATTERY_LIMITED, of(exempt = false))
        assertEquals(AlertHealth.REFUSED_ALLOWED, of(refused = true))
        assertEquals(null, of(refused = true, session = false))
    }

    @Test
    fun aScanAlertThatCannotArriveSaysWhy() {
        assertEquals(null, AlertHealth.scanSilence(canPost = true, alertsOn = true, channelBlocked = false))
        assertEquals(AlertHealth.BLOCKED.line, AlertHealth.scanSilence(canPost = false, alertsOn = false, channelBlocked = true))
        assertEquals(AlertHealth.ALERTS_OFF.line, AlertHealth.scanSilence(canPost = true, alertsOn = false, channelBlocked = true))
        assertEquals(AlertHealth.SCAN_CHANNEL_BLOCKED, AlertHealth.scanSilence(canPost = true, alertsOn = true, channelBlocked = true))
    }

    @Test
    fun theLiveWatchIsNotInTheWayOfAlertsCheckedOnceADay() {
        fun daily(canPost: Boolean = true, alertsOn: Boolean = true, watchOn: Boolean = true, refused: Boolean = false, exempt: Boolean = true) =
            AlertHealth.of(canPost, alertsOn, watchOn, refused, exempt, sessionActive = true, live = false)
        assertEquals(null, daily(watchOn = false))
        assertEquals(null, daily(exempt = false))
        assertEquals(null, daily(refused = true, exempt = false))
        assertEquals(null, daily(refused = true))
        assertEquals(AlertHealth.BLOCKED, daily(canPost = false, watchOn = false))
        assertEquals(AlertHealth.ALERTS_OFF, daily(alertsOn = false, watchOn = false))
    }
}

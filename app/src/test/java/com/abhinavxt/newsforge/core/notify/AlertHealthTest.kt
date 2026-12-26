package com.abhinavxt.newsforge.core.notify

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertHealthTest {

    private fun of(canPost: Boolean = true, watchOn: Boolean = true, refused: Boolean = false, exempt: Boolean = true, session: Boolean = true) =
        AlertHealth.of(canPost, watchOn, refused, exempt, session)

    @Test
    fun theWorstProblemIsTheOneNamed() {
        assertEquals(null, of())
        assertEquals(AlertHealth.BLOCKED, of(canPost = false, watchOn = false))
        assertEquals(AlertHealth.WATCH_OFF, of(watchOn = false, refused = true, exempt = false))
        assertEquals(AlertHealth.REFUSED, of(refused = true, exempt = false))
        assertEquals(AlertHealth.BATTERY_LIMITED, of(exempt = false))
        assertEquals(AlertHealth.REFUSED_ALLOWED, of(refused = true))
        assertEquals(null, of(refused = true, session = false))
    }
}

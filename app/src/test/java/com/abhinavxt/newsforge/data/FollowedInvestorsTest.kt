package com.abhinavxt.newsforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FollowedInvestorsTest {
    private val prefs = FakePreferences()

    @Test
    fun aFollowSurvivesARestartAndOneNameIsFollowedOnce() {
        val first = FollowedInvestors(prefs)
        first.follow("Ramesh Damani")
        first.follow("DAMANI RAMESH")
        first.follow("Ramesh S Damani")
        // One of the known investors is followed already.
        first.follow("Mr Vijay Kedia")
        assertEquals(listOf("Ramesh Damani", "Ramesh S Damani"), FollowedInvestors(prefs).names.value)
        FollowedInvestors(prefs).unfollow("ramesh damani")
        assertEquals(listOf("Ramesh S Damani"), FollowedInvestors(prefs).names.value)
    }

    @Test
    fun restoreMergesThePhoneWinsAndAnOddLineIsKept() {
        val phone = FollowedInvestors(prefs).apply { follow("Ramesh Damani") }
        val file = "{\"n\":\"Mr RAMESH DAMANI\"}\n{\"n\":\"Sunita Rao\"}\nfrom a newer app"
        assertEquals(1, phone.restore(file))
        assertEquals(listOf("Ramesh Damani", "Sunita Rao"), phone.names.value)
        val again = FollowedInvestors(prefs)
        again.follow("Anil Rao")
        assertEquals(true, "from a newer app" in again.export().lines())
        assertEquals(4, again.export().lines().size)
    }
}

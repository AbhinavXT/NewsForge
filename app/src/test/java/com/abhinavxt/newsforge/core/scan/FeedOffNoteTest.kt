package com.abhinavxt.newsforge.core.scan

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedOffNoteTest {
    private fun rule(text: String) = ScanRule("r", "R", emptyList(), formula = (Formula.parse(text) as Formula.Parsed.Ok).query)

    @Test
    fun `said only for a scan on results dates whose feed is off`() {
        val dated = rule("resultsin <= 7")
        assertTrue("\"Meetings\" is off" in ScanAlerts.feedOffNote(dated, "Meetings", enabled = false)!!)
        assertNull(ScanAlerts.feedOffNote(dated, "Meetings", enabled = true))
        assertNull(ScanAlerts.feedOffNote(rule("close > 0"), "Meetings", enabled = false))
    }
}

package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class LiveAlertGateTest {

    private fun ist(text: String) = OffsetDateTime.parse("${text}+05:30").toInstant().toEpochMilli()

    @Test
    fun theMainSwitchAndQuietHoursCloseIt() {
        assertTrue(LiveAlertGate.open(AlertSettings(), ist("2026-09-09T10:00:00")))
        assertFalse(LiveAlertGate.open(AlertSettings(enabled = false), ist("2026-09-09T10:00:00")))
        assertFalse(LiveAlertGate.open(AlertSettings(), ist("2026-09-09T23:00:00")))
    }

    @Test
    fun silentAndMutedCompaniesAreNotHeard() {
        fun hears(mutes: List<MuteRule> = emptyList(), levels: Map<String, CompanyAlertLevel> = emptyMap()) =
            LiveAlertGate.hears("BEL", "BEL broke above its opening range", mutes, levels)
        assertTrue(hears())
        assertFalse(hears(levels = mapOf("BEL" to CompanyAlertLevel.SILENT)))
        assertFalse(hears(mutes = listOf(MuteRule(MuteKind.SYMBOL, "bel"))))
        assertFalse(hears(mutes = listOf(MuteRule(MuteKind.KEYWORD, "opening range"))))
    }
}

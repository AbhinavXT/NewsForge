package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SnapshotFreshnessTest {
    /** December 2026: the 24th is a Thursday, the 28th a Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun duringTheSessionOnlyAFewMinutesOld() {
        assertTrue(SnapshotFreshness.usable(at(24, 11, 56), at(24, 12)))
        assertFalse(SnapshotFreshness.usable(at(24, 10), at(24, 12)))
    }

    @Test
    fun aListIsMadeAfreshWhenOldOrFromBeforeTheClose() {
        assertFalse(SnapshotFreshness.listOutOfDate(at(24, 11, 56), at(24, 12)))
        assertTrue(SnapshotFreshness.listOutOfDate(at(24, 10, 5), at(24, 18)))
        assertTrue(SnapshotFreshness.listOutOfDate(at(24, 15, 28), at(24, 15, 31)))
        assertTrue(SnapshotFreshness.listOutOfDate(at(24, 16), at(24, 16, 6)))
    }

    @Test
    fun whileShutAnythingTakenSinceTheLastClose() {
        assertTrue(SnapshotFreshness.usable(at(24, 16), at(24, 22)))
        assertTrue(SnapshotFreshness.usable(at(24, 16), at(25, 9)))
        assertFalse(SnapshotFreshness.usable(at(24, 10), at(24, 16)))
        // Friday's open session makes Thursday evening's quote old.
        assertFalse(SnapshotFreshness.usable(at(24, 16), at(25, 16)))
        assertTrue(SnapshotFreshness.usable(at(25, 16), at(28, 8)))
    }
}

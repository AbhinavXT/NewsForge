package com.abhinavxt.newsforge.core.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipLaunchTest {

    @Test
    fun onlyAFreshLaunchSyncSoonAfterAnotherIsSkipped() {
        val gap = SyncOutcomes.LAUNCH_GAP_MS
        val last = 1_000_000_000L
        assertTrue(SyncOutcomes.skipLaunch(false, 0, last + gap - 1, last))
        assertFalse(SyncOutcomes.skipLaunch(false, 0, last + gap, last))
        assertFalse(SyncOutcomes.skipLaunch(true, 0, last + 1, last))
        assertFalse(SyncOutcomes.skipLaunch(false, 1, last + 1, last))
        // A clock set back must not stop syncing.
        assertFalse(SyncOutcomes.skipLaunch(false, 0, last - 1, last))
    }
}

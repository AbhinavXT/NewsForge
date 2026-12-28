package com.abhinavxt.newsforge.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherShortcutsTest {
    private val pins = listOf(
        HomePin.Screen(PinScreen.ASK),
        HomePin.Stock("INFY"),
        HomePin.Scan("custom:1"),
        HomePin.Stock("TCS"),
        HomePin.Stock("M&M"),
    )

    private fun ids(pins: List<HomePin>, max: Int = 15) = LauncherShortcuts.select(pins, max).map { it.id }

    @Test
    fun twoPinnedStocksThenScreens() {
        assertEquals(listOf("stock:INFY", "stock:TCS", "screen:scans", "screen:ipos"), ids(pins))
    }

    @Test
    fun screensFillWhatStocksLeave() {
        assertEquals(listOf("screen:scans", "screen:ipos", "screen:ask", "screen:paper"), ids(emptyList()))
        assertEquals(listOf("stock:TCS", "screen:scans", "screen:ipos", "screen:ask"), ids(listOf(HomePin.Stock("TCS"))))
    }

    @Test
    fun theLaunchersLimitIsKept() {
        assertEquals(listOf("stock:INFY", "stock:TCS", "screen:scans"), ids(pins, 3))
        assertEquals(listOf("stock:INFY"), ids(pins, 1))
        assertEquals(emptyList<String>(), ids(pins, 0))
    }

    @Test
    fun unpinningBringsUpTheNextStock() {
        assertEquals(listOf("stock:TCS", "stock:M&M"), ids(HomePins.unpin(pins, "stock:INFY")).take(2))
    }

    @Test
    fun onlyAStockNoLongerOnHomeIsUnpinned() {
        assertTrue(LauncherShortcuts.unpinned("stock:SBIN", pins))
        // Third on Home: not offered, but still pinned.
        assertFalse(LauncherShortcuts.unpinned("stock:M&M", pins))
        assertFalse(LauncherShortcuts.unpinned("screen:scans", emptyList()))
    }

    @Test
    fun onlyKnownScreenNamesOpen() {
        PinScreen.entries.forEach { assertEquals(it, LauncherShortcuts.screen(it.id)) }
        listOf(null, "", "SCANS", "kite", "scans ", "content://x").forEach { assertNull(LauncherShortcuts.screen(it)) }
    }
}

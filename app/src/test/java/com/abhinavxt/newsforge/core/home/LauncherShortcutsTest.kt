package com.abhinavxt.newsforge.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherShortcutsTest {
    private val pins = listOf(
        HomePin.Screen(PinScreen.ASK),
        HomePin.Stock("INFY"),
        HomePin.Scan("custom:1"),
        HomePin.Stock("TCS"),
        HomePin.Stock("M&M"),
        HomePin.Stock("BAJAJ-AUTO"),
        HomePin.Stock("SBIN"),
    )

    @Test
    fun theFirstFourPinnedStocksInOrder() {
        assertEquals(listOf("INFY", "TCS", "M&M", "BAJAJ-AUTO"), LauncherShortcuts.stocks(pins, 15))
        assertEquals(listOf("TCS", "INFY"), LauncherShortcuts.stocks(listOf(HomePin.Stock("TCS"), HomePin.Stock("INFY")), 15))
    }

    @Test
    fun theLaunchersLimitLeavesRoomForTheScreens() {
        assertEquals(listOf("INFY"), LauncherShortcuts.stocks(pins, 5))
        assertEquals(emptyList<String>(), LauncherShortcuts.stocks(pins, 4))
        assertEquals(emptyList<String>(), LauncherShortcuts.stocks(pins, 0))
    }

    @Test
    fun unpinningDropsTheStock() {
        val after = HomePins.unpin(pins, "stock:INFY")
        assertEquals(listOf("TCS", "M&M", "BAJAJ-AUTO", "SBIN"), LauncherShortcuts.stocks(after, 15))
    }

    @Test
    fun onlyKnownScreenNamesOpen() {
        PinScreen.entries.forEach { assertEquals(it, LauncherShortcuts.screen(it.id)) }
        listOf(null, "", "SCANS", "kite", "scans ", "content://x").forEach { assertNull(LauncherShortcuts.screen(it)) }
    }
}

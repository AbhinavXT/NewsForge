package com.abhinavxt.newsforge.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentStocksTest {

    @Test
    fun recentStocksOutliveARestartAndAClearCanBeUndone() {
        val disk = HashMap<String, Any?>()
        fun prefs() = AppearancePreferences(FakePreferences(disk))
        prefs().run { stockOpened("tcs"); stockOpened("M&M") }
        val again = prefs()
        assertEquals(listOf("M&M", "TCS"), again.recentStocks.value)
        val cleared = again.clearRecentStocks()
        assertEquals(emptyList<String>(), prefs().recentStocks.value)
        again.restoreRecentStocks(cleared)
        assertEquals(listOf("M&M", "TCS"), prefs().recentStocks.value)
    }
}

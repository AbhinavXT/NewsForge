package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScanAlertLoadTest {

    private val preferences = ScanPreferences(FakePreferences())
    private val preset = ScanRule.PRESETS.first().id
    private fun wanted(zerodha: Boolean = false, unmetered: Boolean = true) = filesWanted(preferences.current(), zerodha, unmetered)

    @Test fun `files load for the chosen list and for lists with alerts`() {
        assertEquals(0, wanted())
        preferences.setAlert(preset, ScanUniverse.FOLLOWED)
        assertEquals(0, wanted())
        preferences.setAlert(preset, ScanUniverse.NIFTY_50)
        assertEquals(PriceLoad.ALL, wanted())
        assertEquals(PriceLoad.FIRST, wanted(unmetered = false))
        // Zerodha warms the chosen list only.
        assertEquals(PriceLoad.ALL, wanted(zerodha = true))
        preferences.setUniverse(ScanUniverse.NIFTY_500)
        assertEquals(0, wanted(zerodha = true))
        preferences.setAlert(preset, ScanUniverse.ALL)
        assertEquals(PriceLoad.ALL, wanted(zerodha = true))
    }

    @Test fun `off Wi-Fi the newest files come for an alert on the whole market`() {
        val now = LocalDate.of(2026, 3, 10).atTime(11, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        assertFalse(digestFilesWanted(preferences.current(), now, -1))
        preferences.setAlert(preset, ScanUniverse.ALL)
        assertTrue(digestFilesWanted(preferences.current(), now, -1))
    }

    @Test fun `followed company pages are asked for once a day, for company alerts alone`() {
        val asked = ArrayList<Set<String>>()
        fun run(day: Int) = runBlocking {
            val now = LocalDate.of(2026, 3, day).atTime(17, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
            loadAlertPages(preferences, { setOf("BEL") }, { _, symbols -> asked += symbols }, now)
        }
        preferences.setAlert(preset, ScanUniverse.FOLLOWED)
        run(10)
        assertTrue(asked.isEmpty())
        preferences.addCustom(ScanRule("custom:1", "x", emptyList(), custom = true, formula = (Formula.parse("pe < 20") as Formula.Parsed.Ok).query))
        preferences.setAlert("custom:1", ScanUniverse.FOLLOWED)
        run(10)
        run(10)
        run(11)
        assertEquals(listOf(setOf("BEL"), setOf("BEL")), asked)
    }
}

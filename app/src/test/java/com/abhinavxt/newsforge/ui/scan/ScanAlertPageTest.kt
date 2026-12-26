package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.AlertCoverage
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** What the Scans page shows of an alert, and of one that was tapped. */
class ScanAlertPageTest {

    @Test fun `a tapped alert shows its list and leaves the chosen one`() {
        val saved = FakePreferences()
        val preferences = ScanPreferences(saved)
        val id = ScanRule.PRESETS.first().id
        preferences.setUniverse(ScanUniverse.NIFTY_50)
        preferences.setAlert(id, ScanUniverse.NIFTY_500)
        val opened = preferences.current().opened(id, "NIFTY_500")!!
        assertEquals(ScanUniverse.NIFTY_500, ScansUiState(settings = preferences.current(), visiting = opened.list).list)
        assertEquals(ScanUniverse.NIFTY_50, ScansUiState(settings = preferences.current()).list)
        assertEquals(ScanUniverse.NIFTY_50, ScanPreferences(saved).current().universe)
        // Any app can send the tap: one that names no alert opens nothing.
        assertNull(preferences.current().opened(id, "ALL"))
        assertNull(preferences.current().opened("custom:9", "NIFTY_500"))
    }

    private val rule = ScanRule("custom:1", "x", emptyList(), custom = true, formula = (Formula.parse("close > sma(200)") as Formula.Parsed.Ok).query)
    private fun says(judged: Int, held: Int, own: Boolean = false, loads: Boolean = false, trouble: AlertTrouble? = null) =
        alertStatus(rule, ScanAlert(rule.id, ScanUniverse.NIFTY_500), AlertCoverage(judged, 500, LocalDate.of(2026, 3, 10)), held, own, loads, trouble)

    @Test fun `the switch says how many stocks can be judged and what is missing`() {
        val can = "480 of 500 stocks can be judged now, on the prices of 10 Mar."
        val short = "This scan needs ${rule.minBars} sessions; 22 are loaded."
        assertEquals(AlertStatus(rule.id, listOf(can, short), restMegabytes = 31), says(480, 22))
        assertEquals(AlertStatus(rule.id, listOf(can, "$short The rest is loading by itself.")), says(480, 22, loads = true))
        assertEquals(AlertStatus(rule.id, listOf(can)), says(480, 253))
        assertEquals(AlertStatus(rule.id, listOf(can)), says(480, 22, own = true))
        assertEquals(1, says(500, 22).lines.size)
        assertEquals(
            "This phone could not finish checking this scan on Nifty 500 in 2 minutes, so it may never ring. Choose a shorter list.",
            says(480, 253, trouble = AlertTrouble.SLOW).lines.last(),
        )
    }
}

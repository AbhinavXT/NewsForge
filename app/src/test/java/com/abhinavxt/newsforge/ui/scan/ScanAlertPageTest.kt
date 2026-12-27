package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.AlertCoverage
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
    private val on500 = ScanAlert(rule.id, ScanUniverse.NIFTY_500)
    private fun says(judged: Int, held: Int, own: Boolean = false, loads: Boolean = false, trouble: AlertTrouble? = null) =
        alertStatus(rule, on500, AlertCoverage(judged, 500, LocalDate.of(2026, 3, 10)), held, own, loads, trouble)

    @Test fun `the switch says how many stocks can be judged and what is missing`() {
        val can = "480 of 500 stocks can be judged now, on the prices of 10 Mar."
        val short = "This scan needs ${rule.minBars} sessions; 22 are loaded."
        assertEquals(AlertStatus(rule, on500, listOf(can, short), restMegabytes = 31), says(480, 22))
        assertEquals(AlertStatus(rule, on500, listOf(can, "$short The rest is loading by itself.")), says(480, 22, loads = true))
        assertEquals(AlertStatus(rule, on500, listOf(can)), says(480, 253))
        assertEquals(AlertStatus(rule, on500, listOf(can)), says(480, 22, own = true))
        assertEquals(1, says(500, 22).lines.size)
        assertEquals(
            "This phone could not finish checking this scan on Nifty 500 in 2 minutes, so it may never ring. Choose a shorter list.",
            says(480, 253, trouble = AlertTrouble.SLOW).lines.last(),
        )
    }

    @Test fun `on a results date the switch says when it rings, not how many can be judged`() {
        fun lines(text: String, judged: Int = 497, held: Int = 253) = ScanRule("custom:1", "x", emptyList(), custom = true, formula = (Formula.parse(text) as Formula.Parsed.Ok).query)
            .let { alertStatus(it, on500, AlertCoverage(judged, 500, LocalDate.of(2026, 3, 10)), held, false, false, null).lines }
        val rings = "A stock with no results date known counts as outside this scan, so it can ring once a date is announced."
        assertEquals(listOf(rings), lines("resultsin <= 7"))
        assertEquals(listOf(rings), lines("resultsago <= 3"))
        assertEquals(listOf(rings, "This scan needs 200 sessions; 22 are loaded."), lines("resultsin <= 7 and close > sma(200)", 13, 22))
    }

    @Test fun `a count for another list, scan or wording is never shown`() {
        val preferences = ScanPreferences(FakePreferences())
        preferences.addCustom(rule)
        preferences.setAlert(rule.id, ScanUniverse.NIFTY_500)
        val status = says(480, 253)
        assertEquals(status, status.of(preferences.current(), rule.id))
        assertNull(status.of(preferences.current(), "custom:2"))
        assertNull(status.copy(rule = rule.copy(formula = null)).of(preferences.current(), rule.id))
        preferences.setAlert(rule.id, ScanUniverse.ALL)
        assertNull(status.of(preferences.current(), rule.id))
    }

    @Test fun `a count finishes while company pages keep arriving, and a new list says at once that it is counted`() = runBlocking {
        val list = MutableStateFlow("500")
        val said = ArrayList<String>()
        val pages = flow { var n = 0; while (true) { emit(n++); delay(20) } }
        val job = launch(Dispatchers.Default) {
            counted(list, { "counting $it" }, { pages }) { delay(100); "count of $it" }.collect { synchronized(said) { said += it } }
        }
        fun now() = synchronized(said) { said.toList() }
        suspend fun until(what: String) = withTimeoutOrNull(5_000) { while (what !in now()) delay(5) }
        until("count of 500")
        assertEquals(listOf("counting 500", "count of 500"), now().take(2))
        list.value = "ALL"
        until("count of ALL")
        assertEquals(listOf("counting ALL", "count of ALL"), now().dropWhile { "500" in it }.take(2))
        job.cancel()
    }
}

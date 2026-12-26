package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.scan.AlertState
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread

class ScanAlertStorageTest {

    @get:Rule val folder = TemporaryFolder()

    private val saved = java.util.concurrent.ConcurrentHashMap<String, Any?>()
    private val store by lazy { ScanAlertStore(File(folder.root, "scan_alerts")) }
    private fun preferences() = ScanPreferences(FakePreferences(saved), store)

    private fun rule(id: String, formula: String) = ScanRule(
        "custom:$id", id, emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query,
    )

    private fun scans(count: Int) = preferences().also { p -> repeat(count) { p.addCustom(rule("$it", "close > 1")) } }

    private val state = AlertState("f", LocalDate.of(2026, 3, 10), mapOf("A" to LocalDate.of(2026, 3, 9), "B" to LocalDate.of(2026, 3, 10)))
    private fun files() = File(folder.root, "scan_alerts").list().orEmpty().toList()

    @Test fun `the eleventh alert is refused and the ten stay`() {
        val preferences = scans(11)
        repeat(10) { assertNull(preferences.setAlert("custom:$it", ScanUniverse.NIFTY_500)) }
        assertNotNull(preferences.setAlert("custom:10", ScanUniverse.NIFTY_500))
        assertNull(preferences.setAlert("custom:3", ScanUniverse.FOLLOWED))
        assertEquals(10, preferences().current().alerts.size)
        preferences.removeAlert("custom:0")
        assertNull(preferences.setAlert("custom:10", ScanUniverse.ALL))
    }

    @Test fun `the limit names the scans that have alerts, and leaves them changeable`() {
        val p = scans(11)
        val ids = p.current().custom.map { it.id }
        ids.take(10).forEach { p.setAlert(it, ScanUniverse.FOLLOWED) }
        val why = p.current().alertRefusal(ids[10], ScanUniverse.FOLLOWED)!!
        assertTrue(why, "Alerts are on for 0, 1, 2" in why)
        org.junit.Assert.assertNull(p.current().alertRefusal(ids[0], ScanUniverse.NIFTY_50))
    }

    @Test fun `a scan that cannot alert there is refused with why`() {
        val preferences = preferences().apply { addCustom(rule("1", "pe < 20")) }
        assertNotNull(preferences.setAlert("custom:1", ScanUniverse.NIFTY_50))
        assertNull(preferences.setAlert("custom:1", ScanUniverse.FOLLOWED))
        assertNotNull(preferences.setAlert("custom:9", ScanUniverse.FOLLOWED))
        assertNull(preferences.setAlert(ScanRule.PRESETS.first().id, ScanUniverse.NIFTY_50))
    }

    @Test fun `undo brings a deleted scan's alert and state back, a restart without undo drops both`() {
        val preferences = scans(2)
        preferences.setAlert("custom:1", ScanUniverse.NIFTY_50)
        val alert = ScanAlert("custom:1", ScanUniverse.NIFTY_50)
        store.write(alert, state)
        val scan = preferences.current().custom[1]
        preferences.removeCustom(scan.id)
        assertTrue(preferences.current().activeAlerts().isEmpty())
        preferences.restoreCustom(scan, 1)
        assertEquals(listOf(alert), preferences.current().activeAlerts().map { it.second })
        assertEquals(state, store.read(alert))
        preferences.removeCustom(scan.id)
        assertTrue(preferences().current().alerts.isEmpty())
        assertTrue(files().isEmpty())
    }

    @Test fun `a deleted scan's entry gives up its room only when it is needed`() {
        val preferences = scans(11)
        repeat(10) { preferences.setAlert("custom:$it", ScanUniverse.NIFTY_50) }
        preferences.removeCustom("custom:0")
        assertNull(preferences.setAlert("custom:10", ScanUniverse.NIFTY_50))
        assertEquals(10, preferences.current().alerts.size)
    }

    @Test fun `off, or another list, forgets what was remembered, and a copy has no alert`() {
        val preferences = scans(1)
        preferences.setAlert("custom:0", ScanUniverse.NIFTY_50)
        val near = ScanAlert("custom:0", ScanUniverse.NIFTY_50)
        store.write(near, state)
        preferences.setAlert("custom:0", ScanUniverse.NIFTY_50)
        assertEquals(state, store.read(near))
        preferences.setAlert("custom:0", ScanUniverse.NIFTY_500)
        assertNull(store.read(near))
        val far = ScanAlert("custom:0", ScanUniverse.NIFTY_500)
        store.write(far, state)
        preferences.removeAlert("custom:0")
        assertTrue(files().isEmpty())
        // Written by a check that was still running.
        store.write(far, state)
        preferences.setAlert("custom:0", ScanUniverse.NIFTY_500)
        assertNull(store.read(far))
        preferences.duplicateCustom("custom:0")
        assertEquals(listOf(far), preferences.current().alerts)
    }

    @Test fun `an edit keeps the file, and its fingerprint asks for a fresh start`() {
        val preferences = scans(1)
        preferences.setAlert("custom:0", ScanUniverse.NIFTY_50)
        val alert = ScanAlert("custom:0", ScanUniverse.NIFTY_50)
        store.write(alert, state.copy(fingerprint = ScanAlerts.fingerprint(preferences.current().custom[0])))
        preferences.replaceCustom(rule("0", "close > 5"))
        kotlinx.coroutines.runBlocking { preferences.finishForgetting {} }
        assertTrue(ScanAlerts.needsBaseline(store.read(alert), preferences.current().custom[0]))
    }

    @Test fun `settings from before, and with a list this version does not know`() {
        saved["custom"] = "custom:1|Old||close > 1|NEUTRAL"
        saved["universe"] = "NIFTY_500"
        val old = preferences()
        assertTrue(old.current().alerts.isEmpty())
        assertEquals(1, old.current().custom.size)
        saved["alerts"] = "custom:1|NIFTY_9000\ncustom:1|ALL"
        assertEquals(listOf(ScanAlert("custom:1", ScanUniverse.ALL)), preferences().current().alerts)
        assertEquals("custom:1|Old||close > 1|NEUTRAL", saved["custom"])
        assertEquals(ScanUniverse.NIFTY_500, preferences().current().universe)
    }

    @Test fun `a broken or cut file is no state`() {
        val alert = ScanAlert("custom:1", ScanUniverse.ALL)
        assertNull(store.read(alert))
        assertTrue(store.write(alert, state))
        val file = File(folder.root, "scan_alerts").listFiles()!!.single()
        val whole = file.readText()
        for (end in 0 until whole.length) {
            file.writeText(whole.take(end))
            assertNull("cut at $end", store.read(alert))
        }
        file.writeText("nonsense\n")
        assertNull(store.read(alert))
        // A half file a killed app left beside it is not read, and goes at the next start.
        File(folder.root, "scan_alerts/alert1.part").writeText("scanalert 1\n")
        store.keepOnly(listOf(alert))
        assertEquals(listOf(file.name), files())
    }

    @Test fun `two writers at once leave one whole state`() {
        val alert = ScanAlert("custom:1", ScanUniverse.ALL)
        val both = listOf("x", "y").map { name -> state.copy(fingerprint = name, out = (0..500).associate { "$name$it" to state.session }) }
        both.map { own -> thread { repeat(30) { assertTrue(store.write(alert, own)) } } }.forEach { it.join() }
        assertTrue(store.read(alert) in both)
        assertEquals(1, files().size)
    }
}

package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.TrackedSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class SavedScanTest {

    private val stored = java.util.concurrent.ConcurrentHashMap<String, Any?>()
    private fun preferences() = ScanPreferences(FakePreferences(stored))

    private fun rule(id: String, formula: String, name: String = id) = ScanRule(
        "custom:$id", name, emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query,
    )

    private fun three() = preferences().also { p -> listOf("1", "2", "3").forEach { p.addCustom(rule(it, "close > 1")) } }

    @Test fun `a change keeps the id and the place, and says whether the conditions changed`() {
        val preferences = three()
        assertEquals(true, preferences.replaceCustom(rule("2", "close > 5", "Two")))
        assertEquals(false, preferences.replaceCustom(rule("2", "close > 5 sort by close top 3", "Other name")))
        assertNull(preferences.replaceCustom(rule("9", "close > 5")))
        val saved = preferences().current().custom
        assertEquals(listOf("custom:1", "custom:2", "custom:3"), saved.map { it.id })
        assertEquals("Other name", saved[1].name)
        assertFalse(preferences.isCurrent(rule("2", "close > 1")))
        assertTrue(preferences.isCurrent(saved[1]))
    }

    @Test fun `an undone delete returns to its place once`() {
        val preferences = three()
        val second = preferences.current().custom[1]
        preferences.removeCustom(second.id)
        preferences.restoreCustom(second, 1)
        preferences.restoreCustom(second, 1)
        assertEquals(listOf("1", "2", "3"), preferences().current().custom.map { it.name })
    }

    @Test fun `rename and duplicate`() {
        val preferences = three()
        preferences.renameCustom("custom:2", "  Dips ")
        preferences.renameCustom("custom:2", "  ")
        val first = preferences.duplicateCustom("custom:2")!!
        val second = preferences.duplicateCustom("custom:2")!!
        val saved = preferences().current().custom
        assertEquals(listOf("1", "Dips", "3", "Copy of Dips", "Copy of Dips"), saved.map { it.name })
        assertEquals(5, saved.map { it.id }.toSet().size)
        assertTrue(first.sameConditions(second))
        assertNull(preferences.duplicateCustom("custom:9"))
    }

    @Test fun `a formula that no longer parses is kept, and matches nothing`() {
        stored["custom"] = "custom:1|Old|BREAKOUT|wibble > 2|BULL\ncustom:2|Fine||close > 1|NEUTRAL"
        preferences().setMorningDigest(false)
        preferences().renameCustom("custom:1", "Older")
        val old = preferences().current().custom.first()
        assertEquals("wibble > 2", old.unreadable)
        assertEquals("Can't be read: wibble > 2", old.description.substringAfter("→ "))
        assertTrue(stored["custom"].toString().startsWith("custom:1|Older|BREAKOUT|wibble > 2|BULL\n"))

        val bars = List(120) { Candle(it * 86_400_000L, 10.0 + it, 11.0 + it, 9.0 + it, 10.0 + it, 1e6) }
        assertTrue(ScanEngine.run("X", bars, listOf(old)).isEmpty())
        val results = ScanResults.of(setOf("X"), mapOf("X" to bars), emptyMap(), listOf(old), emptyMap(), bars.last().openTimeMillis)
        assertEquals(0, results.judged(listOf(old)))
        assertEquals(ScanResults.UNREADABLE, results.emptyNote(old))
    }

    @Test fun `writes at once lose nothing`() {
        val preferences = preferences()
        (1..8).map { t -> thread { repeat(50) { preferences.addCustom(rule(preferences.nextCustomId().substringAfter(':'), "close > $t")) } } }.forEach { it.join() }
        val saved = preferences().current().custom
        assertEquals(400, saved.map { it.id }.toSet().size)
    }

    @Test fun `forgetting one scan's signals leaves the others`() {
        val values = HashMap<String, Any?>()
        val trading = TradingPreferences(FakePreferences(values))
        trading.track(listOf("custom:1", "custom:2").map { TrackedSignal("X", it, "n", ScanSide.BULL, 1L, 10.0) })
        trading.forgetTracked("custom:1")
        assertEquals(listOf("custom:2"), TradingPreferences(FakePreferences(values)).tracked.value.map { it.ruleId })
    }

    @Test fun `old records are forgotten even when the app dies after saving`() = kotlinx.coroutines.runBlocking {
        val preferences = three()
        preferences.replaceCustom(rule("2", "close > 5"))
        preferences.renameCustom("custom:3", "Renamed")
        // The app is killed here: the next start reads what was stored.
        val forgotten = ArrayList<String>()
        runCatching { preferences().finishForgetting { throw java.io.IOException() } }
        preferences().finishForgetting { forgotten += it }
        preferences().finishForgetting { forgotten += it }
        assertEquals(listOf("custom:2"), forgotten)
    }

    @Test fun `a check still running stores nothing for conditions that were replaced`() {
        val preferences = three()
        val trading = TradingPreferences(FakePreferences())
        val read = preferences.current().custom.associateBy { it.id }
        preferences.replaceCustom(rule("2", "close > 5"))
        trading.forgetTracked("custom:2")
        trading.track(read.keys.map { TrackedSignal("X", it, "n", ScanSide.BULL, 1L, 10.0) }) { preferences.isCurrent(read.getValue(it.ruleId)) }
        assertEquals(listOf("custom:1", "custom:3"), trading.tracked.value.map { it.ruleId }.sorted())
    }

    @Test fun `an edit made while an alert is noted as sent does not quiet the new conditions`() = kotlinx.coroutines.runBlocking {
        var current = true
        val keys = HashSet<String>()
        com.abhinavxt.newsforge.work.markAnnounced(
            // The edit lands here: the old keys are dropped, then ours is written.
            mark = { current = false; keys.clear(); keys += "old" },
            stillCurrent = { current },
            forget = { keys.clear() },
        )
        assertEquals(emptySet<String>(), keys)
    }

    @Test fun `notes on the session and on what was checked`() {
        val bars = List(5) { Candle(it * 86_400_000L, 10.0, 11.0, 9.0, 10.0, 1e6) }
        val up = rule("1", "close > 1")
        val none = rule("2", "close > 100")
        val results = ScanResults.of(setOf("A", "B"), mapOf("A" to bars, "B" to bars), emptyMap(), listOf(up, none), emptyMap(), bars.last().openTimeMillis)
        assertEquals("Checked all 2 stocks.", results.checkedNote(up))
        assertEquals("Checked all 2 stocks.", results.checkedNote(none))
        assertEquals("Nothing matches on 5 Jan.", results.emptyNote(none))
        assertEquals("Results for the session of 5 Jan.", results.sessionNote(offline = false))
        assertEquals("Offline. Results from the data on this phone, for the session of 5 Jan.", results.sessionNote(offline = true))
    }
}

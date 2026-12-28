package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.ui.scan.ScansUiState
import com.abhinavxt.newsforge.ui.scan.Scanned
import com.abhinavxt.newsforge.core.scan.ScanResults
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamedListsTest {

    private val values = HashMap<String, Any?>()
    private var ids = 0
    private fun store() = NamedLists(FakePreferences(values)) { "id${++ids}" }

    @Test fun `lists and their stocks survive a reload`() {
        val first = store()
        val banks = first.create("  My   banks ")!!
        first.add(banks, " sbin")
        first.add(banks, "M&M")
        first.add(banks, "SBIN")
        first.create("Empty")
        assertEquals(listOf("My banks" to listOf("SBIN", "M&M"), "Empty" to emptyList()), store().lists.value.map { it.name to it.symbols })
    }

    @Test fun `rename, remove and delete`() {
        val lists = store()
        val a = lists.create("A")!!
        lists.create("B")
        assertNull(lists.create("a"))
        assertNull(lists.create("   "))
        assertFalse(lists.rename(a, "b"))
        assertTrue(lists.rename(a, "a"))
        lists.add(a, "TCS")
        assertTrue(lists.remove(a, "tcs"))
        assertTrue(lists.delete(a))
        assertFalse(lists.add(a, "TCS"))
        assertEquals(listOf("B"), store().lists.value.map { it.name })
    }

    @Test fun `a line that does not read is kept`() {
        values["lists"] = "not json\n{\"i\":\"x\",\"n\":\"Kept\",\"s\":[\"TCS\"]}"
        val lists = store()
        assertEquals(listOf("Kept"), lists.lists.value.map { it.name })
        lists.create("New")
        assertTrue(lists.export().lines().contains("not json"))
    }

    @Test fun `restore adds what the phone lacks and leaves its own lists`() {
        val phone = store()
        val banks = phone.create("Banks")!!
        phone.add(banks, "SBIN")
        // The same id under another name: renamed here since the backup.
        val raw = "{\"i\":\"$banks\",\"n\":\"Old name\",\"s\":[\"PNB\"]}\n{\"i\":\"z\",\"n\":\"BANKS\",\"s\":[\"ICICIBANK\"]}"
        assertEquals(1, phone.restore(raw))
        assertEquals(listOf("Banks" to listOf("SBIN"), "Old name" to listOf("PNB")), phone.lists.value.map { it.name to it.symbols })
        assertEquals(2, phone.lists.value.map { it.id }.distinct().size)
        assertEquals(0, phone.restore(raw))
    }

    @Test fun `an own list is scanned alone, and a deleted or empty one holds nothing`() = runBlocking {
        val lists = store()
        val id = lists.create("Mine")!!
        suspend fun symbols(named: String?) =
            pageSymbols(ScanUniverse.FOLLOWED, named, lists.lists.value, { setOf("INFY") }, { emptyList() }, null)
        assertEquals(emptySet<String>(), symbols(id))
        lists.add(id, "TCS")
        assertEquals(setOf("TCS"), symbols(id))
        assertEquals(setOf("INFY"), symbols(null))
        lists.delete(id)
        assertEquals(emptySet<String>(), symbols(id))
    }

    @Test fun `the page says which chosen list was deleted, and the universe stays for digests`() {
        val prefs = FakePreferences()
        ScanPreferences(prefs).apply { setUniverse(ScanUniverse.NIFTY_50); setNamedList(ChosenList("gone", "Mine")) }
        val settings = ScanPreferences(prefs).current()
        assertEquals(ScanUniverse.NIFTY_50, settings.universe)
        val state = ScansUiState(settings = settings)
        assertEquals(ScanUniverse.FOLLOWED, state.list)
        assertEquals("gone", state.namedId)
        assertTrue(state.namedNote!!.contains("“Mine” has been deleted"))
        // A tapped alert's list is shown in its place.
        assertNull(state.copy(visiting = ScanUniverse.NIFTY_100).namedId)
        ScanPreferences(prefs).setUniverse(ScanUniverse.ALL)
        assertNull(ScanPreferences(prefs).current().namedList)
    }

    @Test fun `results of one own list are not shown for another or for the followed stocks`() {
        val found = Scanned(ScanUniverse.FOLLOWED, emptyList(), ScanResults(universe = 3, loaded = true), named = "a")
        assertEquals(3, found.shown(ScanUniverse.FOLLOWED, emptyList(), "a").universe)
        assertEquals(0, found.shown(ScanUniverse.FOLLOWED, emptyList(), "b").universe)
        assertEquals(0, found.shown(ScanUniverse.FOLLOWED, emptyList()).universe)
    }
}

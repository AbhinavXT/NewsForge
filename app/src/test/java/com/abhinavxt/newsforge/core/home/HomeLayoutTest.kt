package com.abhinavxt.newsforge.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLayoutTest {
    private val ids = listOf("active", "bullish", "bearish")

    private val known = listOf("NIFTY 50", "NIFTY BANK", "NIFTY IT", "NIFTY AUTO")

    private fun decode(raw: String?, listIds: List<String> = ids) = HomeLayout.decode(raw, listIds, known)

    private fun ids(items: List<HomeItem>) = items.map { it.id }

    @Test
    fun defaults() {
        val d = decode(null)
        assertEquals(HomeLayout.default(ids), d)
        assertEquals(HomeSection.entries.toList(), d.shownSections)
        assertEquals(listOf(HomeEvent.IPOS, HomeEvent.EARNINGS), d.shownEvents)
        assertEquals(HomeUniverse.Index("NIFTY 500"), d.universe)
        assertEquals(listOf("NIFTY 50", "NIFTY BANK"), d.indices)
        assertEquals("", d.chartSymbol)
        assertFalse(d.chartButton)
    }

    @Test
    fun roundTrips() {
        val changed = HomeLayout.default(ids).copy(
            sections = HomeLayout.show(HomeLayout.move(HomeLayout.default(ids).sections, "lists", true, HomeLayout.SECTION_IDS), "account", false),
            lists = listOf(HomeItem("bearish"), HomeItem("active", false), HomeItem("bullish")),
            indices = listOf("NIFTY IT", "NIFTY AUTO"),
            chartSymbol = "INFY",
            chartButton = false,
            pins = listOf(HomePin.Stock("INFY"), HomePin.Screen(PinScreen.BOARD), HomePin.Scan("custom:1")),
        )
        for (universe in listOf(HomeUniverse.Followed, HomeUniverse.Named("list-3"), HomeUniverse.Index("NIFTY 50"))) {
            val layout = changed.copy(universe = universe)
            assertEquals(layout, decode(layout.encode()))
        }
    }

    @Test
    fun unreadableFallsBackToDefault() {
        for (raw in listOf("", "nonsense", "[1]")) assertEquals(HomeLayout.default(ids), decode(raw))
        assertEquals(HomeLayout.default(ids), decode("{\"v\":1}"))
    }

    @Test
    fun anOlderStoreGainsNewRowsWhereTheyBelong() {
        val raw = """{"v":1,"lists":[["bearish",false],["active",true]],"sections":[["events",true],["lists",true]]}"""
        val d = decode(raw)
        // "bullish" follows "active" by default.
        assertEquals(listOf("bearish", "active", "bullish"), ids(d.lists))
        assertFalse(d.lists.first().visible)
        assertFalse(d.lists.last().visible)
        assertEquals(setOf("bullish"), d.newIds)
        assertEquals(listOf("indices", "pins", "account", "events", "lists"), ids(d.sections))
    }

    @Test
    fun aNewerStoreKeepsWhatIsNotKnownHere() {
        val raw = """{"v":9,"new":1,"sections":[["news",true],["lists",true]],"lists":[["scan:7",true],["active",true]],"universe":{"index":"NIFTY 1000"}}"""
        val d = decode(raw)
        assertEquals("news", d.sections.first { it.id == "news" }.id)
        assertEquals(HomeSection.entries.toSet(), d.shownSections.toSet())
        assertEquals(listOf("active"), HomeLayout.visible(d.lists, ids))
        assertEquals(setOf("bullish", "bearish"), d.newIds)
        assertEquals(HomeUniverse.DEFAULT, d.shownUniverse)
        val again = decode(d.encode())
        assertEquals(d.copy(newIds = emptySet()), again)
        assertTrue(again.encode().contains("NIFTY 1000"))
    }

    @Test
    fun newListsAreAppendedHiddenAndMarkedUntilSaved() {
        val saved = HomeLayout.default(ids).encode()
        val d = decode(saved, listOf("fresh") + ids)
        assertEquals(ids + "fresh", ids(d.lists))
        assertEquals(ids, HomeLayout.visible(d.lists, ids + "fresh"))
        assertEquals(setOf("fresh"), d.newIds)
        assertEquals(emptySet<String>(), decode(d.encode(), listOf("fresh") + ids).newIds)
    }

    @Test
    fun theDividendTabArrivesHiddenAndMarkedNew() {
        val raw = """{"v":1,"events":[["ipos",true],["earnings",true],["economy",false]]}"""
        val d = decode(raw)
        assertEquals(listOf(HomeEvent.IPOS, HomeEvent.EARNINGS), d.shownEvents)
        assertEquals(setOf("dividends"), d.newEventIds)
        assertEquals(emptySet<String>(), decode(d.encode()).newEventIds)
    }

    @Test
    fun aLayoutSavedBeforePinsLoadsUnchanged() {
        // As v1.26.0 wrote it.
        val raw = """{"v":1,"sections":[["indices",true],["events",true],["account",false],["lists",true]],""" +
            """"lists":[["bearish",true],["active",false],["bullish",true]],"events":[["economy",true],["ipos",false],["earnings",true]],""" +
            """"universe":{"followed":true},"indices":["NIFTY IT","NIFTY AUTO"],"chart":"INFY","chartButton":true}"""
        val d = decode(raw)
        assertEquals(emptyList<HomePin>(), d.pins)
        assertEquals(listOf("indices", "pins", "events", "account", "lists"), ids(d.sections))
        assertTrue(d.sections.first { it.id == "pins" }.visible)
        assertEquals(listOf(HomeItem("bearish"), HomeItem("active", false), HomeItem("bullish")), d.lists)
        assertEquals(listOf(HomeEvent.ECONOMY, HomeEvent.EARNINGS), d.shownEvents)
        assertEquals(HomeUniverse.Followed, d.universe)
        assertEquals(listOf("NIFTY IT", "NIFTY AUTO"), d.indices)
        assertEquals("INFY", d.chartSymbol)
        assertTrue(d.chartButton)
        assertEquals(emptySet<String>(), d.newIds)
    }

    @Test
    fun unknownPinsSurviveASave() {
        val raw = """{"pins":[{"alert":"7"},{"stock":"INFY"}]}"""
        val saved = decode(decode(raw).encode())
        assertEquals(listOf(HomePin.Unknown("""{"alert":"7"}"""), HomePin.Stock("INFY")), saved.pins)
        assertTrue(saved.encode().contains("""{"alert":"7"}"""))
    }

    @Test
    fun headerIndicesMustBeKnown() {
        fun header(json: String) = decode("""{"indices":$json}""").indices
        assertEquals(listOf("NIFTY IT"), header("""["GONE","NIFTY IT"]"""))
        assertEquals(listOf("NIFTY IT", "NIFTY AUTO"), header("""["NIFTY IT","NIFTY IT","NIFTY AUTO","NIFTY 50"]"""))
        assertEquals(HomeLayout.DEFAULT_INDICES, header("""["GONE",null]"""))
    }

    @Test
    fun jsonNullIsNotAWord() {
        val d = decode("""{"chart":null,"indices":[null,null],"lists":[[null,true],["active",true]],"universe":{"list":null}}""")
        assertEquals(HomeLayout.DEFAULT_CHART, d.chartSymbol)
        assertEquals(HomeLayout.DEFAULT_INDICES, d.indices)
        assertEquals(ids, ids(d.lists))
        assertEquals(HomeUniverse.DEFAULT, d.shownUniverse)
    }

    @Test
    fun movingPassesOverUnknownRowsAndStopsAtTheEnds() {
        val items = listOf(HomeItem("active"), HomeItem("gone"), HomeItem("bullish"))
        assertEquals(listOf("bullish", "gone", "active"), ids(HomeLayout.move(items, "bullish", true, ids)))
        assertEquals(listOf("bullish", "gone", "active"), ids(HomeLayout.move(items, "active", false, ids)))
        assertEquals(items, HomeLayout.move(items, "active", true, ids))
        assertEquals(items, HomeLayout.move(items, "bullish", false, ids))
        assertEquals(items, HomeLayout.move(items, "absent", true, ids))
    }
}

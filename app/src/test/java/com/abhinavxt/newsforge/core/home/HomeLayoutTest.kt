package com.abhinavxt.newsforge.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeLayoutTest {
    private val ids = listOf("active", "bullish", "bearish")

    private fun ids(items: List<HomeItem>) = items.map { it.id }

    @Test
    fun defaults() {
        val d = HomeLayout.decode(null, ids)
        assertEquals(HomeLayout.default(ids), d)
        assertEquals(HomeSection.entries.toList(), d.shownSections)
        assertEquals(listOf(HomeEvent.IPOS, HomeEvent.EARNINGS), d.shownEvents)
        assertEquals(HomeUniverse.Index("NIFTY 500"), d.universe)
        assertEquals(listOf("NIFTY 50", "NIFTY BANK"), d.indices)
        assertEquals("NIFTY 50", d.chartSymbol)
    }

    @Test
    fun roundTrips() {
        val changed = HomeLayout.default(ids).copy(
            sections = HomeLayout.show(HomeLayout.move(HomeLayout.default(ids).sections, "lists", true, HomeLayout.SECTION_IDS), "account", false),
            lists = listOf(HomeItem("bearish"), HomeItem("active", false), HomeItem("bullish")),
            indices = listOf("NIFTY IT", "NIFTY AUTO"),
            chartSymbol = "INFY",
            chartButton = false,
        )
        for (universe in listOf(HomeUniverse.Followed, HomeUniverse.Named("Banks | \"mine\""), HomeUniverse.Index("NIFTY 50"))) {
            val layout = changed.copy(universe = universe)
            assertEquals(layout, HomeLayout.decode(layout.encode(), ids))
        }
    }

    @Test
    fun unreadableFallsBackToDefault() {
        for (raw in listOf("", "nonsense", "[1]")) assertEquals(HomeLayout.default(ids), HomeLayout.decode(raw, ids))
        assertEquals(HomeLayout.default(ids), HomeLayout.decode("{\"v\":1}", ids))
    }

    @Test
    fun anOlderStoreGainsNewRowsWhereTheyBelong() {
        val raw = """{"v":1,"lists":[["bearish",false],["active",true]],"sections":[["events",true],["lists",true]]}"""
        val d = HomeLayout.decode(raw, ids)
        // "bullish" follows "active" by default.
        assertEquals(listOf("bearish", "active", "bullish"), ids(d.lists))
        assertFalse(d.lists.first().visible)
        assertEquals(listOf("indices", "account", "events", "lists"), ids(d.sections))
    }

    @Test
    fun aNewerStoreKeepsWhatIsNotKnownHere() {
        val raw = """{"v":9,"new":1,"sections":[["news",true],["lists",true]],"lists":[["scan:7",true],["active",true]],"universe":{"index":"NIFTY 1000"}}"""
        val d = HomeLayout.decode(raw, ids)
        assertEquals("news", d.sections.first { it.id == "news" }.id)
        assertEquals(listOf(HomeSection.INDICES, HomeSection.ACCOUNT, HomeSection.LISTS, HomeSection.EVENTS).toSet(), d.shownSections.toSet())
        assertEquals(listOf("active", "bullish", "bearish"), HomeLayout.visible(d.lists, ids))
        assertEquals(HomeUniverse.DEFAULT, d.universe)
        assertEquals(d, HomeLayout.decode(d.encode(), ids))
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

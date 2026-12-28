package com.abhinavxt.newsforge.core.home

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomePinsTest {
    private val scans = HomePin.Screen(PinScreen.SCANS)
    private val infy = HomePin.Stock("INFY")
    private val later = HomePin.Unknown("""{"alert":"7"}""")

    private fun decode(raw: String) = HomePins.decode(JSONArray(raw))

    private fun stocks(n: Int) = (1..n).map { HomePin.Stock("S$it") }

    private fun lists(n: Int) = (1..n).map { HomePin.NamedList("list-$it") }

    @Test
    fun everyKindRoundTrips() {
        val pins = PinScreen.entries.map { HomePin.Screen(it) } +
            listOf(HomePin.Scan("custom:1"), HomePin.NamedList("list-3"), HomePin.Stock("M&M"), HomePin.Stock("BAJAJ-AUTO"))
        assertEquals(pins, HomePins.decode(JSONArray(HomePins.encode(pins).toString())))
    }

    @Test
    fun screenIdsAreUnique() {
        assertEquals(PinScreen.entries.size, PinScreen.entries.map { it.id }.distinct().size)
    }

    @Test
    fun whatIsNotReadHereIsKeptAsItWas() {
        val rows = listOf(
            """{"alert":"7"}""",
            """{"screen":"futures"}""",
            """{"stock":"not a symbol"}""",
            """{"scan":null}""",
            """{"list":5}""",
            "{}",
        )
        val pins = decode(rows.joinToString(",", "[", "]"))
        assertEquals(rows.size, pins.size)
        assertEquals(emptyList<HomePin>(), HomePins.shown(pins))
        assertEquals(pins, HomePins.decode(JSONArray(HomePins.encode(pins).toString())))
    }

    @Test
    fun aStockRowWithMoreThanWeReadIsStillThatStock() {
        val pins = decode("""[{"stock":"infy","note":"x"}]""")
        assertEquals("stock:INFY", pins.single().key)
        assertEquals(pins, HomePins.shown(pins))
        assertEquals("Already pinned.", HomePins.refusal(pins, infy))
        assertNotNull(HomePins.refusal(stocks(7) + pins, HomePin.Stock("TCS")))
        assertEquals("x", HomePins.encode(pins).getJSONObject(0).getString("note"))
        assertEquals(emptyList<HomePin>(), HomePins.unpin(pins, infy.key))
    }

    @Test
    fun badRowsAndRepeatsAreDropped() {
        assertEquals(listOf(infy), decode("""[1,"scans",null,[],{"stock":"infy"},{"stock":"INFY"}]"""))
        assertEquals(emptyList<HomePin>(), HomePins.decode(null))
    }

    @Test
    fun symbolsAreCheckedAndUpperCased() {
        assertEquals(infy, HomePins.stock(" infy "))
        for (bad in listOf("", "  ", "TATA MOTORS", "A.B", "A".repeat(21))) assertNull(HomePins.stock(bad))
        assertNotNull(HomePins.stock("A".repeat(20)))
        assertNotNull(HomePins.refusal(emptyList(), HomePin.Stock("infy")))
    }

    @Test
    fun duplicatesAreRefused() {
        val pins = HomePins.pin(HomePins.pin(emptyList(), scans), infy)
        assertEquals(listOf(scans, infy), pins)
        assertEquals("Already pinned.", HomePins.refusal(pins, HomePin.Stock("INFY")))
        assertEquals(pins, HomePins.pin(pins, scans))
    }

    @Test
    fun atMostTwelveAndUnknownOnesTakeNoRoom() {
        val eleven = lists(11) + later
        val twelve = HomePins.pin(eleven, scans)
        assertEquals(eleven + scans, twelve)
        assertNotNull(HomePins.refusal(twelve, infy))
        assertEquals(twelve, HomePins.pin(twelve, infy))
    }

    @Test
    fun atMostEightStocks() {
        val eight = stocks(8)
        assertNotNull(HomePins.refusal(eight, infy))
        assertNull(HomePins.refusal(eight, scans))
    }

    @Test
    fun aStoredListOverTheCapIsKept() {
        assertEquals(lists(14), HomePins.decode(HomePins.encode(lists(14))))
    }

    @Test
    fun unpinAndMove() {
        val pins = listOf(scans, later, infy)
        assertEquals(listOf(later, infy), HomePins.unpin(pins, scans.key))
        assertEquals(listOf(infy, later, scans), HomePins.move(pins, infy.key, true))
        assertEquals(listOf(infy, later, scans), HomePins.move(pins, scans.key, false))
        assertEquals(pins, HomePins.move(pins, scans.key, true))
        assertEquals(pins, HomePins.move(pins, infy.key, false))
        assertEquals(pins, HomePins.move(pins, "stock:GONE", true))
    }
}

package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.kite.Kite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DayPnlTest {
    private val e = 1e-9
    private val json = javaClass.getResource("/kite/positions.json")!!.readText()
    private val open = Kite.positions(json)
    private val closed = Kite.closedPositions(json)

    private fun card(json: String, prices: Map<String, HomePrice> = emptyMap(), readToday: Boolean = true) =
        AccountSummary.zerodha(emptyList(), Kite.positions(json) + Kite.closedPositions(json), null, prices, readToday).positions

    @Test
    fun openAndClosedAreToldApart() {
        assertEquals(listOf("LONGCO", "SHORTCO"), open.map { it.symbol })
        assertEquals(listOf("DONECO"), closed.map { it.symbol })
        assertEquals(-240.25, closed.single().m2m!!, e)
    }

    @Test
    fun todayTakesInWhatWasClosed() {
        val p = card(json)!!
        assertEquals(2, p.count)
        assertEquals(170.0, p.openPnl!!, e)
        // 20.5 on the long, 50 on the short, -240.25 on what was closed.
        assertEquals(-169.75, p.dayPnl!!, e)
    }

    @Test
    fun aNewerPriceMovesLongAndShort() {
        val prices = mapOf("LONGCO" to HomePrice(115.0), "SHORTCO" to HomePrice(194.0), "DONECO" to HomePrice(1.0))
        val p = card(json, prices)!!
        assertEquals(-169.75 + 10 * 3 - 5 * 4, p.dayPnl!!, e)
        assertEquals(170.0 + 10 * 3 - 5 * 4, p.openPnl!!, e)
    }

    @Test
    fun aMissingFigureIsNotKnownRatherThanNothing() {
        for (figure in listOf(""","m2m":20.5""", ""","m2m":-240.25""")) {
            val p = card(json.replace(figure, ""))!!
            assertNull(p.dayPnl)
            assertEquals(170.0, p.openPnl!!, e)
        }
        assertNull(card(json.replace(""""m2m":50""", """"m2m":null"""))!!.dayPnl)
    }

    @Test
    fun everythingClosedStillShowsTheDay() {
        val p = AccountSummary.zerodha(emptyList(), closed, null).positions!!
        assertEquals(0, p.count)
        assertEquals(0.0, p.openPnl!!, e)
        assertEquals(-240.25, p.dayPnl!!, e)
    }

    @Test
    fun theMultiplierCarriesAMoveOn() {
        val cds = """{"data":{"net":[{"tradingsymbol":"USDINR","exchange":"CDS","quantity":-2,"multiplier":1000,"average_price":84,"last_price":83.5,"pnl":1000,"m2m":400}]}}"""
        val p = card(cds, mapOf("USDINR" to HomePrice(83.25)))!!
        assertEquals(1500.0, p.openPnl!!, e)
        assertEquals(900.0, p.dayPnl!!, e)
    }

    @Test
    fun openAndClosedAreToldApart() {
        assertEquals(listOf("LONGCO", "SHORTCO"), open.map { it.symbol })
        assertEquals(listOf("DONECO"), closed.map { it.symbol })
        assertEquals(-240.25, closed.single().m2m!!, e)
    }

    @Test
    fun todayTakesInWhatWasClosed() {
        val p = card(json)!!
        assertEquals(2, p.count)
        assertEquals(170.0, p.openPnl!!, e)
        // 20.5 on the long, 50 on the short, -240.25 on what was closed.
        assertEquals(-169.75, p.dayPnl!!, e)
    }

    @Test
    fun aNewerPriceMovesLongAndShort() {
        val prices = mapOf("LONGCO" to HomePrice(115.0), "SHORTCO" to HomePrice(194.0), "DONECO" to HomePrice(1.0))
        val p = card(json, prices)!!
        assertEquals(-169.75 + 10 * 3 - 5 * 4, p.dayPnl!!, e)
        assertEquals(170.0 + 10 * 3 - 5 * 4, p.openPnl!!, e)
    }

    @Test
    fun aMissingFigureIsNotKnownRatherThanNothing() {
        for (figure in listOf(""","m2m":20.5""", ""","m2m":-240.25""")) {
            val p = card(json.replace(figure, ""))!!
            assertNull(p.dayPnl)
            assertEquals(170.0, p.openPnl!!, e)
        }
        assertNull(card(json.replace(""""m2m":50""", """"m2m":null"""))!!.dayPnl)
    }

    @Test
    fun everythingClosedStillShowsTheDay() {
        val p = AccountSummary.zerodha(emptyList(), closed, null).positions!!
        assertEquals(0, p.count)
        assertEquals(0.0, p.openPnl!!, e)
        assertEquals(-240.25, p.dayPnl!!, e)
    }

    @Test
    fun anEarlierDaysReadIsNotToday() {
        assertNull(card(json, readToday = false)!!.dayPnl)
        assertNull(card("""{"data":{"net":[],"day":[]}}"""))
    }
}

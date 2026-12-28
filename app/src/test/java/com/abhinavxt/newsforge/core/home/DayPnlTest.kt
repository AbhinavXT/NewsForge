package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class DayPnlTest {
    private val e = 1e-9
    private val json = javaClass.getResource("/kite/positions.json")!!.readText()
    private val open = Kite.positions(json)
    private val closed = Kite.closedPositions(json)

    private fun card(json: String, prices: Map<String, HomePrice> = emptyMap(), read: Long? = null, now: Long? = null) =
        AccountSummary.zerodha(emptyList(), Kite.positions(json) + Kite.closedPositions(json), null, prices, read, now).positions

    /** December 2026 in IST: the 24th is a Thursday, the 26th a Saturday, the 28th a Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, MarketClock.ZONE).toInstant().toEpochMilli()

    private fun check(now: Long, today: Boolean, read: Long = now) {
        val p = card(json, read = read, now = now)!!
        assertEquals(today, p.dayIsToday)
        assertEquals(-169.75, p.dayPnl!!, e)
    }

    @After
    fun noHolidays() {
        MarketClock.holidays = emptySet()
    }

    @Test
    fun aNormalDayIsTodayFromTheOpen() {
        check(at(28, 9, 15), true)
        check(at(28, 20), true)
        check(at(28, 9, 14), false)
        // Read before the open, seen after it: the figure is Thursday's or Friday's.
        check(at(28, 10), false, read = at(28, 9))
    }

    @Test
    fun theWeekendTwoInTheMorningAndAHolidayAreTheLastSession() {
        check(at(26, 11), false)
        check(at(27, 23), false)
        check(at(29, 2), false)
        MarketClock.holidays = setOf(LocalDate.of(2026, 12, 25))
        check(at(25, 11), false)
        check(at(28, 8), false, read = at(24, 16))
    }

    @Test
    fun aReadOlderThanTheLastSessionIsNotKnown() {
        assertNull(card(json, read = at(23, 16), now = at(28, 10))!!.dayPnl)
    }

    @Test
    fun aLaterSessionsPriceDoesNotMoveTheLastSessionsFigure() {
        val prices = mapOf("LONGCO" to HomePrice(115.0, atMillis = at(28, 10)))
        val p = card(json, prices, read = at(25, 16), now = at(28, 10))!!
        assertEquals(-169.75, p.dayPnl!!, e)
        assertEquals(200.0, p.openPnl!!, e)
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
    fun noPositionsNoCard() {
        assertNull(card("""{"data":{"net":[],"day":[]}}"""))
    }
}

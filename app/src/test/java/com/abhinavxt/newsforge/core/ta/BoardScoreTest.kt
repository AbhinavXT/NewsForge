package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.desk.BoardSide
import com.abhinavxt.newsforge.core.desk.OiRead
import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.sin

/** Figures worked out from TickerForge's `board.py` constants. */
class BoardScoreTest {

    private val bull = BoardSide.BULL
    private val bear = BoardSide.BEAR

    private fun bar(t: Int, o: Double, c: Double, hi: Double = maxOf(o, c) + 0.2, lo: Double = minOf(o, c) - 0.2) =
        Candle(t * 300_000L, o, hi, lo, c, 1000.0)

    /** A range, then a steady run up with one displacement, so ADX is well clear of choppy. */
    private fun trend(): List<Candle> {
        val out = ArrayList<Candle>()
        var prev = 100.0
        for (i in 0 until 30) {
            val c = 100.0 + 0.8 * sin((i + 1) * 2 * PI / 8)
            out += bar(i, prev, c)
            prev = c
        }
        out += bar(30, 100.6, 100.0, hi = 100.8, lo = 99.7)
        out += bar(31, 100.0, 104.0, hi = 104.2, lo = 99.9)
        for (k in 0 until 30) out += bar(32 + k, 104 + k * 0.5, 104.5 + k * 0.5)
        return out
    }

    @Test
    fun `choppy and unknown ADX score nothing`() {
        assertEquals(0, BoardScore.score(bull, 3.0, OiRead.LONG_BUILDUP, 3.0, 17.9, 1.0))
        assertEquals(0, BoardScore.score(bull, 3.0, OiRead.LONG_BUILDUP, 3.0, null, 1.0))
    }

    @Test
    fun `components carry their weights`() {
        assertEquals(100, BoardScore.score(bull, 3.0, OiRead.LONG_BUILDUP, 3.0, 40.0, 1.0))
        // 30*0.5 + 20*0.6 + 15*0.5 + 15*0.5 + 20*0.25 = 47
        assertEquals(47, BoardScore.score(bull, 1.5, OiRead.SHORT_COVERING, 2.0, 29.0, 0.25))
        // Only the OI component: 20*1.0 for a bear in a short build-up, 20*0 for a bull.
        assertEquals(20, BoardScore.score(bear, null, OiRead.SHORT_BUILDUP, null, 18.0, 0.0))
        assertEquals(0, BoardScore.score(bull, null, OiRead.SHORT_BUILDUP, null, 18.0, 0.0))
        // Unknown earns 20*0.3.
        assertEquals(6, BoardScore.score(bull, null, null, 0.5, 18.0, 0.0))
    }

    @Test
    fun `unknown open interest gives no read`() {
        assertNull(BoardScore.oiRead(1.0, null))
        assertNull(BoardScore.oiRead(null, 1.0))
        assertEquals(OiRead.LONG_BUILDUP, BoardScore.oiRead(0.0, 0.0))
        assertEquals(OiRead.LONG_UNWINDING, BoardScore.oiRead(-1.0, -1.0))
        assertNull(BoardScore.analyze("X", trend(), 119.0, 2.0, null).row!!.oiRead)
    }

    @Test
    fun `the side with a live block wins`() {
        val bars = trend()
        val row = BoardScore.analyze("X", bars, bars.last().close, 2.0, 5.0).row!!
        assertEquals(bull, row.side)
        assertNotNull(row.orderBlockTop)
    }

    @Test
    fun `equal scores go to the day's direction`() {
        // No displacement either way: a straight drift has a trend but no block, and unknown OI scores both alike.
        val drift = List(60) { bar(it, 100 + it * 0.3, 100.3 + it * 0.3) }
        assertEquals(bull, BoardScore.analyze("X", drift, 118.0, 1.0, null).row!!.side)
        assertEquals(bear, BoardScore.analyze("X", drift, 118.0, -1.0, null).row!!.side)
        val up = BoardScore.analyze("X", drift, 118.0, 1.0, null).row!!
        // Halved for having no block: round((20*0.3 + 15) / 2) = 10, half to even.
        assertNull(up.orderBlockTop)
        assertEquals(10, up.score)
    }

    @Test
    fun `ranking, breadth and sector flow`() {
        val base = BoardScore.analyze("X", trend(), 119.0, 1.0, null).row!!
        fun scored(s: String, score: Int, change: Double, side: BoardSide = bull) =
            BoardScore.Scored(s, change, base.copy(symbol = s, side = side, score = score, changePercent = change))
        val all = listOf(
            scored("A", 50, 1.0), scored("B", 70, 0.5), scored("C", 50, -3.0),
            scored("D", 40, -2.0, bear), BoardScore.Scored("E", 4.0, null),
        )
        val board = BoardScore.snapshot(all, 1L, true, { if (it == "E") "IT" else null })
        assertEquals(listOf("B", "C", "A"), board.bull.map { it.symbol })
        assertEquals(listOf(1, 2, 3), board.bull.map { it.rank })
        assertEquals(listOf(3, 1, 1), listOf(board.bullCount, board.choppyCount, board.bearCount))
        assertEquals(listOf("IT", "Unclassified"), board.sectors.map { it.name })
        assertEquals(-0.88, board.sectors[1].changePercent, 1e-9)
        assertEquals(2, BoardScore.rank(all, bull, top = 2).size)
    }

    @Test
    fun `quotes carry price, previous close and open interest`() {
        val json = """{"data":{"NSE:M&M":{"last_price":101.5,"ohlc":{"close":100},"last_trade_time":"2026-12-24 15:29:59"},
            "NFO:M&M26DECFUT":{"last_price":102,"oi":1500,"ohlc":{"close":0}},"NSE:DEAD":{"last_price":0}}}"""
        val quotes = Kite.quotes(json)
        assertEquals(setOf("NSE:M&M", "NFO:M&M26DECFUT"), quotes.keys)
        val share = quotes.getValue("NSE:M&M")
        assertEquals(100.0, share.previousClose!!, 1e-9)
        assertNull(share.openInterest)
        assertEquals(at("2026-12-24T15:29:59"), share.lastTradeMillis)
        assertEquals(1500L, quotes.getValue("NFO:M&M26DECFUT").openInterest)
        assertNull(quotes.getValue("NFO:M&M26DECFUT").previousClose)
    }

    @Test
    fun `futures names come from the instrument list`() {
        val csv = "instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange\n" +
            "1,1,SBIN26DECFUT,\"SBIN\",0,2026-12-29,0,0.05,750,FUT,NFO-FUT,NFO\n" +
            "2,2,SBIN26DEC800CE,\"SBIN\",0,2026-12-29,800,0.05,750,CE,NFO-OPT,NFO\n"
        assertEquals(mapOf("SBIN" to mapOf("2026-12-29" to "SBIN26DECFUT")), Kite.futures(csv))
    }

    @Test
    fun `open interest is compared over the same expiries`() {
        val oi = FuturesOi("X", 100.0, 1.0, 1000, 200, 1e8, false, mapOf("a" to 900L, "b" to 100L))
        val thu = LocalDate.of(2026, 12, 17)
        val fri = thu.plusDays(1)
        assertEquals(10.0, oi.oiChangePercentAt(thu, fri, mapOf("a" to 950L, "b" to 150L, "c" to 9999L))!!, 1e-9)
        // Over the weekend the file is still the session before.
        assertNotNull(oi.oiChangePercentAt(fri, fri.plusDays(3), mapOf("a" to 900L, "b" to 100L)))
        // The file already covers the session: its own change, 200 on 800.
        assertEquals(25.0, oi.oiChangePercentAt(fri, fri, emptyMap())!!, 1e-9)
        assertNull(oi.oiChangePercentAt(thu, fri, mapOf("a" to 950L)))
        assertNull(oi.oiChangePercentAt(thu.minusDays(1), fri, mapOf("a" to 950L, "b" to 150L)))
    }

    @Test
    fun `an expired contract is left out the day after expiry`() {
        val tue = LocalDate.of(2026, 12, 29)
        val wed = tue.plusDays(1)
        val oi = FuturesOi("X", 100.0, 1.0, 1000, 0, 1e8, false, mapOf("2026-12-29" to 600L, "2027-01-26" to 400L))
        // Only January remains: 400 before, 500 now.
        assertEquals(25.0, oi.oiChangePercentAt(tue, wed, mapOf("2027-01-26" to 500L))!!, 1e-9)
        assertNull(oi.oiChangePercentAt(tue, wed, emptyMap()))
        val expired = oi.copy(expiryOi = mapOf("2026-12-29" to 600L))
        assertNull(expired.oiChangePercentAt(tue, wed, mapOf("2027-01-26" to 500L)))
    }

    private fun at(text: String) = LocalDateTime.parse(text).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun `stored bars are fetched again only for what is missing`() {
        fun session(day: Int) = Candle(at("2026-12-${day}T15:25:00"), 1.0, 1.0, 1.0, 1.0, 1.0)
        val held = listOf(18, 21, 22, 23, 24).map(::session)
        // Friday the 25th is taken as an ordinary day here; Saturday covers it once its bar is held.
        assertNull(BoardBars.daysToFetch(held + session(25), at("2026-12-26T10:00:00"), at("2026-12-25T15:31:00")))
        assertEquals(2, BoardBars.daysToFetch(held, at("2026-12-25T11:00:00"), null))
        assertEquals(9, BoardBars.daysToFetch(held.takeLast(2), at("2026-12-25T11:00:00"), null))
        assertEquals(5, BoardBars.lastSessions(held + session(25)).size)
        assertTrue(BoardBars.daysToFetch(emptyList(), 0L, null) == 9)
    }

    @Test
    fun `a bar that may have been forming is fetched once after the close`() {
        // 2026-12-24 is a Thursday; its 15:25 bar finishes at the 15:30 close.
        val held = listOf(18, 21, 22, 23, 24).map { Candle(at("2026-12-${it}T15:25:00"), 1.0, 1.0, 1.0, 1.0, 1.0) }
        val evening = at("2026-12-24T16:00:00")
        assertEquals(1, BoardBars.daysToFetch(held, evening, at("2026-12-24T15:28:00")))
        assertEquals(1, BoardBars.daysToFetch(held, evening, null))
        assertNull(BoardBars.daysToFetch(held, evening, at("2026-12-24T15:30:00")))
        // In the session the newest bar is always moving.
        assertEquals(1, BoardBars.daysToFetch(held, at("2026-12-24T15:29:00"), at("2026-12-24T15:28:00")))
    }

    @Test
    fun `the day's change is close against the previous session's close`() {
        fun close(time: String, c: Double) = Candle(at(time), c, c, c, c, 1.0)
        val bars = listOf(
            close("2026-12-23T15:25:00", 200.0),
            close("2026-12-24T09:15:00", 180.0),
            close("2026-12-24T15:25:00", 190.0),
        )
        assertEquals(-5.0, BoardBars.dayChangePercent(bars)!!, 1e-9)
        assertNull(BoardBars.dayChangePercent(bars.drop(1)))
        assertNull(BoardBars.dayChangePercent(emptyList()))
    }

    @Test
    fun `reversal needs the block near and open interest or a sweep behind the side`() {
        val block = OrderBlock(true, 101.0, 99.0, 0, 1, 0L, 2.0)
        fun trap(bullish: Boolean, index: Int) = LiquidityTrap(index, 0L, 99.0, LiquidityKind.EQL, bullish, 98.0)
        fun at(oi: OiRead?, traps: List<LiquidityTrap> = emptyList(), distance: Double = 0.5) =
            BoardScore.reversal(bull, block, distance, oi, traps, 100)
        // OI support for a bull: 1.0 and 0.6 pass the 0.6 floor, 0.1 does not.
        assertTrue(at(OiRead.LONG_BUILDUP))
        assertTrue(at(OiRead.SHORT_COVERING))
        assertFalse(at(OiRead.LONG_UNWINDING))
        assertFalse(at(OiRead.LONG_BUILDUP, distance = 0.51))
        // A sweep within the last 12 of 100 bars: index 88 counts, 87 does not.
        assertTrue(at(null, listOf(trap(true, 88))))
        assertFalse(at(null, listOf(trap(true, 87))))
        assertFalse(at(null, listOf(trap(false, 99))))
        assertFalse(BoardScore.reversal(bull, null, 0.0, OiRead.LONG_BUILDUP, emptyList(), 100))
    }

    @Test
    fun `proximity fades from the block's near edge over three ATRs`() {
        val block = OrderBlock(true, 101.0, 99.0, 0, 1, 0L, 2.0)
        assertEquals(BoardScore.Proximity(1.0, 0.0, 0.0), BoardScore.proximity(100.0, block, 2.0))
        // 104 is 3 above the top: 1.5 ATRs, half the credit, and -3/104 in price.
        val above = BoardScore.proximity(104.0, block, 2.0)
        assertEquals(0.5, above.credit, 1e-9)
        assertEquals(1.5, above.distanceAtr!!, 1e-9)
        assertEquals(-2.884615, above.distancePercent!!, 1e-6)
        // 96 is 3 below the bottom.
        assertEquals(3.125, BoardScore.proximity(96.0, block, 2.0).distancePercent!!, 1e-9)
        assertEquals(0.0, BoardScore.proximity(120.0, block, 2.0).credit, 0.0)
        assertNull(BoardScore.proximity(100.0, block, null).distanceAtr)
    }

    @Test
    fun `volume ratio is the last bar over the twenty before it`() {
        // Twenty bars of 1000 after one outside the window, then 2500.
        val bars = listOf(bar(0, 1.0, 1.0).copy(volume = 9e9)) + List(20) { bar(it + 1, 1.0, 1.0) } +
            bar(21, 1.0, 1.0).copy(volume = 2500.0)
        assertEquals(2.5, BoardScore.volumeRatio(bars)!!, 1e-9)
        assertNull(BoardScore.volumeRatio(bars.takeLast(20)))
    }

    @Test
    fun `the block is the range of the last down bar before the displacement`() {
        // Bar 30 of the series: open 100.6, close 100.0, high 100.8, low 99.7.
        val row = BoardScore.analyze("X", trend(), 119.0, 2.0, 5.0).row!!
        assertEquals(100.8, row.orderBlockTop!!, 1e-9)
        assertEquals(99.7, row.orderBlockBottom!!, 1e-9)
    }
}

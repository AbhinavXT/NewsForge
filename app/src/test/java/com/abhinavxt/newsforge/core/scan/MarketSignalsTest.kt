package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class MarketSignalsTest {

    private fun row(symbol: String, last: Double, change: Double, dayHigh: Double, yearHigh: Double, dayLow: Double = last - 1, yearLow: Double = 1.0) =
        mapOf(
            "symbol" to symbol, "lastPrice" to "$last", "pChange" to "$change",
            "dayHigh" to "$dayHigh", "yearHigh" to "$yearHigh", "dayLow" to "$dayLow",
            "yearLow" to "$yearLow", "totalTradedVolume" to "1,000",
        )

    private fun market(): List<Map<String, String?>> =
        listOf(mapOf("symbol" to "NIFTY 500", "lastPrice" to "100")) +
            (0 until 25).map { row("S$it", 100.0, 0.5, 101.0, 150.0) } +
            row("HIGH", 200.0, 6.0, 201.0, 201.0) +
            row("LOW", 50.0, -7.0, 52.0, 90.0, dayLow = 49.0, yearLow = 49.0) +
            row("NEAR", 148.0, 1.0, 148.5, 150.0)

    @Test
    fun moversFindNewExtremesAndSuperMoves() {
        val m = MarketMoversBuilder.fromRows(market(), "NIFTY 500", 0L)!!
        assertEquals(28, m.constituents)
        assertEquals(listOf("HIGH"), m.newHighs.map { it.symbol })
        assertEquals(listOf("LOW"), m.newLows.map { it.symbol })
        assertEquals(listOf("HIGH"), m.gainers.map { it.symbol })
        assertEquals(listOf("LOW"), m.losers.map { it.symbol })
        assertTrue("NEAR" in m.nearHighs.map { it.symbol })
        assertFalse("NIFTY 500" in MarketMoversBuilder.members(market(), "NIFTY 500"))
    }

    @Test
    fun thinResponseIsNotAMarket() {
        assertNull(MarketMoversBuilder.fromRows(market().take(5), "NIFTY 500", 0L))
    }

    @Test
    fun newsMoversNeedVolumeAndARecentStory() {
        val now = 10L * 24 * 60 * 60 * 1000
        val stories = listOf(
            NewsMovers.Story("c1", "ABC shares surge after order win", Category.ORDER_WIN, now - 1000, listOf("ABC")),
            NewsMovers.Story("c2", "XYZ falls as SEBI probe widens", Category.REGULATORY, now - 1000, listOf("XYZ")),
            NewsMovers.Story("c3", "OLD stock news", Category.OTHER, now - 3L * 24 * 60 * 60 * 1000, listOf("OLD")),
        )
        val movers = NewsMovers.select(
            stories,
            relativeVolumes = mapOf("ABC" to 3.0, "XYZ" to 2.0, "OLD" to 5.0, "QUIET" to 4.0),
            changes = mapOf("ABC" to 4.0),
            nowMillis = now,
        )
        assertEquals(listOf("ABC", "XYZ"), movers.map { it.symbol })
        assertEquals(Tone.POSITIVE, movers[0].tone)
        assertEquals(Tone.NEGATIVE, movers[1].tone)
    }

    @Test
    fun digestDueOnWeekdaysAfterItsHour() {
        fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
            LocalDateTime.of(y, mo, d, h, mi).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val monday = at(2026, 12, 21, 8, 45)
        assertTrue(ScanDigest.isDue(ScanDigest.Kind.MORNING, monday, -1))
        assertFalse(ScanDigest.isDue(ScanDigest.Kind.MORNING, monday, ScanDigest.dayOf(monday)))
        assertFalse(ScanDigest.isDue(ScanDigest.Kind.MORNING, at(2026, 12, 21, 10, 0), -1))
        assertFalse(ScanDigest.isDue(ScanDigest.Kind.CLOSE, at(2026, 12, 21, 16, 0), -1))
        assertTrue(ScanDigest.isDue(ScanDigest.Kind.CLOSE, at(2026, 12, 21, 18, 0), -1))
        assertFalse(ScanDigest.isDue(ScanDigest.Kind.CLOSE, at(2026, 12, 19, 18, 0), -1))
    }

    @Test
    fun digestLinesPutFreshNamesFirstOnePerSymbol() {
        val rule = ScanRule.single(Scan.BREAKOUT)
        val other = ScanRule.single(Scan.VOLUME_SURGE)
        val hits = listOf(
            ScanHit("OLD", rule, 4, 1.0, null, 0),
            ScanHit("NEW", rule, 1, 1.0, null, 0),
            ScanHit("NEW", other, 1, 1.0, null, 0),
        )
        val lines = ScanDigest.lines(hits)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("NEW · "))
        assertTrue(lines[1].contains("day 4"))
    }

    @Test
    fun pivotsComeFromTheLastCompletedSession() {
        val day = 24L * 60 * 60 * 1000
        val today = LocalDateTime.of(2026, 12, 21, 0, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val bars = listOf(
            Candle(today - day, 100.0, 110.0, 90.0, 100.0, 1.0),
            Candle(today, 100.0, 105.0, 99.0, 101.0, 1.0),
        )
        val midSession = today + 11L * 60 * 60 * 1000
        assertEquals(today - day, SymbolSignalsBuilder.completedSession(bars, midSession)?.openTimeMillis)
        val evening = today + 18L * 60 * 60 * 1000
        assertEquals(today, SymbolSignalsBuilder.completedSession(bars, evening)?.openTimeMillis)
        val signals = SymbolSignalsBuilder.build("ABC", bars, emptyList(), null, null, emptyList(), midSession, EventGaps.NONE)
        assertEquals(100.0, signals.pivots!!.pivot, 1e-9)
        assertEquals(110.0, signals.pivots!!.r1, 1e-9)
    }
}

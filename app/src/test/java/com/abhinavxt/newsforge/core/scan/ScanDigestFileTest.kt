package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.sync.TickBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The closing digest of the whole market, whose prices come with NSE's file of the day. */
class ScanDigestFileTest {

    private val today = LocalDate.of(2026, 12, 24)
    private val before = today.minusDays(1)
    private fun at(hour: Int, minute: Int = 0) = today.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @Test fun `it waits until half past eight for a run to today that is long enough`() {
        val long = (0L..29).map { today.minusDays(29 - it) }
        assertTrue(ScanDigest.waitsForFiles(at(17), long.dropLast(1), 20))
        assertTrue(ScanDigest.waitsForFiles(at(17), listOf(today), 20))
        assertTrue(ScanDigest.waitsForFiles(at(20, 29), emptyList(), 2))
        assertFalse(ScanDigest.waitsForFiles(at(17), long, 20))
        assertFalse(ScanDigest.waitsForFiles(at(20, 30), listOf(today), 20))
        // One bar never is a day done, whatever the rules ask.
        assertEquals(2, ScanDigest.needs(emptyList()))
    }

    @Test fun `it says which stocks were judged on the session before`() {
        val old = SessionFile.openTime(before)
        val new = SessionFile.openTime(today)
        val rest = (1..2431).associate { "S$it" to old }
        assertEquals(
            "The prices of 24 Dec are not on this phone for 2431 stocks you do not follow: judged on the session of 23 Dec.",
            ScanDigest.olderNote(today, rest + ("SBIN" to new), setOf("SBIN")),
        )
        assertEquals(
            "The prices of 24 Dec are not on this phone for 1 stock you do not follow and TCS: judged on the session of 23 Dec.",
            ScanDigest.olderNote(today, mapOf("A" to old, "TCS" to old, "SBIN" to new), setOf("SBIN", "TCS")),
        )
        assertNull(ScanDigest.olderNote(today, mapOf("SBIN" to new), setOf("SBIN")))
    }

    @Test fun `a line on older prices names their session, only where asked`() {
        val rule = ScanRule.BUILT_IN.first()
        val hits = listOf(before to "OLD", today to "NEW").map { (day, symbol) -> ScanHit(symbol, rule, 1, 100.0, 1.0, SessionFile.openTime(day)) }
        val dated = ScanDigest.lines(hits, today = today.toEpochDay())
        assertEquals("OLD · ${rule.name} (new) · prices of 23 Dec", dated.single { it.startsWith("OLD") })
        assertEquals("NEW · ${rule.name} (new)", dated.single { it.startsWith("NEW") })
        assertTrue(ScanDigest.lines(hits).none { "prices of" in it })
    }

    @Test fun `the year's files get three minutes at most, and none of the worker's last one`() {
        assertEquals(180_000L, TickBudget.oldFilesMillis(60_000))
        assertEquals(60_000L, TickBudget.oldFilesMillis(8 * 60_000))
        assertEquals(0L, TickBudget.oldFilesMillis(11 * 60_000))
    }

    @Test fun `the note names another year, and why loading waits`() {
        assertEquals("Prices loaded back to 24 Dec 2025.", PriceLoad.note(LocalDate.of(2025, 12, 24), 253, 1, today))
        assertEquals("Prices loaded back to 1 Dec.", PriceLoad.note(LocalDate.of(2026, 12, 1), 17, 1, today))
        assertEquals("NSE turned the last request away, so loading waits until 18:40.", PriceLoad.holdNote(at(18, 40), refused = true))
        assertEquals("The last prices asked for did not come, so loading waits until 18:40.", PriceLoad.holdNote(at(18, 40), refused = false))
    }
}

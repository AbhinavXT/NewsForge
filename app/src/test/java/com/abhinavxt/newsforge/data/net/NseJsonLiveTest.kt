package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.quote.ExchangeQuotes
import com.abhinavxt.newsforge.core.quote.NseIntradayBars
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The JSON readers against responses NSE actually sent on 22 Dec 2026 (trimmed), so a
 * change of envelope shows up here rather than as an empty screen.
 */
class NseJsonLiveTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("nse/$name")) { "missing fixture $name" }.readBytes()

    @Test
    fun `market-watch index list unwraps its nested envelope`() {
        val rows = NseJson.rows(fixture("indices-data.json"))
        assertEquals(4, rows.size)
        assertEquals("NIFTY 50", rows[0]["symbol"])
        val quotes = ExchangeQuotes.fromRows(rows, setOf("RELIANCE", "HDFCBANK"), fetchedAtMillis = 0L)
        assertEquals(setOf("RELIANCE", "HDFCBANK"), quotes.map { it.symbol }.toSet())
        // The stamp parsed, rather than falling back to the fetch time.
        assertTrue(quotes.all { (it.timestampMillis ?: 0L) > 0L })
    }

    @Test
    fun `quote page flattens into a snapshot`() {
        val snap = NseSymbolQuotes.parse(NseJson.flattenFirst(fixture("symbol-data.json"), "equityResponse"))
        assertNotNull(snap)
        snap!!
        assertEquals("SBIN", snap.symbol)
        assertEquals(1077.73, snap.vwap!!, 1e-9)
        assertEquals(61.12, snap.deliveryPercent!!, 1e-9)
        assertNotNull(snap.buyShare)
        assertNotNull(snap.bandHigh)
    }

    @Test
    fun `price line and overnight cue parse`() {
        val points = NseJson.graphPoints(fixture("symbol-graph.json"))
        assertEquals(40, points.size)
        assertTrue(points.any { it.phase == "NM" })
        val bars = NseIntradayBars.bars(points, 5)
        assertTrue(bars.isNotEmpty())
        assertTrue(bars.all { it.high >= it.low })

        val cue = NseJson.overnightCue(fixture("gift-nifty.json"))!!
        assertEquals(25465.0, cue.giftNifty!!, 1e-9)
        assertEquals(-0.72, cue.giftNiftyChangePercent!!, 1e-9)
        assertEquals(92.5525, cue.usdInr!!, 1e-9)
    }
}

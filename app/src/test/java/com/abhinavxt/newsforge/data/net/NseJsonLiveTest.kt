package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.quote.ExchangeQuotes
import com.abhinavxt.newsforge.core.quote.IndexNames
import com.abhinavxt.newsforge.core.quote.NseIntradayBars
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.json.JSONObject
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

    @Test
    fun `quote page carries the index list`() {
        val snap = NseSymbolQuotes.parse(NseJson.flattenFirst(fixture("symbol-data.json"), "equityResponse"))!!
        assertEquals(39, snap.indices!!.size)
        assertEquals("NIFTY 50", snap.indices!!.first())
        assertEquals("In Nifty 50, Nifty 100, Nifty 200 and 36 more", IndexNames.line(snap.indices))
    }

    @Test
    fun `an empty index list is not the same as none`() {
        fun indices(secInfo: String) = NseSymbolQuotes.parse(
            NseJson.flattenFirst(
                """{"equityResponse":[{"metaData":{"symbol":"X","lastPrice":1},"secInfo":$secInfo}]}""".toByteArray(),
                "equityResponse",
            ),
        )!!.indices
        assertEquals(emptyList<String>(), indices("""{"indexList":[]}"""))
        assertNull(indices("{}"))
        assertNull(indices("""{"indexList":null}"""))
    }

    @Test
    fun `reading the index list changes no other value`() {
        val bytes = fixture("symbol-data.json")
        val first = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONArray("equityResponse").getJSONObject(0)
        // Every scalar, the first section's winning, as the map was built before the list was read.
        val scalars = HashMap<String, String?>()
        for (key in first.keys()) {
            val value = first.get(key)
            if (value is JSONObject) {
                for (inner in value.keys()) {
                    val v = value.get(inner)
                    if (v !is JSONObject && v !is JSONArray && inner !in scalars) scalars[inner] = if (value.isNull(inner)) null else v.toString()
                }
            } else if (value !is JSONArray && key !in scalars) {
                scalars[key] = if (first.isNull(key)) null else value.toString()
            }
        }
        assertEquals(scalars, NseJson.flattenFirst(bytes, "equityResponse") - "indexList")
    }
}

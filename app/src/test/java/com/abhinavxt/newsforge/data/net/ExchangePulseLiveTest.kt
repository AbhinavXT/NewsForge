package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.market.BuyerWarnings
import com.abhinavxt.newsforge.core.market.Derivatives
import com.abhinavxt.newsforge.core.market.DerivativesDay
import com.abhinavxt.newsforge.core.market.ExchangePulseParser
import com.abhinavxt.newsforge.core.market.OiBuildUp
import com.abhinavxt.newsforge.core.market.SnapshotList
import com.abhinavxt.newsforge.core.market.TradeFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The home-page market calls and the derivatives archive files, against what NSE sent on 23 Dec 2026. */
class ExchangePulseLiveTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("nse/$name")) { "missing fixture $name" }.readBytes()

    private fun text(name: String) = fixture(name).decodeToString()

    @Test
    fun `market statistics read whole-market breadth`() {
        val stats = ExchangePulseParser.stats(NseJson.flatten(fixture("market-statistics.json")))!!
        assertEquals(1866, stats.advances)
        assertEquals(1632, stats.declines)
        assertEquals(134, stats.unchanged)
        assertEquals(3632, stats.total)
        assertEquals(53, stats.yearHighs)
        assertEquals(202, stats.yearLows)
        assertEquals(72, stats.upperCircuits)
        assertEquals(90, stats.lowerCircuits)
        assertEquals(503.539, stats.marketCapLakhCrore!!, 1e-3)
        assertEquals("23-Dec-2026 13:23:33", stats.asOf)
    }

    @Test
    fun `headline indices parse`() {
        val list = ExchangePulseParser.indices(NseJson.rows(fixture("index-data.json")))
        assertEquals(4, list.size)
        assertEquals("NIFTY 50", list[0].name)
        assertTrue(list[0].last > 0)
        assertNotNull(list[0].changePercent)
        assertNotNull(list[0].offYearHighPercent)
    }

    @Test
    fun `active contracts read calls, puts and open interest`() {
        val bytes = fixture("active-contracts.json")
        val active = ExchangePulseParser.activeOptions(
            NseJson.arrays(bytes, "mostActiveCall", "mostActivePut", "mostActiveContractbyOI"),
            NseJson.meta(bytes)["as_on_date"],
        )!!
        assertEquals(3, active.calls.size)
        assertEquals(3, active.puts.size)
        assertEquals(3, active.byOpenInterest.size)
        assertTrue(active.calls[0].contract.startsWith("NIFTY"))
        assertTrue(active.asOf!!.contains("2026"))
    }

    @Test
    fun `turnover and ipo tally parse`() {
        val turnover = ExchangePulseParser.turnover(NseJson.rows(fixture("market-turnover.json")))
        assertTrue(turnover.any { it.segment == "Equity" && it.valueRupees > 1e11 })
        val ipo = ExchangePulseParser.ipo(NseJson.rows(fixture("ipo-tracker.json")).first())!!
        assertEquals(210, ipo.total)
        assertEquals(117, ipo.tradingAboveIssue)
    }

    @Test
    fun `snapshot lists sit under data and carry corporate actions`() {
        val losers = ExchangePulseParser.movers(
            NseJson.arrays(fixture("snapshot-L.json"), SnapshotList.LOSERS.key)[SnapshotList.LOSERS.key].orEmpty()
        )
        assertEquals(3, losers.size)
        assertEquals("TECHM", losers[0].symbol)
        assertTrue(losers[0].changePercent!! < 0)
        assertEquals("BONUS 1:1 (ex 30-Nov-2026)", losers[0].corporateAction)
        val busiest = ExchangePulseParser.movers(
            NseJson.arrays(fixture("snapshot-MAVA.json"), SnapshotList.MOST_VALUE.key)[SnapshotList.MOST_VALUE.key].orEmpty()
        )
        assertEquals("HDFCBANK", busiest[0].symbol)
        assertNull(busiest[0].corporateAction)
        assertEquals("23-Dec-2026 13:24", NseJson.flatten(fixture("snapshot-L.json"))["data.Timestamp"])
    }

    @Test
    fun `symbol metadata reads listing flags`() {
        val meta = ExchangePulseParser.symbolMeta(NseJson.meta(fixture("symbol-meta.json")))!!
        assertEquals("SBIN", meta.symbol)
        assertTrue(meta.inFno)
        assertTrue(meta.lendable)
        assertFalse(meta.suspended)
        assertEquals("INE062A01020", meta.isin)
    }

    @Test
    fun `futures open interest sums every expiry and prices off the nearest`() {
        val (date, futures) = Derivatives.futures(text("fo-bhavcopy.csv").lineSequence())
        assertEquals("2026-12-22", date)
        val sbin = futures.getValue("SBIN")
        assertEquals(67_124_250L + 16_707_750L + 714_750L, sbin.openInterest)
        assertEquals(-1_677_000L + 2_513_250L + 116_250L, sbin.oiChange)
        assertEquals(1083.20, sbin.price, 1e-9)
        assertEquals((1083.20 - 1080.20) / 1080.20 * 100, sbin.priceChangePercent!!, 1e-9)
        assertFalse(sbin.index)
        // Options rows are dropped, index futures kept and marked.
        assertTrue(futures.values.any { it.index })
        assertTrue(futures.keys.none { it == "ABCAPITAL" })
    }

    @Test
    fun `build-up reads price against open interest`() {
        val base = com.abhinavxt.newsforge.core.market.FuturesOi("X", 100.0, 1.0, 1_100, 100, 1e8, index = false)
        assertEquals(OiBuildUp.LONG_BUILD_UP, base.buildUp)
        assertEquals(OiBuildUp.SHORT_BUILD_UP, base.copy(priceChangePercent = -1.0).buildUp)
        assertEquals(OiBuildUp.SHORT_COVERING, base.copy(oiChange = -100, openInterest = 900).buildUp)
        assertEquals(OiBuildUp.LONG_UNWINDING, base.copy(priceChangePercent = -1.0, oiChange = -100, openInterest = 900).buildUp)
        assertNull(base.copy(priceChangePercent = 0.1).buildUp)
        val day = DerivativesDay(futures = mapOf("X" to base, "Y" to base.copy(symbol = "Y", priceChangePercent = -1.0)))
        assertEquals(listOf("X"), day.buildUps(OiBuildUp.LONG_BUILD_UP).map { it.symbol })
    }

    @Test
    fun `participant open interest skips the title and total rows`() {
        val rows = Derivatives.participants(text("participant-oi.csv"))
        assertEquals(listOf("Client", "DII", "FII", "Pro"), rows.map { it.participant })
        val fii = rows.first { it.participant == "FII" }
        assertEquals(46137L, fii.indexFuturesLong)
        assertEquals(150807L, fii.indexFuturesShort)
        assertEquals(46137.0 * 100 / (46137 + 150807), fii.indexFuturesLongPercent!!, 1e-9)
    }

    @Test
    fun `limit use is future-equivalent open interest over the limit`() {
        val use = Derivatives.limitUse(text("combine-oi.csv"))
        assertEquals(92259862.99030025 / 102300439 * 100, use.getValue("AMBUJACEM"), 1e-9)
        val flags = TradeFlags(limitUse = mapOf("AMBUJACEM" to 90.0))
        assertTrue(BuyerWarnings.of("AMBUJACEM", flags, emptyList(), 0L).any { it.label == "Near F&O ban" })
        // Banned already: the ban warning says it, not this one.
        val banned = flags.copy(fnoBan = setOf("AMBUJACEM"))
        assertTrue(BuyerWarnings.of("AMBUJACEM", banned, emptyList(), 0L).none { it.label == "Near F&O ban" })
    }

    @Test
    fun `bulk deals parse with side and value`() {
        val deals = Derivatives.deals(text("bulk.csv"), block = false)
        assertEquals(5, deals.size)
        assertEquals("AARNAV", deals[0].symbol)
        assertTrue(deals[0].buy)
        assertEquals(313000L * 37.49, deals[0].valueRupees, 1e-6)
    }

    @Test
    fun `zip reader finds the csv and refuses an html page`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("combineoi.xml"))
            zip.write("<xml/>".toByteArray())
            zip.putNextEntry(ZipEntry("combineoi.csv"))
            zip.write(fixture("combine-oi.csv"))
        }
        val use = Derivatives.fromZip(out.toByteArray()) { Derivatives.limitUse(it.joinToString("\n")) }
        assertTrue(use!!.containsKey("BANDHANBNK"))
        assertNull(Derivatives.fromZip("<html>not found</html>".toByteArray()) { it.count() })
    }
}

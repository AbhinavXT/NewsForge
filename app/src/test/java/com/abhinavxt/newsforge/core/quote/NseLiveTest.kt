package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.market.BuyerWarnings
import com.abhinavxt.newsforge.core.market.MarketMoods
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NseLiveTest {

    private val day = LocalDate.of(2026, 12, 22)
    private fun ist(h: Int, m: Int) = day.atTime(LocalTime.of(h, m)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    /** NSE writes India's wall clock as if it were UTC. */
    private fun wall(h: Int, m: Int, s: Int = 0) = day.atTime(h, m, s).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** Field names as the quote page's sections carry them, from a live response. */
    private val fields = mapOf(
        "symbol" to "SBIN", "lastPrice" to "1073.9", "previousClose" to "1083", "open" to "1081",
        "dayHigh" to "1084.2", "dayLow" to "1072", "averagePrice" to "1077.73",
        "totalTradedVolume" to "2755638", "yearHigh" to "1234.7", "yearLow" to "933.9",
        "totalBuyQuantity" to "474785", "totalSellQuantity" to "760298",
        "deliveryToTradedQuantity" to "61.12", "priceBand" to "974.70-1191.30",
        "cmDailyVolatility" to "1.51", "pdSectorInd" to "NIFTY BANK   ", "pdSymbolPe" to "11.05",
        "pdSectorPe" to "11.74", "lastUpdateTime" to "22-Dec-2026 10:32:12",
    )

    @Test
    fun `quote page parses into a snapshot with VWAP book and band`() {
        val snap = NseSymbolQuotes.parse(fields)!!
        assertEquals(1077.73, snap.vwap!!, 1e-9)
        assertEquals(474785.0 / (474785 + 760298), snap.buyShare!!, 1e-9)
        assertEquals(974.70, snap.bandLow!!, 1e-9)
        assertEquals(1191.30, snap.bandHigh!!, 1e-9)
        assertEquals("NIFTY BANK", snap.sectorIndex)
        assertEquals(ist(10, 32) + 12_000, snap.updatedAtMillis)
        assertNull(NseSymbolQuotes.parse(fields - "lastPrice"))
    }

    @Test
    fun `a sector P-E NSE does not have is left out, not shown as nought`() {
        assertNull(NseSymbolQuotes.parse(fields + ("pdSectorPe" to "0.00"))!!.sectorPe)
        assertNull(NseSymbolQuotes.parse(fields + ("pdSectorPe" to "NA"))!!.sectorPe)
    }

    @Test
    fun `payload carries VWAP and a time-scaled relative volume`() {
        val snap = NseSymbolQuotes.parse(fields)!!
        val now = ist(12, 22) // 187 minutes in: about half the day
        val share = NseSymbolQuotes.sessionShare(now)!!
        val payload = NseSymbolQuotes.toPayload(snap, averageDailyVolume = 5_000_000.0, nowMillis = now)
        assertEquals(false, payload.aboveVwap)
        assertEquals(2_755_638 / (5_000_000.0 * share), payload.relativeVolume!!, 1e-9)
        assertNull(NseSymbolQuotes.toPayload(snap, null, now).relativeVolume)

        assertNull(NseSymbolQuotes.sessionShare(ist(9, 0)))
        assertEquals(1.0 / 6, NseSymbolQuotes.sessionShare(ist(9, 30))!!, 1e-9)
        assertEquals(1.0, NseSymbolQuotes.sessionShare(ist(15, 45))!!, 1e-9)
        assertTrue(NseSymbolQuotes.sessionShare(ist(9, 20))!! < 1.0 / 6)
    }

    @Test
    fun `price line becomes five-minute bars at the right time, without the auction`() {
        val points = listOf(
            NseIntradayBars.Point(wall(9, 0, 59), 1086.0, "PO"),
            NseIntradayBars.Point(wall(9, 15, 30), 1080.0, "NM"),
            NseIntradayBars.Point(wall(9, 16, 30), 1084.0, "NM"),
            NseIntradayBars.Point(wall(9, 18, 30), 1078.0, "NM"),
            NseIntradayBars.Point(wall(9, 20, 5), 1079.0, "NM"),
        )
        val bars = NseIntradayBars.bars(points, minutes = 5)
        assertEquals(2, bars.size)
        assertEquals(ist(9, 15), bars[0].openTimeMillis)
        assertEquals(1080.0, bars[0].open, 1e-9)
        assertEquals(1084.0, bars[0].high, 1e-9)
        assertEquals(1078.0, bars[0].low, 1e-9)
        assertEquals(1078.0, bars[0].close, 1e-9)
        assertEquals(0.0, bars[0].volume, 1e-9)
        assertEquals(ist(9, 20), bars[1].openTimeMillis)
    }

    @Test
    fun `near-circuit warning and the Gift Nifty cue`() {
        val near = NseSymbolQuotes.parse(fields + ("lastPrice" to "1180"))!!
        assertEquals(listOf("Near upper circuit"), BuyerWarnings.circuit(near).map { it.label })
        assertTrue(BuyerWarnings.circuit(NseSymbolQuotes.parse(fields)).isEmpty())
        assertTrue(BuyerWarnings.circuit(null).isEmpty())

        val mood = MarketMoods.read(
            MarketMoods.Inputs(null, null, null, null, null, null, giftNiftyChangePercent = -0.72)
        )!!
        assertEquals(listOf("Gift Nifty -0.72%" to -1), mood.reasons)
    }
}

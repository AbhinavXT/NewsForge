package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskPayloadTest {

    private val now = 1_757_400_000_000L

    private fun quote(vararg extra: Pair<String, Double>): DeskPayload {
        val v = extra.toMap()
        return DeskPayload(
            "BEL", DeskPayload.KIND_QUOTE, now,
            ltp = v["ltp"], previousClose = v["prev_close"], vwap = v["vwap"], dayHigh = v["day.h"], dayLow = v["day.l"],
        )
    }

    @Test
    fun changePercentNeedsBothSides() {
        assertEquals(1.825, quote("ltp" to 312.4, "prev_close" to 306.8).changePercent!!, 0.01)
        assertNull(quote("ltp" to 312.4).changePercent)
        assertNull(quote("ltp" to 312.4, "prev_close" to 0.0).changePercent)
    }

    @Test
    fun vwapBiasIsNullWithoutBothPrices() {
        assertTrue(quote("ltp" to 312.4, "vwap" to 309.8).aboveVwap!!)
        assertFalse(quote("ltp" to 305.0, "vwap" to 309.8).aboveVwap!!)
        assertNull(quote("ltp" to 312.4).aboveVwap)
    }

    @Test
    fun dayRangePositionIsNullWhenTheRangeHasNoWidth() {
        // A stock at circuit would otherwise divide by zero and render pinned at one end,
        // which reads as information when it is the absence of it.
        assertNull(quote("ltp" to 300.0, "day.h" to 300.0, "day.l" to 300.0).positionInDayRange)
        assertEquals(
            0.5,
            quote("ltp" to 305.0, "day.h" to 310.0, "day.l" to 300.0).positionInDayRange!!,
            1e-9,
        )
    }

    @Test
    fun dayRangePositionIsClampedWhenThePriceLeadsTheRange() {
        // Quote and range can be a tick out of step between two snapshots.
        assertEquals(
            1.0,
            quote("ltp" to 315.0, "day.h" to 310.0, "day.l" to 300.0).positionInDayRange!!,
            1e-9,
        )
    }

    @Test
    fun aQuoteWithNoTimestampIsTreatedAsStale() {
        // Unknown age is not fresh; showing it as live is the mistake this prevents.
        assertTrue(DeskPayload("BEL", DeskPayload.KIND_QUOTE, null, ltp = 1.0).isStale(now))
    }

    @Test
    fun stalenessFollowsTheClock() {
        val payload = quote("ltp" to 312.0)
        assertFalse(payload.isStale(now + 60_000))
        assertTrue(payload.isStale(now + 20 * 60_000))
    }

    @Test
    fun theLastSessionsQuoteIsNotStaleWhileTheMarketIsClosed() {
        fun at(text: String) = java.time.ZonedDateTime.parse("$text+05:30[Asia/Kolkata]").toInstant().toEpochMilli()
        val friday = DeskPayload("BEL", DeskPayload.KIND_QUOTE, at("2026-09-11T15:29:00"), ltp = 1.0)
        assertTrue(friday.isLastClose(at("2026-09-13T12:00:00")))
        assertTrue(friday.isLastClose(at("2026-09-14T08:00:00")))
        assertFalse(friday.isLastClose(at("2026-09-14T11:00:00")))
        assertFalse(friday.isLastClose(at("2026-09-15T08:00:00")))
        // Left over from mid-session: there was more trading after it.
        assertFalse(friday.copy(timestampMillis = at("2026-09-11T11:00:00")).isLastClose(at("2026-09-13T12:00:00")))
    }
}

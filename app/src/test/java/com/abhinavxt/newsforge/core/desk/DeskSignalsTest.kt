package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `alert` wire format, as TickerForge's `nfbridge.alert_payload` and `alerts_payloads`
 * write it. Flattened maps, the way NtfyJson hands them over.
 */
class DeskSignalsTest {

    private val single = mapOf(
        "nf" to "1", "kind" to "alert", "ts" to "1789600000", "symbol" to "bel",
        "src" to "alert", "text" to "crossed above PDH 412", "price" to "412.4", "chg" to "1.23",
    )

    @Test
    fun readsOneEvent() {
        val s = DeskSignals.fromFlat(single, "m1", 0L).single()
        assertEquals("BEL", s.symbol)
        assertEquals(DeskSignal.Source.ALERT, s.source)
        assertEquals("crossed above PDH 412", s.text)
        assertEquals(412.4, s.price!!, 1e-9)
        assertEquals(1.23, s.changePercent!!, 1e-9)
        assertEquals(1_789_600_000_000L, s.atMillis)
        assertEquals("m1", s.messageId)
    }

    @Test
    fun readsABatchKeyedBySymbol() {
        val batch = mapOf(
            "nf" to "1", "kind" to "alert", "ts" to "5", "src" to "insider",
            "a.BEL.text" to "promoter buy ₹2 Cr", "a.BEL.side" to "buy",
            "a.ITC.text" to "pledge", "a.ITC.side" to "sell",
            "a.EMPTY.price" to "1",
        )
        val out = DeskSignals.fromFlat(batch)
        assertEquals(listOf("BEL", "ITC"), out.map { it.symbol })
        assertTrue(out.all { it.source == DeskSignal.Source.INSIDER })
        assertEquals(1, out[0].tone)
        assertEquals(-1, out[1].tone)
    }

    @Test
    fun ignoresOtherKindsVersionsAndBlankText() {
        assertTrue(DeskSignals.fromFlat(single + ("kind" to "quote")).isEmpty())
        assertTrue(DeskSignals.fromFlat(single + ("nf" to "2")).isEmpty())
        assertTrue(DeskSignals.fromFlat(single + ("text" to " ")).isEmpty())
    }

    @Test
    fun unknownSourceFallsBackToAlert() {
        assertEquals(DeskSignal.Source.ALERT, DeskSignals.fromFlat(single + ("src" to "new")).single().source)
    }

    @Test
    fun anAlertIsNeverReadAsAPhantomQuote() {
        assertNull(DeskPayloads.fromFlat(single))
        assertTrue(DeskPayloads.isMachine(single))
    }

    @Test
    fun bridgeKindsAreDataNotMessages() {
        for (kind in listOf("quotes", "positions", "screen", "candles", "board")) {
            assertTrue(kind, DeskPayloads.isMachine(mapOf("nf" to "1", "kind" to kind)))
        }
        // A single pushed quote is still something a person sent to read.
        assertTrue(!DeskPayloads.isMachine(mapOf("nf" to "1", "kind" to "quote", "symbol" to "BEL")))
    }
}

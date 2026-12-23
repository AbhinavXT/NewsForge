package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Test

class CorporateActionsTest {

    private fun bar(t: Long, o: Double, c: Double, v: Double = 100.0) = Candle(t, o, maxOf(o, c), minOf(o, c), c, v)

    @Test
    fun `a split halves everything before it and doubles its volume`() {
        val raw = listOf(bar(1, 1000.0, 1010.0), bar(2, 1010.0, 1000.0), bar(3, 502.0, 505.0), bar(4, 505.0, 510.0))
        val adj = CorporateActions.adjust(raw)
        assertEquals(505.0, adj[2].close, 1e-9)
        assertEquals(1000.0 * 502.0 / 1000.0, adj[1].close, 1e-9)
        assertEquals(100.0 * 1000.0 / 502.0, adj[0].volume, 1e-9)
        assertEquals(510.0, adj[3].close, 1e-9)
    }

    @Test
    fun `ordinary moves, even limit moves, are left alone`() {
        val raw = listOf(bar(1, 100.0, 100.0), bar(2, 80.0, 81.0), bar(3, 81.0, 97.0))
        assertEquals(raw, CorporateActions.adjust(raw))
    }

    @Test
    fun `two actions compound`() {
        val raw = listOf(bar(1, 400.0, 400.0), bar(2, 200.0, 200.0), bar(3, 100.0, 100.0))
        val adj = CorporateActions.adjust(raw)
        assertEquals(100.0, adj[0].close, 1e-9)
        assertEquals(100.0, adj[1].close, 1e-9)
        assertEquals(400.0, adj[0].volume, 1e-9)
    }
}

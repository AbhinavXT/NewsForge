package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrengthChangesAndHoldingsTest {

    private fun snap(symbol: String, day: String, score: Int, pillars: Map<Pillar, Int> = emptyMap()) =
        StrengthSnapshot(symbol, day, score, BuyStrengthScorer.verdict(score), pillars, "Above its 20-day average", "Below VWAP")

    @Test
    fun `a band crossing with a real move is reported with its driver`() {
        val before = mapOf("A" to snap("A", "2026-12-22", 52, mapOf(Pillar.TREND to 40, Pillar.ZONE to 60)))
        val now = listOf(snap("A", "2026-12-23", 63, mapOf(Pillar.TREND to 75, Pillar.ZONE to 62)))
        val c = StrengthChanges.diff(before, now).single()
        assertTrue(c.upgrade)
        assertEquals(Verdict.NEUTRAL, c.from)
        assertEquals(Verdict.FAVOURABLE, c.to)
        assertEquals(Pillar.TREND, c.driver)
        assertEquals(35, c.driverDelta)
        assertTrue(c.title.contains("Neutral → Favourable"))
        assertTrue(c.detail.startsWith("Trend +35 drove it"))
    }

    @Test
    fun `noise across a band edge, same day, or unknown is ignored`() {
        val before = mapOf("A" to snap("A", "d1", 56), "B" to snap("B", "d2", 40), "C" to snap("C", "d1", 30))
        val now = listOf(
            snap("A", "d2", 59), // crossed 58 by three points
            snap("B", "d2", 80), // same day
            StrengthSnapshot("C", "d2", 70, Verdict.UNKNOWN, emptyMap()),
            snap("D", "d2", 75), // nothing before
        )
        assertTrue(StrengthChanges.diff(before, now).isEmpty())
    }

    @Test
    fun `downgrades of holdings come first`() {
        val before = mapOf("A" to snap("A", "d1", 72), "H" to snap("H", "d1", 60))
        val now = listOf(snap("A", "d2", 50), snap("H", "d2", 40))
        val out = StrengthChanges.diff(before, now, held = setOf("H"))
        assertEquals(listOf("H", "A"), out.map { it.symbol })
        assertTrue(out.first().detail.endsWith("You hold it: worth a look."))
        assertTrue(!out.first().upgrade)
    }

    @Test
    fun `snapshots survive a round trip, bad lines dropped`() {
        val s = snap("A", "d1", 61, mapOf(Pillar.FLOW to 70))
        val raw = StrengthChanges.encode(listOf(s)) + "\ngarbage\nX|d|1|NOPE|||"
        val back = StrengthChanges.decode(raw)
        assertEquals(1, back.size)
        val a = back.values.single()
        assertEquals(61, a.score)
        assertEquals(mapOf(Pillar.FLOW to 70), a.pillars)
    }

    @Test
    fun `holdings round trip and upsert by symbol`() {
        val list = Holdings.upsert(Holdings.upsert(emptyList(), Holding("infy", 10.0, 1500.5)), Holding("TCS"))
        val back = Holdings.decode(Holdings.encode(list))
        assertEquals(listOf("INFY", "TCS"), back.map { it.symbol })
        assertEquals(1500.5, back[0].averagePrice!!, 1e-9)
        assertNull(back[1].quantity)
        val replaced = Holdings.upsert(back, Holding("INFY", 20.0, 1400.0))
        assertEquals(20.0, replaced.single { it.symbol == "INFY" }.quantity!!, 1e-9)
    }

    @Test
    fun `health weighs strength by value and lists the weak first`() {
        fun strength(score: Int) = BuyStrength("X", score, BuyStrengthScorer.verdict(score), score, score, null, Horizon.SWING, emptyList(), emptyList(), null, 0.8)
        val views = listOf(
            HoldingView(Holding("A", 10.0, 100.0), last = 110.0, changePercent = 10.0, strength = strength(80)),
            HoldingView(Holding("B", 30.0, 100.0), last = 90.0, changePercent = -1.0, strength = strength(30)),
            HoldingView(Holding("C"), last = 50.0, changePercent = null, strength = strength(40)),
        )
        val h = Holdings.health(views)
        assertEquals(1100.0 + 2700.0, h.value!!, 1e-9)
        assertEquals(4000.0, h.cost!!, 1e-9)
        assertEquals(-200.0, h.pnl!!, 1e-9)
        assertEquals(-5.0, h.pnlPercent!!, 1e-9)
        // C has no value, so the plain mean is used.
        assertEquals((80 + 30 + 40) / 3, h.strength)
        assertEquals(listOf("B", "C"), h.weakest.map { it.symbol })
    }
}

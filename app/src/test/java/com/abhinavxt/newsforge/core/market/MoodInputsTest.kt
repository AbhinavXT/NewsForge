package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.OvernightCue
import org.junit.Assert.assertEquals
import org.junit.Test

class MoodInputsTest {
    private val breadth = MarketBreadth("NIFTY 500", 0.4, 300, 200, 0, 0L)
    private val stats = MarketStats(1500, 900, 0, 2400, null, null, null, null, null, null, null)
    private val cue = OvernightCue(null, -0.5, null, null)
    private val flows = listOf(InstitutionalFlow("FII/FPI *", -2500.0, "23-Dec-2026"))

    @Test
    fun `index universe first, the whole exchange otherwise`() {
        val inputs = MarketMoods.inputs(breadth, stats, null, cue, 12.0, 1.0, flows, preOpen = false)
        assertEquals(MarketMoods.Inputs(300, 200, 0.4, 12.0, 1.0, -2500.0, -0.5), inputs)
        assertEquals(1500, MarketMoods.inputs(null, stats, null, null, null, null, null, false).advances)
    }

    @Test
    fun `pre-open drops today's breadth and index`() {
        val inputs = MarketMoods.inputs(breadth, stats, null, cue, 12.0, null, flows, preOpen = true)
        assertEquals(MarketMoods.Inputs(null, null, null, 12.0, null, -2500.0, -0.5), inputs)
    }
}

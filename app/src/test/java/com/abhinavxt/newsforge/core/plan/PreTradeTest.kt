package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.MarketType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreTradeTest {

    private val day = 86_400_000L
    private val plan = TradePlans.plan(PlanInputs(100.0, 95.0, 1000.0))!!
    private fun bars(sign: Int) = List(80) { i -> (100.0 + sign * (i % 7)).let { Candle(i * day, it, it, it, it, 1.0) } }

    @Test
    fun `a clean trade raises nothing, and unknowns are not warnings`() {
        assertTrue(PreTrade.check(plan, 110.0, PreTrade.Companion.Facts()).isEmpty())
    }

    @Test
    fun `each warning fires on its own fact`() {
        val facts = PreTrade.Companion.Facts(
            daysToResults = 2, market = MarketType.DOWN, insiderNet = -3e7, bars = bars(1),
            open = mapOf("TWIN" to (true to bars(1)), "MIRROR" to (true to bars(-1))), overLimit = true,
        )
        val found = PreTrade.check(plan, 105.0, facts)
        assertEquals(PreTrade.entries.toSet() - PreTrade.WILD_MARKET, found.keys)
        assertTrue("TWIN" in found.getValue(PreTrade.SAME_BET) && "MIRROR" !in found.getValue(PreTrade.SAME_BET))
        assertFalse(PreTrade.RESULTS_SOON in PreTrade.check(plan, null, facts.copy(daysToResults = 6)))
    }

    @Test
    fun `flags survive storage and their cost is counted`() {
        val base = JournalEntry(1, "A", "x", true, 100.0, 95.0, 10, 0, exit = 90.0, closedAtMillis = 5, flags = setOf(PreTrade.RESULTS_SOON))
        assertEquals(listOf(base), Journal.decode(Journal.encode(listOf(base))))
        // Lines saved before the checklist existed still read.
        assertEquals(emptySet<PreTrade>(), Journal.decode("1|A|x|L|100.0|95.0|10|0|90.0|5||").single().flags)
        val cost = PreTrade.cost(listOf(base, base.copy(id = 2, exit = 110.0, flags = emptySet())))
        assertEquals(listOf("Results due", "No warning"), cost.map { it.label })
        assertEquals(-100.0, cost.first().rupees, 1e-9)
    }

    @Test
    fun `the day's limit counts only trades closed today`() {
        val now = 10 * day + day / 2
        val lost = JournalEntry(1, "A", "", true, 100.0, 95.0, 10, 0, exit = 90.0, closedAtMillis = now - 1000)
        assertTrue(LossLimit.reached(listOf(lost), 100.0, now))
        assertFalse(LossLimit.reached(listOf(lost.copy(closedAtMillis = now - 2 * day)), 100.0, now))
        assertFalse(LossLimit.reached(listOf(lost), 0.0, now))
    }
}

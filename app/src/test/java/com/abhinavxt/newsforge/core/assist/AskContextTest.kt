package com.abhinavxt.newsforge.core.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AskContextTest {
    @Test
    fun rendersEverySectionWithData() {
        val text = AskContext.render(
            AskContext.Snapshot(
                nowMillis = 1_766_550_000_000L,
                market = listOf("NIFTY 50: 30 up, 20 down"),
                followed = listOf(AskContext.Quote("INFY", 1500.0, 1.2)),
                holdings = listOf(AskContext.HoldingLine("TCS", 10.0, 3000.0, 3300.0, -0.5, 62, "Favourable")),
                strengths = listOf(AskContext.Strength("TCS", 62, "Favourable", "2025-12-24", "Uptrend", "Rich valuation")),
                stories = listOf(AskContext.Story("Infosys wins order", "Order win", listOf("INFY"), "NSE", 1_766_540_000_000L, "Major · 6% of m-cap")),
                scans = listOf("INFY: 20-day high (new)"),
                alerts = listOf("INFY: RSI crosses above 30 (armed)"),
                extra = listOf(AskContext.Section("Insider trades", listOf("TCS: promoter bought"))),
            ),
        )
        for (needle in listOf("NIFTY 50: 30 up", "INFY", "TCS", "Infosys wins order", "6% of m-cap", "20-day high", "RSI crosses", "Insider trades")) {
            assertTrue("missing $needle", needle in text)
        }
    }

    @Test
    fun findsSymbolsTheAppKnows() {
        assertEquals(listOf("INFY"), AskContext.mentionedSymbols("should I add infy here?", setOf("INFY", "TCS")))
        assertTrue(AskContext.mentionedSymbols("what about the market", setOf("INFY")).isEmpty())
    }

    @Test
    fun thePagesStockGoesFirstAndOnlyOnce() {
        assertEquals(listOf("INFY", "TCS"), AskContext.asked("INFY", listOf("TCS", "INFY")))
        assertEquals(listOf("TCS"), AskContext.asked(null, listOf("TCS")))
        assertEquals(listOf("INFY"), AskContext.asked("INFY", emptyList()))
    }

    @Test
    fun aStocksSuggestionsNameItWhetherOrNotHoldingsAreShared() {
        val offered = AskContext.suggestions("INFY", seesHoldings = false)
        assertEquals(3, offered.size)
        assertTrue(offered.all { "INFY" in it })
        assertEquals(offered, AskContext.suggestions("INFY", seesHoldings = true))
        assertEquals(AskContext.SUGGESTIONS, AskContext.suggestions(null, seesHoldings = true))
        assertEquals(AskContext.WITHOUT_HOLDINGS, AskContext.suggestions(null, seesHoldings = false))
    }
}

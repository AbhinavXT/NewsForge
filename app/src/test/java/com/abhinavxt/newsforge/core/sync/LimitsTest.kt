package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitsTest {

    @Test
    fun theLimitsInsideATickFitInIt() = with(TickBudget) {
        assertTrue(LIVE_QUOTES_MS + ALERT_CONTEXT_MS + BOARD_MS + FOLLOWED_BARS_MS < TICK_MS)
    }

    @Test
    fun aHungHistorySourceStillLetsEachHitRingOnce() = runBlocking {
        val rung = ArrayList<String>()
        ringEach(listOf("a", "b", "c"), describeMillis = 20, describe = { if (it == "b") awaitCancellation() else "$it+" }) { rung += it }
        assertEquals(listOf("a+", "b", "c"), rung)
    }

    @Test
    fun aHungQuoteSourceStillLetsTheAlertsBeJudged() = runBlocking {
        val ran = ArrayList<String>()
        quotePass(
            QuoteSteps(
                exchange = { ran += "exchange" },
                live = { awaitCancellation() },
                priceAlerts = { ran += "price" },
                indicatorAlerts = { ran += "indicator" },
                paper = { ran += "paper" },
            ),
            liveMillis = 20,
        )
        assertEquals(listOf("exchange", "price", "indicator", "paper"), ran)
    }
}

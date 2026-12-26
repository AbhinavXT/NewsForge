package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitsTest {

    @Test
    fun theLimitsInsideATickFitInIt() = with(TickBudget) {
        assertTrue(LIVE_QUOTES_MS + ALERT_CONTEXT_MS + ALERT_BARS_MS + BOARD_MS + FOLLOWED_BARS_MS + DELIVERY_MS < TICK_MS)
    }

    @Test
    fun theScanAlertsHaveMoreTimeAfterTheCloseButLeaveTheSyncItsRest() {
        assertEquals(30_000L, TickBudget.scanAlertsMillis(open = true, elapsed = 0))
        assertEquals(120_000L, TickBudget.scanAlertsMillis(open = false, elapsed = 5 * 60_000))
        assertEquals(60_000L, TickBudget.scanAlertsMillis(open = false, elapsed = 6 * 60_000))
        assertEquals(30_000L, TickBudget.scanAlertsMillis(open = false, elapsed = 8 * 60_000))
    }

    @Test
    fun aHungHistorySourceStillLetsEachHitRingOnce() = runBlocking {
        val rung = ArrayList<String>()
        ringEach(listOf("a", "b", "c"), describeMillis = 20, describe = { if (it == "b") awaitCancellation() else "$it+" }) { rung += it }
        assertEquals(listOf("a+", "b", "c"), rung)
    }

    @Test
    fun aSwitchTurnedOffWhileDescribingRingsNothing() = runBlocking {
        var on = true
        val rung = ArrayList<String>()
        ringEach(listOf("a"), describe = { on = false; it }, on = { on }) { rung += it }
        assertEquals(emptyList<String>(), rung)
    }

    @Test
    fun aHungBarSourceLeavesItsStockOutAndGoesLastNextTime() = runBlocking {
        val triedAt = HashMap<String, Long>()
        var now = 0L
        suspend fun pass() = fetchWithin(20, listOf("a", "hung", "b"), triedAt, { ++now }) { if (it == "hung") awaitCancellation() else it }
        assertEquals(setOf("a"), pass().keys)
        assertEquals(setOf("b", "a"), pass().keys)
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

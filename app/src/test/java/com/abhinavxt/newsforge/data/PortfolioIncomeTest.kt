package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.portfolio.Trade
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PortfolioIncomeTest {
    private val today = LocalDate.of(2026, 12, 28)
    private val held = mapOf("ITC" to (10.0 to 300.0), "BEL" to (5.0 to null))
    private val itc = ShareEvents(listOf(Payout("ITC", LocalDate.of(2026, 5, 28), 8.0)), emptyList())

    @Test
    fun holdingsAloneAskNoCompanyForAnything() = runBlocking {
        var asked = 0
        val book = DividendBook(today.minusYears(2)..today, mapOf("ITC" to itc))
        val income = portfolioIncome(emptyList(), held, emptyMap(), emptyList(), today, { book }) { _, _ -> asked++; null }
        assertEquals(0, asked)
        assertEquals(80.0, income.summary.expected12m!!, 1e-9)
        assertEquals(false, income.collecting)
        assertTrue(income.summary.notKnown.isEmpty())
    }

    @Test
    fun withNothingCollectedEveryHoldingIsNotKnown() = runBlocking {
        val income = portfolioIncome(emptyList(), held, emptyMap(), emptyList(), today, { null }) { _, _ -> error("asked") }
        assertNull(income.summary.expected12m)
        assertEquals(listOf("BEL", "ITC"), income.summary.notKnown)
        assertTrue(income.collecting)
    }

    @Test
    fun aTradebookReadsEachCompanyAndFlagsAFloor() = runBlocking {
        val trades = listOf(Trade("ITC", LocalDate.of(2025, 1, 2), true, 10.0, 300.0))
        val asked = mutableListOf<String>()
        val unstated = itc.copy(unpriced = listOf(LocalDate.of(2026, 2, 2)))
        val income = portfolioIncome(trades, mapOf("ITC" to (10.0 to 300.0)), emptyMap(), emptyList(), today, { error("store") }) { s, _ -> asked += s; unstated }
        assertEquals(listOf("ITC"), asked)
        assertEquals(80.0, income.received.sumOf { it.rupees }, 1e-9)
        assertTrue(income.receivedFloor)
    }
}

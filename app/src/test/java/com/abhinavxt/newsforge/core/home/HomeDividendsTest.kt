package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HomeDividendsTest {
    private val today = LocalDate.of(2026, 12, 28)
    private val covered = today.minusYears(2)..today

    @Test
    fun heldExDatesInTheNextFourteenDaysSoonestFirst() {
        val events = mapOf(
            "ITC" to ShareEvents(
                listOf(Payout("ITC", today.plusDays(9), 6.5, partial = true), Payout("ITC", today.plusDays(15), 1.0)),
                emptyList(),
                unpriced = listOf(today.plusDays(9)),
            ),
            "BEL" to ShareEvents(emptyList(), emptyList(), unpriced = listOf(today)),
            "TCS" to ShareEvents(listOf(Payout("TCS", today.plusDays(1), 10.0)), emptyList()),
        )
        val read = HomeDividends.of(mapOf("ITC" to 200.0, "BEL" to null), events, covered, today)
        assertEquals(
            listOf(
                HomeDividend("BEL", today, null, false, null),
                HomeDividend("ITC", today.plusDays(9), 6.5, true, 200.0),
            ),
            read.rows,
        )
        assertEquals(false, read.incomplete)
    }

    @Test
    fun aBonusBeforeTheExDateRaisesTheShares() {
        val events = mapOf("ITC" to ShareEvents(listOf(Payout("ITC", today.plusDays(9), 2.0)), listOf(today.plusDays(2) to 2.0)))
        assertEquals(200.0, HomeDividends.of(mapOf("ITC" to 100.0), events, covered, today).rows.single().shares!!, 1e-9)
    }

    @Test
    fun anUnreadHistoryIsNotAnEmptyOne() {
        assertTrue(HomeDividends.of(mapOf("ITC" to 1.0), emptyMap(), null, today).incomplete)
        assertTrue(HomeDividends.of(mapOf("ITC" to 1.0), emptyMap(), today.minusDays(30)..today, today).incomplete)
        assertTrue(HomeDividends.of(emptyMap(), emptyMap(), covered, today).noHoldings)
    }
}

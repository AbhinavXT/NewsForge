package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ResultsCardsTest {
    private fun at(date: LocalDate) = date.atTime(12, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private val filedOn = LocalDate.of(2026, 10, 30)

    private fun quarter(
        year: Int, sales: Double?, net: Double?, op: Double? = null, eps: Double? = null,
        consolidated: Boolean = true, lender: Boolean = false,
    ) = QuarterFigures(
        "ITC", LocalDate.of(year, 9, 30), consolidated, LocalDateTime.of(year, 10, 30, 18, 0), sales, op, net, eps,
        lender = lender, url = "u$year$consolidated",
    )

    private fun card(vararg quarters: QuarterFigures, days: Long = 2, events: List<PriceEvent> = emptyList()) =
        ResultsCards.of(quarters.toList(), events, null, at(filedOn.plusDays(days)))

    @Test
    fun `sets the group's quarter beside last year's and says how old it is`() {
        val card = card(
            quarter(2026, 500.0, 90.0, consolidated = false), quarter(2026, 12345.0, -5.0, eps = 8.5),
            quarter(2025, 11000.0, 40.0, eps = 8.0),
        )!!
        assertEquals("Q2 FY27", card.quarter)
        assertEquals("Consolidated", card.basis)
        assertEquals("Filed 30 Oct, 2 days ago", card.filed)
        assertEquals("u2026true", card.url)
        assertEquals("₹12,345", card.rows[0].now)
        assertEquals("+12%", card.rows[0].change)
        assertEquals("Sales: 12,345 crore rupees, a year ago 11,000 crore rupees, up 12%", card.rows[0].spoken)
        assertEquals("not known", card.rows[1].now)
        assertEquals("not known", card.rows[1].change)
        assertEquals("−₹5.00", card.rows[2].now)
        assertEquals("to a loss", card.rows[2].change)
        assertEquals(false, card.rows[2].up)
        assertEquals("₹8.50", card.rows[3].now)
    }

    @Test
    fun `is gone after ten days and when nothing is held`() {
        val q = quarter(2026, 1.0, 1.0)
        assertEquals("Filed 30 Oct, today", card(q, days = 0)!!.filed)
        assertEquals("Filed 30 Oct, 10 days ago", card(q, days = 10)!!.filed)
        assertNull(card(q, days = 11))
        assertNull(card())
    }

    @Test
    fun `says when the year before is not there`() {
        val card = card(quarter(2026, 100.0, 10.0), quarter(2025, 90.0, 9.0, consolidated = false))!!
        assertFalse(card.yearAgo)
        assertEquals("", card.rows[0].then)
        assertEquals("Sales: 100 crore rupees", card.rows[0].spoken)
    }

    @Test
    fun `gives a lender revenue and no operating profit`() {
        val card = card(quarter(2026, 100.0, 10.0, lender = true), quarter(2025, 90.0, 9.0, lender = true))!!
        assertEquals(listOf("Revenue", "Net profit", "EPS"), card.rows.map { it.label })
    }

    @Test
    fun `notes an older EPS restated for a split`() {
        val split = PriceEvent("ITC", LocalDate.of(2026, 6, 1), PriceAction.SPLIT, 0.5)
        val card = card(quarter(2026, 1.0, 1.0, eps = 6.0), quarter(2025, 1.0, 1.0, eps = 10.0), events = listOf(split))!!
        assertEquals("₹5.00", card.rows.last().then)
        assertEquals("+20%", card.rows.last().change)
        assertEquals(1, card.notes.size)
    }

    @Test
    fun `asks only after a results meeting of the last ten days`() {
        fun met(daysAgo: Long) = ResultsCards.metLately(listOf(ResultsMeeting(at(filedOn.minusDays(daysAgo)), 0L)), at(filedOn))
        assertTrue(met(0))
        assertTrue(met(10))
        assertFalse(met(11))
        assertFalse(met(-1))
        assertFalse(ResultsCards.metLately(emptyList(), at(filedOn)))
    }
}

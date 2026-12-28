package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.research.Holding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DividendIncomeTest {
    private fun day(s: String) = LocalDate.parse(s)
    private val today = day("2026-12-28")
    private val fullYear = day("2025-11-01")..day("2027-01-27")
    private fun pay(s: String, ex: String, rs: Double) = Payout(s, day(ex), rs)

    @Test fun `no data is not known, covered with no payout is 0`() {
        val holdings = mapOf("A" to (10.0 to 100.0), "B" to (5.0 to 50.0))
        val events = mapOf("A" to ShareEvents(listOf(pay("A", "2026-06-01", 4.0)), emptyList()))
        val short = DividendIncome.summary(holdings, events, day("2026-11-28")..today, emptyMap(), null, today)
        assertEquals(listOf("B"), short.notKnown)
        assertNull(short.rows.single { it.symbol == "B" }.expected12m)
        assertEquals(40.0, short.expected12m!!, 1e-9)
        assertEquals(1, short.yieldLeftOut)
        // A month's read shows A's payout but cannot say it was all of A's year.
        assertEquals(listOf("A"), short.partial)
        assertTrue(short.rows.single { it.symbol == "A" }.floor)
        val none = DividendIncome.summary(holdings, events, null, emptyMap(), null, today)
        assertEquals(listOf("B"), none.notKnown)
        val full = DividendIncome.summary(holdings, events, fullYear, emptyMap(), null, today)
        assertTrue(full.notKnown.isEmpty())
        assertTrue(full.partial.isEmpty())
        val b = full.rows.single { it.symbol == "B" }
        assertEquals(0.0, b.expected12m!!, 0.0)
        assertEquals(0.0, b.yieldOnCost!!, 0.0)
        assertEquals(40.0 / (1000 + 250), full.yieldOnCost!!, 1e-12)
        assertEquals(0, full.yieldLeftOut)
        assertNull(DividendIncome.summary(mapOf("B" to (5.0 to 50.0)), emptyMap(), null, emptyMap(), null, today).expected12m)
    }

    @Test fun `before the backfill only an announced amount counts, as a floor, and the rest is not known`() {
        val events = mapOf(
            "ITC" to ShareEvents(listOf(pay("ITC", "2027-01-06", 6.5)), emptyList()),
            "BEL" to ShareEvents(emptyList(), emptyList(), unpriced = listOf(day("2027-01-02"))),
        )
        val s = DividendIncome.summary(
            mapOf("ITC" to (200.0 to 400.0), "BEL" to (10.0 to 100.0)), events,
            day("2026-11-28")..day("2027-01-27"), mapOf("ITC" to 420.0), null, today,
        )
        val bel = s.rows.single { it.symbol == "BEL" }
        assertEquals(listOf("BEL"), s.notKnown)
        assertNull(bel.expected12m)
        assertNull(bel.yieldOnCost)
        val itc = s.rows.single { it.symbol == "ITC" }
        assertNull(itc.trailingPerShare)
        assertEquals(1300.0, itc.expected12m!!, 1e-9)
        assertTrue(itc.floor)
        assertEquals(6.5 / 400, itc.yieldOnCost!!, 1e-12)
        assertEquals(6.5 / 420, itc.yieldOnPrice!!, 1e-12)
        assertEquals(1300.0, s.expected12m!!, 1e-9)
        assertTrue(s.yieldFloor)
        assertEquals(listOf("ITC"), s.partial)
    }

    @Test fun `a short read takes the larger of what was paid and what is announced, a full one only what was paid`() {
        val events = mapOf("ITC" to ShareEvents(listOf(pay("ITC", "2026-11-30", 5.0), pay("ITC", "2027-01-06", 6.5)), emptyList()))
        val holdings = mapOf("ITC" to (200.0 to 400.0))
        val short = DividendIncome.summary(holdings, events, day("2026-11-28")..today, emptyMap(), null, today)
        assertEquals(1300.0, short.expected12m!!, 1e-9)
        assertEquals(listOf("ITC"), short.partial)
        val full = DividendIncome.summary(holdings, events, fullYear, emptyMap(), null, today)
        assertEquals(1000.0, full.expected12m!!, 1e-9)
        assertTrue(full.partial.isEmpty())
        assertFalse(full.yieldFloor)
    }

    @Test fun `a floor left out of the yield does not make the yield one`() {
        val events = mapOf("B" to ShareEvents(listOf(Payout("B", day("2026-06-01"), 1.0, partial = true)), emptyList()))
        val s = DividendIncome.summary(mapOf("A" to (1.0 to 100.0), "B" to (1.0 to null)), events, fullYear, emptyMap(), null, today)
        assertEquals(listOf("B"), s.partial)
        assertFalse(s.yieldFloor)
    }

    @Test fun `rows of one symbol are summed, their cost weighted by shares`() {
        val held = DividendIncome.positions(listOf(Holding("A", 10.0, 100.0), Holding("A", 30.0, 200.0), Holding("A", 5.0, null), Holding("B", 2.0, null), Holding("C", null, 5.0)))
        assertEquals(mapOf("A" to (45.0 to 175.0), "B" to (2.0 to null)), held)
    }

    @Test fun `a partial payout makes the figure a floor`() {
        val e = ShareEvents(listOf(Payout("A", day("2026-06-01"), 10.0, partial = true)), emptyList())
        val s = DividendIncome.summary(mapOf("A" to (1.0 to 100.0)), mapOf("A" to e), fullYear, emptyMap(), null, today)
        assertEquals(10.0, s.rows.single().trailingPerShare!!, 0.0)
        assertEquals(listOf("A"), s.partial)
    }

    @Test fun `a split on the ex-date itself means the payout was on the old shares`() {
        val past = ShareEvents(listOf(pay("A", "2026-06-01", 10.0)), listOf(day("2026-06-01") to 5.0))
        val r = DividendIncome.summary(mapOf("A" to (50.0 to 20.0)), mapOf("A" to past), fullYear, emptyMap(), null, today).rows.single()
        assertEquals(2.0, r.trailingPerShare!!, 1e-12)
        // One ahead on its own ex-date is not counted on the new shares before it pays.
        val ahead = ShareEvents(listOf(pay("A", "2027-01-10", 10.0)), listOf(day("2027-01-10") to 5.0))
        val s = DividendIncome.summary(mapOf("A" to (50.0 to 20.0)), mapOf("A" to ahead), fullYear, emptyMap(), null, today)
        assertNull(s.rows.single().nextFactor)
        assertEquals(listOf(500.0), s.announced.map { it.rupees })
    }

    @Test fun `a payout before a split or bonus is rescaled to today's shares`() {
        val e = ShareEvents(
            listOf(pay("A", "2026-02-01", 10.0), pay("A", "2026-09-01", 3.0), pay("A", "2025-12-01", 99.0)),
            factors = listOf(day("2026-05-01") to 2.0),
            bonuses = listOf(day("2026-05-01") to 2.0),
        )
        val r = DividendIncome.summary(mapOf("A" to (100.0 to 200.0)), mapOf("A" to e), fullYear, mapOf("A" to 400.0), null, today).rows.single()
        // Rs 10 on an old share is Rs 5 on each of today's; the Dec 2025 payout is over a year old.
        assertEquals(8.0, r.trailingPerShare!!, 1e-9)
        assertEquals(800.0, r.expected12m!!, 1e-9)
        assertEquals(0.04, r.yieldOnCost!!, 1e-12)
        assertEquals(0.02, r.yieldOnPrice!!, 1e-12)
        assertEquals(Dividends.yearly(mapOf("A" to 100.0), mapOf("A" to e), today), r.expected12m!!, 1e-9)
    }

    @Test fun `no buy price, no yield on cost, and the total says it left one out`() {
        val e = mapOf("A" to ShareEvents(listOf(pay("A", "2026-06-01", 4.0)), emptyList()), "B" to ShareEvents(listOf(pay("B", "2026-06-01", 1.0)), emptyList()))
        val s = DividendIncome.summary(mapOf("A" to (10.0 to null), "B" to (10.0 to 0.0)), e, fullYear, emptyMap(), null, today)
        assertTrue(s.rows.all { it.yieldOnCost == null && it.yieldOnPrice == null })
        assertNull(s.yieldOnCost)
        assertEquals(2, s.yieldLeftOut)
        assertEquals(50.0, s.expected12m!!, 1e-9)
    }

    @Test fun `received this financial year runs 1 April to 31 March`() {
        val lines = listOf(
            DividendLine(pay("A", "2026-03-31", 1.0), 10.0),
            DividendLine(pay("A", "2026-04-01", 2.0), 10.0),
            DividendLine(pay("A", "2026-12-01", 3.0), 10.0),
        )
        val run = { t: LocalDate, r: List<DividendLine>? -> DividendIncome.summary(emptyMap(), emptyMap(), null, emptyMap(), r, t).receivedThisFy }
        assertEquals(50.0, run(today, lines)!!, 1e-9)
        assertEquals(10.0, run(day("2026-03-31"), lines)!!, 1e-9)
        assertEquals(50.0, run(day("2027-03-31"), lines)!!, 1e-9)
        assertEquals(0.0, run(day("2027-04-01"), lines)!!, 0.0)
        assertNull(run(today, null))
    }

    @Test fun `a bonus before a coming ex-date counts the new shares and is flagged`() {
        val e = ShareEvents(
            listOf(pay("A", "2027-01-20", 2.0), pay("A", "2027-01-05", 1.0)),
            factors = listOf(day("2027-01-10") to 2.0),
            bonuses = listOf(day("2027-01-10") to 2.0),
            unpriced = listOf(day("2027-01-02"), day("2026-08-01")),
        )
        val s = DividendIncome.summary(mapOf("A" to (100.0 to 10.0)), mapOf("A" to e), fullYear, emptyMap(), null, today)
        assertEquals(listOf(100.0, 400.0), s.announced.map { it.rupees })
        assertNull(s.announced[0].afterFactor)
        assertEquals(2.0, s.announced[1].afterFactor!!, 0.0)
        assertTrue(s.announced[1].afterBonus)
        val r = s.rows.single()
        assertEquals(day("2027-01-05"), r.next!!.exDate)
        assertNull(r.nextFactor)
        assertEquals(day("2027-01-02"), r.nextUnpriced)
        assertEquals(listOf("A" to day("2027-01-02")), s.announcedUnpriced)
        // Last year's unstated dividend is not counted as 0: the figure is a floor and says so.
        assertEquals(1, r.unpricedLastYear)
        assertEquals(listOf("A"), s.partial)
        assertEquals(0.0, r.trailingPerShare!!, 0.0)
    }

    @Test fun `a demerger in the last year is flagged`() {
        val e = ShareEvents(listOf(pay("A", "2026-06-01", 4.0)), emptyList(), demergers = listOf(day("2026-03-01")))
        assertTrue(DividendIncome.summary(mapOf("A" to (1.0 to 1.0)), mapOf("A" to e), fullYear, emptyMap(), null, today).rows.single().demergedLastYear)
        val old = e.copy(demergers = listOf(day("2025-03-01")))
        assertFalse(DividendIncome.summary(mapOf("A" to (1.0 to 1.0)), mapOf("A" to old), fullYear, emptyMap(), null, today).rows.single().demergedLastYear)
    }

    @Test fun `upcoming lists held ex-dates in the window, soonest first`() {
        val events = mapOf(
            "A" to ShareEvents(listOf(pay("A", "2027-01-06", 6.5), pay("A", "2027-02-01", 1.0)), emptyList(), unpriced = listOf(day("2027-01-03"))),
            "B" to ShareEvents(listOf(pay("B", "2027-01-02", 2.0)), emptyList()),
            "C" to ShareEvents(listOf(pay("C", "2027-01-01", 9.0)), emptyList()),
        )
        val got = DividendIncome.upcoming(setOf("A", "B"), events, today, today.plusDays(14))
        assertEquals(listOf("B" to 2.0, "A" to 6.5), got.map { it.first to it.second.perShare })
        assertEquals(listOf("A" to day("2027-01-03")), DividendIncome.upcomingUnpriced(setOf("A", "B"), events, today, today.plusDays(14)))
    }
}

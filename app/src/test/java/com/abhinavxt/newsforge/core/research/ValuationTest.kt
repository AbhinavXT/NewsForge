package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValuationTest {

    private fun page(name: String) = javaClass.getResource("/research/screener-$name.html")!!.readText()
    private val tcs = ScreenerParser.parse("TCS", page("tcs"), 0L)!!

    @Test
    fun `the yearly accounts are read by line and period`() {
        assertEquals(142.64, tcs.statements.getValue("EPS in Rs").values.last(), 0.0)
        assertEquals("Mar 2026", tcs.yearly("EPS in Rs").keys.last())
        // The September balance sheet has no full year beside it.
        assertEquals(106_878.0, tcs.yearly("Reserves").values.last(), 0.0)
        assertEquals(11_283.0 / (362 + 106_878), tcs.debtToEquity!!, 1e-9)
    }

    @Test
    fun `fair value is the middle of the models and moves with growth`() {
        val v = Valuations.of(tcs)!!
        assertTrue(v.models.size >= 4)
        assertTrue(v.fair in v.models.minOf { it.second }..v.models.maxOf { it.second })
        assertTrue(v.bear!! < v.fair && v.fair < v.bull!!)
        assertEquals(v.fair, v.grid.fair[v.grid.growths.indexOf(v.growth)][v.grid.requireds.indexOf(v.required)]!!, 1e-9)
    }

    @Test
    fun `growth read back from a discounted value is the growth put in`() {
        assertEquals(0.12, Valuations.impliedGrowth(10.0, Valuations.dcf(10.0, 0.12, 0.13)!!, 0.13)!!, 1e-6)
        assertNull(Valuations.impliedGrowth(10.0, 1e9, 0.13))
        assertNull(Valuations.dcf(-1.0, 0.1, 0.13))
    }

    @Test
    fun `quality is scored for a company and withheld for a bank`() {
        val q = Valuations.quality(tcs)!!
        assertEquals(7, q.fChecked)
        // Borrowings rose and the margin slipped... only what the accounts say counts.
        assertEquals("safe", q.zone)
        assertTrue(q.roicPercent!! in 30.0..60.0)
        assertNull(Valuations.quality(ScreenerParser.parse("SBIN", page("sbin"), 0L)!!))
    }

    @Test
    fun `past valuation needs three years of prices`() {
        val closes = tcs.yearly("EPS in Rs").mapValues { it.value * 25 }
        val r = Valuations.peRange(tcs, closes)!!
        assertEquals(25.0, r.median, 1e-9)
        assertEquals(if (tcs.pe!! < 21.25) "cheap for itself" else if (tcs.pe!! > 28.75) "dear for itself" else "near its usual", r.read)
        assertNull(Valuations.peRange(tcs, closes.entries.take(2).associate { it.toPair() }))
        assertNotNull(tcs.pe)
    }

    @Test
    fun `the P E history runs monthly and skips losses`() {
        val f = tcs.copy(
            pe = 30.0, quarters = emptyList(),
            statements = mapOf(
                "Net Profit" to mapOf("Mar 2020" to 1.0, "Mar 2021" to 1.0, "Mar 2022" to 1.0, "Mar 2023" to 1.0, "Mar 2024" to 1.0),
                "EPS in Rs" to mapOf("Mar 2020" to 10.0, "Mar 2021" to 22.0, "Mar 2022" to -5.0, "Mar 2023" to 20.0, "Mar 2024" to 20.0),
            ),
        )
        val closes = mapOf("Feb 2020" to 200.0, "Mar 2020" to 200.0, "Sep 2020" to 320.0, "Mar 2021" to 440.0, "Sep 2021" to 440.0, "Mar 2023" to 400.0, "Mar 2024" to 800.0, "Jun 2024" to 400.0)
        val r = Valuations.peRange(f, closes)!!
        // Before the first year and in the run-up to a loss there is no figure; half way between 10 and 22 is 16.
        assertEquals(listOf("2020-03" to 20.0, "2020-09" to 20.0, "2021-03" to 20.0, "2023-03" to 20.0, "2024-03" to 40.0, "2024-06" to 20.0), r.history.map { it.first.toString() to it.second })
        assertEquals(20.0, r.median, 1e-9)
        assertEquals(83, r.cheaperPercent)
        assertEquals("dear for itself", r.read)
    }

    @Test
    fun `the reader's own growth and return replace the guesses`() {
        val base = Valuations.of(tcs)!!
        val own = Valuations.of(tcs, ownGrowth = 0.20, ownRequired = 0.10)!!
        assertEquals(0.20, own.growth, 1e-9)
        assertEquals(0.10, own.required, 1e-9)
        assertTrue(own.fair > base.fair)
        assertTrue(own.bull!! >= own.fair)
    }

    @Test
    fun `the accounts carry cash flow, debtor days and interest cover`() {
        assertEquals(48_013.0, tcs.lastYear("Free Cash Flow")!!, 0.0)
        assertEquals(93.0, tcs.lastYear("Debtor Days")!!, 0.0)
        assertTrue(tcs.interestCover!! > 20)
        assertNull("a bank's interest is its raw material", ScreenerParser.parse("SBIN", page("sbin"), 0L)!!.interestCover)
    }

    @Test
    fun `asking for more return never raises the value, and more growth never lowers it`() {
        for (own in listOf(null, 0.04, 0.08, 0.10, 0.15, 0.30)) {
            val v = Valuations.of(tcs, ownGrowth = own)!!
            val grid = v.grid.fair.map { row -> row.map { it!! } }
            grid.forEach { row -> row.zipWithNext { a, b -> assertTrue("$own $row", b <= a + 1e-6) } }
            grid.zipWithNext { a, b -> a.indices.forEach { assertTrue("$own column $it", b[it] >= a[it] - 1e-6) } }
            assertEquals(v.fair, grid[v.grid.growths.indexOf(v.growth)][v.grid.requireds.indexOf(v.required)], 1e-6)
        }
    }

    private fun earned(vararg eps: Pair<String, Double>) =
        tcs.copy(statements = mapOf("Net Profit" to eps.toMap(), "EPS in Rs" to eps.toMap()))

    private fun years(vararg years: Int) = years.map { "Mar $it" to 100 * Math.pow(1.1, it - 2020.0) }.toTypedArray()

    @Test
    fun `past growth is over the years the accounts are dated, not the columns counted`() {
        fun growth(vararg eps: Pair<String, Double>) = Valuations.pastGrowth(earned(*eps))?.rate
        assertEquals(0.10, growth(*years(2020, 2021, 2022, 2023, 2024, 2025))!!, 1e-9)
        // 2021 is missing: five years back is still 2020.
        assertEquals(0.10, growth(*years(2020, 2022, 2023, 2024, 2025))!!, 1e-9)
        // Neither five, four nor three years back is there.
        assertNull(growth(*years(2019, 2023, 2024, 2025)))
        assertNull(growth(*years(2023, 2024, 2025)))
    }

    @Test
    fun `past growth across a moved year end is a yearly rate over the months between`() {
        fun at(months: Int) = 100 * Math.pow(1.15, months / 12.0)
        fun growth(vararg eps: Pair<String, Double>) = Valuations.pastGrowth(earned(*eps))
        // The 15 months to Mar 2024 are no year; Dec 2022 is 39 months before Mar 2026.
        for (long in listOf("Mar 2024 15m", "Mar 202415m", "Mar 2024")) {
            val r = growth("Dec 2022" to 100.0, long to 999.0, "Mar 2025" to at(27), "Mar 2026" to at(39))!!
            assertEquals(long, 0.15, r.rate, 1e-9)
            assertEquals(39, r.months)
        }
        // Nearest five years: Dec 2020, 63 months back.
        assertEquals(63, growth("Dec 2020" to 100.0, "Dec 2021" to 115.0, "Dec 2022" to 132.0, "Mar 2024 15m" to 999.0, "Mar 2025" to 190.0, "Mar 2026" to at(63))!!.months)
        // A newest column that is not a year is passed over, unless the year before it is stale.
        val to = growth("Dec 2021" to 100.0, "Dec 2022" to 110.0, "Dec 2023" to 120.0, "Dec 2024" to 133.0, "Mar 2026 15m" to 999.0)!!
        assertEquals("Dec 2024" to 36, Periods.label(to.to) to to.months)
        assertNull(growth("Dec 2018" to 100.0, "Dec 2019" to 110.0, "Dec 2020" to 120.0, "Dec 2021" to 133.0, "Mar 2026 15m" to 999.0))
    }

    @Test
    fun `plain years give the same rate as before`() {
        for (name in listOf("tcs", "sbin")) {
            val eps = ScreenerParser.parse(name, page(name), 0L)!!.yearly("EPS in Rs")
            val v = eps.values.toList()
            val rate = Valuations.pastGrowth(ScreenerParser.parse(name, page(name), 0L)!!)!!.rate
            assertEquals(Math.pow(v.last() / v[v.size - 6], 1.0 / 5) - 1, rate, 0.0)
        }
    }

    @Test
    fun `the words about the growth used say where it came from`() {
        fun note(rate: Double, own: Double? = null) =
            Valuations.of(earned(*(2020..2025).map { "Mar $it" to 10 * Math.pow(1 + rate, it - 2020.0) }.toTypedArray()), ownGrowth = own)!!.growthNote
        assertEquals("Growth used: 12% a year, its record of earnings a share over 5 years to Mar 2025", note(0.12))
        assertEquals("Growth used: 18% a year; its record of earnings a share, 41% a year over 5 years to Mar 2025, is limited to 18%", note(0.41))
        assertEquals("Growth used: 0% a year; its record of earnings a share, -7% a year over 5 years to Mar 2025, is limited to 0%", note(-0.07))
        assertEquals("Growth used: 25% a year, yours", note(0.12, own = 0.25))
        assertEquals("Growth used: 5% a year, assumed: no rate can be worked out from the accounts here", Valuations.of(earned("Mar 2025" to 10.0))!!.growthNote)
        val moved = earned("Dec 2022" to 10.0, "Mar 2024 15m" to 99.0, "Mar 2025" to 12.0, "Mar 2026" to 10 * Math.pow(1.1, 3.25))
        assertEquals("Growth used: 10% a year, its record of earnings a share over 3 years and 3 months to Mar 2026", Valuations.of(moved)!!.growthNote)
        val profit = moved.copy(statements = moved.statements - "EPS in Rs", pe = 20.0)
        assertTrue(Valuations.of(profit)!!.growthNote.contains("its record of profit over"))
    }
}

package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.data.net.ExtraJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Against cut-down copies of real filings for September 2026 and the year before, and NSE's list of L&T's. */
class SegmentsTest {
    private fun file(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()
    private val sep = LocalDate.of(2026, 9, 30)
    private fun quarter(name: String, q: LocalDate = sep) = QuarterSegments("X", q, true, Segments.parse(file(name)), Segments.months(file(name)))
    private fun year(name: String) = listOf(quarter("results-$name.xml"), quarter("results-$name-year-before.xml", sep.minusYears(1)))

    @Test
    fun `takes filings only over https from the exchange`() {
        fun row(url: String) = mapOf(
            "symbol" to "TCS", "type" to "Integrated Filing- Financials", "qe_Date" to "30-SEP-2026",
            "broadcast_Date" to "08-Oct-2026 20:00:00", "consolidated" to "Consolidated", "xbrl" to url,
        )
        fun taken(url: String) = Segments.filings(listOf(row(url))).isNotEmpty()
        assertTrue(taken("https://nsearchives.nseindia.in/corporate/xbrl/a.xml"))
        assertTrue(taken("https://nsearchives.nseindia.com/corporate/xbrl/a.xml"))
        assertFalse(taken("http://nsearchives.nseindia.com/a.xml"))
        assertFalse(taken("https://nseindia.com.example.org/a.xml"))
        assertFalse(taken("https://evilnseindia.com/a.xml"))
        assertFalse(taken("https://nseindia.com@example.org/a.xml"))
    }

    @Test
    fun itcByBusinessAgainstTheYearBefore() {
        val table = Segments.table(year("itc"))!!
        assertFalse(table.regrouped)
        assertEquals(listOf("FMCG - Cigarettes", "FMCG - Others", "Agri Business", "Paperboards, Paper & Packaging", "Others"), table.lines.map { it.segment.name })
        val top = table.lines.first()
        assertEquals(16_237.11, top.segment.sales, 0.01)
        assertEquals(4_044.49, top.segment.profit!!, 0.01)
        assertEquals(50.0, top.share, 0.1)
        assertEquals(72.5, top.salesYoY!!, 0.1)
        assertEquals(-26.0, top.profitYoY!!, 0.1)
        assertEquals(100.0, table.lines.sumOf { it.share }, 0.001)
    }

    @Test
    fun businessesRedrawnSinceLastYearAreNotCompared() {
        val table = Segments.table(year("lt"))!!
        assertTrue(table.regrouped)
        assertTrue(table.lines.all { it.salesYoY == null && it.profitYoY == null })
        // The filing lists its deductions as if they were businesses.
        assertTrue(table.lines.none { it.segment.name.startsWith("Less") || it.segment.name.startsWith("Add") })
        assertEquals(-15.66, table.lines.last().segment.profit!!, 0.01)
    }

    @Test
    fun aCompanyWithOneBusinessHasNoTable() {
        assertEquals(emptyList<Segment>(), Segments.parse(file("results-maruti.xml")))
        assertNull(Segments.table(listOf(quarter("results-maruti.xml"))))
        assertTrue(runCatching { Segments.parse("<html/>".toByteArray()) }.isFailure)
    }

    @Test
    fun picksTheGroupsNewestFilingAndTheSameQuarterLastYear() {
        val filings = Segments.filings(ExtraJson.nseList(file("results-list.json")))
        val wanted = Segments.wanted(filings)
        assertEquals(listOf(sep, sep.minusYears(1)), wanted.map { it.quarter })
        assertTrue(wanted.all { it.consolidated })
        // March 2026 standalone was filed three times; only the last counts.
        assertEquals(1, filings.count { it.quarter == LocalDate.of(2026, 3, 31) && !it.consolidated })
    }

    @Test
    fun aNewBusinessLeavesTheOthersCompared() {
        fun q(at: LocalDate, vararg s: Segment) = QuarterSegments("X", at, true, s.toList(), 3)
        val table = Segments.table(listOf(q(sep, Segment("Oil", 150.0, 5.0), Segment("Solar", 10.0, null)), q(sep.minusYears(1), Segment("OIL", 100.0, -5.0))))!!
        assertFalse(table.regrouped)
        assertEquals(50.0, table.lines[0].salesYoY!!, 0.001)
        assertNull("no growth from a loss", table.lines[0].profitYoY)
        assertNull(table.lines[1].salesYoY)
    }

    @Test
    fun keepsAndReadsBack() {
        val q = QuarterSegments("ABC", sep, false, listOf(Segment("A \"b\"", 1.5, null), Segment("C", 0.0, -2.0)))
        assertEquals(q, Segments.decode(Segments.encode(q)))
        assertNull(Segments.decode("{\"s\":\"ABC\",\"q\""))
        assertEquals(sep, Segments.ended(LocalDate.of(2026, 12, 31)))
        assertEquals(LocalDate.of(2026, 12, 31), Segments.ended(LocalDate.of(2027, 1, 1)))
    }

    @Test
    fun sixMonthsAreNotComparedWithThree() {
        assertEquals(3, Segments.months(file("results-itc.xml")))
        val half = String(file("results-itc.xml")).replace("<xbrli:startDate>2026-07-01<", "<xbrli:startDate>2026-04-01<")
        assertEquals(6, Segments.months(half.toByteArray()))
        fun q(at: LocalDate, months: Int?) = QuarterSegments("X", at, true, listOf(Segment("A", 200.0, 20.0), Segment("B", 100.0, 10.0)), months)
        fun table(now: Int?, then: Int?) = Segments.table(listOf(q(sep, now), q(sep.minusYears(1), then)))!!
        assertTrue(table(6, 3).otherPeriod)
        // Unknown on either side, as in a cache written before the periods were kept.
        for (t in listOf(table(6, 3), table(3, null), table(null, 3), table(0, 0))) assertTrue(t.lines.all { it.salesYoY == null && it.profitYoY == null })
        assertFalse(table(3, null).otherPeriod)
        assertTrue(table(3, null).undated && table(0, 0).unchanged != null)
        assertNull(table(3, 3).unchanged)
        assertEquals(listOf("quarter", "half year", "period"), listOf(3, 6, null).map { table(it, it).noun })
        assertEquals(0.0, table(6, 6).lines[0].salesYoY!!, 0.001)
        val old = Segments.decode("""{"s":"X","q":"2026-09-30","c":true,"b":[["A",1.0,null]]}""")!!
        assertNull(old.months)
        assertEquals(q(sep, 6), Segments.decode(Segments.encode(q(sep, 6))))
    }
}

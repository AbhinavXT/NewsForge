package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.desk.CompanyAnswers
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HalfYearlyTest {

    private fun html(name: String) = requireNotNull(javaClass.getResourceAsStream("/research/$name")).use { it.readBytes().decodeToString() }
    private fun parse(html: String) = requireNotNull(ScreenerParser.parse("X", html, 1L))

    /** The TCS page as a half-yearly reporter's would be: only the March and September columns. */
    private fun halfYearly(): Fundamentals {
        val doc = Jsoup.parse(html("screener-tcs.html"))
        for (table in listOfNotNull(doc.selectFirst("#quarters table"), doc.selectFirst("#shareholding table"))) {
            val drop = table.select("thead th").mapIndexedNotNull { i, th -> i.takeIf { th.text().startsWith("Jun") || th.text().startsWith("Dec") } }
            for (tr in table.select("tr")) tr.children().filterIndexed { i, _ -> i in drop }.forEach { it.remove() }
        }
        return parse(doc.outerHtml())
    }

    private fun pct(now: Double, then: Double) = (now - then) / then * 100

    @Test
    fun aYearAgoIsTwelveMonthsBackNotFourColumns() {
        val f = halfYearly()
        val at = f.quarters.associateBy { it.period }
        assertEquals("Sep 2026", f.quarters.last().period)
        assertEquals(pct(at.getValue("Sep 2026").sales!!, at.getValue("Sep 2025").sales!!), f.salesYoY!!, 1e-9)
        assertEquals(pct(at.getValue("Sep 2026").netProfit!!, at.getValue("Sep 2025").netProfit!!), f.profitYoY!!, 1e-9)
        val promoters = f.quarterlyHoldings.getValue("Promoters")
        assertEquals(promoters.getValue("Sep 2026") - promoters.getValue("Sep 2025"), f.promoterChange!!, 1e-9)
    }

    @Test
    fun aYearsSalesAreTheLastTwoHalfYears() {
        val f = halfYearly()
        assertEquals(f.quarters.takeLast(2).sumOf { it.sales!! }, CompanySize.of(f)!!.annualSalesCrore!!, 1e-9)
        assertEquals("half year", Periods.noun(f.quarters))
    }

    @Test
    fun theWordsSayHalfYearAndTheStreakOfQuartersIsLeftOut() {
        val f = halfYearly()
        val notes = BuyStrengthScorer.score(StrengthInputs("X", 1_800_000_000_000, fundamentals = f)).pillars.flatMap { it.factors }
        assertTrue(notes.any { it.label == "Latest half year" && it.note.startsWith("Half year: sales") })
        assertTrue(notes.none { it.label == "Profit streak" })
        assertTrue(CompanyAnswers.results("X", f, null).startsWith("X, half year to Sep 2026"))
    }

    /** What the four-columns-back arithmetic gave for these pages, which report every quarter. */
    @Test
    fun quarterlyReportersReadAsBefore() {
        for (name in listOf("screener-tcs.html", "screener-sbin.html")) {
            val f = parse(html(name))
            val q = f.quarters
            assertEquals(pct(q.last().sales!!, q[q.size - 5].sales!!), f.salesYoY!!, 0.0)
            assertEquals(pct(q.last().netProfit!!, q[q.size - 5].netProfit!!), f.profitYoY!!, 0.0)
            val row = Jsoup.parse(html(name)).selectFirst("#shareholding table")!!.select("tbody tr")
                .firstOrNull { it.text().startsWith("Promoters") }?.select("td")?.drop(1)?.mapNotNull { ScreenerParser.number(it.text()) }
            assertEquals(row?.let { it.last() - it[it.size - 5] }, f.promoterChange)
            assertEquals(q.takeLast(4).sumOf { it.sales!! }, CompanySize.of(f)!!.annualSalesCrore!!, 0.0)
            assertEquals(q.takeLast(4), Periods.trailingYear(q))
            q.forEachIndexed { i, now -> assertEquals(q.getOrNull(i - 4), Periods.yearBefore(q, now)) }
            assertEquals("quarter", Periods.noun(q))
        }
    }

    private fun quarters(vararg periods: String) = periods.map { Quarter(it, 10.0, 1.0) }

    @Test
    fun gapsChangedYearEndsAndOddNamesAreNotKnown() {
        // A missing quarter: no year's sum, and no nearest column for a year ago.
        val gap = quarters("Jun 2025", "Sep 2025", "Mar 2026", "Jun 2026", "Sep 2026")
        assertNull(Periods.trailingYear(gap))
        assertNull(Periods.yearBefore(gap, Quarter("Dec 2026", null, null)))
        assertEquals("period", Periods.noun(quarters("Jun 2025", "Sep 2025", "Mar 2026")))
        // Year-end moved from June to March: by date, whatever the column count.
        val moved = quarters("Jun 2024", "Dec 2024", "Jun 2025", "Sep 2025", "Dec 2025", "Mar 2026")
        assertNull(Periods.yearBefore(moved, moved.last()))
        assertNull(Periods.trailingYear(moved))
        // Gone quarterly: three months are not set against six.
        val switched = quarters("Sep 2024", "Mar 2025", "Sep 2025", "Mar 2026", "Jun 2026", "Sep 2026")
        assertNull(Periods.yearBefore(switched, switched.last()))
        assertNull(Periods.trailingYear(switched))
        // A long or unnamed column is nobody's quarter.
        assertNull(Periods.trailingYear(quarters("Dec 2025", "Mar 2026 15m", "Jun 2026", "Sep 2026")))
        assertNull(Periods.yearBefore(quarters("Sep 2025 9m", "Sep 2026"), Quarter("Sep 2026", null, null)))
        assertNull(Periods.trailingYear(quarters("", "Sep 2026")))
    }

    private val quarterly = arrayOf("Sep 2024", "Dec 2024", "Mar 2025", "Jun 2025", "Sep 2025")

    private fun yearAgo(q: List<Quarter>) = Periods.yearBefore(q, q.last())?.period

    @Test
    fun theFirstSixMonthColumnAfterQuartersHasNoKnownLength() {
        val one = quarters(*quarterly, "Mar 2026")
        assertNull(yearAgo(one))
        assertNull(ResultReadings.of(one))
        assertNull(Periods.trailingYear(one))
        assertEquals("period", Periods.noun(one))
        val said = CompanyAnswers.results("X", parse(html("screener-tcs.html")).copy(quarters = one), null)
        assertTrue(said, said.startsWith("X, period to Mar 2026"))

        // A second one tells: half years, still not to be set against a quarter.
        val two = quarters(*quarterly, "Mar 2026", "Sep 2026")
        assertNull(yearAgo(two))
        assertEquals(two.takeLast(2), Periods.trailingYear(two))
        assertEquals("half year", Periods.noun(two))

        val three = quarters(*quarterly, "Mar 2026", "Sep 2026", "Mar 2027")
        assertEquals("Mar 2026", yearAgo(three))
        assertEquals(three.takeLast(2), Periods.trailingYear(three))
    }

    @Test
    fun backToQuartersSixMonthsAreNotSetAgainstThree() {
        assertNull(yearAgo(quarters("Mar 2025", "Sep 2025", "Mar 2026", "Sep 2026", "Dec 2026", "Mar 2027")))
        assertNull(yearAgo(quarters(*quarterly, "Mar 2026", "Jun 2026", "Sep 2026", "Dec 2026", "Mar 2027")))
    }

    @Test
    fun theQuarterAfterAMissingOneShowsNoGrowth() {
        val gap = quarters("Mar 2025", "Jun 2025", "Sep 2025", "Dec 2025", "Jun 2026")
        assertNull(yearAgo(gap))
        assertNull(Periods.trailingYear(gap))
        assertEquals("period", Periods.noun(gap))
        assertEquals("Sep 2025", yearAgo(gap + quarters("Sep 2026")))
    }
}

package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ScreenerParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DateFiltersTest {

    private val today = LocalDate.of(2026, 12, 24)

    private fun at(date: LocalDate, hour: Int = 0, minute: Int = 0) = date.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun meeting(days: Long, seen: Long = 0, title: String = "Financial Results") =
        ResultsMeeting(at(today.plusDays(days)), at(today.plusDays(seen), 12), title)

    private fun days(vararg meetings: ResultsMeeting, now: Long = at(today, 10)): Pair<Double?, Double?> =
        ResultsDays.of(meetings.toList(), now).let { it[Formula.Fact.RESULTS_IN] to it[Formula.Fact.RESULTS_AGO] }

    private fun query(text: String): Formula.Query = when (val read = Formula.parse(text)) {
        is Formula.Parsed.Ok -> read.query
        is Formula.Parsed.Error -> throw AssertionError("$text: ${read.message}")
    }

    private fun error(text: String): String = (Formula.parse(text) as? Formula.Parsed.Error)?.message ?: throw AssertionError("parsed: $text")

    private fun rule(text: String) = ScanRule("r", "R", emptyList(), formula = query(text))

    private val bar = Candle(MarketClock.closeMillis(today), 100.0, 100.0, 100.0, 100.0, 1.0)
    private val now = at(today, 20)

    @Test
    fun `calendar days in India, 0 on the day`() {
        assertEquals(0.0 to 0.0, days(meeting(0)))
        assertEquals(1.0 to null, days(meeting(1)))
        assertEquals(null to 1.0, days(meeting(-1)))
        assertEquals(null to null, days())
        assertEquals(1.0 to null, days(meeting(1), now = at(today, 23, 59)))
        assertEquals(0.0 to 0.0, days(meeting(1), now = at(today.plusDays(1))))
        assertEquals(null to 1.0, days(meeting(1), now = at(today.plusDays(2), 0, 1)))
        assertEquals(5.0 to 90.0, days(meeting(-180), meeting(-90, -90), meeting(5), meeting(95)))
    }

    @Test
    fun `a moved or cancelled meeting gives way to the newer notice`() {
        // Off the list since two days ago, while the new date is still on it.
        assertEquals(9.0 to null, days(meeting(3, seen = -2), meeting(9)))
        // The old date has passed: it was never held.
        assertEquals(4.0 to null, days(meeting(-5, seen = -8), meeting(4)))
        // Held, and last seen on its day; the next one is a quarter later.
        assertEquals(80.0 to 10.0, days(meeting(-10, seen = -10), meeting(80)))
        // Both still listed: nothing tells them apart, so the earlier.
        assertEquals(3.0 to null, days(meeting(3), meeting(9)))
        assertEquals(null to null, days(meeting(3), meeting(3, title = "Board Meeting to consider results cancelled")))
    }

    @Test
    fun `unknown never matches, and needs no company page`() {
        val unknown = mapOf<Formula.Fact, Double>()
        for (text in listOf("resultsin <= 7", "not resultsin <= 7", "resultsago >= 0", "not resultsago >= 0")) {
            assertTrue(text, ScanEngine.run("A", listOf(bar), listOf(rule(text)), facts = unknown).isEmpty())
        }
        assertEquals(1, ScanEngine.run("A", listOf(bar), listOf(rule("resultsin <= 7")), facts = mapOf(Formula.Fact.RESULTS_IN to 7.0)).size)
        val dated = rule("resultsin <= 7 sort by resultsin")
        assertFalse(dated.needsAccounts)
        assertFalse(dated.accountsOnly)
        assertTrue(dated.noStreak && dated.onlyToday && dated.neverRings)
        assertFalse(rule("resultsin <= 7 and close > 1").neverRings)
        assertTrue(rule("pe < 10 and resultsin <= 7").accountsOnly)
        for (text in listOf("within(3, resultsin < 2)", "streak(resultsin < 9) > 1", "close crosses above resultsin")) {
            assertTrue(text, "today only" in error(text))
        }
        assertTrue(error("ago(resultsin, 1) > 0").isNotEmpty())
    }

    @Test
    fun `stocks without a date are counted and worded as such`() {
        val dated = rule("resultsin <= 7")
        val bars = mapOf("A" to listOf(bar), "B" to listOf(bar))
        val known = mapOf("A" to mapOf(Formula.Fact.RESULTS_IN to 3.0))
        val results = ScanResults.of(bars.keys, bars, emptyMap(), listOf(dated), known, now)
        assertEquals(1, results.judged(listOf(dated)))
        assertFalse(results.fresh.getValue("A").accounts)
        assertEquals("Checked 1 of 2 stocks. 1 could not be checked: no results date announced.", results.checkedNote(dated))
        val none = ScanResults.of(bars.keys, bars, emptyMap(), listOf(dated), emptyMap(), now)
        assertEquals("No match among the 0 of 2 stocks checked. 2 could not be checked: no results date announced.", none.emptyNote(dated))
        val reading = ScanEngine.explain(dated, ScanInput(listOf(bar), nowMillis = now)).single()
        assertNull(reading.holds)
        assertTrue(reading.values, "no results date announced" in reading.values)
    }

    private fun page(name: String): Fundamentals =
        requireNotNull(ScreenerParser.parse("X", requireNotNull(javaClass.getResource("/research/screener-$name.html")).readText(), 1L))

    private fun value(text: String, page: Fundamentals, nowMillis: Long = now): Double? {
        val input = ScanInput(listOf(bar), DatedFacts(emptyMap(), emptyMap(), data = StockData(page)), nowMillis = nowMillis)
        return Formula.value(query("$text > 0").conditions.single().left, input, 0)
    }

    @Test
    fun `change is the difference in points by the figure's own step`() {
        for (page in listOf(page("tcs"), page("sbin"))) {
            for (of in listOf("quarterly(fii)", "quarterly(promoter)", "quarterly(opm)", "opm", "payout")) {
                for (n in listOf(1, 4)) {
                    // The plain yearly word is the company fact, so the newest column is asked as a mean of one.
                    val now = value(if (of.startsWith("quarterly")) of else "avg($of, 1)", page)
                    val then = value("ago($of, $n)", page)
                    val expected = if (now == null || then == null) null else now - then
                    assertEquals("change($of, $n)", expected, value("change($of, $n)", page))
                }
            }
        }
        val tcs = page("tcs")
        assertEquals(value("quarterly(fii)", tcs)!! - value("ago(quarterly(fii), 4)", tcs)!!, value("change(quarterly(fii), 4)", tcs)!!, 1e-9)
        assertNull(value("change(quarterly(fii), 99)", tcs))
        // Newest quarter over 9 months old.
        assertNull(value("change(quarterly(fii), 1)", tcs, at(LocalDate.of(2028, 6, 1))))
        assertNull(value("change(quarterly(fii), 1)", tcs.copy(quarterlyHoldings = emptyMap())))
    }

    @Test
    fun `change is refused for amounts and days, and the day's change stays`() {
        assertTrue("growth(sales, 3)" in error("change(sales, 3) > 0"))
        assertTrue("growth(quarterly(profit), 4)" in error("change(quarterly(profit), 4) > 0"))
        assertTrue("debtordays - ago(debtordays, 1)" in error("change(debtordays, 1) > 0"))
        assertTrue("ret(n)" in error("change(close, 5) > 0"))
        assertEquals("Condition 1: change takes no period", error("change(14) > 0"))
        assertEquals("change > 5", Formula.format(query("change > 5")))
        assertEquals("change(quarterly(fii), 4) > 1", Formula.format(query("change(quarterly(fii),4) > 1")))
        assertTrue("fii is known by quarter only" in error("change(fii, 1) > 0"))
    }

    @Test
    fun `the editor names, round trips and finds both`() {
        for (text in listOf("resultsin <= 7", "resultsago < 3", "change(quarterly(fii), 4) > 1", "change(roce, 1) > 2")) {
            val test = ScanDraft.operand(query(text).conditions.single().left.let(Formula::format))!!
            val side = SideEdit.of(test)
            assertEquals(text, test, side.build().operand)
            assertEquals(text, ScanEdit.new().let { it.copy(draft = it.draft.withText(text)) }.rule!!.formula, query(text))
        }
        assertEquals("Days to results", ScanValues.name(Formula.Operand.Known(Formula.Fact.RESULTS_IN)))
        assertEquals("Change in FII holding over 4 quarters", ScanValues.name(query("change(quarterly(fii), 4) > 0").conditions.single().left))
        fun first(search: String) = Formula.format(ScanValues.search(search).first().operand)
        assertEquals("change(quarterly(fii), 4)", first("fii change"))
        assertEquals("change(quarterly(promoter), 4)", first("promoter change"))
        assertEquals("resultsin", first("results next week"))
        assertEquals("change", first("day's change"))
    }
}

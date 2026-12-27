package com.abhinavxt.newsforge.core.research

import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendsTest {

    private fun page(name: String) = ScreenerParser.parse(name, javaClass.getResource("/research/screener-$name.html")!!.readText(), 0)!!

    /** Six flat, healthy years to Mar 2026; each test bends one line. Null is a blank cell. */
    private fun company(
        vararg changed: Pair<String, List<Double?>>,
        years: List<Int> = (2021..2026).toList(),
        promoters: List<Double?> = List(12) { 50.0 },
        lender: Boolean = false,
    ): Fundamentals {
        val flat = mapOf(
            "Sales" to 1000.0, "Net Profit" to 100.0, "EPS in Rs" to 10.0, "OPM %" to 20.0,
            "Cash from Operating Activity" to 100.0, "Free Cash Flow" to 80.0, "Dividend Payout %" to 40.0,
            "Borrowings" to 10.0, "Equity Capital" to 100.0, "Reserves" to 900.0, "Debtor Days" to 60.0,
        ).mapValues { (_, v) -> List<Double?>(years.size) { v } }
        val rows = flat + changed.toMap() + if (lender) mapOf("Financing Profit" to List<Double?>(years.size) { -1.0 }) else emptyMap()
        val labels = years.map { "Mar $it" }
        val quarters = (0 until promoters.size).map { YearMonth.of(2026, 9).minusMonths(3L * (promoters.size - 1 - it)) }
            .map { it.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase) + " " + it.year }
        fun cells(columns: List<String>, values: List<Double?>) = columns.zip(values).mapNotNull { (c, v) -> v?.let { c to it } }.toMap()
        return page("tcs").copy(
            statements = rows.mapValues { (_, v) -> cells(labels, v) },
            yearColumns = labels + "TTM",
            quarterlyHoldings = mapOf("Promoters" to cells(quarters, promoters)),
            holdingColumns = quarters,
        )
    }

    private fun years(vararg v: Number?) = v.map { it?.toDouble() }
    private fun warnings(vararg changed: Pair<String, List<Double?>>) = Trends.of(company(*changed)).warnings
    private fun fires(start: String, vararg changed: Pair<String, List<Double?>>) {
        val found = warnings(*changed)
        assertTrue("$found", found.any { it.startsWith(start) })
    }
    private fun quiet(start: String, vararg changed: Pair<String, List<Double?>>) {
        val found = warnings(*changed)
        assertTrue("$found", found.none { it.startsWith(start) })
    }

    @Test fun `a flat company makes every check and finds nothing`() {
        val t = Trends.of(company())
        assertEquals(emptyList<String>(), t.warnings)
        assertEquals(8, t.checksMade)
        assertEquals(0, t.checksNotMade)
    }

    @Test fun `profit up while cash falls`() {
        val cash = "Cash from Operating Activity" to years(100, 100, 100, 70, 100, 100)
        fires("Profit over 2024 to 2026", "Net Profit" to years(100, 100, 100, 101, 100, 100), cash)
        quiet("Profit over", cash)
        quiet("Profit over", "Net Profit" to years(100, 100, 100, 101, 100, 100))
    }

    @Test fun `cash must fall by a tenth`() {
        val profit = "Net Profit" to years(100, 100, 100, 101, 100, 100)
        fires("Profit over", profit, "Cash from Operating Activity" to years(100, 100, 100, 70, 100, 100))
        quiet("Profit over", profit, "Cash from Operating Activity" to years(100, 100, 100, 71, 100, 100))
    }

    @Test fun `a smaller loss is no warning, and an earlier loss is worded as one`() {
        val cash = "Cash from Operating Activity" to years(100, 100, 100, 50, 100, 100)
        quiet("Profit over", "Net Profit" to years(-300, -300, -300, -100, -100, -100), cash)
        val found = warnings("Net Profit" to years(-300, -300, -300, 100, 100, 100), cash)
        assertTrue("$found", found.any { "up from a loss of 900 crore" in it })
    }

    @Test fun `profit not turning into cash`() {
        fires("From 2022 to 2026", "Cash from Operating Activity" to List(6) { 59.0 })
        quiet("From 2022", "Cash from Operating Activity" to List(6) { 60.0 })
        // Five years of losses leave nothing to turn into cash: not made, as is the share check.
        val losses = Trends.of(company("Net Profit" to List(6) { -100.0 }, "Dividend Payout %" to List(6) { 0.0 }))
        assertEquals(2, losses.checksNotMade)
    }

    @Test fun `debt growing faster than profit`() {
        fun debt(then: Int, now: Int) = "Borrowings" to years(0, 0, then, then, then, now)
        fires("Borrowings rose", debt(400, 601))
        quiet("Borrowings rose", debt(400, 600))
        // Up sharply but no more than half of shareholders' money.
        quiet("Borrowings rose", debt(200, 500))
        // Profit kept pace.
        quiet("Borrowings rose", debt(400, 640), "Net Profit" to years(100, 100, 100, 100, 100, 160))
        fires("Borrowings rose", debt(400, 640), "Net Profit" to years(100, 100, 100, 100, 100, 159))
    }

    @Test fun `no debt comparison across the lease change`() {
        val t = Trends.of(company("Borrowings" to years(1, 1, 1, 1, 1, 900), years = (2017..2022).toList()))
        assertTrue(t.warnings.none { it.startsWith("Borrowings") })
        assertEquals(1, t.checksNotMade)
        val line = t.lines.first { it.name == "Borrowings" }
        assertNull(line.growth)
        assertNotNull(line.note)
    }

    @Test fun `margin slipping`() {
        fires("Operating margin", "OPM %" to years(20, 20, 20, 20, 17, 17))
        quiet("Operating margin", "OPM %" to years(20, 20, 20, 20, 17, 18))
    }

    @Test fun `customers paying later`() {
        fires("Customers", "Debtor Days" to years(60, 60, 60, 60, 60, 75))
        quiet("Customers", "Debtor Days" to years(60, 60, 60, 60, 60, 74))
        // Over a quarter more, but under 15 days.
        quiet("Customers", "Debtor Days" to years(40, 40, 40, 40, 40, 54))
        // 15 days more, but under a quarter more.
        quiet("Customers", "Debtor Days" to years(100, 100, 100, 100, 100, 115))
    }

    @Test fun `earnings per share behind profit`() {
        val profit = "Net Profit" to years(100, 100, 100, 100, 100, 200) // 14.9% a year
        fires("Earnings per share grew slower", profit, "EPS in Rs" to years(10, 10, 10, 10, 10, 17)) // 11.2%
        quiet("Earnings per share", profit, "EPS in Rs" to years(10, 10, 10, 10, 10, 18)) // 12.5%
    }

    @Test fun `dividends above free cash`() {
        fires("Dividends over 2024 to 2026", "Free Cash Flow" to List(6) { 39.0 })
        quiet("Dividends", "Free Cash Flow" to List(6) { 40.0 })
    }

    @Test fun `the promoters' holding falling over twelve quarters`() {
        fun held(first: Double, last: Double) = Trends.of(company(promoters = listOf(first) + List(10) { 50.0 } + last)).warnings
        assertEquals(listOf("Promoters' holding fell from 53.00% to 50.00% (Dec 2023 to Sep 2026). New shares issued to others can cause this as well as selling."), held(53.0, 50.0))
        assertEquals(emptyList<String>(), held(52.9, 50.0))
        assertEquals(1, Trends.of(company(promoters = List(8) { 50.0 })).checksNotMade)
    }

    @Test fun `a missing figure is not zero and its check is not made`() {
        val t = Trends.of(company("Cash from Operating Activity" to years(100, 100, 100, 100, null, 100)))
        assertEquals(emptyList<String>(), t.warnings)
        assertEquals(2, t.checksNotMade)
        assertNull(t.lines.first { it.name == "Cash from operations" }.points[4].value)
    }

    @Test fun `a year the page skips stays a gap and does not shorten the span`() {
        val t = Trends.of(company("Sales" to years(100, 100, 100, 100, 161), years = listOf(2021, 2022, 2024, 2025, 2026)))
        val sales = t.lines.first()
        assertEquals(6, sales.points.size)
        assertNull(sales.points[2].value)
        assertEquals(10.0, sales.growth!!, 0.05) // over five years, not four
    }

    @Test fun `no growth from a loss, and no share check either`() {
        val t = Trends.of(company("Net Profit" to years(-50, 100, 100, 100, 100, 100)))
        assertNull(t.lines.first { it.name == "Profit" }.growth)
        assertEquals(1, t.checksNotMade)
    }

    @Test fun `under five years only the holding is checked`() {
        val t = Trends.of(company(years = (2023..2026).toList()))
        assertEquals(4, t.years)
        assertEquals(1, t.checksMade)
        assertEquals(7, t.checksNotMade)
    }

    @Test fun `a lender has two checks and its own lines`() {
        val t = Trends.of(company("Cash from Operating Activity" to List(6) { -5.0 }, lender = true))
        assertEquals(2, t.checksMade)
        assertEquals(emptyList<String>(), t.warnings)
        assertEquals(listOf("Revenue", "Profit", "Return on equity (ROE)", "Gross bad loans", "Net bad loans"), t.lines.map { it.name })
    }

    @Test fun `bad loans more than fifteen months old say when they were last known`() {
        fun note(last: String): String? {
            val f = company(lender = true).copy(
                quarterColumns = listOf("Mar 2025", "Jun 2025", "Sep 2026"),
                quarterlyLines = mapOf("Gross NPA %" to mapOf(last to 2.0)),
            )
            return Trends.of(f).lines.first { it.name == "Gross bad loans" }.note
        }
        assertEquals("Last known Mar 2025.", note("Mar 2025")) // 18 months
        assertNull(note("Jun 2025")) // 15 months
    }

    @Test fun `a newest column that is not twelve months is left out and shifts nothing`() {
        val base = company("Sales" to years(1, 2, 3, 4, 5, 6))
        val marked = base.copy(
            statements = base.statements.mapValues { (_, row) -> row + ("Mar 2027 15m" to 999.0) },
            yearColumns = base.yearColumns.dropLast(1) + "Mar 2027 15m" + "TTM",
        )
        val t = Trends.of(marked)
        val sales = t.lines.first()
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), sales.points.map { it.value })
        assertEquals(YearMonth.of(2026, 3), sales.last!!.period)
        assertEquals(6, t.years)
        assertEquals(8, t.checksMade)
    }

    @Test fun `earnings per share says whether each rose or fell`() {
        fun said(profit: Int, eps: Int) =
            warnings("Net Profit" to years(100, 100, 100, 100, 100, profit), "EPS in Rs" to years(10, 10, 10, 10, 10, eps)).single { it.startsWith("Earnings") }
        assertEquals("Earnings per share grew slower than profit: 11.2% a year against 14.9% (2021 to 2026).", said(200, 17))
        assertEquals("Earnings per share fell 4.4% a year while profit grew 14.9% (2021 to 2026).", said(200, 8))
        assertEquals("Earnings per share fell 12.9% a year while profit fell 2.1% (2021 to 2026).", said(90, 5))
    }

    @Test fun `few years with the same year-end are called that`() {
        val t = Trends.of(company(years = (2023..2026).toList()))
        assertEquals("Only 4 years of accounts ending in the same month are known; the yearly checks need 5.", t.shortHistory)
        assertNull(Trends.of(company()).shortHistory)
    }

    @Test fun `no yearly growth across a loss`() {
        val t = Trends.of(
            company(
                "Net Profit" to years(100, 100, -5, 100, 100, 200),
                "Cash from Operating Activity" to years(100, 0, 100, 100, 100, 200),
                "Borrowings" to years(10, 0, 10, 10, 10, 20),
            ),
        )
        fun line(name: String) = t.lines.first { it.name == name }
        assertNull(line("Profit").growth)
        assertEquals("Not given: losses in between", line("Profit").note)
        assertNull(line("Cash from operations").growth)
        assertEquals("Not given: a year at zero or below in between", line("Cash from operations").note)
        assertNotNull(line("Borrowings").growth)
        assertNotNull(line("Sales").growth)
    }

    @Test fun `TCS shows twelve years and no debt warning`() {
        val t = Trends.of(page("tcs"))
        println("TCS ${t.checksMade}/${t.checksNotMade} ${t.warnings}")
        assertEquals(12, t.years)
        assertEquals(8, t.checksMade)
        assertTrue(t.warnings.none { it.startsWith("Borrowings") })
        assertEquals(12, t.lines.first().points.size)
        assertEquals(267021.0, t.lines.first().last!!.value!!, 0.0)
        assertEquals(YearMonth.of(2015, 3), t.lines.first().first!!.period)
    }

    @Test fun `SBIN shows the lender set and no margin or cash warning`() {
        val t = Trends.of(page("sbin"))
        println("SBIN ${t.checksMade}/${t.checksNotMade} ${t.warnings} ${t.lines.drop(3).map { l -> l.points.map { it.value } }}")
        assertEquals(2, t.checksMade)
        assertTrue(t.warnings.none { it.startsWith("Operating margin") || "cash" in it })
        assertEquals(listOf("Revenue", "Profit", "Return on equity (ROE)", "Gross bad loans", "Net bad loans"), t.lines.map { it.name })
        assertEquals(15.0, t.lines[2].last!!.value!!, 0.0)
        assertNotNull(t.lines[3].last)
    }
}

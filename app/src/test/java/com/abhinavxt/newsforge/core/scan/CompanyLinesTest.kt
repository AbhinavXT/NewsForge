package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ScreenerParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanyLinesTest {

    private fun saved(name: String): Fundamentals {
        val html = requireNotNull(javaClass.getResourceAsStream("/research/$name")).use { it.readBytes().decodeToString() }
        return requireNotNull(ScreenerParser.parse("X", html, 1L))
    }

    private fun table(columns: List<String>, vararg rows: Pair<String, List<String>>): String =
        "<table class=\"data-table\"><thead><tr><th></th>" + columns.joinToString("") { "<th>$it</th>" } + "</tr></thead><tbody>" +
            rows.joinToString("") { (name, cells) -> "<tr><td>$name</td>" + cells.joinToString("") { "<td>$it</td>" } + "</tr>" } +
            "</tbody></table>"

    private fun page(vararg sections: Pair<String, String>): Fundamentals {
        val html = "<ul id=\"top-ratios\"><li><span class=\"name\">Current Price</span><span class=\"number\">10</span></li></ul>" +
            sections.joinToString("") { (id, table) -> "<section id=\"$id\">$table</section>" }
        return requireNotNull(ScreenerParser.parse("X", html, 1L))
    }

    private fun sales(columns: List<String>, vararg cells: String) = page("profit-loss" to table(columns, "Sales" to cells.toList()))

    private fun Fundamentals.year(line: CompanyLine) = CompanyLines.yearly(this, line)
    private fun Fundamentals.quarter(line: CompanyLine) = CompanyLines.quarterly(this, line)

    @Test
    fun savedPageOfACompany() {
        val f = saved("screener-tcs.html")
        assertEquals(9.41, f.year(CompanyLine.SALES).growth(10)!!, 0.005)
        assertEquals(53.1, f.year(CompanyLine.ROCE).average(10)!!, 1e-9)
        // 44 39 47 47 49 54 59 63 64 65: the middle two are 49 and 54.
        assertEquals(51.5, f.year(CompanyLine.ROCE).median(10)!!, 1e-9)
        assertEquals(7_688.0, f.year(CompanyLine.DEBT).ago(3)!!, 0.0)
        // Not the half-year Sep 2026 column, and not TTM.
        assertEquals(11_283.0, f.year(CompanyLine.DEBT).value()!!, 0.0)
        assertEquals(267_021.0, f.year(CompanyLine.SALES).value()!!, 0.0)
        assertEquals(107_240.0, f.year(CompanyLine.NET_WORTH).value()!!, 0.0)
        assertEquals(13_784.0, f.quarter(CompanyLine.PROFIT).ago(2)!!, 0.0)
        assertEquals((73_188.0 / 65_799 - 1) * 100, f.quarter(CompanyLine.SALES).growth(4)!!, 1e-9)
        assertEquals(9.01, f.quarter(CompanyLine.FII).value()!!, 0.0)
        assertEquals(9.07, f.quarter(CompanyLine.FII).ago(1)!!, 0.0)
        assertEquals(72.41, f.quarter(CompanyLine.PROMOTER).ago(11)!!, 0.0)
        assertEquals(43.0, f.year(CompanyLine.ROE).average(10)!!, 0.0)
        assertNull(f.year(CompanyLine.SALES).growth(12))
        assertEquals(8, f.quarters.size)
        assertEquals("Dec 2024", f.quarters.first().period)
        assertEquals(63_973.0, f.quarters.first().sales!!, 0.0)
        assertEquals(13_934.0, f.quarters.last().netProfit!!, 0.0)
        assertEquals(13, f.quarterlyLines.getValue("Sales").size)
    }

    @Test
    fun savedPageOfABank() {
        val f = saved("screener-sbin.html")
        // Mar 2017 was a loss.
        assertNull(f.year(CompanyLine.PROFIT).growth(9))
        assertTrue(f.year(CompanyLine.PROFIT).allows(LineFunction.GROWTH, 9))
        assertNull(f.year(CompanyLine.ROCE).average(3))
        assertNull(f.year(CompanyLine.OPERATING_PROFIT).value())
        assertEquals(514_933.0, f.year(CompanyLine.SALES).value()!!, 0.0)
        assertEquals(777_302.0, f.year(CompanyLine.DEBT).value()!!, 0.0)
        assertEquals(141_073.0, f.quarter(CompanyLine.SALES).value()!!, 0.0)
    }

    @Test
    fun refusedUsesAreToldApart() {
        val f = saved("screener-tcs.html")
        assertFalse(f.year(CompanyLine.ROCE).allows(LineFunction.GROWTH, 3))
        assertNull(f.year(CompanyLine.ROCE).growth(3))
        assertFalse(f.year(CompanyLine.DEBTOR_DAYS).allows(LineFunction.GROWTH, 3))
        assertFalse(f.quarter(CompanyLine.OPM).allows(LineFunction.GROWTH, 4))
        assertFalse(f.quarter(CompanyLine.DEBT).allows(LineFunction.VALUE))
        assertFalse(f.year(CompanyLine.FII).allows(LineFunction.VALUE))
        assertFalse(f.year(CompanyLine.ROE).allows(LineFunction.AVERAGE, 7))
        assertFalse(f.year(CompanyLine.ROE).allows(LineFunction.VALUE))
        assertFalse(f.year(CompanyLine.SALES).allows(LineFunction.GROWTH, 0))
        assertNull(f.year(CompanyLine.SALES).growth(Int.MAX_VALUE))
        assertNull(f.year(CompanyLine.SALES).average(Int.MAX_VALUE))
        assertNull(f.year(CompanyLine.SALES).ago(Int.MAX_VALUE))
    }

    @Test
    fun aGapOrBlankYearInTheWindowIsUnknown() {
        val gap = sales(listOf("Mar 2022", "Mar 2024", "Mar 2025"), "100", "120", "130").year(CompanyLine.SALES)
        assertEquals(100.0, gap.ago(3)!!, 0.0)
        assertNull(gap.ago(2))
        assertNull(gap.growth(3))
        assertNull(gap.average(3))
        assertEquals(125.0, gap.average(2)!!, 0.0)

        val blank = page(
            "profit-loss" to table(
                listOf("Mar 2024", "Mar 2025", "Mar 2026", "TTM"),
                "Sales" to listOf("100", "", "", "150"),
                "Net Profit" to listOf("1", "2", "3", "4"),
            ),
        ).year(CompanyLine.SALES)
        // The newest year is blank: not an older year's figure, and not TTM.
        assertNull(blank.value())
        assertEquals(100.0, blank.ago(2)!!, 0.0)
        assertNull(blank.growth(2))
    }

    @Test
    fun changedYearEndsAndLongYearsAreUnknown() {
        val changed = sales(listOf("Dec 2022", "Dec 2023", "Mar 2025"), "100", "110", "130").year(CompanyLine.SALES)
        assertEquals(130.0, changed.value()!!, 0.0)
        assertNull(changed.ago(1))
        assertNull(changed.growth(1))

        val long = sales(listOf("Dec 2022", "Mar 2024 15m", "Mar 2025"), "100", "150", "130").year(CompanyLine.SALES)
        assertNull(long.ago(1))
        assertNull(long.average(2))
        val newestLong = sales(listOf("Dec 2022", "Mar 2024 15m"), "100", "150").year(CompanyLine.SALES)
        assertNull(newestLong.value())
    }

    @Test
    fun lossesAndZeroes() {
        val years = listOf("Mar 2024", "Mar 2025", "Mar 2026")
        for (cells in listOf(listOf("-5", "10", "20"), listOf("20", "10", "-5"), listOf("0", "10", "20"), listOf("20", "10", "0"))) {
            assertNull(sales(years, *cells.toTypedArray()).year(CompanyLine.SALES).growth(2))
        }
        val loss = sales(years, "-30", "0", "60").year(CompanyLine.SALES)
        assertEquals(10.0, loss.average(3)!!, 0.0)
        assertEquals(0.0, loss.median(3)!!, 0.0)
        assertNull(loss.average(4))
    }

    @Test
    fun oddSpacingSignsAndCommas() {
        val f = page(
            "profit-loss" to table(
                listOf(" Mar&nbsp;2025 ", "Mar   2026"),
                "Sales&nbsp;+" to listOf(" 1,00,000 ", "+1,21,000"),
                "OPM %" to listOf("-4%", " 26% "),
            ),
        )
        assertEquals(21.0, f.year(CompanyLine.SALES).growth(1)!!, 1e-9)
        assertEquals(11.0, f.year(CompanyLine.OPM).average(2)!!, 0.0)
    }

    @Test
    fun aPageWithNoConsolidatedAccountsKnowsNothing() {
        // What Screener serves at /consolidated/ for a standalone-only company: the tables without columns.
        val f = page("profit-loss" to table(emptyList(), "Sales" to emptyList()), "quarters" to table(emptyList()))
        for (line in CompanyLine.entries) {
            assertNull(f.year(line).value())
            assertNull(f.quarter(line).value())
        }
    }
}

package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full accounts, cell by cell against the saved Screener.in pages. */
class AccountsTest {

    private fun page(name: String): Fundamentals {
        val html = requireNotNull(javaClass.getResourceAsStream("/research/screener-$name.html")).use { it.readBytes().decodeToString() }
        return requireNotNull(ScreenerParser.parse(name, html, 1L))
    }

    private fun Fundamentals.table(kind: AccountKind) = tables.single { it.kind == kind }

    /** A row as the page prints it, oldest first; "-" for an empty cell. */
    private fun AccountTable.line(label: String) = rows.single { it.label == label }.cells.reversed().joinToString(" ") { it ?: "-" }

    @Test
    fun tcsOneRowATable() {
        val f = page("tcs")
        assertEquals(AccountKind.entries.toList(), f.tables.map { it.kind })
        assertEquals(
            "59,692 60,583 61,237 62,613 64,259 63,973 64,479 63,437 65,799 67,087 70,698 72,275 73,188",
            f.table(AccountKind.QUARTERS).line("Sales"),
        )
        assertEquals(
            "94,648 108,646 117,966 123,104 146,463 156,949 164,177 191,754 225,458 240,893 255,324 267,021 283,248",
            f.table(AccountKind.PROFIT_LOSS).line("Sales"),
        )
        assertEquals(EQUITY, f.table(AccountKind.BALANCE_SHEET).line("Equity Capital"))
        assertEquals(CFO, f.table(AccountKind.CASH_FLOW).line("Cash from Operating Activity"))
        assertEquals(ROCE, f.table(AccountKind.RATIOS).line("ROCE %"))
        assertTrue(f.tables.all { it.basis == "consolidated" })
    }

    @Test
    fun aBankKeepsItsOwnLines() {
        val f = page("sbin")
        val quarters = f.table(AccountKind.QUARTERS)
        assertEquals("-23,923 -10,938 -20,007", quarters.line("Financing Profit").split(" ").takeLast(3).joinToString(" "))
        assertTrue(quarters.rows.none { it.label == "Operating Profit" || it.label == "Raw PDF" })
        // Printed as 0 in all thirteen quarters: not filled, so no row. The same holds for the last twelve months.
        assertTrue(quarters.rows.none { it.label == "Depreciation" })
        assertNull(f.table(AccountKind.PROFIT_LOSS).rows.single { it.label == "Depreciation" }.cells.first())
        assertEquals(11, quarters.rows.single { it.label == "Gross NPA %" }.cells.count { it == null })
        val balance = f.table(AccountKind.BALANCE_SHEET)
        assertTrue(balance.line("Deposits").endsWith("5,439,898 6,043,097 6,347,305"))
        assertTrue(balance.rows.any { it.label == "Borrowing" })
        assertTrue(f.table(AccountKind.PROFIT_LOSS).rows.any { it.label == "Financing Profit" })
    }

    @Test
    fun labelsLoseTheExpanderAndTheTooltip() {
        val f = page("tcs")
        val labels = f.tables.flatMap { t -> t.rows.map { it.label } }
        assertTrue(labels.none { "+" in it || "Share of" in it || '\u00a0' in it })
        assertTrue("CFO/EBITDA" in labels)
        // A row with no value at all is left out.
        assertTrue("Inventory Days" !in labels)
    }

    @Test
    fun newestFirstWithTheOddColumnsNamed() {
        val f = page("tcs")
        assertEquals(AccountPeriod("Sep 2026"), f.table(AccountKind.QUARTERS).periods.first())
        assertEquals(13, f.table(AccountKind.QUARTERS).periods.size)
        assertEquals(AccountPeriod("TTM", "last 12 months"), f.table(AccountKind.PROFIT_LOSS).periods.first())
        val balance = f.table(AccountKind.BALANCE_SHEET).periods
        assertEquals(AccountPeriod("Sep 2026", "half-year, not a full year"), balance.first())
        assertEquals(AccountPeriod("Mar 2026"), balance[1])
        assertNull(f.table(AccountKind.CASH_FLOW).periods.first().note)
    }

    @Test
    fun aYoungCompanysShortPageAndAnOddYear() {
        val f = requireNotNull(
            ScreenerParser.parse(
                "NEW",
                """<ul id="top-ratios"><li><span class="name">Current Price</span><span class="number">10</span></li></ul>
                <section id="profit-loss"><p class="sub">Standalone Figures in Rs. Crores</p><table class="data-table">
                <thead><tr><th></th><th>Mar 2025 15m</th><th>Mar 2026</th></tr></thead>
                <tbody><tr><td>Sales +</td><td></td><td>12</td></tr></tbody></table></section>""",
                1L,
            ),
        )
        val t = f.tables.single()
        assertEquals("standalone", t.basis)
        assertEquals(listOf(AccountPeriod("Mar 2026"), AccountPeriod("Mar 2025", "15 months")), t.periods)
        assertEquals(listOf("12", null), t.rows.single().cells)
    }

    @Test
    fun theSheetKeepsNumbersAsNumbers() {
        val sheet = page("tcs").table(AccountKind.PROFIT_LOSS).sheet("TCS")
        assertEquals("TCS", sheet.first().single())
        assertEquals("TTM (last 12 months)", sheet[1][1])
        val sales = sheet.single { it.first() == "Sales" }
        assertEquals(283_248.0, sales[1])
        // A percentage whose label does not say so gets the sign on the label.
        assertTrue(sheet.any { it.first() == "Sales growth %" })
        assertTrue(sheet.any { it.first() == "OPM %" })
        assertNull(sheet.single { it.first() == "Tax %" }[1])
    }

    private companion object {
        const val EQUITY = "196 197 197 191 375 375 370 366 366 362 362 362 362"
        const val CFO = "19,369 19,109 25,223 25,067 28,593 32,369 38,802 39,949 41,965 44,338 48,908 52,094"
        const val ROCE = "50% 51% 44% 39% 47% 47% 49% 54% 59% 64% 65% 63%"
    }
}

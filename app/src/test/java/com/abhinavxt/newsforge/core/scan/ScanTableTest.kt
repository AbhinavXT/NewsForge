package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.export.Xlsx
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.scan.ScanTable.Cell
import com.abhinavxt.newsforge.core.scan.ScanTable.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanTableTest {

    private val columns = ScanTable.columns(listOf("close", "pe"))

    private fun row(symbol: String, close: Double?, pe: Double? = null, industry: String? = null, period: String? = null) =
        Row(symbol, industry, listOf(Cell(close), Cell(pe, period)), false)

    private fun symbols(table: ScanTable) = table.rows.map { it.symbol }

    @Test fun `unknown is last both ways and ties go by symbol`() {
        val table = ScanTable(columns, listOf(row("E", null), row("D", 2.0), row("B", 1.0), row("A", null), row("C", 2.0)))
        assertEquals(listOf("B", "C", "D", "A", "E"), symbols(table.sorted("close", true)))
        assertEquals(listOf("C", "D", "B", "A", "E"), symbols(table.sorted("close", false)))
        assertEquals(listOf("A", "B", "C", "D", "E"), symbols(table.sorted(ScanTable.BY_SYMBOL, true)))
        // The scan's own order, also for a column that has been taken away.
        assertEquals(symbols(table), symbols(table.sorted(null, true)))
        assertEquals(symbols(table), symbols(table.sorted("rsi", true)))
    }

    @Test fun `groups are by industry with a median from three known values`() {
        val table = ScanTable(
            columns,
            listOf(
                row("A", 1.0, 10.0, "Software"), row("B", 2.0, null, "Software"), row("C", 9.0, 30.0, "Software"),
                row("D", 3.0, 5.0, null),
                row("E", 4.0, 7.0, "banks"), row("F", 6.0, 8.0, "banks"),
            ),
        )
        val groups = table.groups()
        assertEquals(listOf("banks", "Software", null), groups.map { it.industry })
        assertEquals(listOf(2, 3, 1), groups.map { it.rows.size })
        assertEquals(listOf(null, null), groups[0].medians)
        // Three closes, but only two P/E.
        assertEquals(listOf(2.0, null), groups[1].medians)
    }

    @Test fun `a lender has no debt, margin or capital return`() {
        fun page(symbol: String) = ScreenerParser.parse(symbol, javaClass.getResource("/research/screener-${symbol.lowercase()}.html")!!.readText(), 0L)!!
        val words = ScanTable.columns(listOf("debt", "opm", "roce", "debtequity", "pe"))
        val bank = ScanTable.row("SBIN", words, ScanInput(listOf(Candle(0, 1.0, 1.0, 1.0, 1.0, 0.0))), page("SBIN"), paged = false)
        assertEquals(List(4) { true } + false, bank.cells.map { it.notForLender })
        val other = ScanTable.row("TCS", words, null, page("TCS"), paged = false)
        assertTrue(other.cells.none { it.notForLender })
        assertTrue(bank.hasFigures)
    }

    @Test fun `a stock with only the page's price has no other price figure`() {
        val input = ScanInput(listOf(Candle(0, 7.0, 7.0, 7.0, 7.0, 0.0)))
        val words = ScanTable.columns(listOf("close", "volume", "rangepct"))
        assertEquals(listOf(7.0, null, null), ScanTable.row("X", words, input, null, paged = true).cells.map { it.value })
        assertEquals(listOf(7.0, 0.0, 0.0), ScanTable.row("X", words, input, null, paged = false).cells.map { it.value })
        assertNull(ScanTable.row("X", words, null, null, paged = false).industry)
    }

    @Test fun `unknown words are not shown`() {
        assertEquals(listOf("close", "pe"), ScanTable.columns(listOf("close", "fromanewerapp", "pe", "close")).map { it.word })
        assertEquals(2, ScanTable.columns(ScanTable.FIXED).size)
    }

    @Test fun `export keeps numbers, leaves unknowns empty and says what it is`() {
        val table = ScanTable(
            ScanTable.columns(listOf("close", "mcap", "sales")),
            listOf(
                Row("A", null, listOf(Cell(10.5), Cell(100.0, "page of 1 Mar 2026"), Cell(5.0, "accounts to Mar 2026")), true),
                Row("B", null, listOf(Cell(), Cell(notForLender = true), Cell(6.0, "accounts to Dec 2025")), true),
            ),
        )
        val rows = table.export("My scan", 1_772_443_800_000, null)
        assertEquals(listOf("Stock", "Price (₹)", "Market value (₹ crore), page of 1 Mar 2026", "Sales (₹ crore)", "Sales (₹ crore): period"), rows[0])
        assertEquals(listOf("A", 10.5, 100.0, 5.0, "accounts to Mar 2026"), rows[1])
        assertEquals(listOf("B", null, ScanTable.NOT_FOR_LENDER, 6.0, "accounts to Dec 2025"), rows[2])
        assertEquals(listOf("Scan: My scan", "Exported 2 Mar 2026", "Prices as of not known"), rows.last())
        assertEquals("10.5", Xlsx.read(Xlsx.write("Scan", rows))!!.getValue("Scan")[1][1])
    }

    @Test fun `a grouped table exports the industry, empty when not known`() {
        val table = ScanTable(columns, listOf(row("A", 1.0, industry = "Software"), row("B", 2.0)))
        val rows = table.export("S", 0, null, grouped = true)
        assertEquals(listOf("Stock", "Industry", "Price (₹)"), rows[0].take(3))
        assertEquals(listOf("A", "Software", 1.0, null), rows[1])
        assertEquals(listOf("B", null, 2.0, null), rows[2])
        assertEquals(listOf("A", 1.0, null), table.export("S", 0, null)[1])
    }

    @Test fun `500 hits with 8 columns take under a second`() {
        val columns = ScanTable.columns(ScanTable.FIXED + listOf("ret", "volratio", "rsi", "fromsma", "from52h", "adx", "supertrend", "cci"))
        val series = List(500) { s ->
            List(500) { i -> (100.0 + (i * 7 + s) % 13).let { Candle(i * 86_400_000L, it, it + 1, it - 1, it, 1000.0 + i % 5) } }
        }
        val start = System.nanoTime()
        val rows = series.mapIndexed { s, candles -> ScanTable.row("S$s", columns, ScanInput(candles), null, paged = false) }
        val table = ScanTable(columns, rows).sorted("rsi", false)
        table.groups()
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue("$millis ms", millis < 1000)
        assertTrue(table.rows.all { row -> row.cells.all { it.value != null } })
    }
}

package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.data.ScanUniverse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TableViewTest {
    private val columns = ScanTable.columns(listOf("close", "change"))

    private fun row(symbol: String, close: Double?, industry: String? = null) = ScanTable.Row(
        symbol, industry,
        listOf(ScanTable.Cell(close, why = if (close == null) ScanTable.NO_HISTORY else null), ScanTable.Cell(1.5)),
        hasFigures = false,
    )

    private val table = ScanTable(columns, listOf(row("B", 10.0, "Banks"), row("C", null), row("A", 30.0, "Banks")))

    private fun view(sort: String? = null, grouped: Boolean = false, followed: Set<String> = emptySet()) =
        TableView.of(table, sort, false, grouped, emptyList(), null, followed)

    private fun symbols(view: TableView) = view.items.filterIsInstance<TableView.Item.Stock>().map { it.symbol }

    @Test
    fun noSortKeepsTheScansOwnOrder() {
        assertEquals(listOf("B", "C", "A"), symbols(view()))
        assertEquals(listOf("A", "B", "C"), symbols(view(sort = "close")))
    }

    @Test
    fun aFollowedStockIsSaidAndAnUnknownFigureSaysWhy() {
        val stocks = view(followed = setOf("C")).items.filterIsInstance<TableView.Item.Stock>()
        val c = stocks.single { it.symbol == "C" }
        assertTrue(c.followed)
        assertTrue(c.said, c.said.startsWith("C, followed. "))
        assertTrue(c.said, "not known, ${ScanTable.NO_HISTORY}" in c.said)
        assertEquals("–", c.cells[0].text)
        assertTrue("followed" !in stocks.first { it.symbol == "B" }.said)
    }

    @Test
    fun groupsAreHeadedAndTheExportFollowsTheScreen() {
        val view = view(sort = "close", grouped = true)
        assertEquals(listOf("group:Banks", "row:A", "row:B", "group:Industry not known", "row:C"), view.items.map { it.key })
        assertEquals(symbols(view), view.sorted.rows.map { it.symbol })
    }

    @Test
    fun aKeyChangesWithTheListAndTheConditionsButNotTheName() {
        val rule = ScanRule.PRESETS.first()
        val key = TableKey.of(rule, ScanUniverse.FOLLOWED)
        assertEquals(key, TableKey.of(rule.copy(name = "Another"), ScanUniverse.FOLLOWED))
        assertNotEquals(key, TableKey.of(rule, ScanUniverse.ALL))
        assertNotEquals(key, TableKey.of(ScanRule.PRESETS[1].copy(id = rule.id), ScanUniverse.FOLLOWED))
    }
}

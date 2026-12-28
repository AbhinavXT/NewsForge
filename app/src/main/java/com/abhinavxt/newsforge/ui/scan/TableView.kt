package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanTable
import com.abhinavxt.newsforge.core.scan.ScanUnit
import com.abhinavxt.newsforge.core.scan.ScanValue
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.data.ScanUniverse
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** What a table is of: rows made under another list or other conditions are not shown. A new name changes neither. */
data class TableKey(val rule: ScanRule?, val list: ScanUniverse, val named: String? = null) {
    companion object {
        fun of(rule: ScanRule?, list: ScanUniverse, named: String? = null) = TableKey(rule?.copy(name = ""), list, named)
    }
}

/**
 * A [ScanTable] as drawn: sorted, grouped and put into words off the main thread, so that a row has
 * nothing to work out as it scrolls in. [sorted] holds the rows in the order shown, for the export.
 */
data class TableView(
    val sorted: ScanTable,
    val columns: List<Column>,
    val items: List<Item>,
    val grouped: Boolean,
    val withFigures: Int,
    val withOlderPages: Int,
    /** Some cell is a dash. */
    val anyUnknown: Boolean,
) {
    data class Column(val word: String, val name: String, val title: String)

    enum class Tone { PLAIN, UP, DOWN, UNKNOWN }

    /** [why] is what is said of a dash. */
    data class Cell(val text: String, val period: String?, val tone: Tone, val why: String?)

    sealed interface Item {
        val key: String

        data class Stock(
            val symbol: String,
            val cells: List<Cell>,
            val marks: String?,
            val followed: Boolean,
            /** The row as TalkBack reads it. */
            val said: String,
        ) : Item {
            override val key get() = ROW + symbol
        }

        /** An industry's heading and its medians. */
        data class Industry(val name: String, val label: String, val medians: List<String>, val said: String) : Item {
            override val key get() = "group:$name"
        }
    }

    companion object {
        const val ROW = "row:"

        /** A null or absent [sort] keeps the scan's own order. */
        fun of(
            table: ScanTable,
            sort: String?,
            ascending: Boolean,
            grouped: Boolean,
            hits: List<ScanHit>,
            sessionMillis: Long?,
            followed: Set<String>,
        ): TableView {
            val columns = table.columns.map { Column(it.word, ScanValues.name(it.operand()), title(it)) }
            val bySymbol = hits.associateBy { it.symbol }
            val sorted = table.sorted(sort, ascending)
            fun stock(row: ScanTable.Row): Item.Stock {
                val hit = bySymbol[row.symbol]
                val marks = marks(row, hit, sessionMillis)
                val isFollowed = row.symbol in followed
                val cells = table.columns.mapIndexed { i, value ->
                    val cell = row.cells[i]
                    val number = cell.value
                    val tone = when {
                        number == null -> Tone.UNKNOWN
                        value.word != "change" || number == 0.0 -> Tone.PLAIN
                        number > 0 -> Tone.UP
                        else -> Tone.DOWN
                    }
                    Cell(number?.let { figure(value, it) } ?: "–", cell.period, tone, if (number == null) reason(cell) else null)
                }
                val said = buildString {
                    append(row.symbol)
                    if (isFollowed) append(", followed")
                    cells.forEachIndexed { i, cell ->
                        append(". ${columns[i].name} ")
                        append(cell.why?.let { "not known, $it" } ?: table.columns[i].unit.said(cell.text))
                        cell.period?.let { append(", $it") }
                    }
                    marks?.let { append(". $it") }
                }
                return Item.Stock(row.symbol, cells, marks, isFollowed, said)
            }
            val groups = if (grouped) sorted.groups() else null
            val items = if (groups == null) {
                sorted.rows.map(::stock)
            } else {
                groups.flatMap { group ->
                    val name = group.industry ?: "Industry not known"
                    val count = group.rows.size
                    val medians = group.medians.mapIndexed { i, median -> median?.let { figure(table.columns[i], it) } }
                    val said = "Median of $name" + columns.indices.joinToString("") { i ->
                        ". ${columns[i].name} " + (medians[i]?.let { table.columns[i].unit.said(it) } ?: "not shown, fewer than ${ScanTable.MEDIAN_FROM} known")
                    }
                    val head = Item.Industry(name, "$name · $count ${if (count == 1) "stock" else "stocks"}", medians.map { it ?: "–" }, said)
                    listOf<Item>(head) + group.rows.map(::stock)
                }
            }
            val ordered = if (groups == null) sorted else sorted.copy(rows = groups.flatMap { it.rows })
            return TableView(
                ordered, columns, items, grouped, table.withFigures, table.withOlderPages,
                anyUnknown = table.rows.any { row -> row.cells.any { it.value == null } },
            )
        }

        /** What the card of [row] would say beside its price. */
        private fun marks(row: ScanTable.Row, hit: ScanHit?, session: Long?): String? {
            val other = hit?.takeIf { !row.priceFromPage && session != null }?.let { ScanResults.date(it.barMillis).takeIf { own -> own != ScanResults.date(session!!) } }
            return listOfNotNull(
                other?.let { "Prices of $it" },
                "Price from the company page".takeIf { row.priceFromPage },
                EventGaps.UNCHECKED.replaceFirstChar(Char::uppercase).takeIf { row.bonusUnchecked || hit?.bonusUnchecked == true },
            ).joinToString(" · ").ifEmpty { null }
        }

        private fun title(value: ScanValue): String = ScanValues.name(value.operand()) + if (value.unit.suffix.isEmpty()) "" else " (${value.unit.suffix})"

        private fun reason(cell: ScanTable.Cell): String = if (cell.notForLender) ScanTable.NOT_FOR_LENDER else cell.why ?: "not known"
    }
}

/** The unit is in the heading. Whole numbers and crores lose the decimals. */
internal fun figure(value: ScanValue, number: Double): String {
    val whole = value.unit == ScanUnit.CRORE && abs(number) >= 100 || value.unit == ScanUnit.DAYS && number == floor(number) ||
        abs(number) >= 1000 && number == floor(number)
    val sign = if (value.word == "change" && number > 0) "+" else ""
    return sign + String.format(Locale.US, if (whole) "%,.0f" else "%,.2f", number)
}

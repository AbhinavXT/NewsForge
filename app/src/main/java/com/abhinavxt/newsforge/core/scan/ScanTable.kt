package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Stocks against chosen [ScanValues]: the table over scan results, and the figures at the top of a stock.
 * Each column is the value's plain operand, read as a filter reads it. data/ScanRunner.kt fills one.
 */
data class ScanTable(val columns: List<ScanValue>, val rows: List<Row>) {

    /** [value] null is not known, unless [notForLender]. [period] is what the figure is of, where it has one. */
    data class Cell(val value: Double? = null, val period: String? = null, val notForLender: Boolean = false)

    /**
     * [cells] go with [columns]. [hasFigures] says the company page was used; [olderPage] that the phone has
     * one too old to use, which opening the stock refreshes.
     */
    data class Row(val symbol: String, val industry: String?, val cells: List<Cell>, val hasFigures: Boolean, val olderPage: Boolean = false)

    /** A null [industry] is not known. [medians] go with the columns; null under [MEDIAN_FROM] known values. */
    data class Group(val industry: String?, val rows: List<Row>, val medians: List<Double?>)

    /** How many stocks have company figures, for "Company figures for 12 of 43". */
    val withFigures: Int get() = rows.count { it.hasFigures }

    /** How many more have only a page too old to use. */
    val withOlderPages: Int get() = rows.count { it.olderPage }

    /**
     * By a column's word or [BY_SYMBOL]; anything else keeps the order given. Unknown is last in both
     * directions, and ties go by symbol.
     */
    fun sorted(by: String?, ascending: Boolean): ScanTable {
        if (by == BY_SYMBOL) return copy(rows = rows.sortedBy { it.symbol }.let { if (ascending) it else it.reversed() })
        val at = columns.indexOfFirst { it.word == by }
        if (at < 0) return this
        val (known, unknown) = rows.partition { it.cells[at].value != null }
        val order = compareBy<Row> { it.cells[at].value!! * if (ascending) 1 else -1 }.thenBy { it.symbol }
        return copy(rows = known.sortedWith(order) + unknown.sortedBy { it.symbol })
    }

    /** Alphabetical, with no industry last; the rows keep this table's order. */
    fun groups(): List<Group> = rows.groupBy { it.industry }.entries
        .sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.key })
        .map { (industry, rows) -> Group(industry, rows, columns.indices.map { at -> median(rows.mapNotNull { it.cells[at].value }) }) }

    /**
     * Rows for [com.abhinavxt.newsforge.core.export.Xlsx.write]. A column whose figures are of different
     * periods gets a column of periods beside it. [pricesMillis] is the session the scan was run on;
     * [grouped] adds the industry.
     */
    fun export(scan: String, nowMillis: Long, pricesMillis: Long?, grouped: Boolean = false): List<List<Any?>> {
        val periods = columns.indices.map { at -> rows.mapNotNull { it.cells[at].period }.distinct() }
        val head = listOfNotNull("Stock", "Industry".takeIf { grouped }) + columns.flatMapIndexed { at, value ->
            val title = ScanValues.name(value.operand()) + if (value.unit.suffix.isEmpty()) "" else " (${value.unit.suffix})"
            val own = periods[at]
            if (own.size > 1) listOf(title, "$title: period") else listOf(title + own.firstOrNull()?.let { ", $it" }.orEmpty())
        }
        val body = rows.map { row ->
            (if (grouped) listOf<Any?>(row.symbol, row.industry) else listOf(row.symbol)) + row.cells.flatMapIndexed { at, cell ->
                val figure: Any? = if (cell.notForLender) NOT_FOR_LENDER else cell.value
                if (periods[at].size > 1) listOf(figure, cell.period) else listOf(figure)
            }
        }
        val prices = pricesMillis?.let(::date) ?: "not known"
        return listOf(head) + body + listOf(listOf("Scan: $scan", "Exported ${date(nowMillis)}", "Prices as of $prices"))
    }

    companion object {
        /** Shown before the reader's own, and so not among those chosen. */
        val FIXED = listOf("close", "change")
        const val BY_SYMBOL = "symbol"
        const val MEDIAN_FROM = 3
        const val NOT_FOR_LENDER = "not for a lender"

        /** A lender's accounts have no operating profit, and its borrowing is its raw material. */
        private val NOT_OF_LENDERS = setOf("opprofit", "opm", "roce", "debt", "debtequity", "intcover", "debtordays", "cashcycle", "workingdays")

        /** Figures for every stock scanned are needed to place one among them. */
        val NEEDS_ALL_SCANNED = setOf("rs", "sectorpe", "industrype")

        /** The catalogue's entries for [words], in order; a word this version does not know is left out. */
        fun columns(words: List<String>): List<ScanValue> = words.distinct().mapNotNull(ScanValues::of)

        /** A rule that reads every column, so that the facts are gathered as for a scan that filters on them. */
        fun rule(columns: List<ScanValue>): ScanRule = ScanRule(
            "table", "Table", emptyList(),
            formula = Formula.Query(
                Formula.Node.All(columns.map { Formula.Node.Test(Formula.Condition(it.operand(), Formula.Op.GE, Formula.Operand.Const(0.0))) }),
            ),
        )

        /**
         * One stock's row. [input] is null when nothing is held. A [paged] stock has no history, only the
         * page's price, so no other value can be worked out from its one made-up bar.
         */
        fun row(symbol: String, columns: List<ScanValue>, input: ScanInput?, page: Fundamentals?, paged: Boolean): Row {
            val cells = columns.map { column ->
                val operand = column.operand()
                if (page?.isLender == true && column.word in NOT_OF_LENDERS) return@map Cell(notForLender = true)
                if (input == null || paged && operand is Formula.Operand.Of && operand.series != Formula.Series.CLOSE && operand.series != Formula.Series.CAGR) return@map Cell()
                val value = Formula.value(operand, input, input.size - 1) ?: return@map Cell()
                Cell(value, input.asOf(operand) ?: (operand as? Formula.Operand.Known)?.let { page?.let { p -> period(it.fact, p) } })
            }
            return Row(symbol, page?.industry?.takeIf { it.isNotBlank() }, cells, page != null)
        }

        /** What a company fact off the page is of. */
        private fun period(fact: Formula.Fact, page: Fundamentals): String? = when (fact) {
            Formula.Fact.OPERATING_CASH, Formula.Fact.FREE_CASH, Formula.Fact.CASH_SHARE, Formula.Fact.OPERATING_MARGIN, Formula.Fact.DEBTOR_DAYS,
            Formula.Fact.CASH_CYCLE, Formula.Fact.PAYOUT, Formula.Fact.INTEREST_COVER, Formula.Fact.DEBT_EQUITY ->
                page.statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" }?.let { "year to $it" }
            Formula.Fact.SALES_YOY, Formula.Fact.PROFIT_YOY -> page.quarters.lastOrNull()?.let { "quarter to ${it.period}" }
            Formula.Fact.PROMOTER -> page.quarterlyHoldings["Promoters"]?.keys?.lastOrNull()?.let { "at $it" }
            Formula.Fact.STRENGTH, Formula.Fact.LEAD, Formula.Fact.RESULTS_IN, Formula.Fact.RESULTS_AGO, Formula.Fact.AGREE -> null
            else -> "page of ${date(page.fetchedAtMillis)}"
        }

        private fun median(values: List<Double>): Double? = values.takeIf { it.size >= MEDIAN_FROM }?.sorted()
            ?.let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

        private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US).withZone(MarketClock.ZONE)

        private fun date(millis: Long): String = DATE.format(Instant.ofEpochMilli(millis))
    }
}

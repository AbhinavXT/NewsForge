package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Periods
import com.abhinavxt.newsforge.core.research.Quarter
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Stocks against chosen [ScanValues]: the table over scan results, and the figures at the top of a stock.
 * Each column is the value's plain operand, read as a filter reads it. data/ScanRunner.kt fills one.
 */
data class ScanTable(val columns: List<ScanValue>, val rows: List<Row>) {

    /**
     * [value] null is not known, and then [why] says so in a few words, unless [notForLender]. [period] is what
     * the figure is of, where it has one.
     */
    data class Cell(val value: Double? = null, val period: String? = null, val notForLender: Boolean = false, val why: String? = null)

    /**
     * [cells] go with [columns]. [hasFigures] says the company page was used; [olderPage] that the phone has
     * one too old to use, which opening the stock refreshes. [priceFromPage]: no history, so the price is the
     * company page's and has no date. [bonusUnchecked]: a fall a figure rests on may have been a bonus.
     */
    data class Row(
        val symbol: String,
        val industry: String?,
        val cells: List<Cell>,
        val hasFigures: Boolean,
        val olderPage: Boolean = false,
        val priceFromPage: Boolean = false,
        val bonusUnchecked: Boolean = false,
    )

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
        const val NO_PAGE = "company page not read in the last day: open the stock"
        const val NO_HISTORY = "no price history on this phone"
        const val FEW_SESSIONS = "too few sessions"
        const val NO_NIFTY = "Nifty not loaded"
        const val BONUS = "a bonus or split in between"
        const val NOT_ON_PAGE = "not filled in on the page"
        const val NO_RATIO = "cannot be worked out from this company's figures"

        private val AGAINST_NIFTY = setOf("rs", "lead", "beta")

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
         * page's price, so no other value can be worked out from its one made-up bar. [doubtful] is
         * [EventGaps.doubtful] of its bars, and [nifty] whether the Nifty's prices are held.
         */
        fun row(
            symbol: String,
            columns: List<ScanValue>,
            input: ScanInput?,
            page: Fundamentals?,
            paged: Boolean,
            doubtful: Set<Int> = emptySet(),
            nifty: Boolean = true,
        ): Row {
            val last = (input?.size ?: 0) - 1
            // What would still be known if every doubtful move were a bonus.
            val sure = if (input == null || doubtful.isEmpty()) null else ScanInput(input.candles, input.facts, input.breaks + doubtful)
            var unchecked = sure != null && last in doubtful
            val cells = columns.map { column ->
                val operand = column.operand()
                if (page?.isLender == true && column.word in NOT_OF_LENDERS) return@map Cell(notForLender = true)
                val own = rule(listOf(column))
                val priceOfPage = paged && operand is Formula.Operand.Of && operand.series != Formula.Series.CLOSE && operand.series != Formula.Series.CAGR
                // The filter's own minimum history.
                val short = input != null && last < own.minBars - 1
                val value = if (input == null || priceOfPage || short) null else Formula.value(operand, input, last)
                if (value == null) return@map Cell(why = why(column, own.needsAccounts, operand, input, page, priceOfPage || paged && column.word in AGAINST_NIFTY, short, nifty))
                if (sure != null && Formula.value(operand, sure, last) == null) unchecked = true
                Cell(value, input!!.asOf(operand) ?: (operand as? Formula.Operand.Known)?.let { page?.let { p -> period(it.fact, p) } })
            }
            return Row(symbol, page?.industry?.takeIf { it.isNotBlank() }, cells, page != null, priceFromPage = paged, bonusUnchecked = unchecked)
        }

        private fun why(
            column: ScanValue, needsPage: Boolean, operand: Formula.Operand, input: ScanInput?, page: Fundamentals?,
            priceOfPage: Boolean, short: Boolean, nifty: Boolean,
        ): String = when {
            needsPage && page == null -> NO_PAGE
            input == null || priceOfPage -> NO_HISTORY
            short -> FEW_SESSIONS
            column.word in AGAINST_NIFTY && !nifty -> NO_NIFTY
            input.breaks.isNotEmpty() && Formula.value(operand, input.unguarded, input.size - 1) != null -> BONUS
            column.word in AGAINST_NIFTY -> FEW_SESSIONS
            column.word == "delivery" -> deliveryWhy(operand, input)
            column.word in NEEDS_ALL_SCANNED -> "too few companies to compare"
            operand is Formula.Operand.Known && operand.fact in Formula.DATE_FACTS -> input.asOf(operand) ?: "no date known"
            needsPage -> input.asOf(operand)?.takeIf { it.startsWith("too old") } ?: page?.let { noRatio(column.word, it) } ?: NOT_ON_PAGE
            else -> "not known"
        }

        private fun deliveryWhy(operand: Formula.Operand, input: ScanInput): String =
            if ((input.facts as? DatedFacts)?.data?.published.isNullOrEmpty()) "delivery files not loaded"
            // Else what the scans say of files that are short or old.
            else input.asOf(operand)?.removeSuffix(".") ?: "no delivery figures for this stock"

        /** Why a figure worked out from others is unknown though the page has them; null when one is not there. */
        private fun noRatio(word: String, page: Fundamentals): String? {
            fun newest(vararg names: String) = page.yearly(*names).values.lastOrNull()
            return when (word) {
                "intcover" -> newest("Interest")?.let { if (it <= 0) "no interest to cover" else null }
                "debtequity" -> if (newest("Borrowings", "Borrowing") == null || newest("Equity Capital") == null && newest("Reserves") == null) null
                else "no positive net worth"
                "salesyoy", "profityoy" -> {
                    val sales = word == "salesyoy"
                    fun of(q: Quarter?) = if (sales) q?.sales else q?.netProfit
                    val last = page.quarters.lastOrNull()
                    val before = last?.let { Periods.yearBefore(page.quarters, it) }
                    val then = of(before)
                    when {
                        of(last) == null || before != null && then == null -> null
                        then != null && then <= 0 -> if (sales) "no sales a year ago" else "a loss a year ago"
                        // No column of the same length a year back.
                        else -> NO_RATIO.takeIf { page.quarters.size > 1 }
                    }
                }
                "cashprofit" -> page.lastYear("Net Profit")?.let { if (it <= 0) "a loss last year" else null }
                "pb" -> page.bookValue?.let { if (it <= 0) "no positive book value" else null }
                "margin" -> NO_RATIO
                else -> null
            }
        }

        /** What a company fact off the page is of. */
        private fun period(fact: Formula.Fact, page: Fundamentals): String? = when (fact) {
            Formula.Fact.OPERATING_CASH, Formula.Fact.FREE_CASH, Formula.Fact.CASH_SHARE, Formula.Fact.OPERATING_MARGIN, Formula.Fact.DEBTOR_DAYS,
            Formula.Fact.CASH_CYCLE, Formula.Fact.PAYOUT ->
                page.statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" }?.let { "year to $it" }
            // These two take the newest year that is filled in.
            Formula.Fact.INTEREST_COVER -> page.yearly("Interest").keys.lastOrNull()?.let { "year to $it" }
            Formula.Fact.DEBT_EQUITY -> page.yearly("Borrowings", "Borrowing").keys.lastOrNull()?.let { "year to $it" }
            Formula.Fact.SALES_YOY, Formula.Fact.PROFIT_YOY -> page.quarters.lastOrNull()?.let { "${Periods.noun(page.quarters)} to ${it.period}" }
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

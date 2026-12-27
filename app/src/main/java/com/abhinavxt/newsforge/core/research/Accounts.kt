package com.abhinavxt.newsforge.core.research

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

enum class AccountKind(val section: String, val label: String) {
    QUARTERS("quarters", "Quarters"),
    PROFIT_LOSS("profit-loss", "Profit and loss"),
    BALANCE_SHEET("balance-sheet", "Balance sheet"),
    CASH_FLOW("cash-flow", "Cash flow"),
    RATIOS("ratios", "Ratios"),
}

/** A column heading; [note] says how it differs from the others. */
data class AccountPeriod(val label: String, val note: String? = null) {
    val full: String get() = if (note == null) label else "$label ($note)"
}

/** [cells] are the figures as the page prints them, in the order of the table's periods; null where it has none. */
data class AccountRow(val label: String, val cells: List<String?>)

/** One of the page's tables, newest column first. */
data class AccountTable(
    val kind: AccountKind,
    val periods: List<AccountPeriod>,
    val rows: List<AccountRow>,
    /** "consolidated" or "standalone"; null where the page does not say. */
    val basis: String?,
) {
    /** What the table is called: a company that reports by the half year has no quarters. */
    val label: String
        get() = if (kind == AccountKind.QUARTERS &&
            Periods.noun(periods.asReversed().map { Quarter(it.label, null, null) }) == "half year"
        ) "Half-yearly results" else kind.label

    /** For Excel: the figures as numbers, with the percent sign kept on the row's name. */
    fun sheet(title: String): List<List<Any?>> =
        listOf(listOf<Any?>(title), listOf<Any?>("") + periods.map { it.full }) + rows.map { row ->
            val percent = "%" !in row.label && row.cells.any { it?.endsWith("%") == true }
            listOf<Any?>(if (percent) row.label + " %" else row.label) + row.cells.map { it?.let(ScreenerParser::number) }
        }
}

/** The tables of a company page kept on the phone, and when it was read. */
data class SavedAccounts(val tables: List<AccountTable>, val readAtMillis: Long)

/** Every line and column of the page's accounts, table by table. */
object Accounts {
    private val LONG_YEAR = Regex(""" (\d+)m$""")

    fun parse(doc: Document): List<AccountTable> {
        // The latest year end in the profit and loss, which tells a half-year balance sheet from a full year's.
        val yearEnd = headings(doc.selectFirst("#profit-loss table.data-table")).mapNotNull(::month).maxOrNull()
        return AccountKind.entries.mapNotNull { table(doc, it, yearEnd) }
    }

    private fun table(doc: Document, kind: AccountKind, yearEnd: java.time.YearMonth?): AccountTable? {
        val table = doc.selectFirst("#${kind.section} table.data-table") ?: return null
        val headings = headings(table)
        val lender = table.select("tbody tr td:first-child").any { name(it).startsWith("Financing") || name(it) == "Deposits" } ||
            doc.selectFirst("#profit-loss")?.text()?.contains("Financing Profit") == true
        val rows = table.select("tbody tr").mapNotNull { tr ->
            val cells = tr.select("td")
            val name = cells.firstOrNull()?.let(::name) ?: return@mapNotNull null
            // A lender's depreciation printed as 0 is one the page has not filled in.
            val unfilled = lender && name == "Depreciation"
            val values = headings.indices.map { i ->
                cells.getOrNull(i + 1)?.text()?.trim()?.takeIf { text -> ScreenerParser.number(text).let { it != null && !(unfilled && it == 0.0) } }
            }
            if (name == "Raw PDF" || values.all { it == null }) null else AccountRow(name, values.reversed())
        }
        if (rows.isEmpty()) return null
        val periods = headings.mapIndexed { i, heading ->
            val at = month(heading)
            val long = LONG_YEAR.find(heading)
            when {
                heading == "TTM" -> AccountPeriod(heading, "last 12 months")
                long != null -> AccountPeriod(heading.removeSuffix(long.value), "${long.groupValues[1]} months")
                kind == AccountKind.BALANCE_SHEET && i == headings.lastIndex && at != null && yearEnd != null &&
                    at > yearEnd && at.month != yearEnd.month -> AccountPeriod(heading, "half-year, not a full year")
                else -> AccountPeriod(heading)
            }
        }
        val said = table.parents().firstOrNull { it.tagName() == "section" }?.selectFirst("p.sub")?.text().orEmpty()
        val basis = listOf("consolidated", "standalone").firstOrNull { said.startsWith(it, ignoreCase = true) }
        return AccountTable(kind, periods.reversed(), rows, basis)
    }

    private fun month(heading: String) = Periods.month(heading.replace(LONG_YEAR, ""))

    private fun headings(table: Element?): List<String> = table?.select("thead th")?.drop(1)?.map { it.text().trim() }.orEmpty()

    /** A row's label without the "+" that opens its parts or the tooltip that explains it. */
    private fun name(cell: Element): String =
        cell.clone().also { it.select(".has-tooltip").remove() }.text().replace('\u00a0', ' ').trim().removeSuffix("+").trim()
}

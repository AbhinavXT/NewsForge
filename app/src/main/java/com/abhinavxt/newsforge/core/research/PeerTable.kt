package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.scan.CompanyLine
import com.abhinavxt.newsforge.core.scan.CompanyLines
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale
import kotlin.math.abs

/** A column of Screener's peer table that the app shows, found by its heading. */
enum class PeerMeasure(val heading: String, val title: String) {
    PE("P/E", "P/E"),
    YIELD("Div Yld", "Dividend yield"),
    ROCE("ROCE", "ROCE"),
    PROFIT("Qtr Profit Var", "Profit against a year ago"),
    SALES("Qtr Sales Var", "Sales against a year ago"),
    VALUE("Mar Cap", "Market value"),
    ;

    /** The figure as a number; null when blank, and for a P/E that is not above zero. */
    fun number(printed: String?): Double? = printed?.let(ScreenerParser::number)?.takeIf { this != PE || it > 0 }

    /** The printed figure with its unit and direction in words. */
    fun text(printed: String?): String {
        val n = number(printed) ?: return if (this == PE) "not known or a loss" else "not known"
        return when (this) {
            PROFIT, SALES -> (if (n > 0) "up " else if (n < 0) "down " else "") + printed!!.trimStart('-', '+')
            VALUE -> "₹$printed cr"
            else -> printed!!
        }
    }

    /** This company's figure, with the quarter its own page puts the yearly change at; the table dates no other row. */
    fun ownText(printed: String?, f: Fundamentals): String {
        val quarter = f.quarters.lastOrNull()?.period?.takeIf { (this == PROFIT || this == SALES) && number(printed) != null }
        return text(printed) + quarter?.let { ", to $it" }.orEmpty()
    }
}

/**
 * One line of the peer table. [symbol] is null for a company listed on BSE only, and for
 * this company itself; [cells] are as printed, blanks left out.
 */
data class PeerRow(val name: String, val symbol: String?, val cells: Map<PeerMeasure, String>)

data class PeerTable(
    /** What Screener calls the group, "IT services firms". */
    val group: String?,
    val company: PeerRow?,
    val peers: List<PeerRow>,
    val median: Map<PeerMeasure, String>,
    val medianOf: Int?,
) {
    fun medianText(measure: PeerMeasure): String =
        median[measure]?.takeIf { measure.number(it) != null }?.let(measure::text) ?: "not known"

    companion object {
        /** Null when the page has no `#peers` table with a heading this app knows. */
        fun parse(doc: Document): PeerTable? {
            val rows = doc.selectFirst("#peers table")?.select("tr") ?: return null
            val headings = rows.firstOrNull { it.selectFirst("th") != null }?.select("th") ?: return null
            val columns = own(headings).mapIndexedNotNull { i, th ->
                val name = bare(th).removePrefix("Rs.Cr.").trim()
                PeerMeasure.entries.firstOrNull { name == it.heading }?.let { i to it }
            }
            if (columns.isEmpty()) return null
            var company: PeerRow? = null
            val peers = ArrayList<PeerRow>()
            var median = emptyMap<PeerMeasure, String>()
            var medianOf: Int? = null
            for (tr in rows) {
                val cells = own(tr.select("td"))
                val first = tr.selectFirst("td.text") ?: continue
                // A short, long or spanned row would put one column's figure under another's heading.
                val aligned = cells.size == own(headings).size && cells.none { it.hasAttr("colspan") || it.hasAttr("rowspan") }
                val figures = if (!aligned) emptyMap() else columns.mapNotNull { (i, m) -> cells.getOrNull(i)?.let { bare(it) }?.takeIf { it.isNotEmpty() }?.let { m to it } }.toMap()
                val name = bare(first)
                val link = first.selectFirst("a[href^=/company/]")
                when {
                    name.startsWith("Median") -> {
                        median = figures
                        medianOf = Regex("(\\d+) Co").find(name)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    link != null -> peers += PeerRow(link.text().trim(), ScreenerParser.symbolFromUrl(link.attr("href")), figures)
                    name.isNotEmpty() -> company = PeerRow(name, null, figures)
                }
            }
            val group = headings.firstOrNull()?.let(::bare)?.takeIf { it.isNotEmpty() }
            return PeerTable(group, company, peers, median, medianOf)
        }

        /**
         * The cells that are Screener's figures. The others differ by industry, and a row may give
         * one wide cell for all of them, so columns are counted only after they are gone.
         */
        private fun own(cells: List<Element>) = cells.filterNot { it.attr("data-column-group") == "key-insights" }

        /** A cell's text without its hover notes. */
        private fun bare(cell: Element): String = cell.clone().apply { select(".tooltip, button").remove() }.text().trim()
    }
}

fun closerIntro(lender: Boolean) =
    "Reads the ticked companies' own pages for growth" + (if (lender) "" else ", margin, debt") + " and return on equity."

/** The figures "Look closer" adds, each from one company's own page. */
enum class CloserMeasure(val title: String, val hiddenForLender: Boolean = false) {
    SALES_3("Sales growth over 3 years"),
    SALES_5("Sales growth over 5 years"),
    PROFIT_3("Profit growth over 3 years"),
    PROFIT_5("Profit growth over 5 years"),
    MARGIN("Operating margin", true),
    DEBT("Debt to equity", true),
    ROE("Return on equity"),
    ;

    fun text(f: Fundamentals): String {
        if (hiddenForLender && f.isLender) return "not shown for a lender"
        return when (this) {
            // The page's own compounded figures, as the stock page shows them.
            SALES_3 -> growth(f, f.salesGrowth, "3 Years")
            SALES_5 -> growth(f, f.salesGrowth, "5 Years")
            PROFIT_3 -> growth(f, f.profitGrowth, "3 Years")
            PROFIT_5 -> growth(f, f.profitGrowth, "5 Years")
            MARGIN -> CompanyLines.yearly(f, CompanyLine.OPM).let { dated(it.value()?.let { v -> "${whole(v)}%" }, it) }
            DEBT -> {
                val debt = CompanyLines.yearly(f, CompanyLine.DEBT)
                val own = CompanyLines.yearly(f, CompanyLine.NET_WORTH).value()?.takeIf { it > 0 }
                val owed = debt.value()
                dated(if (owed != null && own != null) String.format(Locale.US, "%.2f", owed / own) else null, debt)
            }
            ROE -> dated(f.roe?.let { "${String.format(Locale.US, "%.1f", it)}%" }, newestYear(f))
        }
    }

    private fun newestYear(f: Fundamentals) = CompanyLines.yearly(f, CompanyLine.SALES)

    private fun growth(f: Fundamentals, table: Map<String, Double>, period: String): String {
        val rate = table[period] ?: return "not known"
        val word = if (rate > 0) "up " else if (rate < 0) "down " else ""
        return dated("$word${whole(abs(rate))}%", newestYear(f))
    }

    private fun whole(v: Double) = String.format(Locale.US, "%.0f", v)

    private fun dated(value: String?, figures: com.abhinavxt.newsforge.core.scan.CompanyFigures): String {
        if (value == null) return "not known"
        return figures.newest?.let { "$value, to ${Periods.label(it)}" } ?: value
    }
}

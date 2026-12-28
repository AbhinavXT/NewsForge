package com.abhinavxt.newsforge.core.research

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** One quarter's headline numbers, in ₹ crore. */
data class Quarter(
    val period: String,
    /** "Sales" for most companies, "Revenue" for banks. */
    val sales: Double?,
    val netProfit: Double?,
)

/**
 * A company's fundamentals as Screener.in publishes them on its public company page.
 *
 * Every field is optional: banks have no sales line, new listings have no ten-year growth,
 * and a page that changes its layout should cost a field, not the whole report.
 */
data class Fundamentals(
    val symbol: String,
    val name: String?,
    val about: String?,
    val broadIndustry: String?,
    val industry: String?,
    val marketCapCrore: Double?,
    val price: Double?,
    val yearHigh: Double?,
    val yearLow: Double?,
    val pe: Double?,
    val bookValue: Double?,
    val dividendYield: Double?,
    val roce: Double?,
    val roe: Double?,
    /** Compounded growth tables, keyed by period label ("10 Years", "5 Years", "3 Years", "TTM"). */
    val salesGrowth: Map<String, Double> = emptyMap(),
    val profitGrowth: Map<String, Double> = emptyMap(),
    val priceCagr: Map<String, Double> = emptyMap(),
    val roeHistory: Map<String, Double> = emptyMap(),
    /** Latest quarter's holdings, in per cent. */
    val promoterHolding: Double?,
    /** Points the promoters' stake moved in the twelve months to the newest column; null if the page has no column a year back. */
    val promoterChange: Double?,
    val fiiHolding: Double?,
    val diiHolding: Double?,
    /** Oldest first, at most [ScreenerParser.QUARTERS] of them. */
    val quarters: List<Quarter> = emptyList(),
    val pros: List<String> = emptyList(),
    val cons: List<String> = emptyList(),
    /** The yearly accounts by line, then by period, oldest first: "EPS in Rs" to {"Mar 2025" to 134.2, …, "TTM" to 142.6}. */
    val statements: Map<String, Map<String, Double>> = emptyMap(),
    /** Every line and column of the quarterly results, as [statements]. */
    val quarterlyLines: Map<String, Map<String, Double>> = emptyMap(),
    /** Each holder class's percentage by quarter: "FIIs" to {"Jun 2026" to 9.07, …}. */
    val quarterlyHoldings: Map<String, Map<String, Double>> = emptyMap(),
    /** Column headings of the profit and loss, quarterly results and holdings tables, blank columns included. */
    val yearColumns: List<String> = emptyList(),
    val quarterColumns: List<String> = emptyList(),
    val holdingColumns: List<String> = emptyList(),
    val fetchedAtMillis: Long,
    /** False for the parent company's own accounts, which cannot be compared with the group's. */
    val consolidated: Boolean = true,
    /** Screener's table of others like it; null when the page has none. */
    val peers: PeerTable? = null,
    /** Rupees a share is named at today. */
    val faceValue: Double? = null,
) {
    /** A bank or other lender, whose page has a financing profit in place of an operating one. */
    val isLender: Boolean get() = "Financing Profit" in statements

    /** One line of the accounts, whole years only: a half-year balance sheet has no full year beside it to compare. */
    fun yearly(vararg names: String): Map<String, Double> {
        val years = (statements["Net Profit"] ?: return emptyMap()).keys - "TTM"
        return names.firstNotNullOfOrNull { statements[it] }.orEmpty().filterKeys { it in years }
    }

    /** The newest full year of one line; null when that year is blank, rather than an older one's figure. */
    fun lastYear(name: String): Double? = statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" }?.let { statements[name]?.get(it) }

    /** Borrowings for each rupee of shareholders' money. */
    val debtToEquity: Double?
        get() {
            val debt = yearly("Borrowings", "Borrowing").values.lastOrNull() ?: return null
            val own = (yearly("Equity Capital").values.lastOrNull() ?: 0.0) + (yearly("Reserves").values.lastOrNull() ?: 0.0)
            return if (own > 0) debt / own else null
        }

    /** Last full year's profit before interest and tax for each rupee of interest; null for lenders, whose interest is a raw material. */
    val interestCover: Double?
        get() {
            if ("Financing Profit" in statements) return null
            val interest = yearly("Interest").values.lastOrNull()?.takeIf { it > 0 } ?: return null
            return ((yearly("Profit before tax").values.lastOrNull() ?: return null) + interest) / interest
        }

    /** Price to book, from the page's own price and book value. */
    val priceToBook: Double?
        get() = if (price != null && bookValue != null && bookValue > 0) price / bookValue else null

    /** Latest quarter's net profit against the same quarter a year earlier, in per cent. */
    val profitYoY: Double? get() = yoy { it.netProfit }

    val salesYoY: Double? get() = yoy { it.sales }

    private fun yoy(pick: (Quarter) -> Double?): Double? {
        val last = quarters.lastOrNull() ?: return null
        val now = pick(last) ?: return null
        val then = pick(Periods.yearBefore(quarters, last) ?: return null) ?: return null
        if (then <= 0) return null
        return (now - then) / then * 100.0
    }

    fun growth3y(table: Map<String, Double>): Double? = table["3 Years"]
}

/** A match from Screener's company search. */
data class CompanyMatch(val name: String, val symbol: String)

/**
 * Reads Screener.in's company page.
 *
 * The page is server-rendered HTML with stable ids per section (`#top-ratios`, `#quarters`,
 * `#shareholding`) and a few classed blocks (`.pros`, `.cons`, `.ranges-table`). Lookups go
 * by those, and by a row's own label, never by position on the page.
 */
object ScreenerParser {

    const val QUARTERS = 8

    fun companyUrl(symbol: String, consolidated: Boolean = true): String =
        "https://www.screener.in/company/${symbol.trim().uppercase()}/" + if (consolidated) "consolidated/" else ""

    fun searchUrl(query: String): String =
        "https://www.screener.in/api/company/search/?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8")

    fun parse(symbol: String, html: String, nowMillis: Long): Fundamentals? {
        val doc = Jsoup.parse(html, "https://www.screener.in/")
        val ratios = topRatios(doc)
        // A page without the ratio list is not a company page (a 404 or a login wall).
        if (ratios.isEmpty()) return null
        val highLow = doc.select("#top-ratios li").firstOrNull { label(it) == "High / Low" }
            ?.select(".number")?.map { number(it.text()) }
        val holdings = shareholding(doc)
        val holdingsByPeriod = doc.selectFirst("#shareholding table")?.let(::byPeriod).orEmpty()
        return Fundamentals(
            symbol = symbol.trim().uppercase(),
            name = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() },
            about = doc.selectFirst(".company-profile .about")?.let { about ->
                about.select("sup").remove()
                about.text().trim().takeIf { it.isNotEmpty() }
            },
            broadIndustry = doc.selectFirst("a[title=Broad Industry]")?.text()?.trim(),
            industry = doc.selectFirst("a[title=Industry]")?.text()?.trim(),
            marketCapCrore = ratios["Market Cap"],
            price = ratios["Current Price"],
            yearHigh = highLow?.getOrNull(0),
            yearLow = highLow?.getOrNull(1),
            pe = ratios["Stock P/E"],
            bookValue = ratios["Book Value"],
            faceValue = ratios["Face Value"],
            dividendYield = ratios["Dividend Yield"],
            roce = ratios["ROCE"],
            roe = ratios["ROE"],
            salesGrowth = ranges(doc, "Compounded Sales Growth"),
            profitGrowth = ranges(doc, "Compounded Profit Growth"),
            priceCagr = ranges(doc, "Stock Price CAGR"),
            roeHistory = ranges(doc, "Return on Equity"),
            promoterHolding = holdings["Promoters"]?.lastOrNull(),
            promoterChange = holdingsByPeriod["Promoters"]?.let(::changeInYear),
            fiiHolding = holdings["FIIs"]?.lastOrNull(),
            diiHolding = holdings["DIIs"]?.lastOrNull(),
            quarters = quarters(doc),
            pros = doc.select(".pros li").map { it.text().trim() }.filter { it.isNotEmpty() },
            cons = doc.select(".cons li").map { it.text().trim() }.filter { it.isNotEmpty() },
            statements = statements(doc),
            quarterlyLines = doc.selectFirst("#quarters table")?.let(::byPeriod).orEmpty(),
            quarterlyHoldings = holdingsByPeriod,
            yearColumns = columns(doc.selectFirst("#profit-loss table.data-table")),
            quarterColumns = columns(doc.selectFirst("#quarters table")),
            holdingColumns = columns(doc.selectFirst("#shareholding table")),
            fetchedAtMillis = nowMillis,
            consolidated = doc.selectFirst("[data-consolidated]")?.attr("data-consolidated") != "false",
            // A fault in this one table must not cost the rest of the page.
            peers = runCatching { PeerTable.parse(doc) }.getOrNull(),
        )
    }

    /**
     * The page's accounts in full; null when it is not a company page. Read only for the accounts
     * screen: kept on every [Fundamentals] they would cost a scan of the market some 80 MB.
     */
    fun accounts(html: String): List<AccountTable>? {
        val doc = Jsoup.parse(html)
        return if (topRatios(doc).isEmpty()) null else Accounts.parse(doc)
    }

    /** A company page with nothing in its ratio list, as an ETF's is: Screener has no accounts for it. */
    fun hasNoAccounts(html: String): Boolean = Jsoup.parse(html).let { it.selectFirst("#top-ratios") != null && topRatios(it).isEmpty() }

    /** Screener's search answer: `[{"name": …, "url": "/company/TCS/consolidated/"}]`. */
    fun parseSearch(json: String): List<CompanyMatch> {
        val array = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val symbol = symbolFromUrl(item.optString("url")) ?: return@mapNotNull null
            CompanyMatch(name, symbol)
        }
    }

    /**
     * The ticker in a company link. A BSE-only company is filed under its numeric code,
     * which no NSE call understands, so those are dropped.
     */
    internal fun symbolFromUrl(url: String): String? {
        val parts = url.trim('/').split('/')
        if (parts.size < 2 || parts[0] != "company") return null
        return parts[1].uppercase().takeIf { it.isNotEmpty() && !it.all(Char::isDigit) }
    }

    private fun topRatios(doc: Document): Map<String, Double> =
        doc.select("#top-ratios li").mapNotNull { li ->
            val value = li.selectFirst(".number")?.text()?.let(::number) ?: return@mapNotNull null
            label(li) to value
        }.toMap()

    private fun label(li: Element): String = li.selectFirst(".name")?.text()?.trim().orEmpty()

    private fun ranges(doc: Document, title: String): Map<String, Double> {
        val table = doc.select("table.ranges-table").firstOrNull { it.selectFirst("th")?.text()?.trim() == title }
            ?: return emptyMap()
        return table.select("tr").mapNotNull { tr ->
            val cells = tr.select("td")
            if (cells.size < 2) return@mapNotNull null
            val value = number(cells[1].text()) ?: return@mapNotNull null
            cells[0].text().trim().removeSuffix(":") to value
        }.toMap()
    }

    /** Each holder class's row of quarterly percentages, oldest first. */
    private fun shareholding(doc: Document): Map<String, List<Double>> {
        val table = doc.selectFirst("#shareholding table") ?: return emptyMap()
        return rows(table).mapValues { (_, cells) -> cells.mapNotNull { it } }
    }

    private fun changeInYear(row: Map<String, Double>): Double? {
        val dated = row.mapNotNull { (label, v) -> Periods.month(label)?.let { it to v } }.toMap()
        val newest = dated.keys.maxOrNull() ?: return null
        return dated.getValue(newest) - (dated[newest.minusYears(1)] ?: return null)
    }

    private fun quarters(doc: Document): List<Quarter> {
        val table = doc.selectFirst("#quarters table") ?: return emptyList()
        val periods = table.select("thead th").drop(1).map { it.text().trim() }
        val rows = rows(table)
        val sales = rows["Sales"] ?: rows["Revenue"]
        val profit = rows["Net Profit"]
        return periods.indices.map { i ->
            Quarter(periods[i], sales?.getOrNull(i), profit?.getOrNull(i))
        }.takeLast(QUARTERS)
    }

    private fun statements(doc: Document): Map<String, Map<String, Double>> =
        listOf("profit-loss", "balance-sheet", "cash-flow", "ratios").mapNotNull { doc.selectFirst("#$it table.data-table") }.flatMap { byPeriod(it).toList() }.toMap()

    /** A table's rows by label, then by column heading; blank cells are left out. */
    private fun byPeriod(table: Element): Map<String, Map<String, Double>> {
        val periods = columns(table)
        return rows(table).mapValues { (_, cells) -> periods.zip(cells).mapNotNull { (p, v) -> v?.let { p to it } }.toMap() }
    }

    private fun columns(table: Element?): List<String> = table?.select("thead th")?.drop(1)?.map { it.text().trim() }.orEmpty()

    /** A table's body rows by their label, with the label's "+" expander stripped. */
    private fun rows(table: Element): Map<String, List<Double?>> =
        table.select("tbody tr").mapNotNull { tr ->
            val cells = tr.select("td")
            if (cells.isEmpty()) return@mapNotNull null
            val name = cells[0].text().replace('\u00a0', ' ').removeSuffix("+").trim()
            name to cells.drop(1).map { number(it.text()) }
        }.toMap()

    /** "10,02,646", "1.60", "+27%", "-2,273" → a number; anything else → null. */
    internal fun number(raw: String): Double? =
        raw.replace(",", "").replace("%", "").replace("₹", "").replace('\u00a0', ' ').trim()
            .removePrefix("+").toDoubleOrNull()
}

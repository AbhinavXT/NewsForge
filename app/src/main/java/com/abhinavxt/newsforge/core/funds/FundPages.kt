package com.abhinavxt.newsforge.core.funds

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One line of what a fund holds. [percent] is its share of the fund. */
data class FundHolding(val name: String, val kind: String, val sector: String?, val percent: Double)

/** What a fund holds and what it costs to own, as its public page gives it. */
data class FundFacts(
    val code: Int?,
    val name: String,
    /** The month-end the holdings are from: funds publish them once a month. */
    val asOf: LocalDate?,
    /** Largest first. */
    val holdings: List<FundHolding>,
    val sizeCrore: Double?,
    val yearlyCost: Double?,
    val turnover: Double?,
    val benchmark: String?,
    val exitLoad: String?,
    val managers: List<String>,
) {
    val shares: List<FundHolding> get() = holdings.filter { it.kind == SHARES }

    fun byKind(): List<Pair<String, Double>> = sum { it.kind }
    fun bySector(): List<Pair<String, Double>> = shares.groupBy { it.sector ?: "Other" }.map { (k, v) -> k to v.sumOf { it.percent } }.sortedByDescending { it.second }

    private fun sum(by: (FundHolding) -> String) = holdings.groupBy(by).map { (k, v) -> k to v.sumOf { it.percent } }.sortedByDescending { it.second }

    companion object { const val SHARES = "Shares" }
}

/** Finds a fund's page on groww.in and reads it. Only pages its robots.txt leaves open are used. */
object FundPages {
    const val SITE = "https://groww.in/mutual-funds/"
    /** Every fund's page address, some still under a name the fund has since dropped. */
    const val ALL = "https://groww.in/mf-sitemap.xml"

    fun houseUrl(house: String) = SITE + "amc/" + house.lowercase().replace("&", " and ").replace(Regex("[^a-z0-9]+"), "-").trim('-') + "s"

    private val ROW = Regex("<td[^>]*><a[^>]*href=\"(?:https://groww\\.in)?/mutual-funds/([^\"/]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
    private val DATA = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
    private val LOCATION = Regex("<loc>https://groww\\.in/mutual-funds/([^</]+-growth)</loc>")

    /** The fund house's own table: current names beside page addresses. */
    fun inHouse(html: String, fund: String): List<String> =
        ROW.findAll(html).filter { words(it.groupValues[2].replace(Regex("<[^>]*>"), "").replace("&amp;", "&")) == words(fund) }.map { it.groupValues[1] }.toList()

    /** Addresses that read most like the fund's name. Each still has to be checked with [isFor]. */
    fun closest(sitemap: String, fund: String, count: Int = 3): List<String> {
        val wanted = words(fund)
        return LOCATION.findAll(sitemap).map { it.groupValues[1] }.map { slug ->
            val have = words(slug.replace('-', ' '))
            slug to 2.0 * (wanted intersect have).size / (wanted.size + have.size).coerceAtLeast(1)
        }.filter { it.second >= 0.6 }.sortedByDescending { it.second }.take(count).map { it.first }.toList()
    }

    /** Whether this page is that fund's; its regular and direct plans hold the same things. */
    fun isFor(facts: FundFacts, code: Int, name: String): Boolean = facts.code == code || words(facts.name) == words(name)

    fun read(html: String): FundFacts? {
        val o = DATA.find(html)?.groupValues?.get(1)?.let { JSONObject(it).optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("mfData") } ?: return null
        val rows = rows(o.optJSONArray("holdings"))
        return FundFacts(
            code = text(o, "scheme_code")?.toIntOrNull(),
            name = text(o, "fund_name") ?: text(o, "scheme_name") ?: return null,
            // Midnight in India, written as the evening before in UTC.
            asOf = rows.firstNotNullOfOrNull { text(it, "portfolio_date") }?.let { runCatching { Instant.parse(it).atZone(ZoneId.of("Asia/Kolkata")).toLocalDate() }.getOrNull() },
            holdings = rows.mapNotNull { h ->
                val percent = number(h, "corpus_per") ?: return@mapNotNull null
                FundHolding(text(h, "company_name") ?: return@mapNotNull null, kind(text(h, "nature_name"), text(h, "instrument_name").orEmpty()), text(h, "sector_name"), percent)
            }.sortedByDescending { it.percent },
            sizeCrore = number(o, "aum"),
            yearlyCost = number(o, "expense_ratio"),
            turnover = number(o, "portfolio_turnover"),
            benchmark = text(o, "benchmark_name") ?: text(o, "benchmark"),
            exitLoad = text(o, "exit_load"),
            managers = rows(o.optJSONArray("fund_manager_details")).mapNotNull { text(it, "person_name") }.distinct(),
        )
    }

    private fun kind(raw: String?, instrument: String) = when (raw?.uppercase()) {
        // Filed under equity, but a bet on a price is not a holding in a company.
        "EQUITY" -> if (instrument.contains("future", true) || instrument.contains("derivative", true) || instrument.contains("option", true)) "Futures and options" else FundFacts.SHARES
        "DEBT" -> "Bonds and deposits"
        "CASH" -> "Cash"
        "MF" -> "Other funds"
        "REALEST" -> "Property trusts"
        else -> "Other"
    }

    private fun rows(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject)
    private fun text(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.optString(key).trim().ifEmpty { null }
    private fun number(o: JSONObject, key: String): Double? = text(o, key)?.toDoubleOrNull()

    /** The words that tell one fund from another, however its plan is written. */
    internal fun words(name: String): Set<String> = name.lowercase().replace(Regex("\\(.*?\\)"), " ").replace(Regex("[^a-z0-9]+"), " ")
        .replace("mid cap", "midcap").replace("small cap", "smallcap").replace("large cap", "largecap")
        .split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() && it !in PLAN_WORDS }

    private val PLAN_WORDS = setOf("direct", "regular", "plan", "growth", "option", "fund", "idcw", "scheme", "the", "of", "and", "payout", "reinvestment", "dividend")
}

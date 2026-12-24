package com.abhinavxt.newsforge.core.links

import org.jsoup.Jsoup

/** One of Screener's industries, and the page that lists its companies. */
data class Industry(val name: String, val url: String)

data class Listed(val symbol: String, val name: String, val marketCapCrore: Double?)

/** A company that uses a material. [measured] is filled in for the larger ones. */
data class MaterialUser(val company: Listed, val use: MaterialUse, val industry: String, val measured: Sensitivity? = null)

/** Reads Screener's market pages: every industry, and the companies in each. */
object Industries {
    const val URL = "https://www.screener.in/market/"

    fun parse(html: String): List<Industry> = Jsoup.parse(html, URL).select("a[href^=/market/]")
        .map { Industry(it.text().trim(), it.absUrl("href")) }.filter { it.name.isNotEmpty() && it.url != URL }.distinctBy { it.url }

    /** NSE-listed companies only: Screener gives the others a BSE number, which nothing else here can look up. */
    fun companies(html: String): List<Listed> = Jsoup.parse(html).select("tr").mapNotNull { row ->
        val link = row.selectFirst("a[href^=/company/]") ?: return@mapNotNull null
        val symbol = link.attr("href").removePrefix("/company/").substringBefore('/')
        if (symbol.isEmpty() || symbol.all(Char::isDigit)) return@mapNotNull null
        Listed(symbol, link.text().trim(), row.select("td").getOrNull(4)?.text()?.replace(",", "")?.toDoubleOrNull())
    }.distinctBy { it.symbol }

    fun using(material: Material, industries: List<Industry>): List<Pair<Industry, MaterialUse>> =
        industries.mapNotNull { i -> Materials.usedBy("", i.name).firstOrNull { it.material == material }?.let { i to it } }
}

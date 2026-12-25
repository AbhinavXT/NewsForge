package com.abhinavxt.newsforge.core.funds

/** One company inside a fund. [percent] is its share of the fund. */
data class FundStake(val name: String, val isin: String?, val percent: Double)

data class FundPortfolio(val fund: String, val stakes: List<FundStake>, val importedAtMillis: Long)

data class SharedStake(val name: String, val first: Double, val second: Double) {
    val common: Double get() = minOf(first, second)
}

/** @property percent the part of each fund you would be buying twice: the smaller weight of every shared company, added up. */
data class FundOverlap(val percent: Double, val shared: List<SharedStake>)

/** What you own of one company, held yourself and through funds, ₹. */
data class Exposure(val name: String, val direct: Double, val viaFunds: Double) {
    val total: Double get() = direct + viaFunds
}

/** Reads the monthly holdings sheet every fund house must publish, and compares funds with it. */
object FundHoldings {

    private val COLUMNS = mapOf(
        "name" to listOf("name of the instrument", "name of instrument", "instrument", "company name", "security name", "issuer", "name"),
        "isin" to listOf("isin"),
        "percent" to listOf("% to nav", "% of nav", "percentage to nav", "% to net", "% of net", "% to aum", "weightage"),
    )

    /** Headings, subtotals and cash: a subtotal read as a company would be the fund's biggest holding. */
    private val NOT_COMPANIES = Regex(
        "^\\s*(?:(?:sub\\s*|grand\\s*)?total\\s*$|(?:net|other)\\s*(?:current\\s*)?assets?\\b|cash\\b|tri?[\\s-]*party\\b|treps\\b|reverse\\s*repo\\b|clearing\\s*corporation\\b|listed\\s*/|" +
            "unlisted\\b|awaiting\\s*listing\\b|equity\\s*(?:&|and)\\s*equity\\b|debt\\s+instruments?\\b|money\\s*market\\b|derivatives?\\b|margin\\s*(?:deposit|money)?\\s*$|notes?\\s*:|portfolio\\s*statement\\b|scheme\\s*name\\b)",
        RegexOption.IGNORE_CASE,
    )

    fun parse(rows: List<List<String>>): List<FundStake> {
        var columns: Map<String, Int>? = null
        val out = ArrayList<FundStake>()
        for (row in rows) {
            val at = columns
            if (at == null) {
                columns = header(row)
                continue
            }
            val name = row.getOrNull(at.getValue("name")).orEmpty().replace(Regex("\\s+"), " ").trim()
            if (name.isEmpty() || NOT_COMPANIES.containsMatchIn(name)) continue
            val percent = row.getOrNull(at.getValue("percent")).orEmpty().replace("%", "").replace(",", "").trim().toDoubleOrNull() ?: continue
            if (percent <= 0) continue
            val isin = at["isin"]?.let(row::getOrNull)?.trim()?.uppercase()?.takeIf { it.length == 12 && it.startsWith("IN") }
            // With an ISIN column, a line without one is a heading or a total.
            if ("isin" in at && isin == null) continue
            out += FundStake(name, isin, percent)
        }
        // Excel stores 8.2% as 0.082, so a sheet that adds up to about 1 is in fractions.
        return if (out.sumOf { it.percent } <= 1.5) out.map { it.copy(percent = it.percent * 100) } else out
    }

    private fun header(row: List<String>): Map<String, Int>? {
        val cells = row.map { it.replace(Regex("\\s+"), " ").trim().lowercase() }
        val found = COLUMNS.mapNotNull { (key, words) -> words.firstNotNullOfOrNull { w -> cells.indexOfFirst { w in it }.takeIf { it >= 0 } }?.let { key to it } }.toMap()
        return found.takeIf { "name" in it && "percent" in it }
    }

    fun overlap(a: FundPortfolio, b: FundPortfolio): FundOverlap {
        val byIsin = b.stakes.filter { it.isin != null }.associateBy { it.isin }
        val byName = b.stakes.associateBy { cleanName(it.name) }
        // Fund houses spell names differently, so the ISIN decides; a fund's public page gives only names.
        val shared = a.stakes.mapNotNull { s -> (s.isin?.let(byIsin::get) ?: byName[cleanName(s.name)]?.takeIf { s.isin == null || it.isin == null })?.let { SharedStake(s.name, s.percent, it.percent) } }.sortedByDescending { it.common }
        return FundOverlap(shared.sumOf { it.common }, shared)
    }

    /**
     * @param direct rupees held in each company yourself, by its full name.
     * @param funds rupees held in each fund.
     */
    fun lookThrough(direct: Map<String, Double>, funds: List<Pair<FundPortfolio, Double>>): List<Exposure> {
        val out = LinkedHashMap<String, Exposure>()
        for ((name, value) in direct) out.merge(cleanName(name), Exposure(name, value, 0.0)) { x, y -> x.copy(direct = x.direct + y.direct) }
        for ((fund, value) in funds) for (s in fund.stakes) {
            out.merge(cleanName(s.name), Exposure(s.name, 0.0, value * s.percent / 100)) { x, y -> x.copy(viaFunds = x.viaFunds + y.viaFunds) }
        }
        return out.values.sortedByDescending { it.total }
    }

    /** The funds that hold [company], with its share of each; names are matched because public fund pages give nothing else. */
    fun holding(funds: Collection<FundPortfolio>, company: String): List<Pair<String, Double>> {
        val wanted = cleanName(company)
        if (wanted.isEmpty()) return emptyList()
        return funds.mapNotNull { f ->
            f.stakes.filter { cleanName(it.name) == wanted }.sumOf { it.percent }.takeIf { it > 0 }?.let { f.fund to it }
        }.sortedByDescending { it.second }
    }

    /** "Infosys Limited" and "INFOSYS LTD." are one company. */
    internal fun cleanName(name: String): String {
        var out = name.lowercase().replace(Regex("[^a-z0-9& ]"), " ").replace(Regex("\\s+"), " ").trim().removePrefix("the ")
        while (true) {
            val next = out.replace(Regex(" (limited|ltd|corporation|corp|company|co|india|inc|plc)$"), "").trim()
            if (next == out) return out
            out = next
        }
    }
}

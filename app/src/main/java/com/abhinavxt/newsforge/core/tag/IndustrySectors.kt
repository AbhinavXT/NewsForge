package com.abhinavxt.newsforge.core.tag

/**
 * Screener's industry names (NSE's classification) as this app's [Sector]s, for stocks the
 * symbol list does not carry. An industry with no matching bucket (media, logistics,
 * diversified and the like) is null rather than forced into one.
 */
object IndustrySectors {

    /** First match wins, so the narrower names come before the words they contain. */
    private val RULES: List<Pair<Regex, Sector>> = listOf(
        rule(Sector.TELECOM, "telecom"),
        rule(Sector.INSURANCE, "insurance"),
        // "Non Banking Financial Company" would otherwise read as a bank.
        rule(
            Sector.NBFC,
            "non[ -]banking", "nbfc", "financ", "microfinance", "asset management", "stockbroking", "depositor",
            "exchange and data", "ratings", "fintech", "investment company", "holding company", "capital markets",
        ),
        rule(Sector.BANKING, "bank"),
        rule(
            Sector.CHEMICALS,
            "petrochemical", "chemical", "pesticide", "agrochemical", "fertili[sz]er", "dyes", "paints", "carbon black",
            "industrial gas", "explosive", "printing ink",
        ),
        rule(Sector.DEFENCE, "defen[cs]e", "ship building"),
        rule(Sector.CEMENT, "cement", "construction materials"),
        rule(Sector.PHARMA, "pharma", "biotech"),
        rule(Sector.HEALTHCARE, "hospital", "healthcare", "medical"),
        rule(Sector.IT, "software", "it enabled", "it -", "information technology", "computers", "business process outsourcing"),
        rule(
            Sector.AUTO,
            "passenger car", "[23] ?wheeler", "2/3 wheeler", "commercial vehicle", "tractor", "auto component",
            "automobile", "tyre", "auto dealer",
        ),
        rule(
            Sector.FMCG,
            "fmcg", "fast moving", "food", "tea\\b", "coffee", "dairy", "edible oil", "sugar", "brewer", "distiller",
            "cigarette", "tobacco", "personal care", "personal product", "household product", "beverage", "meat",
            "seafood", "animal feed",
        ),
        rule(
            Sector.METALS,
            "iron", "steel", "alumin", "copper", "zinc", "metal", "mining", "mineral", "coal\\b", "ferro", "ferrous",
        ),
        rule(
            Sector.OIL_GAS,
            "refiner", "oil exploration", "petroleum", "lpg", "gas\\b", "oil equipment", "oil storage", "lubricant",
            "oil, gas",
        ),
        rule(Sector.POWER, "power"),
        rule(
            Sector.CAPITAL_GOODS,
            "electrical", "compressor", "pumps", "diesel engine", "industrial product", "industrial manufacturing",
            "cables", "electrodes", "refractor", "abrasive", "bearing", "casting", "forging", "construction vehicle",
            "railway wagon", "capital goods",
            "electronic component", "plastic products - industrial", "packaging",
        ),
        rule(Sector.REALTY, "realty", "real estate", "residential"),
        rule(
            Sector.INFRA,
            "civil construction", "construction$", "port\\b", "airport", "road asset", "dredging",
            "transport infrastructure",
        ),
        rule(
            Sector.CONSUMER,
            "consumer", "retail", "restaurant", "hotel", "jewel", "apparel", "garment", "footwear",
            "household appliance", "furniture", "paper", "leisure", "textile", "e-commerce", "tour\\b", "travel",
        ),
    )

    private fun rule(sector: Sector, vararg starts: String) =
        Regex("\\b(?:${starts.joinToString("|")})") to sector

    /** The finer [industry] decides; [broadIndustry] is asked only when it says nothing. */
    fun sectorOf(industry: String?, broadIndustry: String? = null): Sector? = match(industry) ?: match(broadIndustry)

    private fun match(name: String?): Sector? {
        val text = name?.trim()?.lowercase(java.util.Locale.US)?.takeIf(String::isNotEmpty) ?: return null
        return RULES.firstOrNull { it.first.containsMatchIn(text) }?.second
    }
}

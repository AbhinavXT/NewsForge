package com.abhinavxt.newsforge.core.news

/** The houses a headline may name as giving a call, each with the ways it is written. */
object BrokerHouses {

    private val HOUSES: List<Pair<String, String>> = listOf(
        "Motilal Oswal" to "motilal oswal|mofsl",
        "Jefferies" to "jefferies",
        "CLSA" to "clsa",
        "Citi" to "citi|citigroup|citi research",
        "Kotak" to "kotak (?:securities|institutional(?: equities)?|equities)",
        "Morgan Stanley" to "morgan stanley",
        "Goldman Sachs" to "goldman(?: sachs)?",
        "JPMorgan" to "j\\.? ?p\\.? ?morgan",
        "Nomura" to "nomura",
        "Macquarie" to "macquarie",
        "UBS" to "ubs",
        "Bernstein" to "bernstein",
        "HSBC" to "hsbc",
        "BofA" to "bofa(?: securities)?|bank of america",
        "Nuvama" to "nuvama",
        "ICICI Securities" to "icici securities|icici ?direct",
        "HDFC Securities" to "hdfc securities",
        "Axis Securities" to "axis securities",
        "Axis Capital" to "axis capital",
        "SBI Securities" to "sbi ?cap securities|sbi securities",
        "JM Financial" to "jm financial",
        "Emkay" to "emkay",
        "Prabhudas Lilladher" to "prabhudas(?: lill?adher)?|pl capital",
        "Anand Rathi" to "anand rathi",
        "Antique" to "antique(?! (?:gold|silver|jewell?ery|jewels?|furniture|finish|collection|design))",
        "Elara" to "elara(?: capital)?",
        "Investec" to "investec",
        "Sharekhan" to "sharekhan",
        "Geojit" to "geojit",
        "InCred" to "incred",
        "Nirmal Bang" to "nirmal bang",
        "Systematix" to "systematix",
        "Centrum" to "centrum",
        "Ambit" to "ambit capital",
        "IIFL" to "iifl (?:securities|capital)",
        "Yes Securities" to "yes securities",
        "Choice" to "choice (?:broking|equity broking)",
        "PhillipCapital" to "phillip ?capital",
        "DAM Capital" to "dam capital",
        "BNP Paribas" to "bnp paribas",
    )

    /** The listed companies that are houses themselves: on their own pages they are the stock, not a broker. */
    private val LISTED = mapOf(
        "Motilal Oswal" to setOf("MOTILALOFS"),
        "Nuvama" to setOf("NUVAMA"),
        "IIFL" to setOf("IIFL", "IIFLSEC", "IIFLCAPS"),
        "ICICI Securities" to setOf("ISEC"),
        "Emkay" to setOf("EMKAY"),
        "Geojit" to setOf("GEOJIT", "GEOJITFSL"),
        "Anand Rathi" to setOf("ANANDRATHI", "ARSSBL"),
        "JM Financial" to setOf("JMFINANCIL"),
        "Choice" to setOf("CHOICEIN"),
        "Systematix" to setOf("SYSTMTXC"),
        "DAM Capital" to setOf("DAMCAPITAL"),
    )

    internal fun symbols(house: String): Set<String> = LISTED[house].orEmpty()

    private val EACH = HOUSES.map { (name, aliases) -> name to Regex("\\b(?:$aliases)\\b", RegexOption.IGNORE_CASE) }

    /** Any of them. */
    internal val ANY = Regex("\\b(?:${HOUSES.joinToString("|") { it.second }})\\b", RegexOption.IGNORE_CASE)

    internal class Mention(val name: String, val range: IntRange)

    internal fun mentions(text: String): List<Mention> =
        EACH.flatMap { (name, regex) -> regex.findAll(text).map { Mention(name, it.range) } }.sortedBy { it.range.first }
}

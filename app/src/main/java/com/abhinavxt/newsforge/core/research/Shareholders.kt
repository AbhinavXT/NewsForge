package com.abhinavxt.newsforge.core.research

import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** One name in a company's quarterly shareholding filing. */
data class Holder(val name: String, val percent: Double, val shares: Long, val promoter: Boolean)

/** Where one company's filing for one quarter is. */
data class HoldingFiling(val symbol: String, val quarter: LocalDate, val filedAt: LocalDate, val url: String)

/** Everyone a company named for one quarter, [Shareholders.KEPT_PERCENT] and up. */
data class QuarterHolders(val symbol: String, val quarter: LocalDate, val holders: List<Holder>)

/** One holder now and a quarter before. A null [before] with [beforeKnown] means they were not named then; a null [now], that they no longer are. */
data class HolderChange(
    val name: String, val promoter: Boolean, val now: Double?, val before: Double?, val beforeKnown: Boolean,
    /** Holds exactly as many shares as before: a percentage that moved is the company issuing or cancelling shares. */
    val sameShares: Boolean = false,
) {
    val change: Double? get() = if (now != null && before != null) (if (sameShares) 0.0 else now - before) else null

    /** In plain words; null when there is no earlier quarter to compare with, or nothing moved. */
    val word: String?
        get() = when {
            !beforeKnown -> null
            before == null -> "New above 1%"
            now == null -> "No longer among holders of 1%"
            change!! >= MOVED -> "Bought %.2f points".format(Locale.US, change)
            change!! <= -MOVED -> "Sold %.2f points".format(Locale.US, -change!!)
            else -> null
        }

    val direction: Int get() = when { !beforeKnown -> 0; before == null -> 1; now == null -> -1; change!! >= MOVED -> 1; change!! <= -MOVED -> -1; else -> 0 }

    private companion object { const val MOVED = 0.01 }
}

/**
 * A well-known investor, or a name the reader follows, and the names they file under. An [exact] one owns only
 * a holder of the same name: another spelling may be another person, and is not joined to it.
 */
data class Investor(val name: String, val aliases: List<String>, val exact: Boolean = false) {
    fun owns(holder: String): Boolean {
        if (exact) return Shareholders.nameWords(holder).let { words -> words.isNotEmpty() && aliases.any { Shareholders.nameWords(it) == words } }
        val words = Shareholders.words(holder)
        return aliases.any { alias -> words.containsAll(Shareholders.words(alias)) }
    }
}

data class Position(val symbol: String, val quarter: LocalDate, val change: HolderChange)

/** The quarterly shareholding filings (Regulation 31), which name every public holder of 1% or more. */
object Shareholders {
    /** Filings name promoters however small they are; those are not worth keeping. */
    const val KEPT_PERCENT = 0.95

    /** Investors whose stakes are followed in the press. A filing gives only a name, so a namesake would match too. */
    val KNOWN: List<Investor> = listOf(
        Investor("Rekha Jhunjhunwala", listOf("Rekha Jhunjhunwala", "Rakesh Jhunjhunwala")),
        Investor("Radhakishan Damani", listOf("Radhakishan Damani", "Bright Star Investments", "Derive Trading")),
        Investor("Ashish Kacholia", listOf("Ashish Kacholia", "Bengal Finance Investment")),
        Investor("Mukul Agrawal", listOf("Mukul Agrawal")),
        Investor("Vijay Kedia", listOf("Vijay Kedia", "Kedia Securities")),
        Investor("Dolly Khanna", listOf("Dolly Khanna")),
        Investor("Madhusudan Kela", listOf("Madhusudan Kela", "Madhuri Kela")),
        Investor("Sunil Singhania (Abakkus)", listOf("Abakkus", "Sunil Singhania")),
        Investor("Ashish Dhawan", listOf("Ashish Dhawan")),
        Investor("Akash Bhanshali", listOf("Akash Bhanshali")),
        Investor("Anil Kumar Goel", listOf("Anil Kumar Goel")),
        Investor("Nemish Shah", listOf("Nemish Shah")),
        Investor("Ajay Upadhyaya", listOf("Ajay Upadhyaya")),
        Investor("Porinju Veliyath", listOf("Porinju Veliyath", "Equity Intelligence India")),
        Investor("Mohnish Pabrai", listOf("Mohnish Pabrai", "Pabrai Investment")),
    )

    fun words(name: String): Set<String> = name.uppercase(Locale.ROOT).split(NOT_WORD).filter { it.isNotEmpty() }.toSet()

    /**
     * [words] without what does not tell one holder from another: M/s and an honorific before a name, and Ltd or
     * Limited anywhere. Private is read as Pvt. An honorific goes when written with a dot, and Mr, Mrs, Dr and Smt
     * without one too unless the name is a firm's: "MS" may be initials and "Shri" part of a name.
     */
    fun nameWords(name: String): Set<String> {
        var rest = name.uppercase(Locale.ROOT).replace(FIRM, " ")
        val person = words(rest).none { it in FIRM_WORDS }
        while (true) {
            val title = HONORIFIC.find(rest) ?: break
            if (title.groupValues[2].isEmpty() && !(person && title.groupValues[1] in UNDOTTED)) break
            rest = rest.substring(title.range.last + 1)
        }
        return rest.split(NOT_WORD).filter { it.isNotEmpty() && it !in LIMITED }.map { if (it == "PRIVATE") "PVT" else it }.toSet()
    }

    /** What a list of [positions] comes to: how many companies, and how many went each way. */
    fun summary(positions: List<Position>): List<String> {
        val holding = positions.count { it.change.now != null }
        fun some(n: Int, what: String) = "$n $what".takeIf { n > 0 }
        return listOfNotNull(
            if (holding == 1) "1 company" else "$holding companies",
            some(positions.count { it.change.direction > 0 }, "bought"),
            some(positions.count { it.change.direction < 0 && it.change.now != null }, "sold"),
            some(positions.count { it.change.direction < 0 && it.change.now == null }, "no longer among holders of 1%"),
        )
    }

    /** NSE's list of filings; the newest version of each company's quarter. Rows that are not a quarter's end are listings and mergers. */
    fun filings(rows: List<Map<String, String?>>): List<HoldingFiling> = rows.mapNotNull { row ->
        val quarter = day(row["date"])?.takeIf { it.monthValue % 3 == 0 && it.dayOfMonth == it.lengthOfMonth() } ?: return@mapNotNull null
        val url = row["xbrl"]?.takeIf { it.startsWith("https://") && it.endsWith(".xml") } ?: return@mapNotNull null
        HoldingFiling(row["symbol"]?.trim()?.uppercase() ?: return@mapNotNull null, quarter, day(row["broadcastDate"]?.substringBefore(' ')) ?: quarter, url)
    }.groupBy { it.symbol to it.quarter }.map { (_, all) -> all.maxBy { it.filedAt } }

    /** The named holders in one filing, someone's several accounts added together, largest first. */
    fun parse(xml: ByteArray): List<Holder> {
        class Fact { var name: String? = null; var part: Double? = null; var shares = 0.0; var promoter = false }
        val facts = LinkedHashMap<String, Fact>()
        val handler = object : DefaultHandler() {
            var context: String? = null
            val text = StringBuilder()

            override fun startElement(uri: String?, local: String?, q: String, attributes: Attributes) {
                context = attributes.getValue("contextRef")
                text.setLength(0)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) { if (context != null) text.append(ch, start, length) }

            override fun endElement(uri: String?, local: String?, q: String) {
                // The name sits under "D_" plus the context that holds the figures.
                val at = context?.removePrefix("D_") ?: return
                context = null
                val value = text.trim().toString()
                when (q.substringAfter(':')) {
                    "NameOfTheShareholder" -> facts.getOrPut(at, ::Fact).name = value
                    "ShareholdingAsAPercentageOfTotalNumberOfShares" -> facts.getOrPut(at, ::Fact).part = value.toDoubleOrNull()
                    "NumberOfShares" -> facts.getOrPut(at, ::Fact).shares = value.toDoubleOrNull() ?: 0.0
                    "TypeOfPromoterShareholding" -> facts.getOrPut(at, ::Fact).promoter = true
                }
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(xml), handler)
        // The filing's own total says whether it writes 4% as 0.04 or as 4.
        val whole = facts.entries.firstOrNull { it.key.startsWith("ShareholdingPattern_") }?.value?.part?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("no total in the filing")
        return facts.values.filter { !it.name.isNullOrBlank() && it.part != null }
            .groupBy { words(it.name!!) to it.promoter }
            .map { (key, all) -> Holder(tidy(all.first().name!!), all.sumOf { it.part!! } / whole * 100, all.sumOf { it.shares }.toLong(), key.second) }
            .filter { it.percent >= KEPT_PERCENT }.sortedByDescending { it.percent }
    }

    fun changes(now: QuarterHolders, before: QuarterHolders?): List<HolderChange> {
        val was = before?.holders.orEmpty().associateBy { words(it.name) }
        val held = now.holders.associateBy { words(it.name) }
        return now.holders.map { was[words(it.name)].let { then -> HolderChange(it.name, it.promoter, it.percent, then?.percent, before != null, then?.shares == it.shares) } } +
            was.filterKeys { it !in held }.values.map { HolderChange(it.name, it.promoter, null, it.percent, true) }
    }

    /** What [investor] holds across the companies read, by size, with those just left at the end. */
    fun positions(investor: Investor, book: Map<String, List<QuarterHolders>>): List<Position> = book.mapNotNull { (symbol, quarters) ->
        val latest = quarters.maxByOrNull { it.quarter } ?: return@mapNotNull null
        val before = previous(quarters, latest)
        fun part(q: QuarterHolders?) = q?.holders?.filter { investor.owns(it.name) }?.takeIf { it.isNotEmpty() }
        val now = part(latest)
        val then = part(before)
        if (now == null && then == null) return@mapNotNull null
        Position(symbol, latest.quarter, HolderChange(investor.name, (now ?: then)!!.any { it.promoter }, now?.sumOf { it.percent }, then?.sumOf { it.percent }, before != null, now != null && now.sumOf { it.shares } == then?.sumOf { it.shares }))
    }.sortedByDescending { it.change.now ?: -1.0 }

    /** The quarter just before [latest]; an older one would call a year's change a quarter's. */
    fun previous(quarters: List<QuarterHolders>, latest: QuarterHolders): QuarterHolders? =
        quarters.firstOrNull { it.quarter == before(latest.quarter) }

    /** Companies whose quarter before has not been read, so who sold out entirely cannot be told. */
    fun lackingPrevious(book: Map<String, List<QuarterHolders>>): List<String> =
        book.filterValues { quarters -> quarters.maxByOrNull { it.quarter }?.let { previous(quarters, it) == null } == true }.keys.toList()

    /** The newest quarter every company must have filed for by [today]: they get 21 days. */
    fun due(today: LocalDate): LocalDate = today.minusDays(21).let { d -> d.withDayOfMonth(1).minusMonths(((d.monthValue - 1) % 3).toLong()).minusDays(1) }

    fun before(quarter: LocalDate): LocalDate = quarter.withDayOfMonth(1).minusMonths(2).minusDays(1)

    fun encode(q: QuarterHolders): String = JSONObject().put("s", q.symbol).put("q", q.quarter.toString()).put(
        "h", JSONArray(q.holders.map { JSONArray().put(it.name).put(it.percent).put(it.shares).put(it.promoter) }),
    ).toString()

    /** Null for a line cut short when the app was closed while writing it. */
    fun decode(line: String): QuarterHolders? = runCatching {
        val o = JSONObject(line)
        val h = o.getJSONArray("h")
        QuarterHolders(o.getString("s"), LocalDate.parse(o.getString("q")), (0 until h.length()).map { i -> h.getJSONArray(i).let { Holder(it.getString(0), it.getDouble(1), it.getLong(2), it.getBoolean(3)) } })
    }.getOrNull()

    private fun tidy(name: String): String = name.replace(Regex("\\s+"), " ").trim(' ', '.', ',').let { n ->
        if (n.any { it.isLowerCase() }) n else n.lowercase(Locale.ROOT).split(' ').joinToString(" ") { w -> if (w.uppercase(Locale.ROOT) in INITIALS || '&' in w) w.uppercase(Locale.ROOT) else w.replaceFirstChar { it.uppercase(Locale.ROOT) } }
    }

    private fun day(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it.trim(), DAY) }.getOrNull() }

    private val INITIALS = setOf("SBI", "LIC", "LICI", "HDFC", "ICICI", "UTI", "NPS", "LLC", "LLP", "DSP", "PTE", "II", "III", "ETF", "A/C", "HUF")
    private val NOT_WORD = Regex("[^A-Z0-9&]+")
    private val FIRM = Regex("\\bM/S\\b")
    private val HONORIFIC = Regex("^[^A-Z0-9&]*(MR|MRS|MS|MISS|DR|SHRI|SMT)(?![A-Z0-9&])(\\.?)")
    private val UNDOTTED = setOf("MR", "MRS", "DR", "SMT")
    private val FIRM_WORDS = setOf(
        "LTD", "LIMITED", "PVT", "PRIVATE", "INVESTMENT", "INVESTMENTS", "TRUST", "FUND", "FUNDS", "LLP", "LLC", "CORPORATION",
        "BANK", "COMPANY", "LABORATORIES", "INDUSTRIES", "ENTERPRISES", "HOLDINGS", "SECURITIES", "FOUNDATION",
    )
    private val LIMITED = setOf("LTD", "LIMITED")
    private val DAY: DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.US)
}

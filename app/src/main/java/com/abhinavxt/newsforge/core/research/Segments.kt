package com.abhinavxt.newsforge.core.research

import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.net.URI
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** One business of a company in one quarter, in crore rupees; [profit] is before interest and tax. */
data class Segment(val name: String, val sales: Double, val profit: Double?)

/** NSE's entry for one quarterly results filing. */
data class ResultFiling(val symbol: String, val quarter: LocalDate, val consolidated: Boolean, val filedAt: LocalDateTime, val url: String)

/**
 * A company's businesses in one quarter; [segments] is empty when it reports only one. [months] is how long
 * the figures cover, 0 when the filing gives no dates, and null when read before that was kept.
 */
data class QuarterSegments(val symbol: String, val quarter: LocalDate, val consolidated: Boolean, val segments: List<Segment>, val months: Int? = null)

/** A business beside itself a year earlier; [share] is of all the businesses' sales, everything in per cent. */
data class SegmentLine(val segment: Segment, val share: Double, val salesYoY: Double?, val profitYoY: Double?)

/**
 * [regrouped] when the company has redrawn its businesses since, so a year-on-year change would compare different
 * things; [otherPeriod] when the two filings cover different lengths of time.
 */
data class SegmentTable(
    val quarter: LocalDate, val lines: List<SegmentLine>, val regrouped: Boolean, val otherPeriod: Boolean = false,
    /** There is a filing a year before, but how long one of the two covers is not known. */
    val undated: Boolean = false,
    val months: Int? = null,
) {
    /** What the newest figures' period is called, in the words of [Periods.noun]. */
    val noun: String get() = when (months) { 3 -> "quarter"; 6 -> "half year"; else -> "period" }

    /** Why no change against last year is shown; null when nothing stands in its way. */
    val unchanged: String? get() = when {
        regrouped -> "The company has regrouped its businesses since last year"
        otherPeriod -> "The filings cover different periods this year and last"
        undated -> "How long a period each filing covers is not known"
        else -> null
    }
}

/** Sales and profit by business, from the results companies file with the exchange. */
object Segments {
    private const val CRORE = 1e7
    private val NSE_DOMAINS = listOf("nseindia.com", "nseindia.in")

    /** The newest version of each quarter's results, group and standalone apart. */
    fun filings(rows: List<Map<String, String?>>): List<ResultFiling> = rows.mapNotNull { row ->
        if (row["type"]?.contains("Financials") != true) return@mapNotNull null
        val quarter = runCatching { LocalDate.parse(row["qe_Date"].orEmpty().trim(), DAY) }.getOrNull() ?: return@mapNotNull null
        val at = runCatching { LocalDateTime.parse(row["broadcast_Date"].orEmpty().trim(), TIME) }.getOrNull() ?: return@mapNotNull null
        val url = row["xbrl"]?.takeIf { it.endsWith(".xml") && fromNse(it) } ?: return@mapNotNull null
        ResultFiling(row["symbol"]?.trim()?.uppercase() ?: return@mapNotNull null, quarter, row["consolidated"] == "Consolidated", at, url)
    }.groupBy { it.quarter to it.consolidated }.map { (_, all) -> all.maxBy { it.filedAt } }

    /** Over https from the exchange, which serves its archive on either domain. */
    private fun fromNse(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return uri.scheme == "https" && NSE_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    /** The newest quarter, for the whole group where that is filed, and the same quarter a year before on the same basis. */
    fun wanted(filings: List<ResultFiling>): List<ResultFiling> {
        val newest = filings.maxWithOrNull(compareBy({ it.quarter }, { it.consolidated })) ?: return emptyList()
        return listOfNotNull(newest, filings.firstOrNull { it.quarter == yearBefore(newest.quarter) && it.consolidated == newest.consolidated })
    }

    /** How many months the filing's own period runs, by the dates of its "One" context; 0 when it gives none. */
    fun months(xml: ByteArray): Int {
        var id = ""
        var start: LocalDate? = null
        var end: LocalDate? = null
        var months = 0
        val handler = object : DefaultHandler() {
            val text = StringBuilder()
            override fun startElement(uri: String?, local: String?, q: String, attributes: Attributes) {
                if (q.substringAfter(':') == "context") { id = attributes.getValue("id").orEmpty(); start = null; end = null }
                text.setLength(0)
            }
            override fun characters(ch: CharArray, from: Int, length: Int) { text.append(ch, from, length) }
            override fun endElement(uri: String?, local: String?, q: String) {
                fun date() = runCatching { LocalDate.parse(text.trim()) }.getOrNull()
                when (q.substringAfter(':')) {
                    "startDate" -> start = date()
                    "endDate" -> end = date()
                    "context" -> if (id == "OneD") {
                        val from = start ?: return
                        val to = end ?: return
                        months = Math.round(ChronoUnit.DAYS.between(from, to.plusDays(1)) / 30.44).toInt()
                    }
                }
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(xml), handler)
        return months
    }

    /** The businesses in one filing, in the company's own order. */
    fun parse(xml: ByteArray): List<Segment> {
        val names = HashMap<String, String>()
        val sales = LinkedHashMap<String, Double>()
        val profits = LinkedHashMap<String, Double>()
        var sawReport = false
        val handler = object : DefaultHandler() {
            var context: String? = null
            val text = StringBuilder()

            override fun startElement(uri: String?, local: String?, q: String, attributes: Attributes) {
                context = attributes.getValue("contextRef")
                text.setLength(0)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) { if (context != null) text.append(ch, start, length) }

            override fun endElement(uri: String?, local: String?, q: String) {
                // "One" is the quarter alone; "Four" is the year so far.
                val at = context?.takeIf { it.startsWith("One") } ?: return
                context = null
                val value = text.trim().toString()
                when (q.substringAfter(':')) {
                    "NatureOfReportStandaloneConsolidated" -> sawReport = true
                    "DescriptionOfReportableSegment" -> names[at] = value.replace(SPACES, " ")
                    "SegmentRevenue" -> value.toDoubleOrNull()?.let { sales[at] = it / CRORE }
                    "SegmentProfitLossBeforeTaxAndFinanceCosts" -> value.toDoubleOrNull()?.let { profits[at] = it / CRORE }
                }
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(xml), handler)
        require(sawReport) { "not a results filing" }
        // Sales and profit sit in separate tables, joined only by the business's name.
        fun byName(of: Map<String, Double>) = of.entries.mapNotNull { (at, v) -> names[at]?.takeIf { it.isNotBlank() && !ADJUSTMENT.containsMatchIn(it) }?.let { it to v } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
        val profit = byName(profits)
        val sold = byName(sales)
        return (sold.keys + profit.keys).map { Segment(it, sold[it] ?: 0.0, profit[it]) }.filter { it.sales != 0.0 || (it.profit ?: 0.0) != 0.0 }
    }

    /** Null when the newest quarter names fewer than two businesses. */
    fun table(quarters: List<QuarterSegments>): SegmentTable? {
        val now = quarters.maxWithOrNull(compareBy({ it.quarter }, { it.consolidated }))?.takeIf { it.segments.size > 1 } ?: return null
        val then = quarters.firstOrNull { it.quarter == yearBefore(now.quarter) && it.consolidated == now.consolidated }?.segments.orEmpty().associateBy { key(it.name) }
        val regrouped = !now.segments.map { key(it.name) }.containsAll(then.keys)
        val before = quarters.firstOrNull { it.quarter == yearBefore(now.quarter) && it.consolidated == now.consolidated }?.months
        // Six months beside three would read as growth: compared only where both are known to be as long.
        val alike = (now.months ?: 0) > 0 && now.months == before
        val otherPeriod = (now.months ?: 0) > 0 && (before ?: 0) > 0 && !alike
        val all = now.segments.sumOf { it.sales.coerceAtLeast(0.0) }
        val lines = now.segments.sortedByDescending { it.sales }.map { s ->
            val before = then[key(s.name)].takeUnless { regrouped || !alike }
            SegmentLine(s, if (all > 0) s.sales.coerceAtLeast(0.0) / all * 100 else 0.0, ResultReadings.growth(s.sales, before?.sales), ResultReadings.growth(s.profit, before?.profit))
        }
        return SegmentTable(now.quarter, lines, regrouped, otherPeriod, undated = then.isNotEmpty() && !alike && !otherPeriod, months = now.months)
    }

    /** The last quarter to have ended by [today]. */
    fun ended(today: LocalDate): LocalDate = today.withDayOfMonth(1).minusMonths(((today.monthValue - 1) % 3).toLong()).minusDays(1)

    fun encode(q: QuarterSegments): String = JSONObject().put("s", q.symbol).put("q", q.quarter.toString()).put("c", q.consolidated).put(
        "b", JSONArray(q.segments.map { JSONArray().put(it.name).put(it.sales).put(it.profit ?: JSONObject.NULL) }),
    ).putOpt("m", q.months).toString()

    /** Null for a line cut short when the app was closed while writing it. */
    fun decode(line: String): QuarterSegments? = runCatching {
        val o = JSONObject(line)
        val b = o.getJSONArray("b")
        QuarterSegments(
            o.getString("s"), LocalDate.parse(o.getString("q")), o.getBoolean("c"),
            (0 until b.length()).map { i -> b.getJSONArray(i).let { Segment(it.getString(0), it.getDouble(1), if (it.isNull(2)) null else it.getDouble(2)) } },
            if (o.has("m")) o.getInt("m") else null,
        )
    }.getOrNull()

    /** The last day of the same month, which moves only in February. */
    private fun yearBefore(quarter: LocalDate): LocalDate = quarter.minusYears(1).let { it.withDayOfMonth(it.lengthOfMonth()) }

    private fun key(name: String) = name.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private val SPACES = Regex("\\s+")
    private val ADJUSTMENT = Regex("^(less|add)\\b|^inter[- ]?segment|^eliminations?\\b", RegexOption.IGNORE_CASE)
    private val DAY: DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.US)
    private val TIME: DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd-MMM-yyyy HH:mm:ss").toFormatter(Locale.US)
}

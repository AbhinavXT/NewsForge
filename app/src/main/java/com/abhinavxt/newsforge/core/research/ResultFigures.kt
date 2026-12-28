package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The headline figures of one quarter; money in crore rupees, [eps] in rupees a share. Null is not known, never
 * nothing. A [lender] (bank or NBFC) has no [operatingProfit], interest being its main cost, and its [sales] are
 * its revenue: interest earned for a bank.
 */
data class QuarterFigures(
    val symbol: String,
    val quarterEnd: LocalDate,
    val consolidated: Boolean,
    val filedAt: LocalDateTime,
    val sales: Double?,
    val operatingProfit: Double?,
    val netProfit: Double?,
    val eps: Double?,
    val source: String = ResultFigures.NSE,
    val lender: Boolean = false,
    /** The filing the figures were read from. */
    val url: String? = null,
)

/** One figure beside itself a year before; [growthPct] is null where a percentage would mislead, and [note] says why. */
data class ResultLine(val label: String, val now: Double?, val then: Double?, val growthPct: Double?, val note: String? = null)

/** What the reader assumed, in per cent, beside what this one quarter shows; [actual] is null when not known. */
data class ForecastCheck(val label: String, val actual: Double?, val yours: Double, val text: String)

data class ResultsDay(val now: QuarterFigures, val yearAgo: QuarterFigures?, val lines: List<ResultLine>, val vsForecast: List<ForecastCheck>)

/** A quarter's figures from the results XBRL filed with the exchange, and how they compare. */
object ResultFigures {
    const val NSE = "NSE"
    private const val CRORE = 1e7
    private const val SALES = "Sales"
    private const val REVENUE = "Revenue"
    private const val OPERATING = "Operating profit"
    private const val NET = "Net profit"
    private const val EPS = "EPS"
    private const val SALES_AT = 0
    private const val NET_AT = 2

    private val LENDER_FORMS = listOf("IntegratedFinance_NBFC", "IntegratedFinance_Banking")

    /** Lines only a lender's profit and loss has, in case the form is not named. */
    private val LENDER_LINES = listOf("InterestEarned", "InterestIncome", "FeesAndCommissionIncome", "ImpairmentOnFinancialInstruments")

    /** Null when the file is not the quarter [filing] says it is: unreadable, or covering other than three months. */
    fun parse(xml: ByteArray, filing: ResultFiling): QuarterFigures? = runCatching {
        if (Segments.months(xml) != 3) return null
        // "OneD" is the quarter alone, without any breakdown; "FourD" is the year so far.
        val values = HashMap<String, String>()
        var end: LocalDate? = null
        var lenderForm = false
        val handler = object : DefaultHandler() {
            var context: String? = null
            var inQuarter = false
            val text = StringBuilder()

            override fun startElement(uri: String?, local: String?, q: String, attributes: Attributes) {
                // The root names the form the filing was made on.
                for (i in 0 until attributes.length) if (LENDER_FORMS.any { it in attributes.getValue(i) }) lenderForm = true
                if (q.substringAfter(':') == "context") inQuarter = attributes.getValue("id") == "OneD"
                context = attributes.getValue("contextRef")
                text.setLength(0)
            }

            override fun characters(ch: CharArray, start: Int, length: Int) { text.append(ch, start, length) }

            override fun endElement(uri: String?, local: String?, q: String) {
                val name = q.substringAfter(':')
                if (inQuarter && name == "endDate") end = runCatching { LocalDate.parse(text.trim()) }.getOrNull()
                if (name == "context") inQuarter = false
                if (context == "OneD") values[name] = text.trim().toString()
                context = null
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(xml), handler)
        if (end != filing.quarter) return null

        fun number(tag: String) = values[tag]?.toDoubleOrNull()
        fun crore(tag: String) = number(tag)?.let { it / CRORE }

        val lender = lenderForm || LENDER_LINES.any { (number(it) ?: 0.0) != 0.0 }
        val revenue = crore("RevenueFromOperations")
        val expenses = crore("Expenses")
        val finance = crore("FinanceCosts")
        val depreciation = crore("DepreciationDepletionAndAmortisationExpense")
        val operating = if (lender || revenue == null || expenses == null || finance == null || depreciation == null) null
        else revenue - (expenses - finance - depreciation)

        // Ind AS companies and banks name their profit lines differently.
        val total = crore("ProfitLossForPeriod") ?: crore("ProfitLossForThePeriod")
        val owners = crore("ProfitOrLossAttributableToOwnersOfParent")
            ?: crore("ProfitLossAfterTaxesMinorityInterestAndShareOfProfitLossOfAssociates")
        // Filers leave a zero in the owners' line where they have not split the profit.
        val net = if (filing.consolidated && owners != null && (owners != 0.0 || total == null || total == 0.0)) owners else total

        val perShare = listOf(
            "BasicEarningsLossPerShareFromContinuingAndDiscontinuedOperations",
            "BasicEarningsLossPerShareFromContinuingOperations",
            "BasicEarningsPerShareAfterExtraordinaryItems",
            "BasicEarningsPerShareBeforeExtraordinaryItems",
        ).mapNotNull(::number)
        // The same for earnings a share: nothing a share beside a profit is a blank.
        val eps = perShare.firstOrNull { it != 0.0 } ?: perShare.firstOrNull()?.takeIf { net == 0.0 }

        val sales = revenue ?: crore("InterestEarned")
        if (sales == null && net == null) return null
        QuarterFigures(filing.symbol, filing.quarter, filing.consolidated, filing.filedAt, sales, operating, net, eps, lender = lender, url = filing.url)
    }.getOrNull()

    /**
     * [now] beside [yearAgo], which is left out unless it is the same quarter a year before on the same basis.
     * A split or bonus in [events] between the two filings restates the older earnings a share, unless they come
     * from elsewhere than the filing, already restated.
     */
    fun compare(now: QuarterFigures, yearAgo: QuarterFigures?, forecast: Forecast? = null, events: List<PriceEvent> = emptyList()): ResultsDay {
        val then = yearAgo?.takeIf {
            it.symbol == now.symbol && it.consolidated == now.consolidated &&
                it.quarterEnd.year == now.quarterEnd.year - 1 && it.quarterEnd.month == now.quarterEnd.month
        }
        val factor = if (then == null || then.source != NSE) 1.0 else events
            .filter { it.symbol == now.symbol && it.exDate > then.filedAt.toLocalDate() && it.exDate <= now.filedAt.toLocalDate() }
            .mapNotNull { it.factor }
            .fold(1.0) { all, f -> all * f }
        val lines = listOf(
            line(if (now.lender) REVENUE else SALES, now.sales, then?.sales),
            line(OPERATING, now.operatingProfit, then?.operatingProfit),
            line(NET, now.netProfit, then?.netProfit),
            line(EPS, now.eps, then?.eps?.times(factor)).let {
                if (factor == 1.0 || it.then == null) it
                else it.copy(note = listOfNotNull(it.note, "year ago adjusted for a split or bonus").joinToString(", "))
            },
        )
        val day = ResultsDay(now, then, lines, emptyList())
        return if (forecast == null) day else day.copy(vsForecast = vsForecast(day, forecast))
    }

    private fun line(label: String, now: Double?, then: Double?): ResultLine {
        val note = when {
            now == null || then == null -> null
            then < 0 && now > 0 -> "from a loss"
            then < 0 && now < 0 -> if (now == then) "the same loss" else if (now > then) "a smaller loss" else "a bigger loss"
            then < 0 -> "after a loss"
            now < 0 -> if (then > 0) "to a loss" else "a loss, from nothing"
            then == 0.0 -> "from nothing"
            else -> null
        }
        return ResultLine(label, now, then, if (note == null) ResultReadings.growth(now, then) else null, note)
    }

    /**
     * Only what the reader typed. Earnings a share is left out, since the forecast's is years ahead. Growth is
     * profit growth for a lender, which has no margin.
     */
    fun vsForecast(day: ResultsDay, forecast: Forecast): List<ForecastCheck> = buildList {
        val growth = forecast.growth
        if (growth.yours && growth.value != null) {
            val line = day.lines[if (forecast.lender) NET_AT else SALES_AT]
            val name = if (forecast.lender) "Profit growth" else "Sales growth"
            add(check(name, line.growthPct, growth.value, "this quarter on a year ago", "a year", line.note))
        }
        val margin = forecast.margin
        if (margin != null && margin.yours && margin.value != null) {
            val sales = day.now.sales
            val profit = day.now.netProfit
            val actual = if (sales == null || sales <= 0 || profit == null) null else profit / sales * 100
            add(check("Net margin", actual, margin.value, "this quarter", null))
        }
    }

    /** [note] says why there is no percentage, when the figures themselves are known. */
    private fun check(label: String, actual: Double?, yours: Double, period: String, per: String?, note: String? = null): ForecastCheck {
        val shown = actual?.let { "${percent(it)} $period" }
            ?: "${note?.replaceFirstChar(Char::uppercase) ?: "Not known"} $period"
        val typed = percent(yours) + per?.let { " $it" }.orEmpty()
        return ForecastCheck(label, actual, yours, "$shown; you assumed $typed. One quarter is a single point against several years.")
    }

    /** "ITC Q2: sales +8%, net profit +3% on a year ago". The quarter is of the April to March year. */
    fun notificationLine(day: ResultsDay): String {
        val quarter = (day.now.quarterEnd.monthValue + 8) % 12 / 3 + 1
        val parts = listOf(day.lines[SALES_AT], day.lines[NET_AT]).mapNotNull { line ->
            val name = line.label.lowercase(Locale.ROOT)
            when {
                line.growthPct != null -> "$name ${signed(line.growthPct)}"
                line.then != null && line.note != null -> "$name ${line.note}"
                else -> null
            }
        }
        val said = if (parts.isEmpty()) "results filed" else parts.joinToString(", ") + " on a year ago"
        return "${day.now.symbol} Q$quarter: $said"
    }

    private fun signed(value: Double) = value.roundToInt().let { if (it > 0) "+$it%" else "$it%" }

    private fun percent(value: Double) =
        (if (abs(value - value.roundToInt()) < 0.05) value.roundToInt().toString() else "%.1f".format(Locale.US, value)) + "%"

    fun encode(q: QuarterFigures): String = JSONObject().put("s", q.symbol).put("q", q.quarterEnd.toString()).put("c", q.consolidated)
        .put("at", q.filedAt.toString()).putOpt("sales", q.sales).putOpt("op", q.operatingProfit).putOpt("net", q.netProfit)
        .putOpt("eps", q.eps).put("src", q.source).put("l", q.lender).putOpt("url", q.url).toString()

    /** Null for a line cut short when the app was closed while writing it. */
    fun decode(line: String): QuarterFigures? = runCatching {
        val o = JSONObject(line)
        fun number(k: String) = if (o.has(k)) o.getDouble(k) else null
        QuarterFigures(
            o.getString("s"), LocalDate.parse(o.getString("q")), o.getBoolean("c"), LocalDateTime.parse(o.getString("at")),
            number("sales"), number("op"), number("net"), number("eps"), o.getString("src"), o.getBoolean("l"), if (o.has("url")) o.getString("url") else null,
        )
    }.getOrNull()
}

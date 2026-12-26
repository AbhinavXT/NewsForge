package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.research.Fundamentals
import java.time.YearMonth
import kotlin.math.pow

/**
 * A line of a company's accounts that a scan can name. [rows] are the page's labels for it,
 * the first one present being read; a bank's page says "Revenue" and "Borrowing".
 */
enum class CompanyLine(val word: String, val unit: Unit, vararg val rows: String) {
    SALES("sales", Unit.AMOUNT, "Sales", "Revenue"),
    // A lender's "Financing Profit" is after interest, so it is not passed off as operating profit.
    OPERATING_PROFIT("opprofit", Unit.AMOUNT, "Operating Profit"),
    OTHER_INCOME("otherincome", Unit.AMOUNT, "Other Income"),
    INTEREST("interest", Unit.AMOUNT, "Interest"),
    DEPRECIATION("depreciation", Unit.AMOUNT, "Depreciation"),
    PBT("pbt", Unit.AMOUNT, "Profit before tax"),
    PROFIT("profit", Unit.AMOUNT, "Net Profit"),
    EPS("eps", Unit.AMOUNT, "EPS in Rs"),
    DEBT("debt", Unit.AMOUNT, "Borrowings", "Borrowing"),
    /** Two rows added together. */
    NET_WORTH("networth", Unit.AMOUNT, "Equity Capital", "Reserves"),
    ASSETS("assets", Unit.AMOUNT, "Total Assets"),
    FIXED_ASSETS("fixedassets", Unit.AMOUNT, "Fixed Assets"),
    CWIP("cwip", Unit.AMOUNT, "CWIP"),
    INVESTMENTS("investments", Unit.AMOUNT, "Investments"),
    WORKING_DAYS("workingdays", Unit.DAYS, "Working Capital Days"),
    ROCE("roce", Unit.PERCENT, "ROCE %"),
    /** Only as the page's own 3, 5 and 10 year averages. */
    ROE("roe", Unit.PERCENT),
    OPM("opm", Unit.PERCENT, "OPM %"),
    OCF("ocf", Unit.AMOUNT, "Cash from Operating Activity"),
    FCF("fcf", Unit.AMOUNT, "Free Cash Flow"),
    PAYOUT("payout", Unit.PERCENT, "Dividend Payout %"),
    DEBTOR_DAYS("debtordays", Unit.DAYS, "Debtor Days"),
    CASH_CYCLE("cashcycle", Unit.DAYS, "Cash Conversion Cycle"),
    PROMOTER("promoter", Unit.PERCENT, "Promoters"),
    FII("fii", Unit.PERCENT, "FIIs"),
    DII("dii", Unit.PERCENT, "DIIs"),
    ;

    enum class Unit { AMOUNT, PERCENT, DAYS }

    /** False for a use that makes no sense, whatever the page holds. */
    fun allows(quarterly: Boolean, function: LineFunction, n: Int = 0): Boolean = when {
        this == ROE -> !quarterly && function == LineFunction.AVERAGE && n in PAGE_AVERAGES
        quarterly && !hasQuarters -> false
        !quarterly && isHolding -> false
        else -> when (function) {
            LineFunction.VALUE -> true
            LineFunction.AGO -> n >= 0
            LineFunction.GROWTH -> n >= 1 && unit == Unit.AMOUNT
            LineFunction.AVERAGE, LineFunction.MEDIAN -> n >= 1
        }
    }

    val isHolding: Boolean get() = this == PROMOTER || this == FII || this == DII

    /** Whether the quarterly results or holdings carry this line. */
    val hasQuarters: Boolean
        get() = isHolding || this in setOf(SALES, OPERATING_PROFIT, OTHER_INCOME, INTEREST, DEPRECIATION, PBT, PROFIT, EPS, OPM)

    companion object {
        fun of(word: String): CompanyLine? = entries.firstOrNull { it.word == word }

        private val PAGE_AVERAGES = setOf(3, 5, 10)
    }
}

enum class LineFunction { VALUE, AGO, GROWTH, AVERAGE, MEDIAN }

/**
 * One line of one company, by full years or by quarters. Counts are in those steps, back from
 * the newest column of the page. Every answer is null when unknown; [allows] tells a use that
 * makes no sense (growth of a percentage) from a figure the page does not have.
 */
class CompanyFigures internal constructor(
    val line: CompanyLine,
    val quarterly: Boolean,
    /** Month of the table's newest year or quarter column, which counts are taken back from; its figure may still be unknown. */
    val newest: YearMonth?,
    private val back: (Int) -> Double?,
    private val pageAverage: (Int) -> Double?,
) {
    fun allows(function: LineFunction, n: Int = 0): Boolean = line.allows(quarterly, function, n)

    fun value(): Double? = if (allows(LineFunction.VALUE)) back(0) else null

    fun ago(n: Int): Double? = if (allows(LineFunction.AGO, n)) back(n) else null

    /** Per cent: compounded yearly over years, the plain change over quarters. */
    fun growth(n: Int): Double? {
        if (!allows(LineFunction.GROWTH, n)) return null
        val all = window(n + 1L) ?: return null
        val now = all.first()
        val then = all.last()
        if (now <= 0 || then <= 0) return null
        val ratio = now / then
        return ((if (quarterly) ratio else ratio.pow(1.0 / n)) - 1) * 100
    }

    fun average(n: Int): Double? = when {
        !allows(LineFunction.AVERAGE, n) -> null
        line == CompanyLine.ROE -> pageAverage(n)
        else -> window(n.toLong())?.average()
    }

    fun median(n: Int): Double? {
        if (!allows(LineFunction.MEDIAN, n)) return null
        val sorted = window(n.toLong())?.sorted() ?: return null
        return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    }

    /** The newest [size] steps, newest first; null if any one of them is missing. */
    private fun window(size: Long): List<Double>? {
        val out = ArrayList<Double>()
        for (i in 0 until size) out += back(i.toInt()) ?: return null
        return out
    }
}

/** Multi-year and quarterly company figures from the page [Fundamentals] was read from. */
object CompanyLines {

    // The profit and loss columns say which years exist: the balance sheet also has a half year.
    fun yearly(f: Fundamentals, line: CompanyLine): CompanyFigures =
        figures(f.statements, line, false, f.yearColumns) { n -> f.roeHistory["$n Years"] }

    fun quarterly(f: Fundamentals, line: CompanyLine): CompanyFigures =
        if (line.isHolding) {
            figures(f.quarterlyHoldings, line, true, f.holdingColumns) { null }
        } else {
            figures(f.quarterlyLines, line, true, f.quarterColumns) { null }
        }

    /** The line's figure n years or quarters before the newest column, matched by month and year. */
    private fun figures(
        table: Map<String, Map<String, Double>>,
        line: CompanyLine,
        quarterly: Boolean,
        columns: List<String>,
        pageAverage: (Int) -> Double?,
    ): CompanyFigures {
        // A marked column ("Mar 2024 15m") still counts as the newest, but is never read as a whole period.
        val dated = columns.mapNotNull { label -> leadingMonth(label)?.let { it to label } }
        val newest = dated.maxOfOrNull { it.first }
        val marked = dated.any { it.first == newest && month(it.second) == null }
        // Half-yearly results are six months each, not quarters: a column counts only when it follows
        // the one before by three months. The oldest has none before it, so the next one tells.
        val months = dated.map { it.first }.toSet()
        fun isQuarter(at: YearMonth) = at.minusMonths(3) in months || (at == months.min() && at.plusMonths(3) in months)
        val rows = if (line == CompanyLine.NET_WORTH) {
            line.rows.map { table[it].orEmpty() }
        } else {
            listOf(line.rows.firstNotNullOfOrNull { table[it] }.orEmpty())
        }
        // A bank's quarterly depreciation is printed as 0 in every column while the year's is not.
        val unfilled = quarterly && line == CompanyLine.DEPRECIATION && rows.single().values.all { it == 0.0 }
        val parts = rows.map { row -> row.mapNotNull { (label, v) -> month(label)?.let { it to v } }.toMap() }
        val step = if (quarterly) 3 else 12
        return CompanyFigures(line, quarterly, newest, back@{ n ->
            if (newest == null || unfilled || n !in 0..MAX_BACK || (n == 0 && marked)) return@back null
            val at = newest.minusMonths(n.toLong() * step)
            if (quarterly && !line.isHolding && !isQuarter(at)) return@back null
            var sum = 0.0
            for (part in parts) sum += part[at] ?: return@back null
            sum
        }, pageAverage)
    }

    /** "Mar 2026" → March 2026; "TTM" and anything with more to it → null. */
    private fun month(label: String): YearMonth? = LABEL.matchEntire(label.trim())?.let(::yearMonth)

    /** The month a heading starts with, whatever follows: "Mar 202615m" is still March 2026. */
    private fun leadingMonth(label: String): YearMonth? = LABEL.matchAt(label.trim(), 0)?.let(::yearMonth)

    private fun yearMonth(match: MatchResult): YearMonth? {
        val (name, year) = match.destructured
        val month = MONTHS.indexOf(name) + 1
        return if (month > 0) YearMonth.of(year.toInt(), month) else null
    }

    private val LABEL = Regex("([A-Za-z]{3})[\\s\u00a0]+(\\d{4})")
    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private const val MAX_BACK = 100
}

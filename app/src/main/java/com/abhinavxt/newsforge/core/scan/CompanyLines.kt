package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.research.Fundamentals
import java.time.YearMonth
import kotlin.math.pow

/**
 * A line of a company's accounts that a scan can name. [rows] are the page's labels for it,
 * the first one present being read; a bank's page says "Revenue" and "Borrowing".
 */
enum class CompanyLine(val word: String, val label: String, val group: ValueGroup, val unit: ScanUnit, val help: String, vararg val rows: String) {
    SALES("sales", "Sales", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Sales, or a bank's revenue", "Sales", "Revenue"),
    // A lender's "Financing Profit" is after interest, so it is not passed off as operating profit.
    OPERATING_PROFIT("opprofit", "Operating profit", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Operating profit; none for banks", "Operating Profit"),
    OTHER_INCOME("otherincome", "Other income", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Other income", "Other Income"),
    INTEREST("interest", "Interest paid", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Interest paid", "Interest"),
    DEPRECIATION("depreciation", "Depreciation", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Depreciation", "Depreciation"),
    PBT("pbt", "Profit before tax", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Profit before tax", "Profit before tax"),
    PROFIT("profit", "Net profit", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Net profit", "Net Profit"),
    EPS("eps", "Earnings per share", ValueGroup.ACCOUNTS, ScanUnit.RUPEES, "Earnings a share, ₹", "EPS in Rs"),
    DEBT("debt", "Debt", ValueGroup.CASH, ScanUnit.CRORE, "Borrowings", "Borrowings", "Borrowing"),
    /** Two rows added together. */
    NET_WORTH("networth", "Net worth", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Share capital and reserves", "Equity Capital", "Reserves"),
    ASSETS("assets", "Total assets", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Total assets", "Total Assets"),
    FIXED_ASSETS("fixedassets", "Fixed assets", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Fixed assets", "Fixed Assets"),
    CWIP("cwip", "Capital work in progress", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Capital work in progress", "CWIP"),
    INVESTMENTS("investments", "Investments", ValueGroup.ACCOUNTS, ScanUnit.CRORE, "Investments", "Investments"),
    WORKING_DAYS("workingdays", "Working capital days", ValueGroup.CASH, ScanUnit.DAYS, "Working capital days", "Working Capital Days"),
    ROCE("roce", "ROCE", ValueGroup.GROWTH, ScanUnit.PERCENT, "Return on capital employed, %", "ROCE %"),
    /** Only as the page's own 3, 5 and 10 year averages. */
    ROE("roe", "ROE", ValueGroup.GROWTH, ScanUnit.PERCENT, "Return on equity, %"),
    OPM("opm", "Operating margin", ValueGroup.GROWTH, ScanUnit.PERCENT, "Operating margin, %", "OPM %"),
    OCF("ocf", "Cash from operations", ValueGroup.CASH, ScanUnit.CRORE, "Cash from operations, ₹ crore", "Cash from Operating Activity"),
    FCF("fcf", "Free cash flow", ValueGroup.CASH, ScanUnit.CRORE, "Free cash flow, ₹ crore", "Free Cash Flow"),
    PAYOUT("payout", "Dividend payout", ValueGroup.CASH, ScanUnit.PERCENT, "Share of profit paid as dividends, %", "Dividend Payout %"),
    DEBTOR_DAYS("debtordays", "Debtor days", ValueGroup.CASH, ScanUnit.DAYS, "Days customers take to pay", "Debtor Days"),
    CASH_CYCLE("cashcycle", "Cash cycle", ValueGroup.CASH, ScanUnit.DAYS, "Days from paying suppliers to being paid", "Cash Conversion Cycle"),
    PROMOTER("promoter", "Promoter holding", ValueGroup.HOLDING, ScanUnit.PERCENT, "Promoters' holding, %", "Promoters"),
    FII("fii", "FII holding", ValueGroup.HOLDING, ScanUnit.PERCENT, "Foreign institutions' holding, %", "FIIs"),
    DII("dii", "DII holding", ValueGroup.HOLDING, ScanUnit.PERCENT, "Indian institutions' holding, %", "DIIs"),
    ;

    /** Money, which alone can be said to grow. */
    val isAmount: Boolean get() = unit == ScanUnit.CRORE || unit == ScanUnit.RUPEES

    /** False for a use that makes no sense, whatever the page holds. */
    fun allows(quarterly: Boolean, function: LineFunction, n: Int = 0): Boolean = when {
        this == ROE -> !quarterly && function == LineFunction.AVERAGE && n in PAGE_AVERAGES
        quarterly && !hasQuarters -> false
        !quarterly && isHolding -> false
        else -> when (function) {
            LineFunction.VALUE -> true
            LineFunction.AGO -> n >= 0
            LineFunction.GROWTH -> n >= 1 && isAmount
            LineFunction.CHANGE -> n >= 1 && unit == ScanUnit.PERCENT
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

enum class LineFunction { VALUE, AGO, GROWTH, AVERAGE, MEDIAN, CHANGE }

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

    /** Points between the newest figure and the one n steps before. */
    fun change(n: Int): Double? {
        if (!allows(LineFunction.CHANGE, n)) return null
        return back(0)?.let { now -> back(n)?.let { now - it } }
    }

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
    internal fun month(label: String): YearMonth? = LABEL.matchEntire(label.trim())?.let(::yearMonth)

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

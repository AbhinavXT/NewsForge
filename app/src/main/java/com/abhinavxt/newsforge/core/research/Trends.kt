package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.scan.CompanyLine
import com.abhinavxt.newsforge.core.scan.CompanyLines
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/** One year, or for bad loans one quarter, of one line. A null value is not known. */
data class TrendPoint(val period: YearMonth, val value: Double?)

/** One line over the years, oldest first; [points] keeps a slot for every period the page has a column for. */
data class TrendLine(
    val name: String,
    val percent: Boolean,
    val points: List<TrendPoint>,
    /** Compounded, per cent a year; only for amounts with a positive start and end. */
    val growth: Double? = null,
    val note: String? = null,
    val quarterly: Boolean = false,
    val decimals: Int = 0,
) {
    val first: TrendPoint? get() = points.firstOrNull { it.value != null }
    val last: TrendPoint? get() = points.lastOrNull { it.value != null }

    fun format(value: Double?): String = when {
        value == null -> "not known"
        percent -> "%.${decimals}f%%".format(Locale.US, value)
        else -> "%,.0f crore".format(Locale.US, value)
    }
}

/** A company over the years: what is worth a look, and the lines behind it. Facts and figures, no advice. */
data class Trends(
    /** Full years with a known profit. */
    val years: Int,
    val warnings: List<String>,
    val checksMade: Int,
    /** Checks that lacked a figure, or a profit to measure from. */
    val checksNotMade: Int,
    val lines: List<TrendLine>,
) {
    /** Said when there are too few years for the yearly checks. A moved year end or a missing year also leaves too few. */
    val shortHistory: String?
        get() = if (years >= MIN_YEARS) null else
            "Only $years ${if (years == 1) "year" else "years"} of accounts ending in the same month are known; the yearly checks need $MIN_YEARS."

    companion object {
        const val MIN_YEARS = 5

        /** A check that found nothing; a warning is its sentence, and null is a check that could not be made. */
        private const val CLEAR = ""

        fun of(f: Fundamentals): Trends {
            val lender = "Financing Profit" in f.statements
            val years = Years(f)
            val enough = years.known >= MIN_YEARS
            fun yearly(check: () -> String?): String? = if (enough) check() else null

            val results = buildList {
                if (!lender) {
                    add(yearly { years.profitUpCashNot() })
                    add(yearly { years.profitNotCash() })
                    add(yearly { years.debtFaster(f) })
                    add(yearly { years.marginSlipping() })
                    add(yearly { years.payingLater() })
                }
                add(yearly { years.moreShares() })
                if (!lender) add(yearly { years.dividendsAboveCash() })
                add(promoterHoldingFall(f))
            }
            return Trends(
                years = years.known,
                warnings = results.filterNotNull().filter { it != CLEAR },
                checksMade = results.count { it != null },
                checksNotMade = results.count { it == null },
                lines = lines(f, years, lender),
            )
        }

        private fun lines(f: Fundamentals, years: Years, lender: Boolean): List<TrendLine> {
            fun amount(name: String, line: CompanyLine) = TrendLine(name, false, years.points(line)).let { it.copy(growth = growth(it)) }

            /** For a line that can be negative: from first to last says little if a year between was not above zero. */
            fun signed(name: String, line: CompanyLine, why: String = "a year at zero or below in between") = amount(name, line).let {
                if (it.points.any { p -> p.value != null && p.value <= 0 }) it.copy(growth = null, note = "Not given: $why") else it
            }
            val profit = signed("Profit", CompanyLine.PROFIT, "losses in between")
            if (lender) {
                // ROE and bad loans are not lines a scan can name, so they are read by their labels.
                val roe = TrendLine("Return on equity (ROE)", true, years.periods.map { TrendPoint(it, byMonth(f, f.statements["ROE %"])[it]) })
                fun badLoans(name: String, row: String): TrendLine {
                    val values = byMonth(f, f.quarterlyLines[row])
                    val quarters = f.quarterColumns.mapNotNull(CompanyLines::month).sorted()
                    val line = TrendLine(name, true, quarters.map { TrendPoint(it, values[it]) }, quarterly = true, decimals = 2)
                    val known = line.last?.period ?: return line
                    if (ChronoUnit.MONTHS.between(known, quarters.last()) <= 15) return line
                    return line.copy(note = "Last known ${known.format(MONTH)}.")
                }
                return listOf(signed("Revenue", CompanyLine.SALES), profit, roe, badLoans("Gross bad loans", "Gross NPA %"), badLoans("Net bad loans", "Net NPA %"))
            }
            val debt = amount("Borrowings", CompanyLine.DEBT).let {
                if (crossesLeaseChange(it.first?.period, it.last?.period)) {
                    it.copy(growth = null, note = "No yearly growth is given: a change in lease accounting in the year to Mar 2020 may account for part of the change.")
                } else {
                    it
                }
            }
            return listOf(
                signed("Sales", CompanyLine.SALES),
                profit,
                TrendLine("Operating margin", true, years.points(CompanyLine.OPM)),
                signed("Cash from operations", CompanyLine.OCF),
                debt,
                TrendLine("Return on capital (ROCE)", true, years.points(CompanyLine.ROCE)),
            )
        }

        fun byMonth(f: Fundamentals, row: Map<String, Double>?): Map<YearMonth, Double> =
            row.orEmpty().mapNotNull { (label, v) -> CompanyLines.month(label)?.let { it to v } }.toMap()

        private fun growth(line: TrendLine): Double? {
            val first = line.first ?: return null
            val last = line.last ?: return null
            val years = ChronoUnit.MONTHS.between(first.period, last.period) / 12.0
            return cagr(first.value!!, last.value!!, years)
        }

        private fun cagr(then: Double, now: Double, years: Double): Double? =
            if (then > 0 && now > 0 && years > 0) ((now / then).pow(1 / years) - 1) * 100 else null

        private fun crossesLeaseChange(from: YearMonth?, to: YearMonth?): Boolean =
            from != null && to != null && from <= YearMonth.of(2019, 3) && to >= YearMonth.of(2020, 3)

        private fun promoterHoldingFall(f: Fundamentals): String? {
            val holding = CompanyLines.quarterly(f, CompanyLine.PROMOTER)
            val newest = holding.newest ?: return null
            val now = holding.value() ?: return null
            // Twelve quarters on the page: the newest and the one eleven before it.
            val then = holding.ago(11) ?: return null
            if (then - now < 3 - EPSILON) return CLEAR
            return ("Promoters' holding fell from %.2f%% to %.2f%% (%s to %s). " +
                "New shares issued to others can cause this as well as selling.").format(
                Locale.US, then, now, newest.minusMonths(33).format(MONTH), newest.format(MONTH),
            )
        }

        private const val EPSILON = 1e-9
        private val MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    }

    /**
     * The full years of the accounts, each figure read by its own month and year, so a missing year stays a gap.
     * A column marked as other than twelve months ("Mar 2026 15m") is not a year and is left out.
     */
    private class Years(private val f: Fundamentals) {
        private val columns = f.yearColumns.mapNotNull(CompanyLines::month)
        private val newest = columns.maxOrNull()

        // shortcut: a company that moved its year end shows the years before the move as not known.
        val periods: List<YearMonth> = newest?.let { end ->
            (ChronoUnit.YEARS.between(columns.min(), end) downTo 0).map { end.minusYears(it) }
        }.orEmpty()

        val known: Int = points(CompanyLine.PROFIT).count { it.value != null }

        fun points(line: CompanyLine): List<TrendPoint> {
            val values = values(line)
            return periods.map { TrendPoint(it, values[it]) }
        }

        /** Net worth is two rows added; any other line is the first of its labels the page has. */
        private fun values(line: CompanyLine): Map<YearMonth, Double> {
            if (line != CompanyLine.NET_WORTH) return byMonth(f, line.rows.firstNotNullOfOrNull { f.statements[it] })
            val (capital, reserves) = line.rows.map { byMonth(f, f.statements[it]) }
            return capital.mapNotNull { (month, v) -> reserves[month]?.let { month to v + it } }.toMap()
        }

        /** [size] years ending [back] years before the newest, oldest first; null if one is not known. */
        private fun window(line: CompanyLine, size: Int, back: Int = 0): List<Double>? {
            val values = values(line)
            val end = newest ?: return null
            return (back + size - 1 downTo back).map { values[end.minusYears(it.toLong())] ?: return null }
        }

        private fun year(back: Int): Int = newest!!.year - back

        fun profitUpCashNot(): String? {
            val profit = window(CompanyLine.PROFIT, 3)?.sum() ?: return null
            val profitThen = window(CompanyLine.PROFIT, 3, 3)?.sum() ?: return null
            val cash = window(CompanyLine.OCF, 3)?.sum() ?: return null
            val cashThen = window(CompanyLine.OCF, 3, 3)?.sum() ?: return null
            if (profit <= 0) return CLEAR
            if (profit <= profitThen) return CLEAR
            if (cash >= cashThen || cashThen - cash < abs(cashThen) * 0.1 - EPSILON) return CLEAR
            val before = if (profitThen < 0) "a loss of ${crore(-profitThen)}" else crore(profitThen)
            return "Profit over ${year(2)} to ${year(0)} added up to ${crore(profit)}, up from $before in ${year(5)} to ${year(3)}, " +
                "while cash from operations fell from ${crore(cashThen)} to ${crore(cash)}."
        }

        fun profitNotCash(): String? {
            val profit = window(CompanyLine.PROFIT, 5)?.sum() ?: return null
            val cash = window(CompanyLine.OCF, 5)?.sum() ?: return null
            if (profit <= 0) return null
            if (cash >= profit * 0.6 - EPSILON) return CLEAR
            return "From ${year(4)} to ${year(0)}, profit added up to ${crore(profit)} but cash from operations to only ${crore(cash)}, under 60% of it."
        }

        fun debtFaster(f: Fundamentals): String? {
            val debt = window(CompanyLine.DEBT, 1)?.single() ?: return null
            val debtThen = window(CompanyLine.DEBT, 1, 3)?.single() ?: return null
            val profit = window(CompanyLine.PROFIT, 1)?.single() ?: return null
            val profitThen = window(CompanyLine.PROFIT, 1, 3)?.single() ?: return null
            val own = window(CompanyLine.NET_WORTH, 1)?.single() ?: return null
            if (crossesLeaseChange(newest!!.minusYears(3), newest)) return null
            val profitKeptUp = if (profitThen > 0) debtThen > 0 && profit / profitThen >= debt / debtThen else profit > 0
            if (debt <= debtThen * 1.5 || profitKeptUp || debt <= own * 0.5) return CLEAR
            val against = if (own > 0) "%.1f times shareholders' money".format(Locale.US, debt / own) else "more than shareholders' money, which is zero or less"
            return "Borrowings rose from ${amount(debtThen)} to ${crore(debt)} while profit went from ${amount(profitThen)} to ${crore(profit)} " +
                "(${year(3)} to ${year(0)}). Borrowings are now $against."
        }

        fun marginSlipping(): String? {
            val late = window(CompanyLine.OPM, 2)?.average() ?: return null
            val early = window(CompanyLine.OPM, 3, 2)?.average() ?: return null
            if (early - late < 3 - EPSILON) return CLEAR
            return "Operating margin averaged %.1f%% over %d to %d, down from %.1f%% over %d to %d."
                .format(Locale.US, late, year(1), year(0), early, year(4), year(2))
        }

        fun payingLater(): String? {
            val now = window(CompanyLine.DEBTOR_DAYS, 1)?.single() ?: return null
            val then = window(CompanyLine.DEBTOR_DAYS, 1, 3)?.single() ?: return null
            if (now - then < 15 || now < then * 1.25 - EPSILON) return CLEAR
            return "Customers took %.0f days to pay in %d, up from %.0f days in %d.".format(Locale.US, now, year(0), then, year(3))
        }

        fun moreShares(): String? {
            // Five years of growth run from the figure five years back.
            fun growth(line: CompanyLine): Double? {
                val now = window(line, 1)?.single() ?: return null
                val then = window(line, 1, 5)?.single() ?: return null
                return cagr(then, now, 5.0)
            }
            val profit = growth(CompanyLine.PROFIT) ?: return null
            val eps = growth(CompanyLine.EPS) ?: return null
            if (profit - eps < 3 - EPSILON) return CLEAR
            val said = if (eps >= 0) {
                "Earnings per share grew slower than profit: %.1f%% a year against %.1f%%".format(Locale.US, eps, profit)
            } else {
                "Earnings per share fell %.1f%% a year while profit %s %.1f%%".format(Locale.US, -eps, if (profit >= 0) "grew" else "fell", abs(profit))
            }
            return "$said (${year(5)} to ${year(0)})."
        }

        fun dividendsAboveCash(): String? {
            val profit = window(CompanyLine.PROFIT, 3) ?: return null
            val payout = window(CompanyLine.PAYOUT, 3) ?: return null
            val free = window(CompanyLine.FCF, 3)?.sum() ?: return null
            // A share of a loss is not a dividend that can be worked out.
            if (profit.indices.any { profit[it] < 0 && payout[it] != 0.0 }) return null
            val paid = profit.indices.sumOf { profit[it] * payout[it] / 100 }
            if (paid <= 0 || paid <= free) return CLEAR
            return "Dividends over ${year(2)} to ${year(0)} came to about ${crore(paid)}, more than the free cash flow of ${crore(free)}."
        }

        private fun amount(v: Double): String = "%,.0f".format(Locale.US, v)
        private fun crore(v: Double): String = amount(v) + " crore"
    }
}

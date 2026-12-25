package com.abhinavxt.newsforge.core.research

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One quarter beside the same quarter a year before, growth in per cent. */
data class QuarterLine(val quarter: Quarter, val salesYoY: Double?, val profitYoY: Double?)

/** A quarter's results in one sentence; [good] is null when it cuts both ways. */
data class ResultReading(val period: String, val text: String, val good: Boolean?, val salesYoY: Double?, val profitYoY: Double?)

object ResultReadings {
    /** Growth this far apart is worth saying which grew faster. */
    private const val GAP = 5.0
    private const val FLAT = 2.0

    /** Oldest first; growth is left out where the year before made a loss or is not held. */
    fun lines(quarters: List<Quarter>): List<QuarterLine> = quarters.map { q ->
        val then = yearBefore(quarters, q)
        QuarterLine(q, growth(q.sales, then?.sales), growth(q.netProfit, then?.netProfit))
    }

    fun of(quarters: List<Quarter>): ResultReading? {
        val now = quarters.lastOrNull() ?: return null
        val then = yearBefore(quarters, now) ?: return null
        val profit = now.netProfit ?: return null
        val before = then.netProfit ?: return null
        val line = lines(quarters).last()
        val sales = line.salesYoY
        val (text, good) = when {
            profit >= 0 && before < 0 -> "Back in profit, from a loss a year ago" to true
            profit < 0 && before >= 0 -> "Made a loss, from a profit a year ago" to false
            profit < 0 -> if (profit > before) "Still losing money, but less than a year ago" to null else "Losing more money than a year ago" to false
            else -> grown(sales, line.profitYoY ?: return null)
        }
        return ResultReading(now.period, text, good, sales, line.profitYoY)
    }

    private fun grown(sales: Double?, profit: Double): Pair<String, Boolean?> = when {
        kotlin.math.abs(profit) < FLAT -> (if (sales != null && sales >= GAP) "Sales grew but profit stood still" else "Profit about the same as a year ago") to null
        profit > 0 -> when {
            sales == null -> "Profit grew" to true
            sales <= -FLAT -> "Profit grew even though sales fell" to null
            profit > sales + GAP -> "Profit grew faster than sales" to true
            sales > profit + GAP -> "Profit grew, but slower than sales" to null
            else -> "Sales and profit grew together" to true
        }
        sales == null -> "Profit fell" to false
        sales >= FLAT -> "Sales grew but profit fell" to false
        sales <= -FLAT -> "Sales and profit both fell" to false
        else -> "Profit fell on flat sales" to false
    }

    /** The quarter a company reporting on [day] is reporting: the last to have ended. */
    fun quarterReportedOn(day: LocalDate): String {
        val month = YearMonth.from(day).minusMonths(1)
        return PERIOD.format(month.minusMonths((month.monthValue % 3).toLong()))
    }

    private fun yearBefore(quarters: List<Quarter>, q: Quarter): Quarter? {
        val at = month(q.period) ?: return null
        return quarters.firstOrNull { month(it.period) == at.minusYears(1) }
    }

    internal fun growth(now: Double?, then: Double?): Double? = if (now == null || then == null || then <= 0) null else (now - then) / then * 100

    private val PERIOD: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    private fun month(period: String): YearMonth? = runCatching { YearMonth.parse(period, PERIOD) }.getOrNull()
}

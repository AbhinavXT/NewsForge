package com.abhinavxt.newsforge.core.research

import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The results columns by the months in their headings. Some companies report half-yearly, so
 * how far back a column sits says nothing about how long ago it was.
 */
object Periods {
    private val PERIOD: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

    /** "Mar 2026" → March 2026; "TTM" and anything with more to it → null. */
    fun month(label: String): YearMonth? = runCatching { YearMonth.parse(label, PERIOD) }.getOrNull()

    fun label(month: YearMonth): String = PERIOD.format(month)

    /** The column twelve months before [q]; null if there is none, or the two are not known to cover the same length. */
    fun yearBefore(quarters: List<Quarter>, q: Quarter): Quarter? {
        val at = month(q.period) ?: return null
        val then = quarters.firstOrNull { month(it.period) == at.minusYears(1) } ?: return null
        // Three months' figures against six is not growth.
        val unlike = isUnsure(quarters, q) || isUnsure(quarters, then) ||
            isHalf(quarters, q) && span(quarters, then) == 3L || isHalf(quarters, then) && span(quarters, q) == 3L
        return then.takeUnless { unlike }
    }

    /** The columns that make up exactly the twelve months to the newest one: four quarters or two half years. */
    fun trailingYear(quarters: List<Quarter>): List<Quarter>? {
        val last = quarters.lastOrNull() ?: return null
        if (quarters.size >= 3 && isHalf(quarters, last)) return quarters.takeLast(2)
        return quarters.takeLast(4).takeIf { four -> four.size == 4 && four.all { span(quarters, it) == 3L } }
    }

    /** What the newest column, or [of], is called in a sentence. */
    fun noun(quarters: List<Quarter>, of: Quarter? = quarters.lastOrNull()): String =
        when {
            of != null && isHalf(quarters, of) -> "half year"
            of != null && isUnsure(quarters, of) -> "period"
            else -> "quarter"
        }

    /** Months from the column before; the oldest has none, so the next one tells. */
    private fun span(quarters: List<Quarter>, q: Quarter): Long? {
        val i = quarters.indexOf(q)
        if (i < 0) return null
        val from = month(quarters.getOrNull(i - 1)?.period ?: q.period) ?: return null
        val to = month((if (i == 0) quarters.getOrNull(1) else q)?.period ?: return null) ?: return null
        return ChronoUnit.MONTHS.between(from, to)
    }

    /** Six months after the column before, and the step before or after it is six too. */
    private fun isHalf(quarters: List<Quarter>, q: Quarter): Boolean {
        val i = quarters.indexOf(q)
        return span(quarters, q) == 6L &&
            (i < 2 || span(quarters, quarters[i - 1]) == 6L || quarters.getOrNull(i + 1)?.let { span(quarters, it) } == 6L)
    }

    /** A lone six-month step: a turn to half years, or a quarter gone missing. */
    private fun isUnsure(quarters: List<Quarter>, q: Quarter): Boolean = span(quarters, q) == 6L && !isHalf(quarters, q)
}

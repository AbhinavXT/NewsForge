package com.abhinavxt.newsforge.core.research

import java.time.YearMonth

/** One holder group's percentage in each of the history's quarters; null where the page does not say. */
data class HoldingRow(val label: String, val values: List<Double?>)

/** How many shareholders there are against a year before, from the two quarters named. */
data class ShareholderCountChange(val from: String, val to: String, val change: Long, val percent: Double?)

/** Who has owned the company, quarter by quarter. Every list is newest first, one place per period. */
data class HoldingHistory(
    val periods: List<String>,
    val rows: List<HoldingRow>,
    val shareholders: List<Long?>,
    /** Null when the newest quarter, or the same month a year before, has no count. */
    val shareholderChange: ShareholderCountChange?,
)

/** Turns [Fundamentals.quarterlyHoldings] into rows. The groups are never added up: rounding makes totals of 99.9. */
object HoldingHistories {

    private val GROUPS = listOf(
        "Promoters" to "Promoters",
        "FIIs" to "Foreign institutions",
        "DIIs" to "Domestic institutions",
        "Government" to "Government",
        "Public" to "Public",
    )

    /** A group only some pages list; left out where a page does not. */
    private const val OTHERS = "Others"
    private const val SHAREHOLDERS = "No. of Shareholders"

    /** Null when the page has no quarter with any figure. */
    fun of(f: Fundamentals): HoldingHistory? {
        val table = f.quarterlyHoldings
        val dated: List<Pair<YearMonth, String>> = (f.holdingColumns + table.values.flatMap { it.keys })
            .distinct()
            .mapNotNull { label -> Periods.month(label)?.let { it to label } }
            // A blank column says nothing about any group.
            .filter { (_, label) -> table.values.any { label in it } }
            .sortedByDescending { it.first }
        if (dated.isEmpty()) return null
        val periods = dated.map { it.second }
        val groups = GROUPS + if (OTHERS in table) listOf(OTHERS to OTHERS) else emptyList()
        val holders = periods.map { table[SHAREHOLDERS]?.get(it)?.toLong() }
        return HoldingHistory(
            periods = periods,
            rows = groups.map { (key, label) -> HoldingRow(label, periods.map { table[key]?.get(it) }) },
            shareholders = holders,
            shareholderChange = change(dated, holders),
        )
    }

    private fun change(dated: List<Pair<YearMonth, String>>, holders: List<Long?>): ShareholderCountChange? {
        val (month, to) = dated.first()
        val now = holders.first() ?: return null
        val at = dated.indexOfFirst { it.first == month.minusYears(1) }
        val then = holders.getOrNull(at) ?: return null
        return ShareholderCountChange(dated[at].second, to, now - then, if (then > 0) (now - then) * 100.0 / then else null)
    }
}

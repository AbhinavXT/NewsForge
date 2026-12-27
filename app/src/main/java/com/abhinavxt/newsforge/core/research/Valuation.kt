package com.abhinavxt.newsforge.core.research

import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** What a share might be worth, by several textbook methods, against its price. Rates are fractions: 0.12 is 12%. */
data class Valuation(
    val price: Double,
    val models: List<Pair<String, Double>>,
    val fair: Double,
    val growth: Double,
    val required: Double,
    /** Growth in earnings a year, for ten years, that today's price needs; null when out of any sane range. */
    val impliedGrowth: Double?,
    val bear: Double?,
    val bull: Double?,
    val grid: Grid,
    /** True when [growth] is the reader's own guess. */
    val ownGrowth: Boolean = false,
    /** The record [growth] was taken from, before its limits; null for the reader's own, or when not known. */
    val record: PastGrowth? = null,
) {
    /** Where [growth] came from, in words. */
    val growthNote: String
        get() {
            fun pct(x: Double) = "%.0f%%".format(Locale.US, x * 100)
            val used = "Growth used: ${pct(growth)} a year"
            if (ownGrowth) return "$used, yours"
            val r = record ?: return "$used, assumed: its past growth is not known"
            val span = "over ${r.years} years to ${Periods.label(r.to)}"
            return if (abs(r.rate - growth) < 0.005) "$used, its record $span"
            else "$used; its record of ${pct(r.rate)} a year $span is limited to ${pct(growth)}"
        }

    /** Fair value over the price as a per cent of fair value: 30 means it trades 30% below. */
    val marginPercent: Double get() = (fair - price) / fair * 100

    val verdict: String
        get() = when {
            marginPercent >= 30 -> "Looks cheap"
            marginPercent >= 0 -> "About fair"
            marginPercent >= -25 -> "A little dear"
            else -> "Looks dear"
        }

    /** Fair value at other growth (rows) and required-return (columns) guesses. */
    data class Grid(val growths: List<Double>, val requireds: List<Double>, val fair: List<List<Double?>>)
}

/** Growth a year, as a fraction, over the [years] to the column of [to]. */
data class PastGrowth(val rate: Double, val years: Int, val to: YearMonth)

/** How sound the business is, from its own accounts. Every score says how much of it could be checked. */
data class BusinessQuality(
    /** Return on all the money in the business, after tax, %. */
    val roicPercent: Double?,
    val fScore: Int,
    val fChecked: Int,
    val altmanZ: Double?,
) {
    val zone: String? get() = altmanZ?.let { if (it > 2.99) "safe" else if (it > 1.81) "grey area" else "distress" }
}

/** Today's P/E against the company's own past, month by month in [history], oldest first. */
data class PeRange(val now: Double, val low: Double, val median: Double, val high: Double, val years: Int, val history: List<Pair<YearMonth, Double>>) {
    /** Share of the past months when it was cheaper than today, in per cent. */
    val cheaperPercent: Int get() = history.count { it.second < now } * 100 / history.size

    val read: String get() = if (now < median * 0.85) "cheap for itself" else if (now > median * 1.15) "dear for itself" else "near its usual"
}

object Valuations {

    private const val TERMINAL = 0.05
    private const val YEARS = 10
    private const val BOND = 0.072
    private const val GROWTH_CAP = 0.18

    /** Below this gap between required return and growth, a perpetual-growth formula explodes; the model is left out instead. */
    private const val MIN_SPREAD = 0.02
    private const val BOOK = "Price to book it earns"
    private const val DIVIDENDS = "Dividends"

    /** Return a buyer should ask: government bond, plus equity risk, plus more for a small company. */
    fun requiredReturn(marketCapCrore: Double?): Double = 0.069 + 0.055 + when {
        marketCapCrore == null -> 0.0
        marketCapCrore < 500 -> 0.03
        marketCapCrore < 5_000 -> 0.02
        marketCapCrore < 20_000 -> 0.01
        else -> 0.0
    }

    /** Yearly growth over the longest of 5, 4 or 3 years: from earnings a share, else profit, else sales. */
    fun pastGrowth(f: Fundamentals): PastGrowth? = listOf(f.yearly("EPS in Rs"), f.yearly("Net Profit"), f.yearly("Sales", "Revenue")).firstNotNullOfOrNull { line ->
        // By the column's month, so a missing year or a moved year end is not counted as a year.
        val v = line.mapNotNull { (label, x) -> Periods.month(label)?.let { it to x } }.toMap()
        val newest = v.keys.maxOrNull() ?: return@firstNotNullOfOrNull null
        val now = v.getValue(newest)
        listOf(5, 4, 3).firstNotNullOfOrNull { n ->
            val then = v[newest.minusYears(n.toLong())]
            if (then == null || then <= 0 || now <= 0) null else PastGrowth((now / then).pow(1.0 / n) - 1, n, newest)
        }
    }

    /** [ownGrowth] and [ownRequired] are the reader's guesses, as fractions; null uses the company's record and size. */
    fun of(f: Fundamentals, ownGrowth: Double? = null, ownRequired: Double? = null): Valuation? {
        val price = f.price?.takeIf { it > 0 } ?: return null
        val eps = f.statements["EPS in Rs"]?.values?.lastOrNull() ?: f.pe?.takeIf { it > 0 }?.let { price / it }
        val required = ownRequired ?: requiredReturn(f.marketCapCrore)
        val record = if (ownGrowth == null) pastGrowth(f) else null
        val growth = ownGrowth ?: (record?.rate ?: TERMINAL).coerceIn(0.0, GROWTH_CAP)

        fun models(g: Double, re: Double): List<Pair<String, Double>> = listOfNotNull(
            eps?.let { dcf(it, g, re) }?.let { "Discounted earnings" to it },
            if (eps != null && f.bookValue != null && eps > 0 && f.bookValue > 0) "Graham number" to sqrt(22.5 * eps * f.bookValue) else null,
            eps?.takeIf { it > 0 }?.let { "Graham with growth" to it * (8.5 + 2 * g * 100) * 4.4 / (BOND * 100) },
            if (f.bookValue != null && f.roe != null) BOOK to minOf(g, re - MIN_SPREAD).let { (f.roe / 100 - it) / (re - it) * f.bookValue } else null,
            if (f.dividendYield != null && f.dividendYield > 0) DIVIDENDS to price * f.dividendYield / 100 * (1 + g) / maxOf(re - g, MIN_SPREAD) else null,
        )

        val base = models(growth, required).filter { (name, x) -> x > 0 && (required - growth >= MIN_SPREAD || name != BOOK && name != DIVIDENDS) }
        // Every guess is judged by the same methods, or the answer jumps where one drops out.
        val used = base.map { it.first }.toSet()
        fun fair(g: Double, re: Double): Double? = median(models(g, re).filter { it.first in used }.map { maxOf(0.0, it.second) })

        val growths = listOf(-0.06, -0.03, 0.0, 0.03, 0.06).map { maxOf(0.0, growth + it) }.distinct()
        val requireds = listOf(-0.02, -0.01, 0.0, 0.01, 0.02).map { maxOf(0.08, required + it) }.distinct()
        return Valuation(
            price = price,
            models = base,
            fair = median(base.map { it.second }) ?: return null,
            growth = growth,
            required = required,
            impliedGrowth = eps?.let { impliedGrowth(it, price, required) },
            bear = fair(growth * 0.5, required + 0.02),
            bull = fair(minOf(maxOf(GROWTH_CAP, growth), growth * 1.5 + 0.02), maxOf(0.08, required - 0.01)),
            grid = Valuation.Grid(growths, requireds, growths.map { g -> requireds.map { fair(g, it) } }),
            ownGrowth = ownGrowth != null,
            record = record,
        )
    }

    /** Ten years of earnings with growth easing from [g] to the long-run rate, then for ever, in today's money. */
    internal fun dcf(eps: Double, g: Double, required: Double): Double? {
        if (eps <= 0 || required <= TERMINAL) return null
        var worth = 0.0
        var e = eps
        for (t in 1..YEARS) {
            e *= 1 + g + (TERMINAL - g) * (t - 1) / (YEARS - 1)
            worth += e / (1 + required).pow(t)
        }
        return worth + e * (1 + TERMINAL) / (required - TERMINAL) / (1 + required).pow(YEARS)
    }

    internal fun impliedGrowth(eps: Double, price: Double, required: Double): Double? {
        var low = -0.20
        var high = 0.60
        if ((dcf(eps, low, required) ?: return null) > price || dcf(eps, high, required)!! < price) return null
        repeat(50) {
            val mid = (low + high) / 2
            if (dcf(eps, mid, required)!! < price) low = mid else high = mid
        }
        return (low + high) / 2
    }

    fun quality(f: Fundamentals): BusinessQuality? {
        fun last(vararg n: String) = f.yearly(*n).values.lastOrNull()
        fun two(vararg n: String) = f.yearly(*n).values.toList().takeLast(2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
        val own = (last("Equity Capital") ?: 0.0) + (last("Reserves") ?: 0.0)
        val debt = last("Borrowings", "Borrowing") ?: 0.0
        // A lender's borrowings are its raw material, so none of these measures mean anything for it.
        if (f.statements.keys.any { it == "Financing Profit" }) return null
        val beforeInterest = last("Profit before tax")?.let { it + (last("Interest") ?: 0.0) }
        val profit = two("Net Profit")
        val cash = last("Cash from Operating Activity")
        val sales = two("Sales", "Revenue")
        val assets = two("Total Assets")
        val checks = listOfNotNull(
            profit?.let { it.second > 0 },
            cash?.let { it > 0 },
            profit?.let { it.second > it.first },
            if (cash != null && profit != null) cash > profit.second else null,
            two("Borrowings", "Borrowing")?.let { it.second <= it.first },
            if (sales != null && assets != null && assets.first > 0 && assets.second > 0) sales.second / assets.second > sales.first / assets.first else null,
            two("OPM %")?.let { it.second >= it.first },
        )
        if (checks.isEmpty()) return null
        val total = assets?.second?.takeIf { it > 0 }
        val terms = if (total == null) emptyList() else listOfNotNull(
            beforeInterest?.let { 3.3 * it / total },
            sales?.let { it.second / total },
            last("Reserves")?.let { 1.4 * it / total },
            f.marketCapCrore?.let { cap -> (total - own).takeIf { it > 0 }?.let { 0.6 * cap / it } },
        )
        return BusinessQuality(
            roicPercent = beforeInterest?.takeIf { own + debt > 0 }?.let { it * (1 - ((last("Tax %") ?: 25.0) / 100).coerceIn(0.0, 0.5)) / (own + debt) * 100 },
            fScore = checks.count { it },
            fChecked = checks.size,
            altmanZ = terms.takeIf { it.size >= 3 }?.sum(),
        )
    }

    /** @param closes a price a share near each period's end, by its label ("Mar 2025"). */
    fun peRange(f: Fundamentals, closes: Map<String, Double>): PeRange? {
        val now = f.pe?.takeIf { it > 0 } ?: return null
        val ends = f.yearly("EPS in Rs")
        val years = ends.count { (period, eps) -> eps > 0 && period in closes }
        if (years < 3) return null
        val latest = f.quarters.lastOrNull()?.let { month(it.period) }?.let { m -> f.statements["EPS in Rs"]?.get("TTM")?.let { m to it } }
        val earned = (ends.mapNotNull { (period, eps) -> month(period)?.let { it to eps } } + listOfNotNull(latest)).toMap().toSortedMap()
        val history = closes.mapNotNull { (label, close) ->
            val at = month(label) ?: return@mapNotNull null
            earnedBy(at, earned)?.takeIf { it > 0 }?.let { at to close / it }
        }.sortedBy { it.first }
        val past = history.map { it.second }.sorted()
        return PeRange(now, past.first(), median(past)!!, past.last(), years, history)
    }

    /** A year's profit per share as of [at]: on a straight line between two reported years, and unknown where either was a loss. */
    private fun earnedBy(at: YearMonth, earned: java.util.SortedMap<YearMonth, Double>): Double? {
        earned[at]?.let { return it }
        val before = earned.headMap(at).takeIf { it.isNotEmpty() }?.lastKey() ?: return null
        val from = earned.getValue(before)
        val after = earned.tailMap(at).takeIf { it.isNotEmpty() }?.firstKey() ?: return from
        val to = earned.getValue(after)
        if (from <= 0 || to <= 0) return null
        return from + (to - from) * before.until(at, ChronoUnit.MONTHS) / before.until(after, ChronoUnit.MONTHS)
    }

    private val MONTH = java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

    private fun month(label: String): YearMonth? = runCatching { YearMonth.parse(label, MONTH) }.getOrNull()

    /** The last close of each month, labelled as the accounts label theirs. */
    fun monthEnds(bars: List<com.abhinavxt.newsforge.core.quote.Candle>): Map<String, Double> {
        val label = MONTH.withZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE)
        return bars.associate { label.format(java.time.Instant.ofEpochMilli(it.openTimeMillis)) to it.close }
    }

    private fun median(v: List<Double>): Double? = v.sorted().let { if (it.isEmpty()) null else (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
}

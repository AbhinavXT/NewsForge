package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.NseSeries
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** One year or quarter of sales, in ₹ crore; [months] is set where the column is not of the usual length. */
data class SalesPoint(val period: String, val months: Int?, val sales: Double?, val marginPercent: Double?)

/** A ratio at one month end: the last session held of that month, and the year whose accounts it used. */
data class RatioPoint(val day: LocalDate, val value: Double?, val accounts: String?)

/** Month ends, oldest first; [notKnown] says why there is not one figure among them. */
data class RatioSeries(val points: List<RatioPoint>, val notKnown: String? = null)

data class ValueRatios(
    val priceToBook: RatioSeries,
    val capToSales: RatioSeries,
    /** Why the months before a date are left out; null when none are. */
    val note: String? = null,
)

/** How a company's figures and its price have gone over the years. */
object ValueHistory {

    /** How long after a year ends its accounts are taken to be out. */
    const val DAYS_TO_PUBLISH = 60L
    const val MONTHS = 60
    /** How far the latest year's shares may be from market cap over price. */
    private const val TOLERANCE = 0.03
    /** How many days before a year ends a bonus can go ex and still be allotted after it. */
    private const val ALLOTMENT_DAYS = 15L
    /** How many sessions before an ex-date are read to tell whether the long history divided them. */
    private const val SIZED_BARS = 20

    private val LONG_YEAR = Regex(""" (\d+)m$""")
    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    /** Oldest first, one for each column of the page's table; the margin is net for a lender and operating for the rest. */
    fun sales(f: Fundamentals, quarterly: Boolean): List<SalesPoint> {
        val lines = if (quarterly) f.quarterlyLines else f.statements
        val revenue = lines["Sales"] ?: lines["Revenue"]
        return (if (quarterly) f.quarterColumns else f.yearColumns).filter { month(it) != null }.map { column ->
            val sales = revenue?.get(column)
            val margin = if (f.isLender) {
                val profit = lines["Net Profit"]?.get(column)
                if (sales != null && sales > 0 && profit != null) profit / sales * 100 else null
            } else {
                lines["OPM %"]?.get(column)
            }
            SalesPoint(column.replace(LONG_YEAR, ""), LONG_YEAR.find(column)?.groupValues?.get(1)?.toInt(), sales, margin)
        }
    }

    /** Per cent of the shares traded that were taken home, over the sessions held; null when none are. */
    fun averageDelivery(days: List<DeliveryDay>): Double? = if (days.isEmpty()) null else days.sumOf { it.percent } / days.size

    /**
     * Price to book and market cap to sales at month ends over up to five years. [events] are the
     * company's since [eventsFrom]; a year that ended before then may have had a bonus not listed, so it is not used.
     */
    fun ratios(f: Fundamentals, bars: List<Candle>, events: ShareEvents?, eventsFrom: LocalDate, today: LocalDate): ValueRatios {
        fun none(why: String) = RatioSeries(emptyList(), why).let { ValueRatios(it, if (f.isLender) RatioSeries(emptyList(), LENDER) else it) }
        if (bars.isEmpty()) return none("No price history held.")
        if (events == null) return none("NSE did not give the list of bonuses, so the number of shares is not known.")
        val face = f.faceValue?.takeIf { it > 0 } ?: return none("The page gives no face value.")
        val bonuses = events.bonuses.filter { !it.first.isAfter(today) }
        val years = f.yearColumns.mapNotNull { column -> month(column)?.let { it to column } }.toMap()
        val latest = years.keys.maxOrNull() ?: return none("The page has no yearly accounts.")
        // Shares in today's terms, in crore.
        fun shares(year: YearMonth): Double? {
            val capital = figure(f, "Equity Capital", year) ?: return null
            val end = year.atEndOfMonth()
            val before = figure(f, "Equity Capital", year.minusYears(1))
            val since = bonuses.filter { (ex, factor) ->
                // One that went ex just before the year end may not be in its capital yet: it is if capital rose.
                ex.isAfter(end) || (ex.isAfter(end.minusDays(ALLOTMENT_DAYS)) && before != null && capital / before < (1 + factor) / 2)
            }.fold(1.0) { all, b -> all * b.second }
            return (capital / face * since).takeIf { it > 0 }
        }
        val cap = f.marketCapCrore
        val price = f.price
        val counted = shares(latest)
        if (cap == null || price == null || price <= 0 || counted == null || abs(counted / (cap / price) - 1) > TOLERANCE) {
            return none("The equity capital of ${years.getValue(latest)} does not give the number of shares that market cap and price do.")
        }

        // [ShareEvents.factors] holds the bonuses too, one entry each.
        val splits = bonuses.fold(events.factors) { left, bonus -> left - bonus }
        val (adjusted, cut, note) = adjust(bars.sortedBy { it.openTimeMillis }, bonuses, splits, events.demergers)
        val ends = adjusted.associateBy { YearMonth.from(day(it)) }.values.sortedBy { it.openTimeMillis }
            .filter { bar -> cut == null || !day(bar).isBefore(cut) }.takeLast(MONTHS)

        fun series(bottom: (YearMonth, String) -> Double?): RatioSeries {
            val points = ends.map { bar ->
                val day = day(bar)
                val year = years.keys.filter { !it.atEndOfMonth().plusDays(DAYS_TO_PUBLISH).isAfter(day) }.maxOrNull()
                    ?.takeIf { !it.atEndOfMonth().isBefore(eventsFrom) }
                val value = year?.let { y ->
                    val count = shares(y) ?: return@let null
                    val below = bottom(y, years.getValue(y))?.takeIf { it > 0 } ?: return@let null
                    bar.close * count / below
                }
                RatioPoint(day, value, year?.let { years.getValue(it).replace(LONG_YEAR, "") })
            }.dropWhile { it.value == null }
            return RatioSeries(points, if (points.isEmpty()) "No month has both a price and the accounts it needs." else null)
        }

        val book = series { year, _ ->
            val capital = figure(f, "Equity Capital", year)
            val reserves = figure(f, "Reserves", year)
            if (capital == null || reserves == null) null else capital + reserves
        }
        val revenue = f.statements["Sales"] ?: f.statements["Revenue"]
        val sales = if (f.isLender) RatioSeries(emptyList(), LENDER) else series { _, column ->
            // Fifteen months of sales would make the company look cheaper than it was.
            revenue?.get(column)?.takeIf { LONG_YEAR.find(column)?.groupValues?.get(1).let { it == null || it == "12" } }
        }
        return ValueRatios(book, sales, note)
    }

    /**
     * The long history takes out only gaps of [CorporateActions.MIN_GAP] or more, so a small bonus is still in it.
     * [bonuses] are those whose ex-date has come. A large fall on a small bonus's ex-date can make a gap the long
     * history did take out; the volumes before it show that, and it is left alone. Otherwise one is taken out here when the gap at its ex-date is near its
     * size, and left when the gap is near none, as in a history that arrived adjusted; in the middle third between
     * the two it cannot be told. The second value is the first day whose prices can be used.
     *
     * Known limits: a 1:10 bonus the source had adjusted, falling about 6 to 9 % on its ex-date, is adjusted again;
     * and a 1:10 bonus late in March with a buyback or issue in the same year can leave earlier years about 10 % off,
     * as the [TOLERANCE] check guards only the latest year.
     */
    private fun adjust(
        sorted: List<Candle>,
        bonuses: List<Pair<LocalDate, Double>>,
        splits: List<Pair<LocalDate, Double>>,
        demergers: List<LocalDate>,
    ): Triple<List<Candle>, LocalDate?, String?> {
        val factors = ArrayList<Pair<Long, Double>>()
        var cut: LocalDate? = null
        var note: String? = null
        fun leaveOut(before: LocalDate, why: String) {
            if (cut.let { it == null || before.isAfter(it) }) {
                cut = before
                note = "Months before ${DAY.format(before)} are left out: $why"
            }
        }
        // The bonuses after the one in hand that the long history divided out, which the bars before it carry too.
        var later = 1.0
        // So do they the splits it divided out: those the bars reach and whose gap is no longer there. A
        // consolidation raises the price, which it never divides out.
        val divided = splits.filter { (ex, factor) ->
            val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
            val open = if (at > 0) sorted[at].open.takeIf { it > 0 } ?: sorted[at].close else 0.0
            factor > 1 && open > 0 && sorted[at - 1].close / open < 1 + (factor - 1) / 2
        }
        val newestFirst = bonuses.sortedByDescending { it.first }
        for ((i, bonus) in newestFirst.withIndex()) {
            val (ex, factor) = bonus
            val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
            // Every bar is after it.
            if (at == 0) continue
            if (at < 0) {
                // The history ends before it, so none of it can have been restated.
                factors += (sorted.last().openTimeMillis + 1) to factor
                continue
            }
            if (NseSeries.sessionsBetween(day(sorted[at - 1]), day(sorted[at])) > NseSeries.HOLE) {
                leaveOut(day(sorted[at]), "prices are missing around a bonus, so it cannot be told whether they allow for it.")
                continue
            }
            val previous = newestFirst.getOrNull(i + 1)?.first
            val since = if (previous == null) 0 else sorted.indexOfFirst { !day(it).isBefore(previous) }
            val before = sorted.subList(maxOf(since, at - SIZED_BARS), at)
            // The long history divided this one out if the volumes before it are no longer as traded, and are whole
            // once divided by its ratio times that of every later action divided out. The later ones alone must
            // not be enough: after a 1:10 split, volumes ten times those traded are whole over 1.25 as well.
            val split = divided.filter { !it.first.isBefore(ex) }.fold(1.0) { all, s -> all * s.second }
            if (!CorporateActions.asSent(before) && CorporateActions.sizedBy(before, factor * later * split)) {
                later *= factor
                continue
            }
            val open = sorted[at].open.takeIf { it > 0 } ?: sorted[at].close
            if (open <= 0) continue
            val gap = sorted[at - 1].close / open
            val third = (factor - 1) / 3
            if (gap > 1 + 2 * third) {
                factors += sorted[at].openTimeMillis to factor
            } else if (gap >= 1 + third) {
                leaveOut(day(sorted[at]), "the price moved so much on a bonus's ex-date that it cannot be told whether they allow for it.")
            }
        }
        for (ex in demergers) {
            val at = sorted.indexOfFirst { !day(it).isBefore(ex) }
            if (at > 0 && CorporateActions.gapScaled(sorted, at)) {
                leaveOut(day(sorted[at]), "the company demerged, and the earlier prices were restated while its accounts were not.")
            }
        }
        return Triple(CorporateActions.scaled(sorted, factors), cut, note)
    }

    /** One line's figure for the year ending in [year], matched by its heading's month and year. */
    private fun figure(f: Fundamentals, line: String, year: YearMonth): Double? =
        f.statements[line]?.entries?.firstOrNull { month(it.key) == year }?.value

    private fun month(column: String): YearMonth? = Periods.month(column.replace(LONG_YEAR, ""))

    private fun day(bar: Candle): LocalDate = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    private const val LENDER = "Not worked out for a bank or other lender: its sales are interest."
}

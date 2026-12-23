package com.abhinavxt.newsforge.core.quote

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.sqrt

/** One bucket's record: how many, the mean return in per cent, and how often it was up. */
data class Bucket(val label: String, val count: Int, val mean: Double, val upShare: Double, val tStat: Double?) {
    /** Loosely, unlikely to be noise: |t| above 2 with ten or more samples. */
    val notable: Boolean get() = count >= 10 && (tStat?.let { kotlin.math.abs(it) >= 2.0 } ?: false)
}

/** What a stock has done after its own big days. */
data class FollowThrough(val label: String, val count: Int, val next1: Double, val next5: Double, val continued: Double)

data class SeasonalityReport(
    val sessions: Int,
    val fromDay: LocalDate,
    val weekdays: List<Bucket>,
    val months: List<Bucket>,
    /** Last two and first three sessions of each month against the rest. */
    val turnOfMonth: Bucket?,
    val restOfMonth: Bucket?,
    /** The week ending on a monthly F&O expiry against other weeks. */
    val expiryWeek: Bucket?,
    val otherWeeks: Bucket?,
    val afterBigUp: FollowThrough?,
    val afterBigDown: FollowThrough?,
    val bigMovePercent: Double,
)

/**
 * Calendar and event habits from a stock's own daily bars.
 *
 * Every figure carries its count, and a t-statistic so a reader can tell a habit from a
 * coincidence: with two years of bars a month has two samples, which says nothing, and the
 * card says so rather than hiding it.
 */
object Seasonality {
    private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    /** NSE moved monthly equity-derivative expiries from the last Thursday to the last Tuesday. */
    private val TUESDAY_FROM: LocalDate = LocalDate.of(2025, 9, 1)

    fun of(bars: List<Candle>): SeasonalityReport? {
        val sorted = bars.sortedBy { it.openTimeMillis }.filter { it.close > 0 }
        if (sorted.size < 60) return null
        val days = sorted.map { Instant.ofEpochMilli(it.openTimeMillis).atZone(IST).toLocalDate() }
        val rets = (1 until sorted.size).map { i -> Triple(days[i], (sorted[i].close / sorted[i - 1].close - 1) * 100, i) }

        val weekdays = DayOfWeek.entries.take(5).mapNotNull { d ->
            bucket(d.name.lowercase().replaceFirstChar { it.uppercase() }.take(3), rets.filter { it.first.dayOfWeek == d }.map { it.second })
        }

        // Monthly returns from month-end closes.
        val monthEnds = days.indices.groupBy { days[it].withDayOfMonth(1) }.toSortedMap().mapValues { (_, ix) -> sorted[ix.last()].close }
        val monthly = monthEnds.entries.zipWithNext { a, b -> b.key.month to (b.value / a.value - 1) * 100 }
        val months = Month.entries.mapNotNull { m ->
            bucket(m.name.lowercase().replaceFirstChar { it.uppercase() }.take(3), monthly.filter { it.first == m }.map { it.second })
        }

        // Turn of month: position within each month's sessions.
        val byMonth = rets.groupBy { it.first.withDayOfMonth(1) }
        val tom = ArrayList<Double>()
        val rest = ArrayList<Double>()
        for ((_, rs) in byMonth) rs.forEachIndexed { i, r -> if (i < 3 || i >= rs.size - 2) tom += r.second else rest += r.second }

        // Expiry weeks: Monday to the monthly expiry (or the session before, on a holiday).
        val weekly = rets.groupBy { it.first.with(DayOfWeek.MONDAY) }.mapValues { (_, rs) -> rs.fold(1.0) { a, r -> a * (1 + r.second / 100) } * 100 - 100 }
        val expiryWeeks = weekly.filterKeys { monday -> isExpiryWeek(monday) }.values.toList()
        val otherWeeks = weekly.filterKeys { monday -> !isExpiryWeek(monday) }.values.toList()

        // Follow-through after big days: the stock's own scale, twice its typical move.
        val absMean = rets.map { kotlin.math.abs(it.second) }.average()
        val big = (absMean * 2.5).coerceIn(2.0, 8.0)
        fun follow(label: String, pick: (Double) -> Boolean): FollowThrough? {
            val hits = rets.filter { pick(it.second) && it.third + 5 < sorted.size }
            if (hits.size < 3) return null
            val n1 = hits.map { (sorted[it.third + 1].close / sorted[it.third].close - 1) * 100 }
            val n5 = hits.map { (sorted[it.third + 5].close / sorted[it.third].close - 1) * 100 }
            val cont = hits.indices.count { i -> (n5[i] > 0) == (hits[i].second > 0) }.toDouble() / hits.size
            return FollowThrough(label, hits.size, n1.average(), n5.average(), cont)
        }

        return SeasonalityReport(
            sessions = sorted.size,
            fromDay = days.first(),
            weekdays = weekdays,
            months = months,
            turnOfMonth = bucket("Turn of month", tom),
            restOfMonth = bucket("Rest of month", rest),
            expiryWeek = bucket("Expiry weeks", expiryWeeks),
            otherWeeks = bucket("Other weeks", otherWeeks),
            afterBigUp = follow("After a day up ${String.format(java.util.Locale.US, "%.1f", big)}%+") { it >= big },
            afterBigDown = follow("After a day down ${String.format(java.util.Locale.US, "%.1f", big)}%+") { it <= -big },
            bigMovePercent = big,
        )
    }

    /** The monthly expiry for the month a week ends in, on the rule in force then. */
    fun monthlyExpiry(month: LocalDate): LocalDate {
        val day = if (month.withDayOfMonth(1).isBefore(TUESDAY_FROM)) DayOfWeek.THURSDAY else DayOfWeek.TUESDAY
        return month.with(TemporalAdjusters.lastInMonth(day))
    }

    private fun isExpiryWeek(monday: LocalDate): Boolean {
        val friday = monday.plusDays(4)
        return listOf(monday, friday).any { d -> monthlyExpiry(d).let { !it.isBefore(monday) && !it.isAfter(friday) } }
    }

    private fun bucket(label: String, xs: List<Double>): Bucket? {
        if (xs.isEmpty()) return null
        val mean = xs.average()
        val sd = if (xs.size < 2) null else sqrt(xs.sumOf { (it - mean) * (it - mean) } / (xs.size - 1))
        val t = sd?.takeIf { it > 0 }?.let { mean / (it / sqrt(xs.size.toDouble())) }
        return Bucket(label, xs.size, mean, xs.count { it > 0 }.toDouble() / xs.size, t)
    }
}

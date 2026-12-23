package com.abhinavxt.newsforge.core.market

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.sqrt

/** One day of institutional cash-market flows, in crore. */
data class FlowDay(val date: LocalDate, val fii: Double, val dii: Double)

/** What the stored flow days add up to. */
data class FlowSummary(
    val latest: FlowDay?,
    /** Sessions in a row FIIs have been net buyers (positive) or sellers (negative). */
    val fiiStreak: Int,
    val diiStreak: Int,
    val fii5: Double?,
    val dii5: Double?,
    val fii20: Double?,
    val dii20: Double?,
    val days: Int,
)

/**
 * FII and DII cash flows, kept day by day.
 *
 * NSE serves only the latest day, so the app keeps each one it sees; streaks and sums grow
 * as the days collect.
 */
object FlowHistory {
    private val NSE_DATE = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)
    const val MAX_DAYS = 400

    /** The day in NSE's `fiidiiTradeReact` rows, when both sides are there. */
    fun day(flows: List<InstitutionalFlow>): FlowDay? {
        val fii = flows.firstOrNull { it.category.contains("FII", true) || it.category.contains("FPI", true) } ?: return null
        val dii = flows.firstOrNull { it.category.contains("DII", true) } ?: return null
        val date = runCatching { LocalDate.parse(fii.date.trim(), NSE_DATE) }.getOrNull() ?: return null
        return FlowDay(date, fii.netCrore, dii.netCrore)
    }

    fun merge(stored: List<FlowDay>, day: FlowDay): List<FlowDay> =
        (stored.filterNot { it.date == day.date } + day).sortedBy { it.date }.takeLast(MAX_DAYS)

    fun summary(days: List<FlowDay>): FlowSummary {
        val sorted = days.sortedBy { it.date }
        fun streak(pick: (FlowDay) -> Double): Int {
            val last = sorted.lastOrNull() ?: return 0
            val sign = if (pick(last) >= 0) 1 else -1
            var n = 0
            for (d in sorted.asReversed()) {
                if ((if (pick(d) >= 0) 1 else -1) != sign) break
                n++
            }
            return n * sign
        }
        fun sum(n: Int, pick: (FlowDay) -> Double): Double? = if (sorted.size < n) null else sorted.takeLast(n).sumOf(pick)
        return FlowSummary(
            latest = sorted.lastOrNull(),
            fiiStreak = streak { it.fii },
            diiStreak = streak { it.dii },
            fii5 = sum(5) { it.fii }, dii5 = sum(5) { it.dii },
            fii20 = sum(20) { it.fii }, dii20 = sum(20) { it.dii },
            days = sorted.size,
        )
    }

    fun encode(days: List<FlowDay>): String = days.joinToString("\n") { "${it.date}|${it.fii}|${it.dii}" }

    fun decode(raw: String?): List<FlowDay> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('|')
        if (p.size != 3) return@mapNotNull null
        val date = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return@mapNotNull null
        FlowDay(date, p[1].toDoubleOrNull() ?: return@mapNotNull null, p[2].toDoubleOrNull() ?: return@mapNotNull null)
    }.sortedBy { it.date }.toList()
}

/** Where a sector sits against the market on a relative-rotation chart. */
enum class Quadrant(val label: String, val blurb: String) {
    LEADING("Leading", "Stronger than the market and still gaining"),
    WEAKENING("Weakening", "Stronger than the market but losing pace"),
    LAGGING("Lagging", "Weaker than the market and still slipping"),
    IMPROVING("Improving", "Weaker than the market but catching up"),
}

data class RotationPoint(val ratio: Double, val momentum: Double)

data class SectorRotation(
    val name: String,
    val label: String,
    val now: RotationPoint,
    /** Oldest first, ending at [now]. */
    val trail: List<RotationPoint>,
    /** Change over the last four weeks, per cent, and the market's. */
    val month: Double?,
) {
    val quadrant: Quadrant
        get() = when {
            now.ratio >= 100 && now.momentum >= 100 -> Quadrant.LEADING
            now.ratio >= 100 -> Quadrant.WEAKENING
            now.momentum >= 100 -> Quadrant.IMPROVING
            else -> Quadrant.LAGGING
        }
}

/**
 * A relative-rotation chart, in the spirit of JdK's RRG: each sector's strength against
 * the Nifty (RS-Ratio) and how fast that is changing (RS-Momentum), both centred on 100,
 * on weekly samples so a single day's noise does not throw a sector across quadrants.
 */
object Rotation {

    /** NSE index names that answer the year chart, with short labels. */
    val SECTORS: List<Pair<String, String>> = listOf(
        "NIFTY BANK" to "Bank", "NIFTY PVT BANK" to "Pvt bank", "NIFTY PSU BANK" to "PSU bank",
        "NIFTY FIN SERVICE" to "Financials", "NIFTY IT" to "IT", "NIFTY AUTO" to "Auto",
        "NIFTY PHARMA" to "Pharma", "NIFTY HEALTHCARE" to "Healthcare", "NIFTY FMCG" to "FMCG",
        "NIFTY METAL" to "Metal", "NIFTY REALTY" to "Realty", "NIFTY ENERGY" to "Energy",
        "NIFTY OIL AND GAS" to "Oil & gas", "NIFTY INFRA" to "Infra", "NIFTY MEDIA" to "Media",
        "NIFTY CONSR DURBL" to "Durables", "NIFTY IND DEFENCE" to "Defence", "NIFTY CPSE" to "CPSE",
        "NIFTY MIDCAP 100" to "Midcap 100", "NIFTY SMLCAP 100" to "Smallcap 100",
    )
    const val BENCHMARK = "NIFTY 50"

    const val WEEK = 5
    const val WINDOW = 12
    const val TRAIL = 5
    const val SMOOTH = 10

    /**
     * @param sector and [bench] are daily (millis, close) points; matched by day.
     */
    fun of(name: String, label: String, sector: List<Pair<Long, Double>>, bench: List<Pair<Long, Double>>): SectorRotation? {
        val benchByDay = bench.associate { it.first / DAY to it.second }
        val rs = sector.mapNotNull { (t, c) -> benchByDay[t / DAY]?.takeIf { it > 0 }?.let { c / it * 100 } }
        if (rs.size < WEEK * (2 * WINDOW + TRAIL + 2)) return null
        // Weekly samples, newest last.
        // Smoothed before sampling (a 10-session mean of the daily ratio), and the momentum's
        // change taken over two weeks, so a single week's swing does not throw the tail about.
        val smooth = rs.indices.map { i -> rs.subList(maxOf(0, i - SMOOTH + 1), i + 1).average() }
        val weekly = smooth.indices.reversed().step(WEEK).map { smooth[it] }.reversed()
        val ratio = normalise(weekly)
        val roc = ratio.mapIndexed { i, r -> if (i < 2 || r == null || ratio[i - 2] == null) null else (r - ratio[i - 2]!!) / 2 }
        val momentum = normalise(roc)
        val points = ratio.indices.mapNotNull { i ->
            val r = ratio[i] ?: return@mapNotNull null
            val m = momentum[i] ?: return@mapNotNull null
            RotationPoint(r, m)
        }
        if (points.isEmpty()) return null
        val month = if (sector.size > 20) (sector.last().second / sector[sector.size - 21].second - 1) * 100 else null
        return SectorRotation(name, label, points.last(), points.takeLast(TRAIL), month)
    }

    /** 100 + z-score over the last [WINDOW] values; null until the window is full. */
    private fun normalise(values: List<Double?>): List<Double?> = values.indices.map { i ->
        if (i < WINDOW - 1) return@map null
        val window = values.subList(i - WINDOW + 1, i + 1)
        if (window.any { it == null }) return@map null
        val w = window.map { it!! }
        val mean = w.average()
        val sd = sqrt(w.sumOf { (it - mean) * (it - mean) } / w.size)
        if (sd < 1e-12) 100.0 else 100 + (values[i]!! - mean) / sd
    }

    private const val DAY = 86_400_000L
}

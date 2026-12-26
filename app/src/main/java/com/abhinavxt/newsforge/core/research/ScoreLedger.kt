package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** One buy-strength reading, kept so the score can later be checked against what happened. */
data class ScoreMark(
    val symbol: String,
    /** IST trading day, ISO. */
    val day: String,
    val score: Int,
    val verdict: Verdict,
    val price: Double,
    /** What each pillar said that day, for learning which to trust; empty on older marks. */
    val pillars: Map<Pillar, Int> = emptyMap(),
    /** Scored on everything, not just what the phone happened to hold. */
    val complete: Boolean = false,
    /** Written by the after-close sweep, or over one it wrote. */
    val swept: Boolean = false,
    /** When [price] was taken; asked of a new mark only, and not saved. */
    val pricedAtMillis: Long = 0,
)

/** How marks in one verdict band did afterwards. */
data class BandOutcome(
    val verdict: Verdict,
    val marks: Int,
    /** Marks old enough to have a 5-session result, and their average return, per cent. */
    val checked5: Int,
    val average5: Double?,
    val hitRate5: Double?,
    val checked20: Int,
    val average20: Double?,
    val hitRate20: Double?,
)

data class LedgerReport(
    val bands: List<BandOutcome>,
    /** Every checked mark together: the bar each band has to clear. */
    val all: BandOutcome,
    val firstDay: String?,
    val total: Int,
)

/**
 * A record of the scores the app gave, and a check of what the stocks did next.
 *
 * The honest test of any score is forward returns by band: if "Strong" names do not beat
 * the average of everything scored, the score is decoration. One mark per stock per day,
 * the newest [MAX_MARKS] kept, encoded one per line so a corrupt line costs only itself.
 */
object ScoreLedger {

    /** About half a year of the weekly market-wide marks beside the daily ones. */
    const val MAX_MARKS = 8000

    fun encode(marks: List<ScoreMark>): String = marks.joinToString("\n") { m ->
        listOf(m.symbol, m.day, m.score.toString(), m.verdict.name, String.format(Locale.US, "%.2f", m.price),
            m.pillars.entries.joinToString(",") { (p, v) -> "${p.name}=$v" },
        ).joinToString("|") + listOfNotNull("full".takeIf { m.complete }, "close".takeIf { m.swept })
            .joinToString(",").let { if (it.isEmpty()) "" else "|$it" }
    }

    fun decode(text: String?): List<ScoreMark> = text.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('|')
        // Marks kept before pillars were recorded have five fields; flags are a seventh.
        if (p.size !in 5..7) return@mapNotNull null
        val verdict = runCatching { Verdict.valueOf(p[3]) }.getOrNull() ?: return@mapNotNull null
        val score = p[2].toIntOrNull() ?: return@mapNotNull null
        val price = p[4].toDoubleOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val pillars = p.getOrNull(5).orEmpty().split(',').mapNotNull { kv ->
            val pillar = Pillar.entries.firstOrNull { it.name == kv.substringBefore('=') } ?: return@mapNotNull null
            kv.substringAfter('=', "").toIntOrNull()?.let { pillar to it }
        }.toMap()
        val flags = p.getOrNull(6).orEmpty().split(',')
        ScoreMark(p[0], p[1], score, verdict, price, pillars, "full" in flags, "close" in flags)
    }.toList()

    fun dayOf(millis: Long): String = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate().toString()

    /**
     * Adds [fresh], replacing any mark for the same stock on the same day, except a complete one with a
     * partial one. [afterClose] is the sweep on the day's final prices, which replaces either; after it
     * no mark priced before the close gets in, complete or not.
     */
    fun record(existing: List<ScoreMark>, fresh: List<ScoreMark>, afterClose: Boolean = false): List<ScoreMark> {
        if (fresh.isEmpty()) return existing
        val full = existing.filter { it.complete }.map { it.symbol to it.day }.toSet()
        val swept = existing.filter { it.swept }.map { it.symbol to it.day }.toSet()
        val added = fresh.filter { m ->
            val key = m.symbol to m.day
            afterClose || (m.complete || key !in full) &&
                (key !in swept || m.pricedAtMillis >= MarketClock.closeMillis(LocalDate.parse(m.day)))
        }.map { if (afterClose || (it.symbol to it.day) in swept) it.copy(swept = true) else it }
        val keys = added.map { it.symbol to it.day }.toSet()
        return (existing.filterNot { (it.symbol to it.day) in keys } + added)
            .sortedBy { it.day }
            .takeLast(MAX_MARKS)
    }

    /**
     * Forward returns per band, from each mark's price to the close [5] and [20] sessions
     * after its day. [bars] holds daily bars per symbol; marks without bars are left out.
     */
    fun report(marks: List<ScoreMark>, bars: Map<String, List<Candle>>): LedgerReport {
        data class Row(val mark: ScoreMark, val r5: Double?, val r20: Double?)

        val rows = marks.filter { it.verdict != Verdict.UNKNOWN }.map { m ->
            val series = bars[m.symbol].orEmpty()
            val day = runCatching { LocalDate.parse(m.day) }.getOrNull()
            if (series.isEmpty() || day == null) return@map Row(m, null, null)
            val days = series.map { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() }
            val start = days.indexOfFirst { it > day }
            fun ahead(n: Int): Double? {
                if (start < 0) return null
                val idx = start + n - 1
                val close = series.getOrNull(idx)?.close ?: return null
                return (close - m.price) / m.price * 100.0
            }
            Row(m, ahead(5), ahead(20))
        }

        fun outcome(verdict: Verdict, of: List<Row>): BandOutcome {
            val five = of.mapNotNull { it.r5 }
            val twenty = of.mapNotNull { it.r20 }
            return BandOutcome(
                verdict = verdict,
                marks = of.size,
                checked5 = five.size,
                average5 = five.takeIf { it.isNotEmpty() }?.average(),
                hitRate5 = five.takeIf { it.isNotEmpty() }?.let { l -> l.count { it > 0 }.toDouble() / l.size },
                checked20 = twenty.size,
                average20 = twenty.takeIf { it.isNotEmpty() }?.average(),
                hitRate20 = twenty.takeIf { it.isNotEmpty() }?.let { l -> l.count { it > 0 }.toDouble() / l.size },
            )
        }

        val bands = listOf(Verdict.STRONG, Verdict.FAVOURABLE, Verdict.NEUTRAL, Verdict.WEAK, Verdict.AVOID)
            .map { v -> outcome(v, rows.filter { it.mark.verdict == v }) }
        return LedgerReport(
            bands = bands,
            all = outcome(Verdict.UNKNOWN, rows),
            firstDay = marks.minOfOrNull { it.day },
            total = marks.size,
        )
    }
}

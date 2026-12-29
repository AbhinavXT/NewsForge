package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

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
    /** When [price] was taken; 0 on older marks, and where it came from the daily bars. */
    val pricedAtMillis: Long = 0,
    /** The Nifty's level at that time, when one was held. */
    val nifty: Double? = null,
    /** When the reader was given this score; 0 on the after-close run's and on older marks. */
    val givenAtMillis: Long = 0,
    /** A newer score before the close than the day's first: shown as the latest, never judged or counted. */
    val later: Boolean = false,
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
 * the average of everything scored, the score is decoration. A stock keeps up to two marks a
 * day: the first the reader was given before the close, which is the one judged, and the latest
 * besides. The newest [MAX_MARKS] kept, encoded one per line so a corrupt line costs only itself.
 */
object ScoreLedger {

    /** About half a year of the weekly market-wide marks beside the daily ones. */
    const val MAX_MARKS = 8000

    fun encode(marks: List<ScoreMark>): String = marks.joinToString("\n") { m ->
        listOf(m.symbol, m.day, m.score.toString(), m.verdict.name, String.format(Locale.US, "%.2f", m.price),
            m.pillars.entries.joinToString(",") { (p, v) -> "${p.name}=$v" },
        ).joinToString("|") + listOfNotNull(
            "full".takeIf { m.complete },
            "close".takeIf { m.swept },
            // Flags, not fields: releases that drop longer lines ignore a flag they do not know.
            m.pricedAtMillis.takeIf { it > 0 }?.let { "at=$it" },
            m.nifty?.let { String.format(Locale.US, "nifty=%.2f", it) },
            m.givenAtMillis.takeIf { it > 0 }?.let { "seen=$it" },
            "later".takeIf { m.later },
        ).joinToString(",").let { if (it.isEmpty()) "" else "|$it" }
    }

    fun decode(text: String?): List<ScoreMark> = SymbolRenames.unshadowed(text.orEmpty().lineSequence().mapNotNull { line ->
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
        fun value(key: String) = flags.firstOrNull { it.startsWith("$key=") }?.substringAfter('=')
        SymbolRenames.isOld(p[0]) to ScoreMark(
            SymbolRenames.current(p[0]), p[1], score, verdict, price, pillars, "full" in flags, "close" in flags,
            pricedAtMillis = value("at")?.toLongOrNull() ?: 0L,
            nifty = value("nifty")?.toDoubleOrNull()?.takeIf { it > 0 },
            givenAtMillis = value("seen")?.toLongOrNull() ?: 0L,
            later = "later" in flags,
        )
    }.toList()) { Triple(it.symbol, it.day, givenBeforeClose(it)) }

    /** A score given before the open carries the close before it, give or take this much. */
    private const val SAME_PRICE_PERCENT = 1.0

    /** Kept prices have two decimals, the bars may carry more. */
    private const val ROUNDING = 0.01

    /** How far apart a price and the Nifty's level may be taken and still describe one moment. */
    private const val NIFTY_APART_MS = 5L * 60 * 1000

    /** The Nifty beside a price taken at [pricedAt], from the nearest in time of the [reads] held: level to read time. */
    fun niftyBeside(pricedAt: Long, reads: List<Pair<Double?, Long>>): Double? =
        reads.sortedBy { abs(pricedAt - it.second) }.firstNotNullOfOrNull { niftyBeside(pricedAt, it.first, it.second) }

    /** The Nifty's [level], read at [levelAt], if it belongs beside a price taken at [pricedAt]. */
    fun niftyBeside(pricedAt: Long, level: Double?, levelAt: Long): Double? {
        if (level == null || level <= 0 || pricedAt <= 0 || abs(pricedAt - levelAt) > NIFTY_APART_MS) return null
        val open = MarketClock.openMillis(LocalDate.parse(dayOf(pricedAt)))
        // One from before the bell is still the last session's.
        return level.takeIf { (levelAt < open) == (pricedAt < open) }
    }

    /** Whether [price] is about [close]: the same scale, and no real move between them. */
    internal fun near(price: Double, close: Double): Boolean =
        close > 0 && abs(price / close - 1) * 100 <= SAME_PRICE_PERCENT

    /**
     * Whether [price], kept on the day of [bar], is on the scale the bars are on now: not so after a
     * split, say. A change of scale as small as a 1:20 bonus on a flat day can still pass.
     */
    internal fun onScale(price: Double, bar: Candle, before: Candle?): Boolean =
        price in (bar.low - ROUNDING)..(bar.high + ROUNDING) || before != null && near(price, before.close)

    fun dayOf(millis: Long): String = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate().toString()

    /** Whether the reader was given [mark] before the close of its day: the one a later score leaves alone. */
    fun givenBeforeClose(mark: ScoreMark): Boolean = !mark.swept && !mark.later && mark.givenAtMillis > 0 &&
        mark.givenAtMillis < MarketClock.closeMillis(LocalDate.parse(mark.day))

    /** By day, and within one the score given before the close first: the order they were given in. */
    private val GIVEN_ORDER = compareBy<ScoreMark>({ it.day }, { !givenBeforeClose(it) })

    /** One mark per stock and day, the last: what a history or a latest band reads. */
    fun lastOfDay(marks: List<ScoreMark>): List<ScoreMark> =
        marks.sortedWith(GIVEN_ORDER).associateBy { it.symbol to it.day }.values.toList()

    /** One mark per stock and day, the first given: what a day counts as when it may count once. */
    fun firstOfDay(marks: List<ScoreMark>): List<ScoreMark> =
        marks.filter { !it.later }.sortedWith(GIVEN_ORDER).distinctBy { it.symbol to it.day }

    /**
     * Adds [fresh]. A stock's day holds two places. The first score given before the close keeps its
     * own, giving way only to a complete one when it was partial, and one on too little data to the
     * first that says something. Every other mark shares the second,
     * where the newest wins, except a partial one over a complete one; a newer score before the close
     * goes there marked [ScoreMark.later]. [afterClose] is the sweep on the day's final prices, which
     * takes the second place whatever is in it; after it no mark priced before the close gets in
     * there, complete or not.
     *
     * A [ScoreMark.later] mark is for its own day's display and goes once a newer day is recorded.
     * Past [MAX_MARKS], a day's other mark goes first where the given one makes its call, then the
     * oldest days.
     */
    fun record(existing: List<ScoreMark>, fresh: List<ScoreMark>, afterClose: Boolean = false): List<ScoreMark> {
        if (fresh.isEmpty()) return existing
        fun place(m: ScoreMark) = Triple(m.symbol, m.day, givenBeforeClose(m))
        val held = existing.associateBy(::place)
        // A second place whose newer score is no newer than a first one just replaced.
        val stale = HashSet<Triple<String, String, Boolean>>()
        val added = fresh.mapNotNull { m ->
            if (afterClose) return@mapNotNull m.copy(swept = true)
            val second = held[Triple(m.symbol, m.day, false)]
            var next = m
            if (givenBeforeClose(m)) {
                val first = held[place(m)]
                if (first == null) return@mapNotNull m
                val says = m.verdict != Verdict.UNKNOWN
                if (says && (first.verdict == Verdict.UNKNOWN || m.complete && !first.complete)) {
                    if (second?.later == true) stale += Triple(m.symbol, m.day, false)
                    return@mapNotNull m
                }
                if (!m.complete && first.complete) return@mapNotNull null
                next = m.copy(later = true)
            }
            when {
                !next.complete && second?.complete == true -> null
                second?.swept != true -> next
                next.pricedAtMillis >= MarketClock.closeMillis(LocalDate.parse(next.day)) -> next.copy(swept = true)
                else -> null
            }
        }
        val places = added.map(::place).toSet() + stale
        val newest = fresh.maxOf { it.day }
        val merged = existing.filterNot { place(it) in places || it.later && it.day < newest } + added
        return capped(merged.sortedWith(GIVEN_ORDER))
    }

    /** At most [MAX_MARKS] of [sorted], oldest first. */
    private fun capped(sorted: List<ScoreMark>): List<ScoreMark> {
        var excess = sorted.size - MAX_MARKS
        if (excess <= 0) return sorted
        val called = sorted.filter { givenBeforeClose(it) && it.verdict != Verdict.UNKNOWN }.mapTo(HashSet()) { it.symbol to it.day }
        // A window of the day's close overlaps the given one, so is never judged beside it.
        return sorted.filterNot {
            val spare = excess > 0 && !it.later && !givenBeforeClose(it) && (it.symbol to it.day) in called
            if (spare) excess--
            spare
        }.takeLast(MAX_MARKS)
    }

    /**
     * Forward returns per band, from each mark's price to the close [5] and [20] sessions
     * after its day. [bars] holds daily bars per symbol; marks without bars are left out. A price
     * no longer on the bars' scale gives way to the close of the mark's day. A day counts once,
     * by the first score given.
     */
    fun report(marks: List<ScoreMark>, bars: Map<String, List<Candle>>): LedgerReport {
        data class Row(val mark: ScoreMark, val r5: Double?, val r20: Double?)

        val rows = firstOfDay(marks.filter { it.verdict != Verdict.UNKNOWN }).map { m ->
            val series = bars[m.symbol].orEmpty()
            val day = runCatching { LocalDate.parse(m.day) }.getOrNull()
            if (series.isEmpty() || day == null) return@map Row(m, null, null)
            val days = series.map { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() }
            val start = days.indexOfFirst { it > day }
            val at = days.indexOfLast { it <= day }
            val base = series.getOrNull(at)?.let { bar ->
                val fits = if (days[at] == day) onScale(m.price, bar, series.getOrNull(at - 1)) else near(m.price, bar.close)
                if (fits) m.price else bar.close
            } ?: m.price
            fun ahead(n: Int): Double? {
                if (start < 0) return null
                val idx = start + n - 1
                val close = series.getOrNull(idx)?.close ?: return null
                return (close - base) / base * 100.0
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
            total = firstOfDay(marks).size,
        )
    }
}

package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.util.Locale

/** One stock's buy strength on one day, pillar by pillar, kept to compare with the next. */
data class StrengthSnapshot(
    val symbol: String,
    val day: String,
    val score: Int,
    val verdict: Verdict,
    val pillars: Map<Pillar, Int>,
    /** The strongest reason each way at the time, for the alert's text. */
    val topFor: String? = null,
    val topAgainst: String? = null,
) {
    companion object {
        fun of(s: BuyStrength, day: String) = StrengthSnapshot(
            symbol = s.symbol,
            day = day,
            score = s.score,
            verdict = s.verdict,
            pillars = s.pillars.mapNotNull { p -> p.score?.let { p.pillar to it } }.toMap(),
            topFor = s.reasonsFor.firstOrNull()?.note,
            topAgainst = s.reasonsAgainst.firstOrNull()?.note,
        )
    }
}

/** A stock that crossed into a better or worse band since the last snapshot. */
data class StrengthChange(
    val symbol: String,
    val from: Verdict,
    val to: Verdict,
    val fromScore: Int,
    val toScore: Int,
    /** The pillar that moved most in the change's direction, and by how many points. */
    val driver: Pillar?,
    val driverDelta: Int,
    val reason: String?,
    val held: Boolean,
    /** The reader's own reason for holding it, shown so the change can be judged against it. */
    val thesis: String? = null,
) {
    val upgrade: Boolean get() = toScore > fromScore

    val title: String
        get() = "%s %s %s → %s (%d → %d)".format(
            Locale.US, symbol, if (upgrade) "▲" else "▼", from.label, to.label, fromScore, toScore,
        )

    val detail: String
        get() = buildString {
            if (driver != null) append("%s %+d drove it".format(Locale.US, driver.label, driverDelta))
            if (reason != null) {
                if (isNotEmpty()) append(": ")
                append(reason)
            }
            if (held) {
                if (isNotEmpty()) append(". ")
                append(if (upgrade) "You hold it." else "You hold it: worth a look.")
            }
            if (thesis != null) append("\n").append(thesis)
        }
}

/**
 * Compares today's buy strength with the last one kept, and reports band changes worth
 * an alert.
 *
 * A change has to cross a band and move at least [MIN_MOVE] points: a stock sitting on
 * 58 would otherwise flip between Neutral and Favourable every other day on noise.
 */
object StrengthChanges {

    const val MIN_MOVE = 6

    /**
     * Raised when a change to the app can move scores with nothing new in the market, as new
     * rules for sorting stories do. A score kept under an older number is not compared.
     */
    const val RULES = 2

    private val ORDER = listOf(Verdict.AVOID, Verdict.WEAK, Verdict.NEUTRAL, Verdict.FAVOURABLE, Verdict.STRONG)

    fun diff(
        previous: Map<String, StrengthSnapshot>,
        current: List<StrengthSnapshot>,
        held: Set<String> = emptySet(),
    ): List<StrengthChange> = current.mapNotNull { now ->
        val before = previous[now.symbol] ?: return@mapNotNull null
        if (before.day == now.day) return@mapNotNull null
        if (now.verdict == Verdict.UNKNOWN || before.verdict == Verdict.UNKNOWN) return@mapNotNull null
        if (now.verdict == before.verdict) return@mapNotNull null
        if (abs(now.score - before.score) < MIN_MOVE) return@mapNotNull null
        val up = now.score > before.score
        // Upgrades and downgrades both: the band order must agree with the score's move.
        if ((ORDER.indexOf(now.verdict) > ORDER.indexOf(before.verdict)) != up) return@mapNotNull null
        val deltas = now.pillars.mapNotNull { (p, v) -> before.pillars[p]?.let { p to v - it } }
            .filter { (_, d) -> if (up) d > 0 else d < 0 }
        val driver = deltas.maxByOrNull { (p, d) -> abs(d) * p.weight }
        StrengthChange(
            symbol = now.symbol,
            from = before.verdict,
            to = now.verdict,
            fromScore = before.score,
            toScore = now.score,
            driver = driver?.first,
            driverDelta = driver?.second ?: 0,
            reason = if (up) now.topFor else now.topAgainst,
            held = now.symbol in held,
        )
    }.sortedWith(compareByDescending<StrengthChange> { it.held }.thenByDescending { abs(it.toScore - it.fromScore) })

    // ---- Storage: one line per stock ----------------------------------------------------

    fun encode(snapshots: Collection<StrengthSnapshot>): String = snapshots.joinToString("\n") { s ->
        listOf(
            s.symbol, s.day, s.score.toString(), s.verdict.name,
            s.pillars.entries.joinToString(";") { (p, v) -> "${p.name}=$v" },
            clean(s.topFor), clean(s.topAgainst),
        ).joinToString("|")
    }

    fun decode(raw: String?): Map<String, StrengthSnapshot> = SymbolRenames.unshadowed(raw.orEmpty().lineSequence().mapNotNull { line ->
        val f = line.split('|')
        if (f.size != 7) return@mapNotNull null
        val verdict = runCatching { Verdict.valueOf(f[3]) }.getOrNull() ?: return@mapNotNull null
        val pillars = f[4].split(';').mapNotNull { kv ->
            val (k, v) = kv.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            val p = runCatching { Pillar.valueOf(k) }.getOrNull() ?: return@mapNotNull null
            v.toIntOrNull()?.let { p to it }
        }.toMap()
        SymbolRenames.isOld(f[0]) to StrengthSnapshot(SymbolRenames.current(f[0]), f[1], f[2].toIntOrNull() ?: return@mapNotNull null, verdict, pillars, f[5].ifEmpty { null }, f[6].ifEmpty { null })
    }.toList()) { it.symbol }.associateBy { it.symbol }

    private fun clean(s: String?): String = s.orEmpty().replace('|', '/').replace('\n', ' ')

    private fun abs(v: Int) = if (v < 0) -v else v
}

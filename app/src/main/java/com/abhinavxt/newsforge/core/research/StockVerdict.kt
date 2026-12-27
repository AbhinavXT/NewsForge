package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words of the verdict card: what would move the band, and how such bands have done. */
object StockVerdict {

    /** One change to one part, and the score and band it gives. */
    data class Change(val text: String, val score: Int, val verdict: Verdict)

    private const val MAX_LINES = 3
    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.US)

    /**
     * Arithmetic, not opinion: one part changed, scored again by the scorer's own second half,
     * listed only when the band moves. The part tried each way is the one that moves the score
     * most, so when it does not move the band no other part on that side would.
     */
    fun changes(s: BuyStrength): List<Change> {
        if (s.verdict == Verdict.UNKNOWN) return emptyList()
        fun tally(pillars: List<PillarScore> = s.pillars, flags: List<RedFlag> = s.redFlags) =
            BuyStrengthScorer.tally(pillars, flags, s.horizon, s.weights)

        fun change(t: BuyStrengthScorer.Tally, what: String) = t.takeIf { it.verdict != s.verdict }
            ?.let { Change("$what, the score would be about ${it.score}: ${it.verdict.label}.", it.score, it.verdict) }

        val unflagged = s.redFlags.map { it to tally(flags = s.redFlags - it) }
            .maxByOrNull { (_, t) -> t.score }
            ?.let { (flag, t) -> change(t, "Without the red flag “${flag.label}”") }

        fun flat(side: (Int) -> Boolean): Change? {
            val (part, t) = s.pillars.filter { it.score?.let(side) == true }
                .map { p -> p to tally(pillars = s.pillars.map { if (it === p) it.copy(score = 50) else it }) }
                .maxByOrNull { (_, t) -> kotlin.math.abs(t.score - s.score) } ?: return null
            return change(t, "If the ${part.pillar.label} part turned flat (neither for nor against)")
        }

        return listOfNotNull(unflagged, flat { it > 50 }, flat { it < 50 })
    }

    /** The lines of "What would change this". Empty only when there is no band to change. */
    fun changeLines(s: BuyStrength, nowMillis: Long): List<String> {
        if (s.verdict == Verdict.UNKNOWN) return emptyList()
        val moves = changes(s).map { it.text }.ifEmpty {
            val flag = if (s.redFlags.isEmpty()) "" else " or red flag"
            listOf("No single part$flag would change the band.")
        }
        val results = s.nextResultsMillis?.takeIf { it >= nowMillis - 24 * 60 * 60 * 1000L }?.let {
            "Results are due on ${date(it)}; new figures can move the parts."
        }
        return (moves + listOfNotNull(results)).take(MAX_LINES)
    }

    fun date(millis: Long): String = DATE.format(Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE))

    /** "from 9 of 11 parts", or null when every part was known. */
    fun partsKnown(s: BuyStrength): String? {
        val known = s.pillars.count { it.score != null }
        return if (known < s.pillars.size) "from $known of ${s.pillars.size} parts" else null
    }

    /**
     * How earlier scores in this band did, from the phone's own checked calls only. [record] is
     * clear calls as right to wrong per band; [days] how many scoring days each came from.
     */
    fun record(
        verdict: Verdict,
        horizon: Horizon,
        record: Map<Verdict, Pair<Int, Int>>,
        days: Map<Verdict, Int>,
    ): List<String> {
        if (horizon != Horizon.SWING) return listOf("Kept for Swing scores only.")
        if (verdict == Verdict.UNKNOWN) return listOf("No record: there is not enough data for a band.")
        if (verdict == Verdict.NEUTRAL) return listOf("Neutral makes no call either way, so no record is kept for it.")
        val (right, wrong) = record[verdict] ?: (0 to 0)
        val cases = right + wrong
        if (cases < MIN_CASES) return listOf("Too few cases so far to say ($cases).")
        val on = days[verdict]
            ?: return listOf("Not known yet over how many days these $cases cases came. The next daily check works it out.")
        if (on < PredictionReview.MIN_DAYS) return listOf("Too few days so far to say ($cases cases over $on).")

        // A right call beat the Nifty for the upper bands and lagged it for the lower ones.
        val up = verdict == Verdict.STRONG || verdict == Verdict.FAVOURABLE
        val did = if (up) "beat" else "lagged"
        val all = record.entries.sumOf { it.value.first + it.value.second }
        val same = record.entries.sumOf { (v, n) ->
            val upper = v == Verdict.STRONG || v == Verdict.FAVOURABLE
            if (upper == up) n.first else n.second
        }
        return listOf(
            "Of $cases earlier ${verdict.label} scores with a clear move, $right $did the Nifty over the next five sessions. Over $on days.",
            "For comparison, $same of $all scores across all bands $did it.",
            "A clear move is 1% or more away from the Nifty. Neutral scores are left out.",
        )
    }

    private const val MIN_CASES = 10
}

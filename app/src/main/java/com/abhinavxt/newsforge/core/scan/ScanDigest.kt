package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * The two scan digests: set-ups going into the session, and what the close produced.
 *
 * PKScreener posts its strategy alerts around the open and again near four. Here the
 * morning one reads the last session's bars before the bell, and the evening one waits
 * until the day's bars have had time to arrive over the bridge.
 */
object ScanDigest {

    enum class Kind(val title: String, val after: LocalTime) {
        MORNING("Set-ups for today", LocalTime.of(8, 30)),
        CLOSE("Today's scan results", LocalTime.of(17, 0)),
    }

    const val MAX_LINES = 6

    /** Trading days only, once a day, any time after the kind's hour. */
    fun isDue(kind: Kind, nowMillis: Long, lastSentDay: Long): Boolean {
        val local = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE)
        if (!MarketClock.isTradingDay(local.toLocalDate())) return false
        if (local.toLocalTime() < kind.after) return false
        // The morning digest is pointless once the session is under way.
        if (kind == Kind.MORNING && local.toLocalTime() >= MarketClock.OPEN_TIME) return false
        return local.toLocalDate().toEpochDay() != lastSentDay
    }

    /** NSE's file of the day is out by then on most evenings. */
    private val FILE_BY: LocalTime = LocalTime.of(20, 30)

    /** Sessions in a row that [rules] ask for, at most the year that is loaded. */
    fun needs(rules: List<ScanRule>): Int = (rules.maxOfOrNull { it.minBars } ?: 1).coerceIn(2, PriceLoad.ALL)

    /**
     * Whether the closing digest of the whole market, which only NSE's daily files price, waits for more of
     * them: [run], the sessions held in a row, must reach today and be the [needs] of the rules.
     */
    fun waitsForFiles(nowMillis: Long, run: List<LocalDate>, needs: Int): Boolean {
        val local = Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE)
        return local.toLocalTime() < FILE_BY && (run.isEmpty() || run.last() < local.toLocalDate() || run.size < needs)
    }

    /** Why few stocks could be judged when the digest could wait no longer; null when [run] is long enough. */
    fun shortNote(run: Int, needs: Int): String? = if (run >= needs) null else
        "Only $run ${if (run == 1) "session" else "sessions"} in a row of the market's daily prices ${if (run == 1) "is" else "are"} on this phone and these scans need up to $needs, " +
            "so stocks without a longer history of their own were not fully checked."

    /**
     * Says which stocks were judged on an older session than [today], when its file is not here; null when none was.
     * [ends] is each stock's newest bar.
     */
    fun olderNote(today: LocalDate, ends: Map<String, Long>, followed: Set<String>): String? {
        val older = ends.filterValues { dayOf(it) < today.toEpochDay() }
        if (older.isEmpty()) return null
        val session = ScanResults.date(older.values.groupingBy { it }.eachCount().maxBy { it.value }.key)
        val (own, rest) = older.keys.partition { it in followed }
        val who = listOfNotNull(
            rest.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "stock" else "stocks"} you do not follow" },
            own.size.takeIf { it > 0 }?.let { if (it <= NAMED) own.sorted().joinToString(", ") else "$it you follow" },
        ).joinToString(" and ")
        return "The prices of ${ScanResults.date(MarketClock.closeMillis(today))} are not on this phone for $who: judged on the session of $session."
    }

    private const val NAMED = 3

    fun dayOf(nowMillis: Long): Long =
        Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()

    /**
     * Fresh entries first — a name new to a list is the news — then the longest-held, one
     * line per symbol so a name matching five scans does not fill the shade. With [today], a
     * line judged on an older session names it.
     */
    fun lines(hits: List<ScanHit>, max: Int = MAX_LINES, today: Long? = null): List<String> =
        hits.groupBy { it.symbol }
            .map { (symbol, own) ->
                val ordered = own.sortedWith(compareBy<ScanHit>({ !it.fresh }, { !it.rule.isPipe }, { it.rule.name }))
                val names = ordered.take(2).joinToString(", ") { hit ->
                    when {
                        hit.rule.noStreak -> hit.rule.name
                        hit.fresh -> "${hit.rule.name} (new)"
                        else -> "${hit.rule.name} (day ${hit.streak})"
                    }
                }
                val extra = if (own.size > 2) " +${own.size - 2}" else ""
                val doubt = if (own.any { it.bonusUnchecked }) " · ${EventGaps.UNCHECKED}" else ""
                val older = if (today != null && dayOf(own.first().barMillis) < today) " · prices of ${ScanResults.date(own.first().barMillis)}" else ""
                Triple(own.any { it.fresh }, own.size, "$symbol · $names$extra$doubt$older")
            }
            .sortedWith(compareBy({ !it.first }, { -it.second }))
            .take(max)
            .map { it.third }
}

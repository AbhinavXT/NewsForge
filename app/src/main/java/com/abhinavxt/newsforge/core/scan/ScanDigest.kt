package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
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

    fun dayOf(nowMillis: Long): Long =
        Instant.ofEpochMilli(nowMillis).atZone(MarketClock.ZONE).toLocalDate().toEpochDay()

    /**
     * Fresh entries first — a name new to a list is the news — then the longest-held, one
     * line per symbol so a name matching five scans does not fill the shade.
     */
    fun lines(hits: List<ScanHit>, max: Int = MAX_LINES): List<String> =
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
                Triple(own.any { it.fresh }, own.size, "$symbol · $names$extra$doubt")
            }
            .sortedWith(compareBy({ !it.first }, { -it.second }))
            .take(max)
            .map { it.third }
}

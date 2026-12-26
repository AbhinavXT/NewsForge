package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase

/** Whether a kept live quote may still be scored on. */
object SnapshotFreshness {
    private const val MAX_AGE_MS = 5L * 60 * 1000

    /** A few minutes old at most, or taken since the last close while the market is shut. */
    fun usable(takenAtMillis: Long, nowMillis: Long): Boolean =
        nowMillis - takenAtMillis <= MAX_AGE_MS ||
            MarketClock.phase(nowMillis) != MarketPhase.OPEN && takenAtMillis >= MarketClock.lastCloseMillis(nowMillis)

    /** A list of scores made at [scoredAtMillis] is to be made afresh, not carried on: old, or from before the last close. */
    fun listOutOfDate(scoredAtMillis: Long, nowMillis: Long): Boolean =
        nowMillis - scoredAtMillis > MAX_AGE_MS || scoredAtMillis < MarketClock.lastCloseMillis(nowMillis)
}

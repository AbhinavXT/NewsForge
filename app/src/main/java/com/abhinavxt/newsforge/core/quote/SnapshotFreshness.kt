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
}

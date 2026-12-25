package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.PositionSnapshot
import com.abhinavxt.newsforge.core.notify.WatchSource
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.data.db.ScreenResultDao
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The watchlist rows the broker account owns, and the one-time hand-over of the rows and
 * screen chips an older version took from a computer.
 */
class PositionRows(
    private val watchlistDao: WatchlistDao,
    private val screenDao: ScreenResultDao,
    private val isAdopted: () -> Boolean,
    private val setAdopted: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /**
     * Once ever: old DESK rows become ordinary follows and old chips go. Must run before
     * anything else writes either. Safe to repeat if it stops before being marked done.
     */
    suspend fun adoptOld() = lock.withLock {
        if (isAdopted()) return@withLock
        watchlistDao.moveSource(WatchSource.DESK.name, WatchSource.MANUAL.name, WatchTier.WATCHING.name)
        screenDao.clear()
        setAdopted()
    }

    /** Replaces every broker row with [snapshot]; rows followed by hand are untouched. */
    suspend fun replace(snapshot: PositionSnapshot) {
        adoptOld()
        val at = snapshot.takenAtMillis ?: clock()
        watchlistDao.replaceSource(
            source = WatchSource.DESK.name,
            entries = snapshot.tiers.map { (symbol, tier) ->
                WatchlistEntity(
                    symbol = symbol,
                    source = WatchSource.DESK.name,
                    addedAt = at,
                    tier = tier.name,
                    weight = snapshot.weights[symbol],
                )
            },
        )
    }
}

package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.FollowedBackup
import com.abhinavxt.newsforge.core.backup.FollowedRecord
import com.abhinavxt.newsforge.core.notify.WatchSource
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.SymbolAlertEntity
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity

/** The stocks followed by hand and their alert levels, for the backup file. */
class FollowedStocks(
    private val watchlistDao: WatchlistDao,
    private val symbolAlertDao: SymbolAlertDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun export(): String {
        val followed = watchlistDao.entriesFrom(WatchSource.MANUAL.name).associateBy { it.symbol }
        val levels = symbolAlertDao.all().associate { it.symbol to it.level }
        return FollowedBackup.encode(
            (followed.keys + levels.keys).sorted().map {
                FollowedRecord(it, followed[it]?.tier, followed[it]?.addedAt ?: 0L, levels[it])
            },
        )
    }

    /** Adds what is not here and changes nothing that is. Returns how many stocks were newly followed. */
    suspend fun restore(raw: String): Int {
        val missing = FollowedBackup.missing(
            restored = FollowedBackup.decode(raw),
            followedHere = watchlistDao.entriesFrom(WatchSource.MANUAL.name).mapTo(HashSet()) { it.symbol },
            levelledHere = symbolAlertDao.all().mapTo(HashSet()) { it.symbol },
        )
        val follows = missing.mapNotNull { record ->
            record.tier?.let { WatchlistEntity(record.symbol, WatchSource.MANUAL.name, record.addedAt, it) }
        }
        if (follows.isNotEmpty()) watchlistDao.addAll(follows)
        for (record in missing) {
            record.alert?.let { symbolAlertDao.set(SymbolAlertEntity(record.symbol, it, clock())) }
        }
        return follows.size
    }
}

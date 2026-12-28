package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.FollowedBackup
import com.abhinavxt.newsforge.core.backup.FollowedRecord
import com.abhinavxt.newsforge.core.notify.WatchSource
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.SymbolAlertEntity
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity

/** What a restore added, and how many follows it left out as too many. */
data class FollowedRestore(val stocks: Int = 0, val alerts: Int = 0, val leftOut: Int = 0)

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

    /**
     * Adds what is not here and changes nothing that is. One transaction, so a restore that
     * fails leaves the phone as it was, and nothing set meanwhile is read as absent.
     */
    suspend fun restore(raw: String): FollowedRestore {
        val records = FollowedBackup.decode(raw)
        val overCap = FollowedBackup.overCap(records)
        var result = FollowedRestore()
        watchlistDao.inOneTransaction {
            val followedHere = watchlistDao.entriesFrom(WatchSource.MANUAL.name).mapTo(HashSet()) { it.symbol }
            val missing = FollowedBackup.missing(
                restored = records.filter { it.symbol !in overCap },
                followedHere = followedHere,
                levelledHere = symbolAlertDao.all().mapTo(HashSet()) { it.symbol },
            )
            val follows = missing.mapNotNull { record ->
                record.tier?.let { WatchlistEntity(record.symbol, WatchSource.MANUAL.name, record.addedAt, it) }
            }
            if (follows.isNotEmpty()) watchlistDao.addMissing(follows)
            val alerts = missing.mapNotNull { record ->
                record.alert?.let { SymbolAlertEntity(record.symbol, it, clock()) }
            }
            alerts.forEach { symbolAlertDao.setMissing(it) }
            result = FollowedRestore(follows.size, alerts.size, overCap.count { it !in followedHere })
        }
        return result
    }
}

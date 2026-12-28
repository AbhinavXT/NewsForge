package com.abhinavxt.newsforge.core.backup

import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import java.util.Locale

/**
 * One stock as the reader set it up, as it appears in a backup file.
 *
 * [tier] is null for a company that has its own alert level and is not followed by hand,
 * [alert] is null where the level is the default. Both are kept as written rather than
 * parsed, so that a tier from a newer build survives a round trip through this one.
 */
data class FollowedRecord(
    val symbol: String,
    val tier: String? = null,
    val addedAt: Long = 0L,
    val alert: String? = null,
)

/**
 * The followed stocks as text, one per line, and what a restore takes of them.
 *
 * Only what the reader chose travels: rows followed by hand and company alert levels. The
 * broker's rows are a snapshot of the account and are written again by the next one.
 */
object FollowedBackup {

    /** Its name in [FeedBackup.BOOKS_KEY]; a build that does not know it passes over it. */
    const val NAME: String = "watchlist"

    fun encode(records: List<FollowedRecord>): String = records.joinToString("\n") {
        listOf(it.symbol, it.tier.orEmpty(), it.addedAt.toString(), it.alert.orEmpty()).joinToString("\t")
    }

    /** Lines without a symbol are dropped; fields a later build appends are ignored. */
    fun decode(raw: String): List<FollowedRecord> = raw.lines().mapNotNull { line ->
        val fields = line.split('\t').map { it.trim() }
        val symbol = fields[0].uppercase(Locale.US)
        val tier = fields.getOrNull(1)?.takeIf { it.isNotEmpty() }
        val alert = fields.getOrNull(3)?.takeIf { it.isNotEmpty() }
        if (symbol.isEmpty() || (tier == null && alert == null)) return@mapNotNull null
        FollowedRecord(symbol, tier, fields.getOrNull(2)?.toLongOrNull() ?: 0L, alert)
    }.distinctBy { it.symbol }

    /**
     * What of [restored] this phone lacks. A stock followed by hand here, or given its own
     * alert level here, keeps both as they are: the default level is stored as nothing, so
     * a followed stock with no level of its own has chosen the default.
     *
     * An alert level this build does not know is left out, which leaves the default.
     */
    fun missing(
        restored: List<FollowedRecord>,
        followedHere: Set<String>,
        levelledHere: Set<String>,
    ): List<FollowedRecord> = restored.mapNotNull { record ->
        if (record.symbol in followedHere) return@mapNotNull null
        val alert = record.alert?.takeIf { name ->
            record.symbol !in levelledHere && CompanyAlertLevel.entries.any { it.name == name }
        }
        record.copy(alert = alert).takeIf { it.tier != null || it.alert != null }
    }
}

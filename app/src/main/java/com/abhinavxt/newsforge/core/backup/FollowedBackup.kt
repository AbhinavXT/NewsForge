package com.abhinavxt.newsforge.core.backup

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.WatchTier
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

    /** The most followed stocks one file can bring; far past any list kept by hand. */
    const val MAX_FOLLOWS: Int = 500

    fun encode(records: List<FollowedRecord>): String = records.joinToString("\n") {
        listOf(it.symbol, it.tier.orEmpty(), it.addedAt.toString(), it.alert.orEmpty()).joinToString("\t")
    }

    /**
     * Lines without a symbol are dropped; fields a later build appends are ignored. Lines
     * for the same symbol are merged.
     */
    fun decode(raw: String): List<FollowedRecord> = raw.lines().mapNotNull { line ->
        val fields = line.split('\t').map { it.trim() }
        val symbol = fields[0].uppercase(Locale.US)
        val tier = fields.getOrNull(1)?.takeIf { it.isNotEmpty() }
        val alert = fields.getOrNull(3)?.takeIf { it.isNotEmpty() }
        if (symbol.isEmpty() || (tier == null && alert == null)) return@mapNotNull null
        SymbolRenames.isOld(symbol) to
            FollowedRecord(SymbolRenames.current(symbol), tier, fields.getOrNull(2)?.toLongOrNull() ?: 0L, alert)
        // The new name's line first, so that its alert level is the one taken.
    }.sortedBy { it.first }.map { it.second }.groupBy { it.symbol }.values.map(::merge)

    /** The strongest tier, with the time it was added, and the first alert level given. */
    private fun merge(lines: List<FollowedRecord>): FollowedRecord {
        val followed = lines.filter { it.tier != null }
            .maxByOrNull { line -> WatchTier.entries.firstOrNull { it.name == line.tier }?.order ?: -1 }
        return (followed ?: lines.first()).copy(alert = lines.firstNotNullOfOrNull { it.alert })
    }

    /** The symbols [restored] follows beyond [MAX_FOLLOWS]; a restore takes nothing of them. */
    fun overCap(restored: List<FollowedRecord>): Set<String> =
        restored.filter { it.tier != null }.drop(MAX_FOLLOWS).mapTo(HashSet()) { it.symbol }

    /**
     * What of [restored] this phone lacks: the follow of a stock not followed by hand here,
     * and the alert level of one with no level of its own here. The phone's own tier and
     * level are never changed.
     *
     * An alert level this build does not know is left out, which leaves the default.
     */
    fun missing(
        restored: List<FollowedRecord>,
        followedHere: Set<String>,
        levelledHere: Set<String>,
    ): List<FollowedRecord> = restored.mapNotNull { record ->
        val tier = record.tier?.takeIf { record.symbol !in followedHere }
        val alert = record.alert?.takeIf { name ->
            record.symbol !in levelledHere && CompanyAlertLevel.entries.any { it.name == name }
        }
        record.copy(tier = tier, alert = alert).takeIf { tier != null || alert != null }
    }
}

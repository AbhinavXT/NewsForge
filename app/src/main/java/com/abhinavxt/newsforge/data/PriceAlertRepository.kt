package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.data.db.PriceAlertDao
import com.abhinavxt.newsforge.data.db.PriceAlertEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A price alert as the screens show it: armed, or fired and when. */
data class PriceAlertItem(
    val rule: PriceAlertRule,
    val triggeredAt: Long?,
    val triggeredPrice: Double?,
    /** Set on a share that has since split, so the level may no longer mean what it did. */
    val checkLevel: Boolean = false,
) {
    /** Waiting for the reader to confirm the level: it does not ring until then. */
    val paused: Boolean get() = checkLevel && triggeredAt == null
    val armed: Boolean get() = !checkLevel && triggeredAt == null
}

/** The price levels the reader has asked to hear about. */
class PriceAlertRepository(
    private val dao: PriceAlertDao,
    private val clock: () -> Long = System::currentTimeMillis,
    private val splitAlerts: SplitAlerts? = null,
) {

    fun alertsFor(symbol: String): Flow<List<PriceAlertItem>> =
        dao.observeFor(symbol).map { rows -> marked(rows.mapNotNull { it.toItem() }) }

    fun all(): Flow<List<PriceAlertItem>> = dao.observeAll().map { rows -> marked(rows.mapNotNull { it.toItem() }) }

    private fun marked(items: List<PriceAlertItem>): List<PriceAlertItem> {
        val split = splitAlerts?.ids().orEmpty()
        return items.map { if (it.rule.id in split) it.copy(checkLevel = true) else it }
    }

    /** The rules to check: every one not yet fired, less those paused for the reader to confirm. */
    suspend fun armed(): List<PriceAlertRule> {
        // Read first: opening the database is what writes the marks.
        val rows = dao.armed()
        return marked(rows.mapNotNull { it.toItem() }).filterNot { it.checkLevel }.map { it.rule }
    }

    /**
     * @param checkLevel puts back an alert that was paused, still paused.
     * @return the new alert's id.
     */
    suspend fun add(symbol: String, kind: PriceAlertKind, threshold: Double, checkLevel: Boolean = false): Long {
        val id = dao.add(
            PriceAlertEntity(
                symbol = symbol.uppercase(),
                kind = kind.name,
                threshold = threshold,
                createdAt = clock(),
            )
        )
        if (checkLevel) {
            splitAlerts?.add(listOf(id))
            // Writes nothing new, but the screens read the list again, now with the mark.
            dao.rearm(id)
        }
        return id
    }

    /** @return false when another poller already fired it, so it must not ring twice. */
    suspend fun markTriggered(id: Long, price: Double): Boolean =
        dao.markTriggered(id, clock(), price) > 0

    suspend fun remove(id: Long) {
        dao.remove(id)
        splitAlerts?.remove(id)
    }

    /** Arms [id] at its stored level, which also confirms a paused one. */
    suspend fun rearm(id: Long) {
        // The mark goes first, so that the screens read it gone when the row's write wakes them.
        splitAlerts?.remove(id)
        dao.rearm(id)
    }

    /** A kind this build does not know is skipped rather than guessed at. */
    private fun PriceAlertEntity.toItem(): PriceAlertItem? {
        val kind = PriceAlertKind.parse(kind) ?: return null
        return PriceAlertItem(PriceAlertRule(id, symbol, kind, threshold), triggeredAt, triggeredPrice)
    }
}

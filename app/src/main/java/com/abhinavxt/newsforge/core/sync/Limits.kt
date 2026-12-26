package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long each part of a tick may take. The parts that can hang on a price source run one after
 * another inside [TICK_MS], so together they must stay under it.
 */
object TickBudget {
    const val TICK_MS = 5L * 60 * 1000
    const val LIVE_QUOTES_MS = 60_000L
    const val ALERT_CONTEXT_MS = 10_000L
    /** Shared by every bar an indicator alert needs. */
    const val ALERT_BARS_MS = 60_000L
    /** For the market's ex-dates; past it, the list already held is used. */
    const val PRICE_EVENTS_MS = 5_000L
    const val BOARD_MS = 90_000L
    const val FOLLOWED_BARS_MS = 30_000L
    /** For one pass over the scan alerts while the market is open; the rest go first next time. */
    const val SCAN_ALERTS_MS = 30_000L
    /** After the close, when no live alert waits for them. */
    const val CLOSED_SCAN_ALERTS_MS = 120_000L
    /** For delivery files still arriving; they go on loading after it. */
    const val DELIVERY_MS = 20_000L

    /** For the newest daily files, which the scan digests read. */
    const val NEW_FILES_MS = 90_000L

    /** For the rest of a year of daily files once the sync is done: the next sync goes on from there. */
    private const val OLD_FILES_MS = 3L * 60 * 1000

    /** WorkManager stops a worker at ten minutes; this leaves it one. */
    private const val WORKER_MS = 9L * 60 * 1000

    /** What is left for the year's files after a sync that has run for [elapsed]. */
    fun oldFilesMillis(elapsed: Long): Long = (WORKER_MS - elapsed).coerceIn(0, OLD_FILES_MS)

    /** For the digests and what else follows the scan alerts in a sync. */
    private const val AFTER_ALERTS_MS = 2L * 60 * 1000

    /** For the scan alerts of a sync that has run for [elapsed]. */
    fun scanAlertsMillis(open: Boolean, elapsed: Long): Long =
        if (open) SCAN_ALERTS_MS else (WORKER_MS - AFTER_ALERTS_MS - elapsed).coerceIn(SCAN_ALERTS_MS, CLOSED_SCAN_ALERTS_MS)

    /** After the tick, outside its lock. */
    const val WARM_UP_MS = 60_000L
}

/** What a tick does with prices, in order. */
class QuoteSteps(
    val exchange: suspend () -> Unit,
    val live: suspend () -> Unit,
    val priceAlerts: suspend () -> Unit,
    val indicatorAlerts: suspend () -> Unit,
    val paper: suspend () -> Unit,
)

/** Live quotes are a stock at a time, so they are cut off and the alerts judged on the prices held. */
suspend fun quotePass(steps: QuoteSteps, liveMillis: Long = TickBudget.LIVE_QUOTES_MS) {
    steps.exchange()
    withTimeoutOrNull(liveMillis) { steps.live() }
    steps.priceAlerts()
    steps.indicatorAlerts()
    steps.paper()
}

/**
 * Rings every hit, however slow the extra detail is: [describe] shares one limit across the hits,
 * and whatever it has not reached rings without. Each [ring] cannot be cancelled halfway, so a hit
 * is never recorded as sent and left unrung. A hit reached while [on] is false is not rung at all.
 */
suspend fun <T> ringEach(
    hits: List<T>,
    describeMillis: Long = TickBudget.ALERT_CONTEXT_MS,
    describe: suspend (T) -> T,
    on: () -> Boolean = { true },
    ring: suspend (T) -> Unit,
) {
    val ready = hits.toMutableList()
    withTimeoutOrNull(describeMillis) { for (i in hits.indices) ready[i] = describe(hits[i]) }
    for (hit in ready) if (on()) withContext(NonCancellable) { ring(hit) }
}

/**
 * Fetches for [keys] until the time runs out, least recently tried first so one that hangs does
 * not stay ahead of the rest.
 *
 * @return only those that finished.
 */
suspend fun <K : Any, V> fetchWithin(
    limitMillis: Long,
    keys: List<K>,
    triedAt: MutableMap<K, Long>,
    clock: () -> Long = System::currentTimeMillis,
    fetch: suspend (K) -> V,
): Map<K, V> {
    val done = LinkedHashMap<K, V>()
    withTimeoutOrNull(limitMillis) {
        for (key in keys.sortedBy { triedAt[it] ?: 0L }) {
            triedAt[key] = clock()
            done[key] = fetch(key)
        }
    }
    return done
}

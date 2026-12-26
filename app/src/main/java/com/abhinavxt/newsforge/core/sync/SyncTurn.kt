package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How recent a successful sync makes the one queued at process start redundant. */
const val LAUNCH_GAP_MS = 10L * 60 * 1000

/**
 * Runs one sync at a time, and not at all when another has made it redundant: one succeeded while
 * this one waited, or, for the launch sync, within [LAUNCH_GAP_MS]. Retries always run.
 *
 * The time is kept only for a success: a failure, a retry or a cancellation clears it.
 *
 * @param sync calls its argument once it has succeeded.
 */
suspend fun <T> Mutex.syncTurn(
    periodic: Boolean,
    attempt: Int,
    lastSucceeded: () -> Long,
    setLastSucceeded: (Long) -> Unit,
    skipped: T,
    clock: () -> Long = System::currentTimeMillis,
    sync: suspend (succeeded: () -> Unit) -> T,
): T {
    val askedAt = clock()
    return withLock {
        val now = clock()
        val last = lastSucceeded()
        val redundant = attempt == 0 && (last in askedAt + 1..now || (!periodic && now - last in 0 until LAUNCH_GAP_MS))
        if (redundant) return@withLock skipped
        var ok = false
        try {
            sync { ok = true }
        } finally {
            setLastSucceeded(if (ok) clock() else 0L)
        }
    }
}

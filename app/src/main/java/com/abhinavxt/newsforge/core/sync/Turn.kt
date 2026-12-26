package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [block] alone under this lock, giving up after [limitMillis], the wait for the lock included.
 *
 * @return null when it gave up. A cancellation from outside still throws.
 */
suspend fun <T> Mutex.turn(limitMillis: Long, block: suspend () -> T): T? =
    withTimeoutOrNull(limitMillis) { withLock { block() } }

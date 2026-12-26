package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncTurnTest {

    private val lock = Mutex()
    private var now = 1_000_000_000L
    private var last = 0L
    private var runs = 0

    private suspend fun sync(periodic: Boolean = false, attempt: Int = 0, ok: Boolean = true) =
        lock.syncTurn(periodic, attempt, { last }, { last = it }, Unit, { now }) { succeeded ->
            runs++
            delay(10)
            now += 10
            if (ok) succeeded()
        }

    @Test
    fun aLaunchSyncIsSkippedOnlyAfterARecentSuccess() = runBlocking {
        sync()
        now += LAUNCH_GAP_MS - 1
        sync()
        assertEquals(1, runs)
        sync(periodic = true)
        sync(attempt = 1)
        assertEquals(3, runs)
        now += LAUNCH_GAP_MS
        sync()
        assertEquals(4, runs)
    }

    @Test
    fun aFailedSyncDoesNotStopTheNextLaunch() = runBlocking {
        sync()
        sync(periodic = true, ok = false)
        sync()
        assertEquals(3, runs)
    }

    @Test
    fun aCancelledSyncDoesNotStopTheNextLaunch() = runBlocking {
        last = now
        val started = CompletableDeferred<Unit>()
        val job = launch {
            lock.syncTurn(true, 0, { last }, { last = it }, Unit, { now }) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        job.cancelAndJoin()
        sync()
        assertEquals(1, runs)
    }

    @Test
    fun ofTwoStartingTogetherOnlyOneRunsInFull() = runBlocking {
        for (periodicFirst in listOf(true, false)) {
            runs = 0
            last = 0L
            val first = launch { sync(periodic = periodicFirst) }
            val second = launch { sync(periodic = !periodicFirst) }
            first.join()
            second.join()
            assertEquals(1, runs)
        }
    }

    @Test
    fun theSecondRunsWhenTheFirstFailed() = runBlocking {
        val first = launch { sync(ok = false) }
        val second = launch { sync(periodic = true) }
        first.join()
        second.join()
        assertEquals(2, runs)
    }
}

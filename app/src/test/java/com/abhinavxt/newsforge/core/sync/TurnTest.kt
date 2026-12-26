package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TurnTest {

    @Test
    fun aHungBlockIsGivenUpAndTheLockFreed() = runBlocking {
        val lock = Mutex()
        assertNull(lock.turn(20) { awaitCancellation() })
        assertFalse(lock.isLocked)
    }

    @Test
    fun oneRunsAtATime() = runBlocking {
        val lock = Mutex()
        val seen = ArrayList<String>()
        val first = launch { lock.turn(5_000) { seen += "a in"; delay(20); seen += "a out" } }
        val second = launch { lock.turn(5_000) { seen += "b in" } }
        first.join()
        second.join()
        assertEquals(listOf("a in", "a out", "b in"), seen)
    }

    @Test
    fun cancellationFromOutsideIsNotTakenForATimeout() = runBlocking {
        val lock = Mutex()
        val started = CompletableDeferred<Unit>()
        var returned = false
        val job = launch {
            lock.turn(60_000) { started.complete(Unit); awaitCancellation() }
            returned = true
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(returned)
        assertFalse(lock.isLocked)
    }
}

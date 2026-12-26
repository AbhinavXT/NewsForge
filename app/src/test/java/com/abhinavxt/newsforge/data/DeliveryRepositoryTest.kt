package com.abhinavxt.newsforge.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections

class DeliveryRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private val today = LocalDate.of(2026, 1, 9)
    private var now = today.atTime(20, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val asked: MutableList<LocalDate> = Collections.synchronizedList(ArrayList())
    private var answer: suspend (LocalDate) -> DayFile = { file() }

    private fun file() = DayFile.Csv("SYMBOL,SERIES,DELIV_QTY,DELIV_PER,CLOSE_PRICE,PREV_CLOSE\nX,EQ,10,40,100,99\n")

    private fun repository() = DeliveryRepository({ asked += it; answer(it) }, folder.root, CoroutineScope(Dispatchers.Default), { now })

    /** A weekday the app's list does not know as a holiday. */
    private val holiday = LocalDate.of(2025, 12, 25)

    @Test fun `a day with no file before one that has is not a session, and is remembered`() = runBlocking {
        answer = { if (it == holiday) DayFile.Absent else file() }
        val files = repository().sessions()
        assertEquals(setOf(holiday), files.closed)
        assertEquals(22, files.days.size)
        assertFalse(files.loading)
        asked.clear()
        assertEquals(setOf(holiday), repository().sessions().closed)
        assertEquals(emptyList<LocalDate>(), asked.toList())
    }

    @Test fun `the newest day without a file yet, and a failed one, stay sessions`() = runBlocking {
        val failed = LocalDate.of(2026, 1, 6)
        answer = { if (it == today) DayFile.Absent else if (it == failed) DayFile.Failed else file() }
        val files = repository().sessions()
        assertEquals(emptySet<LocalDate>(), files.closed)
        assertEquals(20, files.days.size)
    }

    @Test fun `only what is missing is asked again, with a growing wait`() = runBlocking {
        val gap = LocalDate.of(2026, 1, 6)
        answer = { if (it == gap) DayFile.Failed else file() }
        val repository = repository()
        repository.sessions()
        suspend fun after(millis: Long): List<LocalDate> {
            now += millis
            asked.clear()
            repository.sessions()
            return asked.toList()
        }
        assertEquals(emptyList<LocalDate>(), after(59_000))
        assertEquals(listOf(gap), after(1_000))
        assertEquals(emptyList<LocalDate>(), after(119_000))
        assertEquals(listOf(gap), after(1_000))
        answer = { file() }
        assertEquals(listOf(gap), after(240_000))
        assertEquals(emptyList<LocalDate>(), after(3_600_000))
    }

    @Test fun `after total failure the next caller asks nothing`() = runBlocking {
        answer = { DayFile.Failed }
        val repository = repository()
        assertFalse(repository.sessions().loading)
        assertEquals(22, asked.size)
        repository.sessions()
        assertEquals(22, asked.size)
    }

    @Test fun `callers share one load, and one giving up does not stop it`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val slow = LocalDate.of(2026, 1, 6)
        answer = { if (it == slow) gate.await(); file() }
        val repository = repository()
        withTimeout(10_000) {
            val limited = repository.sessions(waitMillis = 1_000)
            assertTrue(limited.loading)
            assertEquals(21, limited.days.size)
            val cancelled = launch { repository.sessions() }
            val waiting = async { repository.sessions() }
            yield()
            cancelled.cancelAndJoin()
            gate.complete(Unit)
            assertEquals(22, waiting.await().days.size)
            assertEquals(22, asked.size)
        }
    }
}

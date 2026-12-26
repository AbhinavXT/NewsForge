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
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale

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
        // One earlier day and today's, not the month.
        assertEquals(2, asked.size)
        repository.sessions()
        assertEquals(2, asked.size)
    }

    @Test fun `a server that is down costs two requests a run, also when the app restarts before each`() = runBlocking {
        answer = { DayFile.Failed }
        repeat(10) { repository().sessions() }
        assertEquals(20, asked.size)
        answer = { file() }
        assertEquals(22, repository().sessions().days.size)
    }

    @Test fun `an unlisted holiday as the first day asked does not stop the load`() = runBlocking {
        now = LocalDate.of(2025, 12, 26).atTime(20, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
        answer = { if (it == holiday) DayFile.Absent else file() }
        val files = repository().sessions()
        assertEquals(setOf(holiday), files.closed)
        assertEquals(22, files.days.size)
    }

    @Test fun `one bad load beside an unlisted holiday does not hold up the next`() = runBlocking {
        answer = { if (it == holiday || it < LocalDate.of(2025, 12, 11)) DayFile.Absent else file() }
        val repository = repository()
        // Every absent day has its turn, the ones further back too.
        repeat(6) { repository.sessions(); now += 3_600_000 }
        answer = { if (it == holiday) DayFile.Absent else file() }
        val files = repository.sessions()
        assertEquals(setOf(holiday), files.closed)
        assertEquals(22, files.days.size)
    }

    /** As NSE does: a day without a session gets the file of the session before it. */
    private fun dated(day: LocalDate) =
        "SYMBOL, SERIES, DATE1, PREV_CLOSE, CLOSE_PRICE, DELIV_QTY, DELIV_PER\nX, EQ, ${DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)}, 99, 100, 10, 40\n"

    @Test fun `another day's file is not taken for the day asked, whether a holiday or not out yet`() = runBlocking {
        val before = LocalDate.of(2026, 1, 8)
        answer = { DayFile.of(dated(if (it == holiday) it.minusDays(1) else if (it == today) before else it), it) }
        val files = repository().sessions()
        assertEquals(setOf(holiday), files.closed)
        assertFalse(today in files.days)
        assertEquals(before, files.days.keys.max())
        assertEquals(21, files.days.size)
    }

    @Test fun `a wrong day's file already on the phone is asked for again`() = runBlocking {
        val file = File(folder.root, "delivery").apply { mkdirs() }.resolve("$today.csv").apply { writeText(dated(today.minusDays(1))) }
        answer = { DayFile.of(dated(it), it) }
        val files = repository().sessions()
        assertTrue(today in asked)
        assertEquals(22, files.days.size)
        assertEquals(dated(today), file.readText())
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

    private fun closedFiles() = folder.root.walk().filter { it.name.endsWith(".none") }.toList()

    @Test fun `no answer from NSE makes a load ask without end`(): Unit = runBlocking {
        val servers = listOf<Triple<Int, Int, (LocalDate) -> DayFile>>(
            Triple(0, 5) { DayFile.Absent },
            Triple(1, 5) { if (it == today) file() else DayFile.Absent },
            Triple(0, 2) { DayFile.Csv("<html><body>Not found</body></html>") },
        )
        for ((held, requests, server) in servers) {
            answer = { server(it) }
            asked.clear()
            folder.root.listFiles()?.forEach { it.deleteRecursively() }
            val repository = repository()
            val files = withTimeout(5_000) { repository.sessions() }
            assertEquals(requests, asked.size)
            assertEquals(held, files.days.size)
            assertEquals(emptySet<LocalDate>(), files.closed)
            assertEquals(emptyList<File>(), closedFiles())
            assertFalse(files.loading)
            repository.sessions()
            assertEquals(requests, asked.size)
        }
    }

    @Test fun `more than three days without a file are failures, whichever round finds them`(): Unit = runBlocking {
        val gone = listOf(LocalDate.of(2026, 1, 6), holiday, LocalDate.of(2025, 12, 17))
        answer = { if (it in gone) DayFile.Absent else file() }
        assertEquals(gone.toSet(), repository().sessions().closed)
        assertEquals(25, asked.size)
        folder.root.listFiles()?.forEach { it.deleteRecursively() }
        asked.clear()
        answer = { if (it in gone || it < LocalDate.of(2025, 12, 11)) DayFile.Absent else file() }
        val files = withTimeout(5_000) { repository().sessions() }
        assertEquals(emptySet<LocalDate>(), files.closed)
        assertEquals(emptyList<File>(), closedFiles())
        assertTrue("${asked.size}", asked.size <= 30)
        assertEquals(asked.size, asked.toSet().size)
    }

    @Test fun `a day remembered as closed is asked again after a day, then after a week`(): Unit = runBlocking {
        answer = { if (it == holiday) DayFile.Absent else file() }
        repository().sessions()
        val start = now
        suspend fun at(days: Double): Boolean {
            now = start + (days * 86_400_000).toLong()
            asked.clear()
            // As after a restart: the file has to say when.
            repository().sessions()
            return holiday in asked
        }
        assertFalse(at(0.9))
        assertTrue(at(1.1))
        assertFalse(at(7.9))
        assertTrue(at(8.2))
        answer = { file() }
        assertTrue(at(15.3))
        val files = repository().sessions()
        assertEquals(emptySet<LocalDate>(), files.closed)
        assertTrue(holiday in files.days)
        assertEquals(emptyList<File>(), closedFiles())
    }

    @Test fun `a cache file is replaced whole, never written in place`(): Unit = runBlocking {
        val delivery = File(folder.root, "delivery").apply { mkdirs() }
        val broken = File(delivery, "$today.csv").apply { writeText("cut") }
        // A second name for the same file sees any write made in place.
        val witness = File(folder.root, "witness").also { Files.createLink(it.toPath(), broken.toPath()) }
        repository().sessions()
        assertEquals("cut", witness.readText())
        assertTrue(broken.readText().startsWith("SYMBOL"))
        assertTrue(delivery.list()!!.none { it.endsWith(".part") })
    }

    @Test fun `a scan the reader opens asks again after a minute, whatever the wait has grown to`(): Unit = runBlocking {
        answer = { DayFile.Failed }
        val repository = repository()
        repeat(10) { repository.sessions(); now += 3_600_000 }
        repository.sessions()
        asked.clear()
        now += 59_000
        repository.sessions(soon = true)
        assertEquals(0, asked.size)
        now += 1_000
        repository.sessions()
        assertEquals(0, asked.size)
        repository.sessions(soon = true)
        // Saturday by now, so there is no file of today to ask for beside the one that tells whether NSE is up.
        assertEquals(1, asked.size)
        answer = { file() }
        now += 60_000
        assertEquals(22, repository.sessions(soon = true).days.size)
    }
}

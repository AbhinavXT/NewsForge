package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.PriceLoad
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale

/** Sessions held with holes between them, and loads that are cut short. */
class SessionRunTest {

    @get:Rule val folder = TemporaryFolder()

    private fun at(day: LocalDate) = day.atTime(20, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private var now = at(LocalDate.of(2026, 9, 1))
    private val asked: MutableList<LocalDate> = Collections.synchronizedList(ArrayList())
    private var answer: suspend (LocalDate) -> DayFile = { DayFile.Csv(csv(it)) }

    private fun csv(day: LocalDate) =
        "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n" +
            "X, EQ, ${DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)}, 99, 98, 101, 97, 100, 1000, 10, 40\n"

    private fun files() = SessionFileRepository(File(folder.root, "sessions"), File(folder.root, "delivery"), { asked += it; answer(it) }, { now }, { now += it })
    private suspend fun barDays(files: SessionFileRepository) = files.bars(SessionFileRepository.KEEP).bars("X").map { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() }

    private fun sessions(from: LocalDate, count: Int) = generateSequence(from) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(count).toList()

    @Test fun `bars never jump over sessions that are not known`() = runBlocking {
        files().load(PriceLoad.ALL)
        now = at(LocalDate.of(2026, 11, 20))
        files().load(PriceLoad.FIRST)
        assertEquals(sessions(LocalDate.of(2026, 11, 20), 22).reversed(), barDays(files()))
    }

    @Test fun `a lost connection is tried again within minutes, by delivery at once`() = runBlocking {
        answer = { throw IOException("no route") }
        assertEquals(0, files().load(22))
        assertEquals(1, asked.size)
        answer = { DayFile.Csv(csv(it)) }
        now += 5 * 60_000
        val delivery = DeliveryRepository({ error("beside the queue") }, folder.root, CoroutineScope(Dispatchers.Default), files()) { now }
        assertEquals(22, delivery.sessions().days.size)
        assertEquals(30, files().load(30))
    }

    @Test fun `a file that delivery brought is told to those reading the bars`() = runBlocking {
        val files = files()
        files.ask(LocalDate.of(2026, 9, 1))
        assertEquals(1, files.version.value)
    }

    @Test fun `sessions of long ago are dropped however few are kept`() {
        val files = files()
        for (day in listOf(LocalDate.of(2024, 9, 2), LocalDate.of(2026, 8, 31), LocalDate.of(2026, 9, 1))) {
            files.write(SessionFile(day, listOf(SessionRow("X", "EQ", 98.0, 101.0, 97.0, 100.0, 1000.0, 10.0, 40.0, 99.0))))
        }
        assertEquals(listOf(LocalDate.of(2026, 8, 31), LocalDate.of(2026, 9, 1)), files.days())
    }

    @Test fun `a page's year of loading does not hold up another load`() = runBlocking {
        val reached = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        answer = { if (asked.size == 40) { reached.complete(Unit); gate.await() }; DayFile.Csv(csv(it)) }
        val files = files()
        val page = async(Dispatchers.Default) { files.load(PriceLoad.ALL) }
        reached.await()
        assertEquals(22, withTimeoutOrNull(20_000) { files.load(PriceLoad.FIRST) })
        gate.complete(Unit)
        assertEquals(PriceLoad.ALL, page.await())
    }

    @Test fun `a day proven closed does not break the run, one without an answer does`() = runBlocking {
        val holiday = LocalDate.of(2026, 8, 26)
        answer = { if (it == holiday) DayFile.OtherDay else DayFile.Csv(csv(it)) }
        assertEquals(22, files().load(22))
        assertEquals(22, files().run().size)
        File(folder.root, "sessions/$holiday.none").delete()
        assertEquals(listOf(27, 28, 31, 1), files().run().map { it.dayOfMonth })
    }

    @Test fun `a server without files closes no day because an older one is held`() = runBlocking {
        files().load(22)
        now = at(LocalDate.of(2026, 9, 4))
        answer = { DayFile.Absent }
        files().load(22)
        assertTrue(File(folder.root, "sessions").list()!!.none { it.endsWith(".none") })
        answer = { if (it == LocalDate.of(2026, 9, 4)) DayFile.Csv(csv(it)) else DayFile.Absent }
        now += 3_600_000
        files().load(22)
        // NSE sent today's, so it is answering, and it has none of the two days before.
        assertEquals(LocalDate.of(2026, 9, 4), files().run().last())
        assertEquals(24 - 1, files().run().size)
    }

    @Test fun `a damaged file ends the run where it was`() = runBlocking {
        files().load(22)
        File(folder.root, "sessions/2026-08-28.csv.gz").writeText("junk")
        assertEquals(listOf(LocalDate.of(2026, 8, 31), LocalDate.of(2026, 9, 1)), barDays(files()))
    }

    @Test fun `a stock back from a series not kept starts where it came back, a suspended one does not`() = runBlocking {
        val files = files()
        val days = sessions(LocalDate.of(2026, 9, 1), 20).reversed()
        fun row(symbol: String, previous: Double) = SessionRow(symbol, "EQ", 98.0, 101.0, 97.0, 100.0, 1000.0, 10.0, 40.0, previous)
        days.forEachIndexed { i, day ->
            val away = i in 5..14
            files.write(SessionFile(day, listOf(row("ALWAYS", 100.0)) + if (away) emptyList() else listOf(row("MOVED", if (i == 15) 140.0 else 100.0), row("HALTED", 100.0))))
        }
        val bars = files.bars(20)
        assertEquals(listOf(20, 5, 10), listOf("ALWAYS", "MOVED", "HALTED").map { bars.bars(it).size })
    }

    @Test fun `leaving Wi-Fi stops the year at the mobile limit`() = runBlocking {
        var unmetered = true
        answer = { if (asked.size == 30) unmetered = false; DayFile.Csv(csv(it)) }
        val limit = { if (unmetered) PriceLoad.ALL else PriceLoad.FIRST }
        assertEquals(30, files().load(PriceLoad.ALL, limit))
        assertEquals(30, asked.size)
        unmetered = true
        answer = { if (asked.size == 40) unmetered = false; DayFile.Csv(csv(it)) }
        assertEquals(40, files().load(PriceLoad.ALL, limit))
    }

    @Test fun `the wait after a lost connection grows, and ends when the phone is online or the reader asks`() = runBlocking {
        answer = { DayFile.NoAnswer }
        val waits = (1..6).map {
            files().load(22)
            val hold = files().hold()!!
            assertFalse(hold.refused)
            val wait = hold.until - now
            now = hold.until
            wait / 60_000
        }
        assertEquals(listOf(1L, 2L, 4L, 8L, 15L, 15L), waits)
        for (end in listOf(SessionFileRepository::online, SessionFileRepository::tryNow)) {
            files().load(22)
            end(files())
            assertNull(files().hold())
        }
        answer = { if (asked.size > 100) DayFile.NoAnswer else DayFile.Csv(csv(it)) }
        asked.clear()
        files().load(PriceLoad.ALL)
        assertEquals("an answer starts the waits afresh", 60_000L, files().hold()!!.until - now)
    }

    @Test fun `nobody cuts short a refusal, but files missing for days may be asked for again`() = runBlocking {
        answer = { DayFile.Refused }
        files().load(22)
        files().tryNow()
        files().online()
        assertEquals(Hold(now + 3_600_000, refused = true), files().hold())
        now += 3_600_000
        answer = { DayFile.Absent }
        val files = files()
        files.load(22)
        files.online()
        assertEquals(Hold(now + 3_600_000, refused = false), files.hold())
        files.tryNow()
        answer = { DayFile.Csv(csv(it)) }
        assertEquals(22, files.load(22))
    }

    @Test fun `a watched load stands still, says so, and goes on when the reader asks`() = runBlocking {
        answer = { if (asked.size > 10) DayFile.NoAnswer else DayFile.Csv(csv(it)) }
        val files = files()
        val states = files.whileWatched(flowOf(false)) { 22 }.stateIn(CoroutineScope(coroutineContext + Job()), SharingStarted.Eagerly, LoadState())
        withTimeout(60_000) {
            val held = states.first { it.hold != null }
            assertEquals(10 to 22, held.held.size to held.wanted)
            answer = { DayFile.Csv(csv(it)) }
            files.tryNow()
            assertNull(states.first { it.held.size == 22 }.hold)
        }
        coroutineContext.cancelChildren()
    }

    @Test fun `asking to go on while a stopped load is ending is not lost`() = runBlocking {
        answer = { if (asked.size > 10) DayFile.NoAnswer else DayFile.Csv(csv(it)) }
        val files = files()
        // The page shows the wait before the load has returned; the limit is asked for in between.
        var tapped = 0
        files.load(22, limit = { if (files.hold() != null) { tapped++; files.tryNow() }; 22 })
        assertEquals(1, tapped)
        assertNull(files.hold())
        answer = { DayFile.Csv(csv(it)) }
        assertEquals(22, files.load(22))
    }

    @Test fun `what a missing file says by its status`() {
        val said = listOf(null, -1, 200, 401, 403, 404, 408, 429, 500, 503, 400).map(DayFile::without)
        assertEquals(
            listOf(
                DayFile.Failed, DayFile.NoAnswer, DayFile.NoAnswer, DayFile.Refused, DayFile.Refused, DayFile.Absent,
                DayFile.NoAnswer, DayFile.Refused, DayFile.NoAnswer, DayFile.NoAnswer, DayFile.Failed,
            ),
            said,
        )
    }

    @Test fun `a file found damaged is asked for again, not taken for a page`() = runBlocking {
        val files = files()
        files.load(3)
        val day = files.run()[1]
        File(folder.root, "sessions/$day.csv.gz").writeText("junk")
        assertNull(files.read(day))
        assertEquals(3, files.load(3))
        assertNull(files.hold())
        assertEquals(2, asked.count { it == day })
    }
}

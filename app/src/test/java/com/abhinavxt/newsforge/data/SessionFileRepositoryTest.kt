package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale

class SessionFileRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private val today = LocalDate.of(2026, 1, 9)
    private var now = today.atTime(20, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val asked: MutableList<LocalDate> = Collections.synchronizedList(ArrayList())
    private val times = ArrayList<Long>()
    private var answer: suspend (LocalDate) -> DayFile = { DayFile.Csv(csv(it)) }

    private val sessions get() = File(folder.root, "sessions")
    private val old get() = File(folder.root, "delivery")

    private fun csv(day: LocalDate, symbol: String = "X") =
        "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n" +
            "$symbol, EQ, ${DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)}, 99, 98, 101, 97, 100, 1000, 10, 40\n"

    private fun session(day: LocalDate) = SessionFile(day, listOf(SessionRow("X", "EQ", 98.0, 101.0, 97.0, 100.0, 1000.0, 10.0, 40.0, 99.0)))

    private fun repository() = SessionFileRepository(sessions, old, { asked += it; times += now; answer(it) }, { now }, { now += it })

    private fun parts() = sessions.list().orEmpty().filter { it.endsWith(".part") }

    @Test fun `loads newest first, one a second, and says how far it is`() = runBlocking {
        val progress = ArrayList<Int>()
        assertEquals(22, repository().load(22) { got, wanted -> assertEquals(22, wanted); progress += got })
        assertEquals(today, asked.first())
        assertEquals(asked.sortedDescending(), asked)
        assertEquals((1..22).toList(), progress)
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 1000 })
        assertEquals(22, repository().days().size)
        assertEquals(emptyList<String>(), parts())
    }

    @Test fun `a refusal stops it, also after a restart, and it goes on from there an hour later`() = runBlocking {
        val refused = LocalDate.of(2026, 1, 5)
        answer = { if (it == refused) DayFile.Failed else DayFile.Csv(csv(it)) }
        assertEquals(4, repository().load(22))
        assertEquals(5, asked.size)
        asked.clear()
        assertEquals(4, repository().load(22))
        assertEquals(emptyList<LocalDate>(), asked.toList())
        now += 3_600_000
        answer = { DayFile.Csv(csv(it)) }
        assertEquals(22, repository().load(22))
        assertEquals(refused, asked.first())
        assertEquals(18, asked.size)
    }

    @Test fun `a load cut off half way goes on without asking again`() = runBlocking {
        answer = { if (asked.size > 10) throw kotlinx.coroutines.CancellationException("closed") else DayFile.Csv(csv(it)) }
        runCatching { repository().load(22) }
        asked.clear()
        answer = { DayFile.Csv(csv(it)) }
        assertEquals(22, repository().load(22))
        assertEquals(12, asked.size)
    }

    @Test fun `a day without a file is no session once an older one answers, asked again after a week`() = runBlocking {
        val holiday = LocalDate.of(2026, 1, 6)
        answer = { if (it == holiday || it == today) DayFile.Absent else DayFile.Csv(csv(it)) }
        assertEquals(5, repository().load(5))
        asked.clear()
        assertEquals(5, repository().load(5))
        // Today's may just not be out, so it is asked each time.
        assertEquals(listOf(today), asked.toList())
        now += 8L * 86_400_000
        asked.clear()
        answer = { DayFile.Csv(csv(it)) }
        repository().load(30)
        assertTrue(holiday in asked)
    }

    @Test fun `three days running without a file, or a page in place of one, stop it and close no day`() = runBlocking {
        for ((server, requests) in listOf<Pair<DayFile, Int>>(DayFile.Absent to 4, DayFile.Csv("<html></html>") to 1)) {
            folder.root.listFiles()?.forEach { it.deleteRecursively() }
            asked.clear()
            answer = { server }
            assertEquals(0, repository().load(22))
            assertEquals(requests, asked.size)
            assertTrue(sessions.list()!!.none { it.endsWith(".none") })
        }
    }

    @Test fun `another day's file is not kept`() = runBlocking {
        answer = { DayFile.Csv(csv(it.minusDays(1))) }
        assertEquals(0, repository().load(5))
        assertEquals(emptyList<LocalDate>(), repository().days())
    }

    @Test fun `a damaged or half-written file is asked for again`() = runBlocking {
        repository().load(3)
        val (cut, junk) = repository().days()
        val file = File(sessions, "$cut.csv.gz")
        file.writeBytes(file.readBytes().let { it.copyOf(it.size / 2) })
        File(sessions, "$junk.csv.gz").writeText("junk")
        val half = File(sessions, "2026-01-02.123.part").apply { writeText("half"); setLastModified(0) }
        assertEquals(1, repository().bars(3).sessions.size.let { repository().days().size })
        assertFalse(half.exists())
        asked.clear()
        assertEquals(3, repository().load(3))
        assertEquals(listOf(junk, cut), asked.toList())
        assertNull(repository().read(LocalDate.of(2026, 1, 2)))
    }

    @Test fun `copies delivery kept are converted and removed without a request`() = runBlocking {
        old.mkdirs()
        val days = listOf(today, today.minusDays(1))
        for (d in days) File(old, "$d.csv").writeText(csv(d))
        File(old, "2026-01-07.csv").writeText("cut")
        File(old, "2026-01-06.none").writeText("1 2 3")
        assertEquals(2, repository().load(2))
        assertEquals(emptyList<LocalDate>(), asked.toList())
        assertEquals(days.reversed(), repository().days())
        assertEquals(listOf("2026-01-06.none", "2026-01-07.csv"), old.list()!!.sorted())
    }

    @Test fun `only the newest sessions are kept`() {
        val repository = repository()
        val days = (0L..262L).map { today.minusDays(it) }
        days.forEach { assertTrue(repository.write(session(it))) }
        assertEquals(days.take(SessionFileRepository.KEEP).reversed(), repository.days())
    }

    @Test fun `bars are oldest first, of the asked stocks, and a missing session stays missing`() = runBlocking {
        val days = listOf(2L, 1L, 0L).map { today.minusDays(it) }
        val repository = repository()
        val both = session(days[0]).rows.single()
        repository.write(SessionFile(days[0], listOf(both, both.copy(symbol = "Y"))))
        repository.write(session(days[1]))
        repository.write(SessionFile(days[2], listOf(both, both.copy(symbol = "Y", close = 105.0), both.copy(symbol = "Z", open = Double.NaN))))
        val all = repository.bars(250)
        assertEquals(days, all.sessions)
        assertEquals(setOf("X", "Y"), all.symbols)
        assertEquals(listOf(SessionFile.openTime(days[0]), SessionFile.openTime(days[2])), all.bars("Y").map { it.openTimeMillis })
        assertEquals(105.0, all.bars("Y").last().close, 0.0)
        assertEquals(1000.0, all.bars("Y").last().volume, 0.0)
        assertEquals(setOf("Y"), repository.bars(1, setOf("Y")).symbols)
        assertEquals(1, repository.bars(1).bars("X").size)
        assertEquals(emptyList<Any>(), all.bars("Z"))
    }

    @Test fun `two readers and a loader at once`() = runBlocking {
        val repository = repository()
        val delivery = DeliveryRepository({ DayFile.Csv(csv(it)) }, folder.root, CoroutineScope(Dispatchers.Default), repository) { now }
        val loader = async(Dispatchers.Default) { repository.load(40) }
        val one = async(Dispatchers.Default) { delivery.sessions() }
        val two = async(Dispatchers.Default) { repeat(20) { repository.bars(40).symbols }; repository.bars(40) }
        assertEquals(40, loader.await())
        assertEquals(22, one.await().days.size)
        two.await()
        assertEquals(40, repository.bars(40).bars("X").size)
        assertEquals(emptyList<String>(), parts())
    }

    @Test fun `delivery reads the stored sessions and asks for none of them`() = runBlocking {
        val repository = repository()
        repository.load(22)
        val delivery = DeliveryRepository({ asked += it; DayFile.Failed }, folder.root, CoroutineScope(Dispatchers.Default), repository) { now }
        asked.clear()
        assertEquals(22, delivery.held().days.size)
        assertEquals(22, delivery.sessions().days.size)
        assertEquals(emptyList<LocalDate>(), asked.toList())
    }
}

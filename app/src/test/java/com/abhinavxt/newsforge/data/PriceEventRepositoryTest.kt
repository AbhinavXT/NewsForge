package com.abhinavxt.newsforge.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class PriceEventRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private var today = LocalDate.of(2026, 3, 10)
    private var hour = 10
    private val asked = ArrayList<Pair<LocalDate, LocalDate>>()
    private var market = listOf(row("OLD", LocalDate.of(2024, 6, 3)), row("ABC", LocalDate.of(2026, 3, 2)), row("SOON", LocalDate.of(2026, 3, 16)))
    private var answer: (LocalDate, LocalDate) -> List<Map<String, String?>>? = { from, to -> within(from, to) }

    private fun row(symbol: String, date: LocalDate) =
        mapOf("symbol" to symbol, "subject" to "Bonus 1:4", "exDate" to date.format(DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)))

    private fun within(from: LocalDate, to: LocalDate) = market.filter {
        LocalDate.parse(it["exDate"]!!, DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)) in from..to
    }

    private fun repository() = PriceEventRepository(
        { from, to -> asked += from to to; answer(from, to) },
        folder.root,
        { today.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() },
        minYearRows = 1,
    )

    private fun symbols(e: PriceEvents?) = e?.all?.map { it.symbol }

    @Test fun `two requests the first time, none again that day, even after a restart`() = runBlocking {
        val events = repository().events()!!
        assertEquals(
            listOf(today.minusYears(2) to today.minusYears(1), today.minusYears(1).plusDays(1) to today.plusDays(30)),
            asked,
        )
        assertEquals(listOf("OLD", "ABC", "SOON"), symbols(repository().events()))
        assertEquals(2, asked.size)
        assertEquals(today.minusYears(2) to today, events.from to events.to)
    }

    @Test fun `no event is told apart from not known`() = runBlocking {
        val events = repository().events()!!
        assertEquals(emptyList<Any>(), events.between("NONE", today.minusDays(5), today))
        assertNull(events.between("NONE", today, today.plusDays(1)))
        assertNull(events.between("NONE", today.minusYears(3), today))
        assertEquals(1, events.between("SOON", today, today.plusDays(10))!!.size)
    }

    @Test fun `the next day one request brings the recent part, and pruned coverage moves on`() = runBlocking {
        val repository = repository()
        repository.events()
        asked.clear()
        market = market + row("NEW", LocalDate.of(2026, 3, 20))
        today = today.plusDays(1)
        val events = repository.events()!!
        assertEquals(listOf(today.minusDays(31) to today.plusDays(30)), asked)
        assertEquals(listOf("OLD", "ABC", "SOON", "NEW"), symbols(events))
        assertEquals(today.minusYears(2) to today, events.from to events.to)
    }

    @Test fun `a failed, empty or cut-short answer keeps the old one and its date`() = runBlocking {
        val repository = repository()
        repository.events()
        val first = today
        for (bad in listOf<(LocalDate, LocalDate) -> List<Map<String, String?>>?>(
            { _, _ -> null },
            { _, _ -> emptyList() },
            { _, _ -> listOf(row("OTHER", LocalDate.of(2026, 3, 9))) },
        )) {
            today = today.plusDays(1)
            answer = bad
            val events = repository.events()!!
            assertEquals(listOf("OLD", "ABC", "SOON"), symbols(events))
            assertEquals(first, events.to)
        }
        assertEquals(first, repository().events()!!.to)
    }

    @Test fun `half a first answer is nothing, and it is asked again only after an hour`() = runBlocking {
        answer = { from, to -> if (from < today.minusYears(1)) within(from, to) else emptyList() }
        val repository = repository()
        assertNull(repository.events())
        assertNull(repository.events())
        assertEquals(2, asked.size)
        hour = 11
        answer = { from, to -> within(from, to) }
        assertNotNull(repository.events())
    }

    @Test fun `a damaged file counts as absent`() = runBlocking {
        repository().events()
        val file = File(folder.root, "price_events.txt")
        val good = file.readText()
        for (bad in listOf("", "rubbish", good.substringBeforeLast('\n'), good.replace("BONUS", "BON"))) {
            file.writeText(bad)
            asked.clear()
            assertNotNull(repository().events())
            assertEquals(2, asked.size)
        }
    }

    @Test fun `callers arriving together share one refresh`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val repository = PriceEventRepository({ from, to -> calls++; gate.await(); within(from, to) }, folder.root, minYearRows = 0)
        market = listOf(row("ABC", LocalDate.now().minusDays(3)))
        val a = async { repository.events() }
        val b = async { repository.events() }
        gate.complete(Unit)
        a.await()
        b.await()
        assertEquals(2, calls)
    }
}

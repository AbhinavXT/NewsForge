package com.abhinavxt.newsforge.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    // Shaped like the real answer: dividends on every day, few weeks ahead, in date order, around the price events.
    private var market = filler(2) + listOf(row("OLD", LocalDate.of(2024, 6, 3)), row("ABC", LocalDate.of(2026, 3, 2)), row("SOON", LocalDate.of(2026, 3, 16)))
    private var answer: (LocalDate, LocalDate) -> List<Map<String, String?>>? = { from, to -> within(from, to) }

    private fun row(symbol: String, date: LocalDate, subject: String = "Bonus 1:4") =
        mapOf("symbol" to symbol, "subject" to subject, "exDate" to date.format(DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)))

    private fun filler(perDay: Int, around: LocalDate = LocalDate.of(2026, 3, 10)) =
        generateSequence(around.minusYears(3)) { it.plusDays(1) }.takeWhile { it <= around.plusDays(14) }
            .flatMap { day -> List(perDay) { row("DIV$it", day, "Dividend - Rs 1 Per Share") } }.toList()

    private fun date(row: Map<String, String?>) = LocalDate.parse(row["exDate"]!!, DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US))

    private fun within(from: LocalDate, to: LocalDate) = market.filter { date(it) in from..to }.sortedBy { date(it) }

    private fun <T> firstPart(rows: List<T>) = rows.take(rows.size * 6 / 10)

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

    @Test fun `a slow answer gives the held list now and the new one to the next caller`() = runBlocking {
        val repository = repository()
        repository.events()
        today = today.plusDays(1)
        val slow = CompletableDeferred<Unit>()
        val late = PriceEventRepository({ from, to -> slow.await(); within(from, to) }, folder.root,
            { today.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() }, minYearRows = 1)
        val scope = CoroutineScope(Dispatchers.Default)
        assertEquals(today.minusDays(1), late.eventsWithin(300, scope)!!.to)
        slow.complete(Unit)
        assertEquals(today, late.eventsWithin(10_000, scope)!!.to)
    }

    @Test fun `an arriving list is announced, a held one is not`() = runBlocking {
        val first = repository()
        first.events()
        assertEquals(1, first.written.value)
        val second = repository()
        second.held()
        second.events()
        assertEquals(0, second.written.value)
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

    @Test fun `the price factor survives a restart, and a file from before it was kept is fetched again`() = runBlocking {
        market = market + row("RIGHT", LocalDate.of(2026, 3, 2), "Rights 1:9 @ Premium 91")
        repository().events()
        fun factors(e: PriceEvents?) = listOf("ABC", "RIGHT").map { s -> e!!.all.single { it.symbol == s }.factor }
        asked.clear()
        assertEquals(listOf(0.8, null), factors(repository().events()))
        assertEquals(0, asked.size)
        val file = File(folder.root, "price_events.txt")
        file.writeText(file.readText().replace(Regex("(BONUS|RIGHTS) \\S+ "), "$1 "))
        assertEquals(listOf(0.8, null), factors(repository().events()))
        assertEquals(2, asked.size)
    }

    @Test fun `callers arriving together share one refresh`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val repository = PriceEventRepository({ from, to -> calls++; gate.await(); within(from, to) }, folder.root, minYearRows = 0)
        market = filler(1, LocalDate.now())
        val a = async { repository.events() }
        val b = async { repository.events() }
        gate.complete(Unit)
        a.await()
        b.await()
        assertEquals(2, calls)
    }

    private fun nextDay() {
        today = today.plusDays(1)
    }

    @Test fun `the first part of a daily answer is refused and nothing moves`() = runBlocking {
        val repository = repository()
        repository.events()
        val first = today
        today = today.plusDays(1)
        answer = { from, to -> firstPart(within(from, to)) }
        assertEquals(first, repository.events()!!.to)
        // Thinned rather than cut: every month and the end are there, only the count tells.
        today = today.plusDays(1)
        answer = { from, to -> within(from, to).filterIndexed { i, _ -> i % 5 != 0 } }
        assertEquals(first, repository.events()!!.to)
        // Cut inside the last few days, after a week unopened: what was announced for them is missing.
        today = today.plusDays(7)
        answer = { from, _ -> within(from, today.minusDays(5)) }
        assertEquals(first, repository.events()!!.to)
    }

    @Test fun `the first part of a first answer is refused, however many rows it has`() = runBlocking {
        market = filler(6)
        for (cut in listOf(1, 2)) {
            var call = 0
            answer = { from, to -> within(from, to).let { if (++call == cut) firstPart(it) else it } }
            val repository = PriceEventRepository(
                { from, to -> answer(from, to) },
                folder.newFolder(),
                { today.atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() },
            )
            assertNull(repository.events())
        }
    }

    @Test fun `rows without a readable date or symbol make a bad answer only beyond a few percent`() = runBlocking {
        fun broken(rows: List<Map<String, String?>>, every: Int, key: String) =
            rows.mapIndexed { i, r -> if (i % every == 0) r + (key to "-".takeIf { key == "exDate" }) else r }
        for (key in listOf("exDate", "symbol")) {
            folder.root.listFiles()!!.forEach { it.delete() }
            answer = { from, to -> broken(within(from, to), 10, key) }
            assertNull(repository().events())
        }
        folder.root.listFiles()!!.forEach { it.delete() }
        answer = { from, to -> broken(within(from, to), 50, "exDate") }
        assertNotNull(repository().events())
    }

    @Test fun `a known event is kept when a later answer lacks it, and a moved one is on both dates`() = runBlocking {
        val repository = repository()
        repository.events()
        market = market.filter { it["symbol"] != "ABC" && it["symbol"] != "SOON" } + row("SOON", LocalDate.of(2026, 3, 18))
        nextDay()
        val events = repository.events()!!
        assertEquals(today, events.to)
        assertEquals(
            listOf("OLD" to LocalDate.of(2024, 6, 3), "ABC" to LocalDate.of(2026, 3, 2), "SOON" to LocalDate.of(2026, 3, 16), "SOON" to LocalDate.of(2026, 3, 18)),
            events.all.map { it.symbol to it.exDate },
        )
    }

    @Test fun `after days of refusals the smaller count is the new base and known events stay`() = runBlocking {
        repository().events()
        val first = today
        market = market.filter { it["symbol"] != "DIV1" && it["symbol"] != "ABC" }
        repeat(3) {
            nextDay()
            assertEquals(first, repository().events()!!.to)
        }
        nextDay()
        val events = repository().events()!!
        assertEquals(today, events.to)
        assertEquals(listOf("OLD", "ABC", "SOON"), symbols(events))
        nextDay()
        assertEquals(today, repository().events()!!.to)
    }

    @Test fun `failures are asked four times a day in all, across restarts`() = runBlocking {
        answer = { _, _ -> null }
        for (day in 1..2) {
            asked.clear()
            for (h in 0..23) {
                hour = h
                repository().events()
                repository().events()
            }
            assertEquals(4, asked.size)
            nextDay()
        }
    }

    @Test fun `an answer that ends before today covers only up to its last ex-date`() = runBlocking {
        answer = { from, to -> within(from, minOf(to, today.minusDays(5))) }
        val repository = repository()
        val events = repository.events()!!
        assertEquals(today.minusDays(5), events.to)
        assertNull(events.between("NONE", today, today))
        repository.events()
        assertEquals(2, asked.size)
    }

    @Test fun `newly listed dates do not hide rows lost since the last answer`() = runBlocking {
        val repository = repository()
        repository.events()
        val first = today
        today = today.plusDays(50)
        market = filler(2, today)
        answer = { from, to -> within(from, to).filterIndexed { i, r -> date(r) > first || i % 3 != 0 } }
        assertEquals(first, repository.events()!!.to)
    }

    @Test fun `refused answers that disagree do not become the new base`() = runBlocking {
        repository().events()
        val first = today
        answer = { from, to -> within(from, to).filterIndexed { i, _ -> i % 2 == 0 } }
        repeat(3) {
            nextDay()
            repository().events()
        }
        nextDay()
        answer = { from, to -> within(from, to).filterIndexed { i, _ -> i % 4 == 0 } }
        assertEquals(first, repository().events()!!.to)
    }

    @Test fun `an answer dated ahead of a corrected clock claims no day up to now`() = runBlocking {
        val real = today
        today = real.plusDays(10)
        repository().events()
        today = real
        answer = { _, _ -> null }
        val events = repository().events()!!
        assertEquals(events.from, events.to)
        assertNull(events.between("NONE", real, real))
    }

    @Test fun `a first answer whose second half fails is four requests a day, not eight`() = runBlocking {
        answer = { from, to -> if (from < today.minusYears(1)) within(from, to) else null }
        for (h in 0..23) {
            hour = h
            repository().events()
        }
        assertEquals(4, asked.size)
    }

    @Test fun `every kept answer is passed on whole, with the ex-dates it answers for`() = runBlocking {
        val heard = ArrayList<Triple<Set<String>, LocalDate, LocalDate>>()
        fun listening() = PriceEventRepository(
            { from, to -> asked += from to to; answer(from, to) }, folder.root,
            { today.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() },
            minYearRows = 1,
            seen = { rows, from, to -> heard += Triple(rows.mapTo(HashSet()) { it["symbol"]!! }, from, to) },
        )
        listening().events()
        assertEquals(today.minusYears(2) to today, heard.single().second to heard.single().third)
        assertEquals(setOf("OLD", "ABC", "SOON", "DIV0", "DIV1"), heard.single().first)
        today = today.plusDays(1)
        // Refused as short: nothing is heard.
        answer = { from, to -> firstPart(within(from, to)) }
        listening().events()
        assertEquals(1, heard.size)
        answer = { from, to -> within(from, to) }
        hour += 2
        listening().events()
        assertEquals(today.minusDays(31) to today, heard.last().second to heard.last().third)
    }

    @Test fun `a listener that fails changes nothing for the price events`() = runBlocking {
        val repository = PriceEventRepository(
            { from, to -> asked += from to to; answer(from, to) }, folder.root,
            { today.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() },
            minYearRows = 1,
            seen = { _, _, _ -> throw IllegalStateException("no") },
        )
        assertEquals(listOf("OLD", "ABC", "SOON"), symbols(repository.events()))
        assertEquals(1, repository.written.value)
        assertEquals(listOf("OLD", "ABC", "SOON"), symbols(repository().events()))
        assertEquals(2, asked.size)
    }
}

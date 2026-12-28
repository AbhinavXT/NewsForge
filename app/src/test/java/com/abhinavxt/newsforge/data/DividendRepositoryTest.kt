package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.data.net.ExtraJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

class DividendRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private val format = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US)
    private var today = LocalDate.of(2026, 3, 10)
    private var hour = 10
    private val asked = ArrayList<Pair<LocalDate, LocalDate>>()
    private var held: PriceEvents? = null
    private var version = 1L
    private var maxRows = 100
    private var market = daily()
    private var answer: () -> List<Map<String, String?>>? = { market }

    private fun row(symbol: String, date: LocalDate, subject: String = "Dividend - Rs 5 Per Share", broadcast: String? = null) =
        mapOf("symbol" to symbol, "subject" to subject, "exDate" to date.format(format), "series" to "EQ", "caBroadcastDate" to broadcast)

    // A row a day, as the check for a whole answer expects.
    private fun daily() = generateSequence(LocalDate.of(2024, 12, 1)) { it.plusDays(1) }.takeWhile { it <= LocalDate.of(2026, 4, 1) }
        .map { row("FILL", it, "Annual General Meeting") }.toList()

    private fun repository() = DividendRepository(
        { from, to -> asked += from to to; answer() },
        folder.root,
        { held },
        version,
        { today.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() },
        minYearRows = 1,
        maxRows = maxRows,
    )

    private fun prices(vararg events: PriceEvent) = PriceEvents(today.minusYears(2), today, events.toList())

    private fun day(month: Int, day: Int) = LocalDate.of(2026, month, day)

    private fun amounts(symbol: String) = runBlocking {
        repository().events()!!.bySymbol[symbol]!!.payouts.map { it.exDate to it.perShare }
    }

    private fun hear(vararg rows: Map<String, String?>, from: LocalDate = today.minusDays(30)) = repository().seen(rows.toList(), from, today)

    @Test fun `nothing is asked or known before the price events were ever read`() = runBlocking {
        assertNull(repository().events())
        assertEquals(0, asked.size)
    }

    @Test fun `what is held is read without asking, even when it starts late`() = runBlocking {
        held = prices()
        hear(row("NEW", day(3, 2)))
        assertEquals(1, repository().held()!!.bySymbol["NEW"]!!.payouts.size)
        assertEquals(0, asked.size)
    }

    @Test fun `the first whole read through the hook needs no request of its own`() = runBlocking {
        held = prices()
        hear(row("ITC", day(2, 2)), from = today.minusYears(2))
        val book = repository().events()!!
        assertEquals(today.minusYears(2)..today, book.covered)
        assertEquals(0, asked.size)
    }

    @Test fun `a store that starts late asks for the year before, once`() = runBlocking {
        held = prices()
        hear(row("NEW", day(3, 2)))
        market = daily() + row("OLD", LocalDate.of(2025, 6, 3)) + row("NEW", day(3, 2))
        val book = repository().events()!!
        assertEquals(
            listOf(today.minusDays(400) to today.minusDays(200), today.minusDays(199) to today.plusDays(30)),
            asked,
        )
        assertTrue(asked.all { (from, to) -> ChronoUnit.DAYS.between(from, to) <= 365 })
        assertEquals(today.minusDays(400)..today, book.covered)
        assertEquals(setOf("NEW", "OLD"), book.bySymbol.keys)
        hour = 20
        repository().events()
        today = today.plusDays(1)
        repository().events()
        assertEquals(2, asked.size)
    }

    @Test fun `after three days without a whole answer nothing more is asked until an update`() = runBlocking {
        held = prices()
        hear(row("NEW", day(3, 2)))
        answer = { null }
        repeat(10) {
            for (h in 0..23) {
                hour = h
                repository().events()
            }
            today = today.plusDays(1)
        }
        assertEquals(3, asked.size)
        // The span stays short, so a company not listed is not known to pay nothing.
        assertTrue(repository().events()!!.covered!!.start > today.minusYears(1))
        version = 2
        answer = { market }
        market = daily() + row("NEW", day(3, 2))
        repository().events()
        assertEquals(5, asked.size)
    }

    @Test fun `half an answer claims nothing`() = runBlocking {
        held = prices()
        // A month with nothing in it, in the second half.
        answer = { market.filterNot { it["exDate"]!!.contains("Jan-2026") } }
        assertNull(repository().events())
        assertEquals(2, asked.size)
    }

    @Test fun `a revision of both amount and date counts once`() = runBlocking {
        hear(row("ITC", day(3, 12), "Dividend - Rs 5 Per Share"), row("FILL", day(3, 20), "Annual General Meeting"))
        hear(row("ITC", day(3, 16), "Dividend - Rs 6 Per Share"), row("FILL", day(3, 20), "Annual General Meeting"))
        assertEquals(listOf(day(3, 16) to 6.0), amounts("ITC"))
    }

    @Test fun `a missing row is dropped only where the next top-up asks again`() = runBlocking {
        val edge = today.minusDays(30)
        hear(row("OLD", edge.minusDays(1)), row("EDGE", edge), from = today.minusYears(2))
        hear(from = today.minusYears(2))
        assertEquals(setOf("OLD"), repository().events()!!.bySymbol.keys)
    }

    @Test fun `an older row an answer missed still gives way to its revision`() = runBlocking {
        hear(row("ITC", day(1, 5), "Dividend - Rs 5 Per Share"), from = today.minusYears(2))
        hear(row("ITC", day(1, 5), "Dividend - Rs 6 Per Share"), from = today.minusYears(2))
        assertEquals(listOf(day(1, 5) to 6.0), amounts("ITC"))
    }

    @Test fun `over the row cap the earliest days go and are no longer claimed`() = runBlocking {
        maxRows = 2
        hear(row("A", day(3, 2)), row("B", day(3, 3)), row("C", day(3, 4)), from = today.minusYears(2))
        val book = repository().events()!!
        assertEquals(setOf("B", "C"), book.bySymbol.keys)
        assertEquals(day(3, 3), book.covered!!.start)
    }

    @Test fun `a later fetch corrects the amount`() = runBlocking {
        hear(row("ITC", day(3, 2), "Dividend - Rs 5 Per Share"))
        hear(row("ITC", day(3, 2), "Dividend - Rs 6 Per Share"))
        assertEquals(listOf(day(3, 2) to 6.0), amounts("ITC"))
    }

    @Test fun `a later fetch moves the ex-date, earlier or later`() = runBlocking {
        hear(row("LATE", day(3, 2)), row("SOON", day(3, 6)))
        hear(row("LATE", day(3, 6)), row("SOON", day(3, 2)))
        assertEquals(listOf(day(3, 6) to 5.0), amounts("LATE"))
        assertEquals(listOf(day(3, 2) to 5.0), amounts("SOON"))
    }

    @Test fun `an amount put back is the newest again`() = runBlocking {
        val five = row("ITC", day(3, 2), "Dividend - Rs 5 Per Share")
        hear(five)
        hear(row("ITC", day(3, 2), "Dividend - Rs 6 Per Share"))
        hear(five)
        assertEquals(listOf(day(3, 2) to 5.0), amounts("ITC"))
    }

    @Test fun `the broadcast date outranks the order of arrival`() = runBlocking {
        val newer = row("ITC", day(3, 2), "Dividend - Rs 6 Per Share", "20-Feb-2026")
        hear(newer)
        hear(newer, row("ITC", day(3, 2), "Dividend - Rs 5 Per Share", "10-Feb-2026"))
        assertEquals(listOf(day(3, 2) to 6.0), amounts("ITC"))
    }

    @Test fun `a special is not a revision of a plain dividend, a final is`() = runBlocking {
        hear(row("ITC", day(3, 2)))
        hear(row("ITC", day(3, 2)), row("ITC", day(3, 2), "Special Dividend - Rs 20 Per Share"))
        assertEquals(setOf(5.0, 20.0), amounts("ITC").map { it.second }.toSet())
        hear(row("ITC", day(3, 2), "Final Dividend - Rs 7 Per Share"), row("ITC", day(3, 2), "Special Dividend - Rs 20 Per Share"))
        assertEquals(setOf(7.0, 20.0), amounts("ITC").map { it.second }.toSet())
    }

    @Test fun `an unstated amount stays unpriced and a part-stated one partial, after a reload too`() = runBlocking {
        hear(row("UNP", day(3, 2), "Dividend"), row("PART", day(3, 3), "Interim Dividend - Rs 4 Per Share & Special Dividend"))
        val book = repository().events()!!.bySymbol
        assertEquals(emptyList<Any>(), book["UNP"]!!.payouts)
        assertEquals(listOf(day(3, 2)), book["UNP"]!!.unpriced)
        assertTrue(book["PART"]!!.payouts.single().partial)
    }

    @Test fun `the saved answer reads back as it was parsed`() = runBlocking {
        val rows = ExtraJson.nseList(javaClass.getResourceAsStream("/nse/corporate-actions-dividends.json")!!.readBytes())
        today = day(12, 28)
        repository().seen(rows, today.minusYears(2), today)
        val read = repository().events()!!.bySymbol
        val parsed = Dividends.dividendRows(rows)
            .mapValues { (_, e) -> e.payouts.filter { it.exDate >= today.minusYears(2) } to e.unpriced }
            .filterValues { it.first.isNotEmpty() || it.second.isNotEmpty() }
        assertEquals(parsed, read.mapValues { (_, e) -> e.payouts to e.unpriced })
    }

    @Test fun `splits and bonuses come from the price events, a moved one once`() = runBlocking {
        held = prices(
            PriceEvent("ITC", day(2, 2), PriceAction.BONUS, 0.5),
            PriceEvent("ITC", day(2, 9), PriceAction.BONUS, 0.5),
            PriceEvent("ITC", day(1, 5), PriceAction.SPLIT, 0.2),
            PriceEvent("ITC", day(1, 6), PriceAction.DEMERGER),
        )
        hear(row("ITC", day(1, 2)), from = today.minusYears(2))
        val e = repository().events()!!.bySymbol["ITC"]!!
        assertEquals(listOf(day(1, 5) to 5.0, day(2, 9) to 2.0), e.factors)
        assertEquals(listOf(day(2, 9) to 2.0), e.bonuses)
        assertEquals(listOf(day(1, 6)), e.demergers)
    }

    @Test fun `a span apart from the held one does not claim the days between`() = runBlocking {
        hear(row("A", day(1, 5)), from = day(1, 1))
        today = day(6, 30)
        hear(row("B", day(6, 2)), from = day(6, 1))
        val book = repository().events()!!
        assertEquals(day(6, 1)..today, book.covered)
        assertEquals(setOf("A", "B"), book.bySymbol.keys)
    }

    @Test fun `a read stands for a few days, then no longer reaches today`() = runBlocking {
        hear(row("A", day(3, 2)), from = today.minusYears(2))
        val read = today
        today = read.plusDays(5)
        assertEquals(today, repository().events()!!.covered!!.endInclusive)
        today = read.plusDays(6)
        assertEquals(read, repository().events()!!.covered!!.endInclusive)
        today = read.minusDays(1)
        assertNull(repository().events())
    }

    @Test fun `rows over two years old are dropped`() = runBlocking {
        hear(row("GONE", day(3, 2)), from = today.minusYears(2))
        today = today.plusYears(2).plusDays(1)
        hear(row("HERE", today))
        assertEquals(setOf("HERE"), repository().events()!!.bySymbol.keys)
    }

    @Test fun `a damaged line is skipped and the span no longer claimed`() = runBlocking {
        hear(row("A", day(3, 2)), row("B", day(3, 3)), from = today.minusYears(2))
        val file = File(folder.root, "dividends.txt")
        file.writeText(file.readText().dropLast(4))
        assertNull(repository().events())
        // Asked for again, the good line stays and the lost one returns.
        held = prices()
        market = daily() + row("A", day(3, 2)) + row("B", day(3, 3))
        assertEquals(setOf("A", "B"), repository().events()!!.bySymbol.keys)
    }
}

package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.EventLookup
import com.abhinavxt.newsforge.core.scan.ScanBars
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random

/** A market with its own calendar, whose files carry the closes of the session before, as NSE's do. */
class SessionNeighbourTest {

    @get:Rule val folder = TemporaryFolder()

    private fun at(day: LocalDate, hour: Int = 20) = day.atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private val end = LocalDate.of(2026, 9, 10)
    private var now = at(end)
    private val asked = ArrayList<LocalDate>()

    /** Days the calendar has wrong, either way. */
    private var holidays = emptySet<LocalDate>()
    private var special = emptySet<LocalDate>()
    private fun open(day: LocalDate) = day in special || day.dayOfWeek < DayOfWeek.SATURDAY && day !in holidays
    private fun before(day: LocalDate) = generateSequence(day.minusDays(1)) { it.minusDays(1) }.first(::open)
    private fun real(to: LocalDate, count: Int) = generateSequence(to) { it.minusDays(1) }.filter(::open).take(count).toList().reversed()

    /** Stock [n] on [day]; two in a hundred do not move at all. */
    private fun close(n: Int, day: LocalDate) = if (n % 50 == 0) 100.0 else 100 + Math.floorMod((day.toEpochDay() * 7919 + n * 104729L) * 31, 1000L) / 100.0

    private fun csv(day: LocalDate) = buildString {
        append("SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n")
        val date = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)
        val last = before(day)
        for (n in 0 until 120) { val c = close(n, day); append("S$n, EQ, $date, ${close(n, last)}, $c, $c, $c, $c, 1000, 10, 40\n") }
    }

    private val healthy: (LocalDate) -> DayFile = { if (open(it)) DayFile.Csv(csv(it)) else DayFile.of(csv(before(it)), it) }
    private var answer: (LocalDate) -> DayFile = healthy
    private fun files() = SessionFileRepository(File(folder.root, "sessions"), File(folder.root, "delivery"), { asked += it; answer(it) }, { now }, { })

    @Test fun `a 404 on an unlisted holiday between files already held is no hole`() = runBlocking {
        val holiday = LocalDate.of(2026, 9, 8)
        holidays = setOf(holiday)
        answer = { if (it == holiday) DayFile.Absent else healthy(it) }
        // Everything else had come before, so nothing more shows that the server is answering.
        for (day in real(end, 30)) files().ask(day)
        assertEquals(30, files().load(30))
        assertEquals(real(end, 30), files().run())
        asked.clear()
        files().load(30)
        assertEquals(emptyList<LocalDate>(), asked)
    }

    @Test fun `another day's file served late does not close a session`() = runBlocking {
        val late = LocalDate.of(2026, 9, 9)
        answer = { if (it >= late) DayFile.of(csv(before(late)), it) else healthy(it) }
        now = at(end, 9)
        files().load(5)
        answer = { if (it == late) DayFile.of(csv(before(late)), it) else healthy(it) }
        now = at(end)
        files().load(5)
        assertEquals("a hole must end the run", listOf(end), files().run())
        answer = healthy
        now += 3_600_000
        assertEquals(5, files().load(5))
        assertEquals(real(end, 5), files().run().takeLast(5))
    }

    @Test fun `a weekend session is found by the hole it leaves, and its Sunday is asked for once`() = runBlocking {
        special = setOf(LocalDate.of(2026, 9, 5))
        assertEquals(10, files().load(10))
        assertEquals(real(end, 10), files().run())
        assertEquals(1, asked.count { it == LocalDate.of(2026, 9, 5) })
        asked.clear()
        now += 86_400_000L * 9
        files().load(10)
        assertTrue(asked.none { it.dayOfWeek >= DayOfWeek.SATURDAY })
    }

    @Test fun `a load that ends short waits longer each time`() = runBlocking {
        val gone = LocalDate.of(2026, 9, 8)
        answer = { if (it == gone) DayFile.Absent else healthy(it) }
        val waits = (1..4).map {
            files().load(10)
            val hold = files().hold()
            assertNotNull("no reason for stopping at ${files().run().size}", hold)
            (hold!!.until - now).also { now = hold.until } / 60_000
        }
        assertEquals(listOf(1L, 2L, 4L, 8L), waits)
        answer = healthy
        assertEquals(10, files().load(10))
        assertEquals(null, files().hold())
    }

    private fun bar(n: Int, day: LocalDate, scale: Double = 1.0) = (close(n, day) * scale).let { Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), it, it, it, it, 1000.0) }
    private fun day(bar: Candle) = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    @Test fun `an old stored history never keeps a stock from the files' session`() {
        val files = real(end, 22).map { bar(1, it) }
        val stored = real(LocalDate.of(2026, 8, 20), 250).map { bar(1, it) }
        val joined = ScanBars.of("S1", stored, files, null, now)
        assertEquals(end, day(joined.last()))
        assertTrue("${joined.size}", joined.size > 250)
        assertEquals(real(end, joined.size), joined.map(::day))
        // On another scale the two cannot be joined.
        val other = ScanBars.of("S1", stored.map { it.copy(close = it.close / 2) }, files, null, now)
        assertEquals(files, other)
        // Nor over sessions neither has.
        assertEquals(files, ScanBars.of("S1", stored.dropLast(20), files, null, now))
    }

    @Test fun `a stored bar restated for a later bonus is not put on files that are not`() {
        val files = real(LocalDate.of(2026, 9, 8), 22).map { bar(1, it) }
        val stored = listOf(bar(1, LocalDate.of(2026, 9, 9), scale = 0.5))
        val events: EventLookup = { symbol, from, to -> listOf(PriceEvent("S1", end, PriceAction.BONUS, 0.5)).filter { it.symbol == symbol && it.exDate in from..to } }
        assertEquals(files, ScanBars.of("S1", stored, files, events, now))
        // Without a listed event it is taken.
        assertEquals(23, ScanBars.of("S1", listOf(bar(1, LocalDate.of(2026, 9, 9))), files, { _, _, _ -> emptyList() }, now).size)
    }

    @Test fun `whatever the server does and the phone holds, no scan reads over a missing session`() {
        for (seed in 0L until 40) runBlocking {
            val random = Random(seed)
            folder.root.listFiles()!!.forEach { it.deleteRecursively() }
            val start = LocalDate.of(2026, 6, 1)
            val span = (0L..220).map { start.minusDays(60).plusDays(it) }
            holidays = span.filter { it.dayOfWeek < DayOfWeek.SATURDAY && random.nextInt(15) == 0 }.toSet()
            special = span.filter { it.dayOfWeek >= DayOfWeek.SATURDAY && random.nextInt(12) == 0 }.toSet()
            var today = start
            val trouble: (LocalDate) -> DayFile = { day ->
                when (random.nextInt(12)) {
                    0 -> DayFile.NoAnswer
                    1 -> DayFile.Absent
                    // The day's file is not out yet, or an old copy is served.
                    2 -> DayFile.of(csv(before(day)), day)
                    else -> if (!open(day) && random.nextBoolean()) DayFile.Absent else healthy(day)
                }
            }
            repeat(12) {
                now = at(today, if (random.nextInt(4) == 0) 9 else 20)
                answer = { if (it > today) error("the future") else trouble(it) }
                val files = files()
                if (random.nextBoolean()) files.ask(today.minusDays(random.nextInt(6).toLong()))
                files.load(5 + random.nextInt(20))
                val run = files.run()
                val told = "seed $seed on $today"
                if (run.isNotEmpty()) {
                    assertEquals(told, real(run.last(), run.size), run)
                    val held = files.bars(60).bars("S1")
                    val until = real(today, 40).let { it[random.nextInt(it.size)] }
                    // At times on another scale, as before a bonus was known.
                    val scale = if (random.nextInt(3) == 0) 0.5 else 1.0
                    val stored = real(until, 1 + random.nextInt(60)).map { bar(1, it, scale) }
                    val read = ScanBars.of("S1", stored, held, null, now)
                    assertEquals(told, real(day(read.last()), read.size), read.map(::day))
                    if (read.size > 1 && stored.size > 1) {
                        assertTrue(told, day(read.last()) >= run.last())
                        assertTrue(told, read.maxOf { it.close } / read.minOf { it.close } < 1.5)
                    }
                }
                today = today.plusDays(random.nextInt(9).toLong())
            }
            // A server in order heals all of it, a day off wrongly said to have no file after a week.
            answer = healthy
            today = today.plusDays(8)
            now = at(today) + 7_200_000
            repeat(3) { files().load(30); now += 3_600_000 }
            val to = if (open(today)) today else before(today)
            // A session on the newest weekend shows only in the file after it.
            assertEquals("seed $seed", real(files().run().last(), 30), files().run().takeLast(30))
            assertTrue("seed $seed", files().run().last() == to || to.dayOfWeek >= DayOfWeek.SATURDAY)
        }
    }

    @Test fun `a weekend session just inside the oldest day wanted is asked for`() = runBlocking {
        special = setOf(LocalDate.of(2026, 9, 5))
        assertEquals(5, files().load(5))
        assertEquals(real(end, 5), files().run().takeLast(5))
    }

    @Test fun `a file cut short is damaged, and asked for again later`() = runBlocking {
        val cut = LocalDate.of(2026, 9, 8)
        // A hundred stocks of a hundred and twenty still agree with the days around.
        answer = { if (it == cut) DayFile.Csv(csv(it).lines().take(101).joinToString("\n")) else healthy(it) }
        files().load(5)
        assertEquals(listOf(LocalDate.of(2026, 9, 9), end), files().run())
        answer = healthy
        now += 3_600_000
        asked.clear()
        assertEquals(5, files().load(5))
        assertTrue(cut in asked)
        assertEquals(120, files().read(cut)!!.rows.size)
    }

    @Test fun `a newest file cut short is not kept`() = runBlocking {
        answer = { if (it == end) DayFile.Csv(csv(it).lines().take(101).joinToString("\n")) else healthy(it) }
        files().load(5)
        assertEquals(real(before(end), 4), files().run().takeLast(4))
        assertEquals(null, files().read(end))
    }
}

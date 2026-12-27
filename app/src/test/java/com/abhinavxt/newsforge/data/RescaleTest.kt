package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.quote.NseHistory
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalTime
import java.util.Random
import kotlin.math.abs

/** A split sized by the gap, as older versions stored it, against the same history sized by the announced ratio. */
class RescaleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val exDay = LocalDate.of(2026, 12, 23)
    private val days = generateSequence(exDay.minusDays(800)) { it.plusDays(1) }.takeWhile { it <= exDay.plusDays(500) }.filter(MarketClock::isTradingDay).toList()

    private fun time(day: LocalDate, hour: Int = 0) = day.atTime(LocalTime.of(hour, 0)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun dayOf(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** Split by 20 on [exDay]: as traded, with the ex-day opening [open] from where the ratio puts it. */
    private fun traded(open: Double, factor: Double, base: Double) = days.mapIndexed { i, day ->
        val before = base + (i % 7) * base / 3_600
        val close = if (day < exDay) before else before * factor * (1 + open)
        val start = if (day == exDay) (base + ((i - 1) % 7) * base / 3_600) * factor * (1 + open) else close
        Candle(time(day), start, maxOf(start, close) * 1.01, minOf(start, close) * 0.99, close, if (day < exDay) 100.0 else 2_000.0)
    }

    /**
     * As the exchange shows a stock: prices on a 5-paisa tick moving up to 2 percent a session, volumes of no
     * pattern, the session before [exDay] closing at [last] and the ex-day opening at [exOpen].
     */
    private fun ticked(last: Double, exOpen: Double, seed: Long = 1): List<Candle> {
        val random = Random(seed)
        fun tick(price: Double) = Math.rint(price * 20) / 20
        val lastBefore = days.last { it < exDay }
        return days.map { day ->
            val level = if (day < exDay) last else exOpen
            val open = if (day == exDay) exOpen else tick(level * (1 + (random.nextDouble() - 0.5) * 0.02))
            val close = if (day == lastBefore) last else tick(level * (1 + (random.nextDouble() - 0.5) * 0.02))
            val wide = maxOf(0.05, tick(level * 0.01))
            Candle(time(day), open, maxOf(open, close) + wide, minOf(open, close) - wide, close, 1_000.0 + random.nextInt(90_000))
        }
    }

    private inner class World(
        open: Double = 0.03, val factor: Double = 0.05, val base: Double = 36_000.0,
        val raw: List<Candle> = traded(open, factor, base),
        /** Events listed besides the split. */
        more: List<PriceEvent> = emptyList(),
    ) {
        val events = PriceEvents(exDay.minusYears(2), exDay.plusDays(60), listOf(PriceEvent("AAA", exDay, PriceAction.SPLIT, factor)) + more)

        var now = time(exDay.plusDays(20), 20)
        var listed = true
        var complete = true
        var dies = false
        val asked = ArrayList<Int>()
        val dao = FinalBarsTest.Dao()
        val warmFile = folder.newFile()
        val rescaled = ArrayList<String>()
        var broker: List<Candle>? = null
        var refusing = false

        /** What the exchange gives: a top-up one window, a year four, more as many as hold them. */
        fun fetch(bars: Int): FetchedHistory {
            val windows = if (bars <= 50) 1 else if (bars <= 300) 4 else bars / 60 + 1
            repeat(windows) { asked += bars }
            if (dies) throw CancellationException("killed")
            if (refusing) return FetchedHistory(emptyList(), false)
            var got = raw.filter { it.openTimeMillis in now - windows * 91 * DAY..now }
            // A walk cut off keeps its newest windows.
            if (!complete) got = got.takeLast(40)
            val sized = HashMap<Long, Boolean>()
            val list = events.takeIf { listed }
            val adjusted = CorporateActions.adjustDays(got.map { NseHistory.Day(dayOf(it.openTimeMillis), it, null, "EQ") }, sized) { from, to -> list?.between("AAA", from, to).orEmpty() }
            return FetchedHistory(adjusted, complete, sized = sized)
        }

        fun repository() = CandleRepository(
            dao, clock = { now }, log = {}, warmFile = warmFile, whole = { _, bars -> fetch(bars) },
            events = { events.takeIf { listed } }, onRescaled = { rescaled += it }, broker = { _, _, _ -> broker },
        )

        /** What a version without the list stored on [day]: the last year, sized by the gap. */
        fun old(day: LocalDate, from: LocalDate = day.minusDays(360), leave: (LocalDate) -> Boolean = { false }) = runBlocking {
            val got = raw.filter { dayOf(it.openTimeMillis) in from..day && !leave(dayOf(it.openTimeMillis)) }
            dao.upsertAll(CorporateActions.adjust(got).map { CandleEntity("AAA", CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume) })
        }

        fun held() = dao.rows.value.values.sortedBy { it.openTimeMillis }

        /** Every held bar against what a first load with the list would have given. */
        fun assertFresh(note: String = "") {
            val truth = CorporateActions.adjust(raw, listed = { from, to -> events.between("AAA", from, to).orEmpty() }).associateBy { it.openTimeMillis }
            // Older bars are pruned, and no read reaches them.
            for (bar in held().filter { it.openTimeMillis >= now - CandleRepository.DAILY_KEEP_MS }) {
                val want = truth.getValue(bar.openTimeMillis)
                val off = listOf(bar.open to want.open, bar.high to want.high, bar.low to want.low, bar.close to want.close, bar.volume to want.volume).any { (a, b) -> abs(a / b - 1) > 1e-9 }
                assertTrue("$note ${dayOf(bar.openTimeMillis)} held ${bar.close}/${bar.volume}, fresh ${want.close}/${want.volume}", !off)
            }
        }
    }

    @Test
    fun `a top-up whose window starts a session before the ex-date restates all that is older`() = runBlocking {
        val w = World()
        w.old(exDay.plusDays(19))
        // 91 days back from now reaches the session before the ex-date and no further.
        w.now = time(exDay.minusDays(1).plusDays(91))
        w.repository().topUp("AAA")
        w.assertFresh()
        assertEquals(listOf("AAA"), w.rescaled)
    }

    @Test
    fun `a deep load stores the two years over bars sized by the gap`() = runBlocking {
        val w = World()
        w.old(exDay.plusDays(20))
        val before = w.held().size
        val bars = w.repository().deepDailyBars("AAA")
        assertTrue("$before ${bars.size}", bars.size > before)
        w.assertFresh()
    }

    @Test
    fun `a hole is filled over bars sized by the gap`() = runBlocking {
        val w = World()
        val hole = exDay.minusDays(200)..exDay.minusDays(110)
        w.old(exDay.plusDays(20)) { it in hole }
        w.repository().warm(listOf("AAA"), max = 4)
        assertTrue(w.held().any { dayOf(it.openTimeMillis) in hole })
        w.assertFresh()
    }

    @Test
    fun `a warm-up asks once for a history sized by the gap, four requests within a year`() = runBlocking {
        val w = World()
        w.listed = false
        w.repository().warm(listOf("AAA"), max = 4)
        assertEquals(w.raw.last { it.openTimeMillis < w.now }.close, w.held().last().close, 1e-9)
        w.asked.clear()
        w.now += DAY / 24
        w.repository().warm(listOf("AAA"), max = 4)
        assertTrue("${w.asked}", w.asked.none { it > 50 })
        w.listed = true
        w.repository().warm(listOf("AAA"), max = 4)
        assertEquals(4, w.asked.count { it > 50 })
        w.assertFresh()
        w.repository().warm(listOf("AAA"), max = 4)
        assertEquals(4, w.asked.count { it > 50 })
        assertEquals(listOf("AAA"), w.rescaled)
    }

    @Test
    fun `an ex-date beyond a year takes nine requests, a chart asks as a warm-up does`() = runBlocking {
        val w = World()
        w.now = time(exDay.plusDays(400), 9)
        w.old(exDay.plusDays(400), from = exDay.minusDays(200))
        w.repository().request("AAA", CandleInterval.DAY)
        assertEquals(6, w.asked.size)
        w.assertFresh()
    }

    @Test
    fun `cut off at any point the old bars stay whole and are asked for again`() = runBlocking {
        val w = World()
        w.old(exDay.plusDays(19))
        val old = w.held()
        w.complete = false
        w.repository().warm(listOf("AAA"), max = 4)
        assertEquals(old, w.held())
        w.complete = true
        w.dies = true
        w.now += DAY + 1
        runCatching { w.repository().request("AAA", CandleInterval.DAY, bars = 10) }
        assertEquals(old, w.held())
        w.dies = false
        w.now += DAY + 1
        w.repository().warm(listOf("AAA"), max = 4)
        w.assertFresh()
    }

    @Test
    fun `an ex-day that opened unmoved has nothing to repair and is not asked for`() = runBlocking {
        val w = World(open = 0.0)
        w.old(exDay.plusDays(20))
        repeat(3) {
            w.repository().warm(listOf("AAA"), max = 4)
            w.now += 40 * DAY
        }
        assertTrue("${w.asked}", w.asked.none { it > 50 })
        w.assertFresh()
    }

    @Test
    fun `bars already adjusted by the ratio are left alone`() = runBlocking {
        val w = World()
        w.repository().warm(listOf("AAA"), max = 4)
        w.asked.clear()
        w.repository().warm(listOf("AAA"), max = 4)
        assertTrue(w.asked.none { it > 50 })
        assertTrue(w.rescaled.isEmpty())
        // And a top-up without the list does not take them back to the gap.
        w.listed = false
        w.now = time(exDay.minusDays(1).plusDays(91))
        w.repository().topUp("AAA")
        w.assertFresh()
    }

    @Test
    fun `any order of syncs, loads, outages and kills ends as a fresh install does`() = runBlocking {
        for (seed in 0 until 150) {
            val random = Random(seed.toLong())
            val w = World(open = listOf(0.08, -0.06, 0.0, 0.2)[seed % 4], factor = listOf(0.05, 0.5, 0.2)[seed % 3])
            val start = exDay.plusDays(random.nextInt(40).toLong() - 10)
            if (seed % 5 != 0) {
                val gone = start.minusDays(random.nextInt(250).toLong()).let { it.minusDays(random.nextInt(90).toLong())..it }
                w.old(start, from = start.minusDays(if (random.nextBoolean()) 360 else 90)) { seed % 3 == 0 && it in gone }
            }
            w.now = time(start, 20)
            var repository = w.repository()
            val steps = ArrayList<String>()
            repeat(25) {
                w.listed = random.nextInt(3) > 0
                w.complete = random.nextInt(5) > 0
                w.dies = random.nextInt(8) == 0
                w.now += random.nextInt(5) * DAY + DAY / 3
                val step = random.nextInt(5)
                steps += "$step ${w.listed} ${w.complete} ${w.dies} ${dayOf(w.now)}"
                runCatching {
                    when (step) {
                        0 -> repository.topUp("AAA")
                        1 -> repository.deepDailyBars("AAA")
                        2 -> repository.warm(listOf("AAA"), max = 4)
                        3 -> repository.request("AAA", CandleInterval.DAY)
                        else -> repository = w.repository()
                    }
                }
            }
            w.listed = true
            w.complete = true
            w.dies = false
            repository = w.repository()
            repeat(4) {
                w.now += 2 * DAY
                repository.warm(listOf("AAA"), max = 4)
            }
            w.assertFresh("seed $seed $steps")
        }
    }

    @Test
    fun `the broker's bars are never rescaled, though an ex-day opened unmoved and a small bonus came since`() = runBlocking {
        val w = World(open = 0.0)
        // Zerodha's: whole volumes, restated for the split and for a later 1 for 10.
        val bonus = exDay.plusDays(10)
        val sent = CorporateActions.scaled(w.raw, listOf(time(exDay) to 20.0, time(bonus) to 1.1)).map { it.copy(volume = Math.rint(it.volume)) }
        w.dao.upsertAll(sent.filter { it.openTimeMillis < w.now }.map { CandleEntity("AAA", CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume) })
        val before = w.held()
        // The login has lapsed: only the exchange answers.
        w.repository().warm(listOf("AAA"), max = 4)
        assertEquals(before.filter { it.openTimeMillis < time(exDay) }, w.held().filter { it.openTimeMillis < time(exDay) })
        assertTrue(w.rescaled.isEmpty())
    }

    @Test
    fun `a repair by the broker is told of as one by the exchange is`() = runBlocking {
        val w = World()
        w.old(exDay.plusDays(20))
        w.broker = CorporateActions.scaled(w.raw.filter { it.openTimeMillis < w.now }, listOf(time(exDay) to 20.0))
        w.repository().warm(listOf("AAA"), max = 4)
        w.assertFresh()
        assertEquals(listOf("AAA"), w.rescaled)
    }

    @Test
    fun `an older file scaled by the gap does not undo a repair`() = runBlocking {
        val w = World()
        w.repository().warm(listOf("AAA"), max = 4)
        val file = CorporateActions.adjust(w.raw.filter { it.openTimeMillis < w.now }.takeLast(400))
        w.repository().keep("AAA", file)
        w.assertFresh()
        // And over nothing it is kept as it is, to be repaired like any other.
        val other = World()
        other.repository().keep("AAA", file)
        other.repository().warm(listOf("AAA"), max = 4)
        other.assertFresh()
    }

    @Test
    fun `a cheap stock is repaired whole`() = runBlocking {
        // Adjusted to about Rs 2, where a tick is more than the 3 percent the gap was out by.
        for (hole in listOf(false, true)) {
            val w = World(base = 40.0)
            w.old(exDay.plusDays(20)) { hole && it in exDay.minusDays(200)..exDay.minusDays(110) }
            w.repository().warm(listOf("AAA"), max = 4)
            w.assertFresh("hole $hole")
        }
    }

    @Test
    fun `a refused history is asked for less and less often, and after five times once a month`() = runBlocking {
        val w = World()
        w.old(exDay.plusDays(20))
        w.refusing = true
        val days = ArrayList<Int>()
        for (day in 0 until 80) {
            val before = w.asked.count { it > 50 }
            w.repository().warm(listOf("AAA"), max = 4)
            if (w.asked.count { it > 50 } > before) days += day
            w.now += DAY + 1
        }
        assertEquals(listOf(0, 1, 3, 7, 14, 44, 74), days)
    }

    @Test
    fun `a split whose gap came out whole is repaired, though its volumes stayed whole`() = runBlocking {
        // 1 for 10, opened at 90 from 990 and at 111 from 999: divided by 11 and by 9 where 10 was right.
        for ((last, open) in listOf(990.0 to 90.0, 999.0 to 111.0, 2_000.0 to 180.0)) {
            val w = World(factor = 0.1, raw = ticked(last, open))
            w.old(exDay.plusDays(20))
            val before = w.held().last { it.openTimeMillis < time(exDay) }
            assertEquals(last / (last / open), before.close, 1e-9)
            if (last != 2_000.0) assertEquals(Math.rint(before.volume), before.volume, 1e-9)
            w.repository().warm(listOf("AAA"), max = 4)
            w.assertFresh("$last to $open")
            assertEquals(listOf("AAA"), w.rescaled)
        }
    }

    @Test
    fun `the broker's bars on the paisa are never rescaled, though they open unmoved past a bonus the list lacks`() = runBlocking {
        val raw = ticked(990.0, 99.0)
        val w = World(factor = 0.1, raw = raw)
        // Restated for the split and a later 1 for 10, rounded to the paisa: the ex-day opens at the close before it.
        val sent = CorporateActions.scaled(raw, listOf(time(exDay) to 10.0, time(exDay.plusDays(10)) to 1.1))
            .map { it.copy(open = paisa(it.open), high = paisa(it.high), low = paisa(it.low), close = paisa(it.close), volume = Math.rint(it.volume)) }
        w.dao.upsertAll(sent.filter { it.openTimeMillis < w.now }.map { CandleEntity("AAA", CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume) })
        val at = w.held().indexOfFirst { it.openTimeMillis == time(exDay) }
        assertEquals(w.held()[at - 1].close, w.held()[at].open, 0.0)
        val before = w.held()
        repeat(3) {
            w.repository().warm(listOf("AAA"), max = 4)
            w.now += 2 * DAY
        }
        assertEquals(before.filter { it.openTimeMillis < time(exDay) }, w.held().filter { it.openTimeMillis < time(exDay) })
        assertTrue(w.rescaled.isEmpty())
    }

    @Test
    fun `a history sized by a ratio that is not whole, where the stock opened at it, is not asked for`() = runBlocking {
        // A 1:2 bonus, three shares for two, opened at exactly two thirds of the close before.
        val w = World(factor = 2.0 / 3, raw = ticked(150.0, 100.0))
        w.old(exDay.plusDays(20))
        repeat(3) {
            w.repository().warm(listOf("AAA"), max = 4)
            w.now += 2 * DAY
        }
        assertTrue("${w.asked}", w.asked.none { it > 50 })
        w.assertFresh()
        assertTrue(w.rescaled.isEmpty())
    }

    @Test
    fun `a close put right after a quote, or one session restated, is no change of scale`() = runBlocking {
        val w = World()
        w.now = time(exDay.plusDays(200), 20)
        val r = w.repository()
        val recent = w.raw.filter { it.openTimeMillis < w.now }.takeLast(40)
        r.keep("AAA", recent)
        // The newest two made from quotes 0.8 percent off the close, then the closes.
        r.keep("AAA", recent.dropLast(2) + recent.takeLast(2).map { it.copy(close = it.close * 1.008) })
        r.keep("AAA", recent)
        // An older session restated alone, as a source can.
        r.keep("AAA", recent.mapIndexed { i, b -> if (i == 20) b.copy(close = b.close * 1.008) else b })
        assertTrue(w.rescaled.isEmpty())
        // A change of scale moves them all.
        r.keep("AAA", recent.map { it.copy(open = it.open * 1.1, high = it.high * 1.1, low = it.low * 1.1, close = it.close * 1.1) })
        assertEquals(listOf("AAA"), w.rescaled)
    }

    @Test
    fun `a hole is filled the day the exchange answers again, however long it refused`() = runBlocking {
        val w = World()
        // Small enough that the bars left are a whole first load, which is not asked for again.
        val hole = exDay.minusDays(150)..exDay.minusDays(130)
        w.old(exDay.plusDays(20)) { it in hole }
        assertTrue(w.held().size >= CandleRepository.FIRST_LOAD_BARS)
        w.refusing = true
        repeat(20) {
            w.repository().warm(listOf("AAA"), max = 4)
            w.now += DAY + 1
        }
        w.refusing = false
        w.repository().warm(listOf("AAA"), max = 4)
        assertTrue(w.held().any { dayOf(it.openTimeMillis) in hole })
        w.assertFresh()
    }

    private fun paisa(price: Double) = Math.rint(price * 100) / 100

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}

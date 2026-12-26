package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.db.CandleDao
import com.abhinavxt.newsforge.data.db.CandleEntity
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.TreeMap

/** Stored histories with holes, over days of syncs a quarter of an hour apart, without Kite. */
class MendingTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** As the table is, but quick with hundreds of stocks. */
    private class Dao : CandleDao {
        val rows = HashMap<String, TreeMap<Long, CandleEntity>>()
        private fun of(symbol: String) = rows[symbol] ?: TreeMap()
        override fun observeSeries(symbol: String, interval: String, since: Long, limit: Int) = flow { emit(of(symbol).tailMap(since).values.take(limit)) }
        override fun observeMany(symbols: List<String>, interval: String, since: Long) = flow { emit(symbols.sorted().flatMap { of(it).tailMap(since).values }) }
        override suspend fun upsertAll(candles: List<CandleEntity>) = candles.forEach { rows.getOrPut(it.symbol) { TreeMap() }[it.openTimeMillis] = it }
        override suspend fun openTimesWithVolume(symbol: String, interval: String, since: Long) = of(symbol).tailMap(since).keys.toList()
        override suspend fun newestOpenTime(symbol: String, interval: String) = of(symbol).lastEntry()?.key
        override suspend fun count(symbol: String, interval: String) = of(symbol).size
        override suspend fun pruneOlderThan(interval: String, cutoff: Long) = 0
    }

    private val start = LocalDate.of(2026, 9, 28)
    private val all = generateSequence(start.minusDays(800)) { it.plusDays(1) }.takeWhile { it < start.plusDays(40) }.filter(MarketClock::isTradingDay)
        .map { Candle(it.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 100.0, 101.0, 99.0, 100.0, 10.0) }.toList()

    /** The stocks still with a hole at the end of each day, and what was asked in it. */
    private fun run(followed: Int, scanned: Int, holed: Int, days: Int): Pair<List<Int>, List<Int>> = runBlocking {
        val dao = Dao()
        val file = folder.newFile()
        var now = 0L
        var requests = 0
        val names = (1..followed).map { "F$it" }
        val others = (1..scanned).map { "S$it" }
        fun time(day: LocalDate) = day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        val hole = time(start.minusDays(200))..time(start.minusDays(110))
        val withHole = (names + others).shuffled(java.util.Random(1)).take(holed).toSet()
        for (name in names + others) dao.upsertAll(all.filter { it.openTimeMillis in time(start.minusDays(370)) until time(start) && !(name in withHole && it.openTimeMillis in hole) }
            .map { CandleEntity(name, CandleInterval.DAY.wireName, it.openTimeMillis, it.open, it.high, it.low, it.close, it.volume) })
        // The old version loaded each of them whole, as far as it knew.
        file.writeText((names + others).joinToString("\n") { "${time(start.minusDays(1))} ${time(start.minusDays(1))} 0 $it" })
        fun left() = withHole.count { name -> dao.rows.getValue(name).keys.none { it in hole } }
        val open = ArrayList<Int>()
        val took = ArrayList<Int>()
        for (d in 0 until days) {
            val day = start.plusDays(d.toLong())
            requests = 0
            // The process ends every night.
            val candles = CandleRepository(dao, clock = { now }, log = {}, warmFile = file, whole = { _, bars ->
                // A day's bar comes in the evening.
                val windows = if (bars <= 50) 1 else if (bars <= 300) 4 else bars / 60 + 1
                requests += windows
                FetchedHistory(all.filter { it.openTimeMillis in now - windows * 91 * 86_400_000L..now - 19 * 3_600_000L }, true)
            })
            for (quarter in 0 until 56) {
                now = LocalDateTime.of(day, java.time.LocalTime.of(8, 0)).plusMinutes(quarter * 15L).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
                candles.warm(names)
                if (others.isNotEmpty()) candles.warm(others, max = 6)
            }
            open += left()
            took += requests
        }
        open to took
    }

    @Test
    fun `holes heal in the background with few stocks and with many`() {
        for ((followed, scanned) in listOf(30 to 0, 200 to 0, 200 to 500)) {
            val (open, took) = run(followed, scanned, holed = 28, days = 4)
            assertEquals("$followed $scanned", 0, open[1])
            // Beside one request for each place of a run, only the repairs.
            assertTrue("$took", took.sum() <= 4 * 56 * (4 + if (scanned > 0) 6 else 0) + 28 * 5)
        }
    }

    @Test
    fun `over a month nothing is mended twice`() {
        val (open, took) = run(30, 0, holed = 28, days = 30)
        assertEquals(0, open.last())
        assertTrue("$took", took.drop(1).all { it <= 56 * 4 })
    }
}

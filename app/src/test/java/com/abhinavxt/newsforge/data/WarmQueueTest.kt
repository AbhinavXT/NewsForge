package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Which stocks a warm-up asks for, and how much of each. */
class WarmQueueTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val monday = LocalDate.of(2026, 3, 2)
    private var now = ZonedDateTime.of(monday.plusDays(1), LocalTime.of(14, 0), MarketClock.ZONE).toInstant().toEpochMilli()
    private val bar = Candle(monday.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), 1.0, 1.0, 1.0, 1.0, 1.0)
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `stocks that never answer go behind those not tried yet`() = runBlocking {
        val asked = ArrayList<String>()
        val candles = CandleRepository(FinalBarsTest.Dao(), clock = { now }, fallback = { s, _ -> asked += s; null }, log = {})
        val names = (1..8).map { "S$it" }
        candles.warm(names, max = 6)
        now += 60_000
        candles.warm(names, max = 6)
        // Equals come in any order, but the two left out the first time are next.
        assertEquals(6, asked.take(6).toSet().size)
        assertEquals(names.toSet() - asked.take(6).toSet(), asked.drop(6).take(2).toSet())
        assertEquals(12, asked.size)
    }

    @Test
    fun `silent stocks do not hold the queue when the app is restarted before every run`() = runBlocking {
        val asked = ArrayList<String>()
        val file = folder.root.resolve("warm")
        val names = (1..8).map { "S$it" }
        repeat(2) {
            CandleRepository(FinalBarsTest.Dao(), clock = { now }, fallback = { s, _ -> asked += s; null }, log = {}, warmFile = file).warm(names, max = 6)
            now += 60_000
        }
        assertEquals(names, asked.take(8))
    }

    /** A new repository over the same bars and file, as after the process ended. */
    private fun restarted(dao: FinalBarsTest.Dao, asked: MutableList<Pair<String, Int>>, complete: Boolean = true) = CandleRepository(
        dao, clock = { now },
        fallback = { _, _ -> null },
        whole = { s, bars -> asked += s to bars; FetchedHistory(if (s.startsWith("SILENT")) emptyList() else listOf(bar), complete) },
        log = {},
        warmFile = folder.root.resolve("warm"),
    )

    @Test
    fun `silent stocks do not block one with old bars across restarts`() = runBlocking {
        val dao = FinalBarsTest.Dao()
        val asked = ArrayList<Pair<String, Int>>()
        restarted(dao, asked).keep("OLD", listOf(bar))
        val names = (1..4).map { "SILENT$it" } + "OLD"
        restarted(dao, asked).warm(names, max = 4, mend = false)
        now += 15 * 60 * 1000
        restarted(dao, asked).warm(names, max = 4, mend = false)
        assertEquals("OLD", asked[4].first)
    }

    @Test
    fun `a short listing is topped up after a restart, and asked whole once its bars are gone`() = runBlocking {
        val dao = FinalBarsTest.Dao()
        val asked = ArrayList<Pair<String, Int>>()
        restarted(dao, asked).warm(listOf("NEW"))
        now += day
        restarted(dao, asked).warm(listOf("NEW"))
        dao.rows.value = emptyMap()
        restarted(dao, asked).warm(listOf("NEW"))
        assertEquals(listOf(300, CandleRepository.TOP_UP_BARS, 300), asked.map { it.second })
    }

    @Test
    fun `an incomplete listing is asked whole once a day`() = runBlocking {
        val dao = FinalBarsTest.Dao()
        val asked = ArrayList<Pair<String, Int>>()
        for (wait in listOf(0L, day / 24, day / 24 * 22, day / 24)) {
            now += wait
            restarted(dao, asked, complete = false).warm(listOf("NEW"))
        }
        val top = CandleRepository.TOP_UP_BARS
        assertEquals(listOf(300, top, top, 300), asked.map { it.second })
    }

    @Test
    fun `a damaged file is an empty one and is written over`() = runBlocking {
        val dao = FinalBarsTest.Dao()
        val asked = ArrayList<Pair<String, Int>>()
        folder.root.resolve("warm").writeBytes(byteArrayOf(0, -1, 32, 7))
        restarted(dao, asked).warm(listOf("NEW"))
        now += day
        restarted(dao, asked).warm(listOf("NEW"))
        assertEquals(listOf(300, CandleRepository.TOP_UP_BARS), asked.map { it.second })
    }

    @Test
    fun `times ahead of a clock set back count as never`() = runBlocking {
        val dao = FinalBarsTest.Dao()
        val asked = ArrayList<Pair<String, Int>>()
        val real = now
        now += 10 * day
        restarted(dao, asked).warm(listOf("NEW"))
        restarted(dao, asked).warm(listOf("SILENT1", "SILENT2"), max = 1)
        now = real
        // Its full load is not taken as done, and a silent stock is as good as untried.
        restarted(dao, asked).warm(listOf("NEW"))
        restarted(dao, asked).warm(listOf("SILENT1", "SILENT2"), max = 1)
        assertEquals(listOf("NEW", "SILENT1", "NEW", "SILENT1"), asked.map { it.first })
        assertEquals(300, asked[2].second)
    }

    @Test
    fun `stocks not asked for in 30 days are dropped from the file`() = runBlocking {
        val asked = ArrayList<Pair<String, Int>>()
        restarted(FinalBarsTest.Dao(), asked).warm(listOf("GONE"))
        now += 31 * day
        restarted(FinalBarsTest.Dao(), asked).warm(listOf("NEW"))
        assertEquals(listOf("NEW"), folder.root.resolve("warm").readLines().map { it.substringAfterLast(' ') })
    }

    @Test
    fun `a run cut off is remembered after a restart`() = runBlocking {
        val file = folder.root.resolve("warm")
        val asked = ArrayList<String>()
        fun repository() = CandleRepository(
            FinalBarsTest.Dao(), clock = { now },
            fallback = { s, _ -> asked += s; if (s == "SLOW") kotlinx.coroutines.awaitCancellation() else null },
            log = {}, warmFile = file,
        )
        kotlinx.coroutines.withTimeoutOrNull(200) { repository().warm(listOf("SLOW", "NEXT"), max = 1) }
        kotlinx.coroutines.withTimeoutOrNull(2_000) { repository().warm(listOf("SLOW", "NEXT"), max = 1) }
        assertEquals(listOf("SLOW", "NEXT"), asked)
    }

    @Test
    fun `a first load cut short is asked in full again, a short listing is not`() = runBlocking {
        for ((complete, second) in listOf(false to 300, true to CandleRepository.TOP_UP_BARS)) {
            val asked = ArrayList<Int>()
            val candles = CandleRepository(
                FinalBarsTest.Dao(), clock = { now },
                fallback = { _, _ -> null },
                whole = { _, bars -> asked += bars; FetchedHistory(listOf(bar), complete) },
                log = {},
            )
            candles.warm(listOf("AAA"))
            now += day
            candles.warm(listOf("AAA"))
            assertEquals(listOf(300, second), asked)
        }
    }

    @Test
    fun `a warm-up says once what came of it, also when cut off`() = runBlocking {
        val lines = ArrayList<String>()
        val candles = CandleRepository(
            FinalBarsTest.Dao(), clock = { now }, fallback = { _, _ -> null },
            whole = { s, _ ->
                if (s == "SLOW") kotlinx.coroutines.awaitCancellation()
                FetchedHistory(if (s == "GOOD") listOf(bar) else emptyList(), complete = s != "NO")
            },
            log = { lines += it },
        )
        // Tried once already, so it comes after the others.
        kotlinx.coroutines.withTimeoutOrNull(200) { candles.warm(listOf("SLOW")) }
        kotlinx.coroutines.withTimeoutOrNull(2_000) { candles.warm(listOf("GOOD", "NONE", "NO", "SLOW")) }
        assertEquals(
            listOf(
                "warm-up: asked 1, stored 0, empty 0, refused 0, 0 seconds, cut off 1",
                "warm-up: asked 4, stored 1, empty 1, refused 1, 0 seconds, cut off 1",
            ),
            lines,
        )
    }
}

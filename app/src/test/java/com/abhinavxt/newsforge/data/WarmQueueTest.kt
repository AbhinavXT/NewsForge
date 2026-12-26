package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Which stocks a warm-up asks for, and how much of each. */
class WarmQueueTest {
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
        val asked = HashSet<String>()
        val names = (1..8).map { "S$it" }
        repeat(100) {
            CandleRepository(FinalBarsTest.Dao(), clock = { now }, fallback = { s, _ -> asked += s; null }, log = {}).warm(names, max = 6)
        }
        assertEquals(names.toSet(), asked)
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

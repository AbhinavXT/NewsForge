package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Strategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class AutoRunTest {
    private val monday = LocalDate.of(2026, 3, 2).toEpochDay()
    private val week = (0L..4).map { monday + it }

    private fun candle(day: Long, open: Double, close: Double = open) = Candle(
        LocalDate.ofEpochDay(day).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(),
        open, maxOf(open, close) + 1, minOf(open, close) - 1, close, 1000.0,
    )

    private val list = (1..10).map { "S$it" }

    /** Every stock has every day of the week but [gone], whose bars stop after Monday. */
    private fun market(gone: String) = Market(list.associateWith { s -> week.filter { s != gone || it == monday }.map { candle(it, 100.0) } })

    @Test
    fun waitsForAHeldStocksBarThenGoesOn() {
        val market = market("S1")
        fun ready(due: Long, asked: Set<String> = setOf("S1")) = AutoRun.readyThrough(market, list, listOf("S1"), monday, due, asked, emptySet())
        assertEquals("not asked for yet", monday, ready(monday + 4, asked = emptySet()))
        assertEquals("Tuesday's own evening", monday, ready(monday + 1))
        assertEquals("one session later", monday, ready(monday + 2))
        assertEquals("two sessions later it goes on", monday + 1, ready(monday + 3))
        // The same stock only followed: nine in ten is enough.
        assertEquals(monday + 4, AutoRun.readyThrough(market, list, emptyList(), monday, monday + 4, emptySet(), emptySet()))
    }

    @Test
    fun aHeldStockThatDoesNotAnswerIsNotLeftToBeClosedAsStopped() {
        val days = AutoRun.tradingDays(monday - 1, monday + 80)
        val market = Market(list.associateWith { s -> days.filter { s != "S1" || it == monday }.map { candle(it, 100.0) } })
        fun sessionsReady(due: Long, unanswered: Set<String>) =
            market.sessionsSince(monday, AutoRun.readyThrough(market, list, listOf("S1"), monday, due, setOf("S1"), unanswered))
        assertEquals("held back before the engine's twentieth", 19, sessionsReady(days[30], setOf("S1")))
        assertEquals("an answer without the bars means it stopped", 28, sessionsReady(days[30], emptySet()))
        assertEquals("and after forty it is taken to be gone", 48, sessionsReady(days[50], setOf("S1")))
    }

    @Test
    fun aSessionIsFinishedHalfAnHourAfterTheClose() {
        fun at(day: Long, hour: Int, minute: Int) = ZonedDateTime.of(LocalDate.ofEpochDay(day), LocalTime.of(hour, minute), MarketClock.ZONE).toInstant().toEpochMilli()
        assertEquals(monday - 3, AutoRun.lastFinished(at(monday, 15, 59)))
        assertEquals(monday, AutoRun.lastFinished(at(monday, 16, 0)))
        assertEquals(monday + 4, AutoRun.lastFinished(at(monday + 6, 12, 0)))
    }

    @Test
    fun aSmallBonusIsAppliedOnlyWhereThePricesStillShowIt() {
        val raw = listOf(candle(monday, 110.0), candle(monday + 1, 100.0))
        val small = listOf((monday + 1) to 1.1)
        assertEquals(100.0, AutoRun.restate(raw, small).first().close, 1e-9)
        val adjusted = listOf(candle(monday, 100.0), candle(monday + 1, 100.0))
        assertEquals("already adjusted by the broker", adjusted, AutoRun.restate(adjusted, small))
    }

    @Test
    fun learningContinuesFromFinishedUnits() {
        val series = list.associateWith { s -> AutoRun.tradingDays(monday - 1, monday + 900).map { candle(it, 100.0 + it % 17 + s.length) } }
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val exits = AutoLearner.exits(AutoSettings())
        val done = AutoLearner.tune(Strategy.SMA_CROSS, series, windows, exits).encode()
        val saved = mapOf(Strategy.SMA_CROSS to done, Strategy.EMA_CROSS to done, Strategy.MOMENTUM to "cut short")
        val (fit, left) = AutoRun.units(saved::get, market, windows, exits)
        assertEquals(listOf(Strategy.SMA_CROSS), fit.map { it.strategy })
        assertEquals(Strategy.entries - Strategy.SMA_CROSS, left)
        // Other costs: it is tuned again.
        assertTrue(AutoRun.units(saved::get, market, windows, Exits(stopPercent = 8.0, nextOpen = true)).first.isEmpty())
    }

    @Test
    fun theStateKeepsTheLearningAndWhatWasAskedFor() {
        val state = AutoState.start(AutoSettings(), listOf("AAA"), after = monday).copy(
            job = LearnJob(5, monday, listOf("AAA", "M&M")),
            asked = Asked(monday, setOf("AAA"), emptySet()),
            factors = mapOf("AAA" to listOf(monday to 1.1)),
            trades = emptyList<PaperTrade>(),
        )
        assertEquals(state, AutoState.decode(state.encode()))
        val plain = AutoState.decode(state.copy(job = null, asked = null, factors = emptyMap()).encode())!!
        assertNull(plain.job)
        assertNull(plain.asked)
    }
}

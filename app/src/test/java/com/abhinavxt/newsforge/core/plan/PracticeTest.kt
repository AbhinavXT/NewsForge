package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanSide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Holidays, replay, scan trades and mistake tags. */
class PracticeTest {
    private val christmas = LocalDate.of(2026, 12, 25)
    private fun at(day: LocalDate, hour: Int, minute: Int = 0) = day.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    @After
    fun forgetHolidays() {
        MarketClock.holidays = emptySet()
    }

    @Test
    fun aHolidayIsShutAndFillsNothing() {
        val noon = at(christmas, 12)
        assertEquals(MarketPhase.OPEN, MarketClock.phase(noon))
        MarketClock.holidays = setOf(christmas)
        assertEquals(MarketPhase.WEEKEND, MarketClock.phase(noon))
        assertFalse(MarketClock.isTradingDay(christmas))
        val order = PaperTrade(1, "INFY", true, 10, 100.0, 95.0, null, at(christmas.minusDays(1), 18), pending = true)
        val quote = mapOf("INFY" to DeskPayload(symbol = "INFY", kind = "quote", timestampMillis = noon, ltp = 90.0, dayOpen = 90.0))
        assertTrue(PaperBook.advance(listOf(order), quote, noon).single().pending)
    }

    /** Weekday bars, flat at 100 with a range of 2 unless [shape] says otherwise. */
    private fun bars(n: Int, shape: (Int) -> Candle? = { null }): List<Candle> =
        generateSequence(LocalDate.of(2025, 1, 1)) { it.plusDays(1) }.filter(MarketClock::isTradingDay).take(n).toList()
            .mapIndexed { i, day -> (shape(i) ?: Candle(0, 100.0, 101.0, 99.0, 100.0, 1.0)).copy(openTimeMillis = at(day, 9, 15)) }

    @Test
    fun replayFillsAtTheNextOpenAndStopsOnTheSameDay() {
        val first = Replay.HISTORY
        val deal = Replay.deal("X", bars(300) { i -> if (i == first + 1) Candle(0, 102.0, 103.0, 90.0, 101.0, 1.0) else null }) { 0 }!!
        assertEquals(first, deal.shown.lastIndex)
        val done = deal.enter(true, 5.0).next().trades.single()
        assertEquals(PaperBook.slipped(102.0, buying = true), done.entry, 1e-9)
        assertEquals("Stop", done.exitReason)
        assertEquals(PaperBook.slipped(95.0, buying = false), done.exit!!, 1e-9)
    }

    @Test
    fun replayEndsFlatAndNeedsHistory() {
        var r = Replay.deal("X", bars(300)) { 0 }!!.enter(true, null)
        assertNull("a cancelled order never happened", r.exit().position)
        repeat(100) { r = r.next() }
        assertTrue(r.done)
        assertEquals(Replay.LENGTH, r.at - r.start)
        assertNull(r.position)
        assertNull(Replay.deal("X", bars(100)) { 0 })
    }

    @Test
    fun onlyFreshBullishHitsAreTradedOnce() {
        val bull = ScanRule("b", "Breakout", emptyList(), bias = ScanSide.BULL)
        val bear = ScanRule("s", "Breakdown", emptyList(), bias = ScanSide.BEAR)
        fun hit(symbol: String, rule: ScanRule, streak: Int = 1) = ScanHit(symbol, rule, streak, 100.0, 1.0, 0L)
        val history = listOf("A", "B", "C", "D").associateWith { bars(30) }
        val hits = listOf(hit("A", bull), hit("B", bear), hit("C", bull, streak = 3), hit("D", bull))
        val orders = ScanTrades.orders(hits, history, emptyList(), 1_000_000.0, 50L)
        assertEquals(listOf("A", "D"), orders.map { it.symbol }.sorted())
        assertEquals(2, orders.map { it.id }.toSet().size)
        assertEquals(250, orders[0].quantity)
        assertEquals(96.0, orders[0].stop!!, 1e-9)
        assertTrue(ScanTrades.orders(hits, history, orders, 1_000_000.0, 60L).isEmpty())
        val many = (1..15).map { hit("S$it", bull) }
        val ranges = many.associate { it.symbol to bars(30) }
        val first = ScanTrades.orders(many, ranges, emptyList(), 1_000_000.0, 50L)
        assertEquals(ScanTrades.MAX_A_DAY, first.size)
        assertTrue("a second run the same day adds none", ScanTrades.orders(many, ranges, first, 1_000_000.0, 60L).isEmpty())
        assertEquals("cash for one only", 1, ScanTrades.orders(hits, history, emptyList(), 30_000.0, 50L).size)
    }

    @Test
    fun mistakesAreKeptAndCosted() {
        val tagged = PaperTrade(1, "INFY", true, 10, 100.0, 95.0, null, 1L, exit = 90.0, closedAtMillis = 2L, mistakes = setOf(Mistake.CHASED, Mistake.TOO_BIG))
        val clean = tagged.copy(id = 2, exit = 120.0, mistakes = emptySet())
        assertEquals(tagged.mistakes, PaperBook.decode(PaperBook.encode(1.0, listOf(tagged))).second.single().mistakes)
        val journal = PaperBook.asJournal(listOf(tagged, clean))
        assertEquals(journal, Journal.decode(Journal.encode(journal)))
        // A line saved before tags existed has one field fewer.
        assertNotNull(Journal.decode(Journal.encode(journal).lines().first().substringBeforeLast('|')).singleOrNull())
        val cost = Mistake.cost(journal)
        assertEquals(listOf("Chased it", "Too big", "No mistake marked"), cost.map { it.label })
        assertTrue(cost.first().rupees < 0 && cost.last().rupees > 0)
    }
}

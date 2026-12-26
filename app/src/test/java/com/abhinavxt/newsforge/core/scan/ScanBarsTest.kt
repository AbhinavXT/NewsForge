package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScanBarsTest {

    private val last = LocalDate.of(2026, 3, 10)
    private val days = generateSequence(last) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(200).toList().reversed()
    private fun bar(day: LocalDate, close: Double = 100.0) =
        Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), close, close, close, close, 1000.0)
    private fun bars(n: Int, end: Int = 0) = days.dropLast(end).takeLast(n).map { bar(it) }
    private val now = MarketClock.closeMillis(last) - 3_600_000

    private fun listed(vararg events: PriceEvent): EventLookup = { symbol, from, to -> events.filter { it.symbol == symbol && it.exDate in from..to } }
    private val exDay = days[days.size - 5]
    /** 200 until the ex-date, 100 from it, as traded over a 1:1 bonus. */
    private val traded = days.takeLast(20).map { bar(it, if (it < exDay) 200.0 else 100.0) }
    private val bonus = PriceEvent("X", exDay, PriceAction.BONUS, 0.5)

    @Test fun `files win only past 10 to 9 as many sessions`() {
        assertFalse(ScanBars.fromFiles(bars(90), bars(100)))
        assertTrue(ScanBars.fromFiles(bars(90), bars(101)))
        assertTrue(ScanBars.fromFiles(emptyList(), bars(1)))
        assertFalse(ScanBars.fromFiles(bars(1), emptyList()))
    }

    @Test fun `files that end later win with at least 9 to 10 as many`() {
        assertTrue(ScanBars.fromFiles(bars(90, end = 1), bars(81)))
        assertFalse(ScanBars.fromFiles(bars(90, end = 1), bars(80)))
        assertFalse(ScanBars.fromFiles(bars(90), bars(81)))
    }

    @Test fun `files that end earlier never win for being longer`() {
        assertFalse(ScanBars.fromFiles(bars(150), bars(180, end = 12)))
        assertEquals(bars(150), ScanBars.of("X", bars(150), bars(180, end = 12), null, now))
    }

    @Test fun `yesterday's stored bar is put on files that end the session before, so that all stocks end on one day`() {
        val files = bars(100, end = 2)
        val stored = bars(5, end = 1)
        assertEquals(bars(101, end = 1), ScanBars.of("X", stored, files, null, now))
    }

    @Test fun `a bonus is applied once, and the guard then finds nothing left`() {
        val adjusted = ScanBars.adjusted("X", traded, listed(bonus))
        assertTrue(adjusted.all { it.close == 100.0 })
        assertEquals(2000.0, adjusted.first().volume, 0.0)
        val gaps = EventGaps.of("X", adjusted, listed(bonus))
        assertTrue(gaps.known.isEmpty() && gaps.doubtful.isEmpty())
    }

    @Test fun `one listed again on a moved date is still applied once, where the price moved`() {
        val moved = bonus.copy(exDate = days[days.size - 12])
        assertTrue(ScanBars.adjusted("X", traded, listed(moved, bonus)).all { it.close == 100.0 })
    }

    @Test fun `a split and a bonus on one day multiply`() {
        val four = traded.map { if (it.close == 200.0) bar(java.time.Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate(), 400.0) else it }
        assertTrue(ScanBars.adjusted("X", four, listed(bonus, PriceEvent("X", exDay, PriceAction.SPLIT, 0.5))).all { it.close == 100.0 })
    }

    @Test fun `events not known leave the bars as traded, and the guard says so`() {
        val unknown: EventLookup = { _, _, _ -> null }
        assertEquals(traded, ScanBars.adjusted("X", traded, unknown))
        assertEquals(traded, ScanBars.adjusted("X", traded, null))
        assertTrue(EventGaps.of("X", traded, unknown).doubtful.isNotEmpty())
    }

    @Test fun `today's bar is kept on a file's history, but not across a missing session`() {
        val today = bar(last, 110.0)
        val files = bars(100, end = 1)
        assertEquals(files + today, ScanBars.of("X", listOf(today), files, null, now))
        val short = bars(100, end = 3)
        assertEquals(short, ScanBars.of("X", listOf(today), short, null, now))
    }

    @Test fun `stored bars are read as before when the files have no more`() {
        val stored = bars(100)
        assertEquals(stored, ScanBars.of("X", stored, bars(100), listed(bonus), now))
    }

    @Test fun `bars are made when asked for, for the stocks that have any`() {
        var made = 0
        val all = ScanBars.merged(setOf("A", "B", "C"), mapOf("A" to bars(3)), setOf("B", "Z"), { made++; if (it == "B") bars(5) else emptyList() }, null, now)
        assertEquals(0, made)
        assertEquals(setOf("A", "B"), all.keys)
        assertNull(all["C"])
        assertEquals(5, all.getValue("B").size)
        assertEquals(listOf(3, 5), all.values.map { it.size })
    }

    @Test fun `what the page says about the prices loaded`() {
        val from = LocalDate.of(2025, 11, 12)
        assertEquals("Prices loaded back to 12 Nov. This scan needs 221 sessions; 64 are loaded.", PriceLoad.note(from, 64, 221))
        assertEquals("Prices loaded back to 12 Nov.", PriceLoad.note(from, 64, 64))
        assertEquals("No daily prices of the market are loaded yet.", PriceLoad.note(null, 0, 221))
    }

    @Test fun `how much is loaded, and its size`() {
        assertEquals(0, PriceLoad.wanted(listChosen = false, wholeMarket = false, zerodha = false, unmetered = true, restAsked = false))
        assertEquals(0, PriceLoad.wanted(listChosen = true, wholeMarket = false, zerodha = true, unmetered = true, restAsked = false))
        assertEquals(253, PriceLoad.wanted(listChosen = true, wholeMarket = true, zerodha = true, unmetered = true, restAsked = false))
        assertEquals(22, PriceLoad.wanted(listChosen = true, wholeMarket = false, zerodha = false, unmetered = false, restAsked = false))
        assertEquals(253, PriceLoad.wanted(listChosen = true, wholeMarket = false, zerodha = false, unmetered = false, restAsked = true))
        assertEquals(31, PriceLoad.restMegabytes(22))
        assertEquals(0, PriceLoad.restMegabytes(253))
    }

    @Test fun `company figures of the whole market are never said to be on their way`() {
        val rule = ScanRule("q", "Roce", emptyList(), formula = (Formula.parse("roce > 20") as Formula.Parsed.Ok).query)
        val results = ScanResults.of(setOf("A", "B"), mapOf("A" to bars(64), "B" to bars(64)), emptyMap(), listOf(rule), mapOf("A" to mapOf(Formula.Fact.ROCE to 30.0)), now)
        assertTrue("so far" in results.checkedNote(rule)!!)
        val market = results.copy(wholeMarket = true)
        assertTrue(market.checkedNote(rule), "not loaded for all NSE stocks" in market.checkedNote(rule)!! && "so far" !in market.checkedNote(rule)!!)
        val empty = market.copy(hits = emptyMap())
        assertTrue(empty.emptyNote(rule), "not loaded for all NSE stocks" in empty.emptyNote(rule) && "later" !in empty.emptyNote(rule))
    }

    @Test fun `a history too short to judge is not checked, never no match`() {
        val rule = ScanRule("q", "Long", emptyList(), formula = (Formula.parse("close > sma(200)") as Formula.Parsed.Ok).query)
        val results = ScanResults.of(setOf("A"), mapOf("A" to bars(64)), emptyMap(), listOf(rule), emptyMap(), now).copy(loadedSessions = 64)
        assertTrue(results.emptyNote(rule), results.emptyNote(rule).startsWith("Not checked yet."))
        assertTrue("check again later" in results.copy(wholeMarket = true).unchecked(rule))
        // All is in, so nothing more is on its way.
        val full = results.copy(wholeMarket = true, loadedSessions = 253).unchecked(rule)
        assertTrue(full, "fewer than the 200 sessions" in full && "later" !in full)
        assertEquals(0, results.judged(listOf(rule)))
    }
}

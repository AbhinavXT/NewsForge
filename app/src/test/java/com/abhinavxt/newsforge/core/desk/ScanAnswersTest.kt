package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.plan.StrategyRecord
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.Scan
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class ScanAnswersTest {
    private val day = LocalDate.of(2026, 3, 3)
    private val now = ZonedDateTime.of(day.plusDays(1), LocalTime.of(10, 0), MarketClock.ZONE).toInstant().toEpochMilli()

    /** [closes] as daily bars ending on [day]. */
    private fun bars(vararg closes: Double): List<Candle> = closes.mapIndexed { i, c ->
        val at = day.minusDays((closes.size - 1 - i).toLong()).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        Candle(at, c, c + 1, c - 1, c, 1000.0)
    }

    private val series = mapOf(
        "AAA" to bars(100.0, 101.0, 110.0),
        "BBB" to bars(100.0, 101.0, 104.0),
        "CCC" to bars(100.0, 101.0, 99.0),
    )

    private fun rule(id: String, formula: String) = ScanRule(id, id, emptyList(), formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)

    private fun results(vararg rules: ScanRule) = ScanResults.of(series.keys, series, emptyMap(), rules.toList(), emptyMap(), now)

    @Test
    fun evaluationMatchesTheEngineStockByStock() {
        val rules = ScanRule.BUILT_IN + rule("up", "close > 100")
        val expected = series.flatMap { (s, b) -> ScanEngine.run(s, b, rules, newerThanMillis = now - ScanResults.FRESH_BAR_MS) }
            .groupBy { it.rule.id }.mapValues { ScanEngine.ranked(it.value) }
        val got = ScanResults.of(series.keys, series, emptyMap(), rules, emptyMap(), now)
        assertEquals(expected, got.hits)
        assertEquals(3, got.universe)
        assertEquals(0, got.withHistory)
    }

    @Test
    fun severalScansMustAllPassAndSortAndTopHold() {
        val sorted = rule("sorted", "close > 100 sort by close asc")
        val above = rule("above", "close > 105")
        assertEquals(listOf("BBB", "AAA"), ScanAnswers.passing(listOf(sorted), results(sorted)).map { it.symbol })
        assertEquals(listOf("AAA"), ScanAnswers.passing(listOf(sorted, above), results(sorted, above)).map { it.symbol })
        val top = rule("top", "close > 0 sort by close top 2")
        assertEquals(listOf("AAA", "BBB"), ScanAnswers.passing(listOf(top), results(top)).map { it.symbol })
    }

    @Test
    fun scanSaysWhichDayItRunsToAndTellsNothingFoundFromNothingRead() {
        val none = rule("none", "close > 500")
        val found = ScanAnswers.scan("none", listOf(none), results(none)).text
        assertTrue(found, found.startsWith("No stock passes none.") && "Bars to 3 Mar." in found && "3 of 3 stocks could be judged." in found && "may not" !in found)
        val later = now + 30L * 24 * 60 * 60 * 1000
        val stale = ScanResults.of(series.keys, series, emptyMap(), listOf(none), emptyMap(), later)
        assertTrue(ScanAnswers.scan("none", listOf(none), stale).text.startsWith("No recent price history"))
    }

    @Test
    fun onlyStocksReallyJudgedAreCounted() {
        val none = rule("none", "close > 500")
        val old = series.getValue("AAA").map { it.copy(openTimeMillis = it.openTimeMillis - 30L * 24 * 60 * 60 * 1000) }
        val mixed = ScanResults.of(series.keys + "OLD", series + ("OLD" to old), emptyMap(), listOf(none), emptyMap(), now)
        assertTrue("3 of 4 stocks could be judged." in ScanAnswers.scan("none", listOf(none), mixed).text)

        val debt = ScanRule.SCREENS.first { it.id == "screen:debt-free" }
        val page = ScanResults.of(setOf("PPP"), emptyMap(), mapOf("PPP" to old.takeLast(1)), listOf(debt), emptyMap(), now)
        assertTrue(ScanAnswers.scan("d", listOf(debt), page).text.startsWith("No recent price history"))
        assertTrue(ScanAnswers.scan("d", listOf(debt), results(debt)).text.startsWith("None of the 3"))

        val strong = rule("strong", "rs > 75")
        val unread = ScanAnswers.scan("strong", listOf(strong), results(strong), strengthUnread = true).text
        assertTrue(unread, "Relative strength could not be read" in unread && "No stock passes" !in unread)
    }

    @Test
    fun aBarNeverWrittenDownMayNotBeTheClose() {
        val none = rule("none", "close > 500")
        val got = results(none)
        val stored = series + ("AAA" to series.getValue("AAA").dropLast(1))
        val partial = ScanAnswers.unfinished(got, stored)
        assertEquals(setOf("AAA"), partial)
        assertTrue("may not be the close" in ScanAnswers.scan("none", listOf(none), got, partial).text)
    }

    @Test
    fun scanNamesAreReadLongestFirst() {
        val all = ScanRule.BUILT_IN + ScanRule.SCREENS
        assertEquals(listOf("Volume breakout"), ScanAnswers.named("volume breakout", all).map { it.name })
        assertEquals(listOf(Scan.BREAKOUT.label, Scan.YEAR_HIGH.label), ScanAnswers.named("breakout, 52-week high", all).map { it.name })
        assertEquals(listOf("screen:debt-free"), ScanAnswers.named("debt-free", all).map { it.id })
        val bad = assertThrows(DeskProblem::class.java) { ScanAnswers.named("brekout", all) }
        assertTrue(bad.message!!, "Breakout" in bad.message!!)
    }

    private val row = BoardRow(BoardSide.BULL, 1, "AAA", 80, 110.0, 2.0, null, null, null, null, false, null, null, null, null)

    @Test
    fun boardShowsWhatItHasAndSaysWhatItLacks() {
        assertEquals("The Board needs a Zerodha login.", ScanAnswers.board(null, null, false, null, null, now).text)
        assertEquals("boom", ScanAnswers.board(null, null, true, null, "boom", now).text)
        assertTrue("A new scan has started" in ScanAnswers.board(null, null, true, 0 to 0, null, now).text)
        val held = BoardSnapshot(now - 3_600_000, false, 1, 0, 0, listOf(row), emptyList(), emptyList())
        val old = ScanAnswers.board(held, BoardSide.BULL, true, 5 to 200, null, now)
        assertTrue(old.text, "1 h ago" in old.text && "5 of 200" in old.text && "Bearish" !in old.text)
        assertEquals(listOf("AAA"), old.symbols)
        assertTrue("The last try: boom" in ScanAnswers.board(held, null, true, 0 to 0, "boom", now).text)
    }

    private val watched = listOf(Watched(Strategy.DONCHIAN, listOf(20.0, 10.0)))
    private val rising = bars(*DoubleArray(70) { if (it < 65) 100.0 else 100.0 + (it - 64) * 5 })

    @Test
    fun signalsNameTheDayTheStrategyWentIn() {
        val one = ScanAnswers.signalsFor("AAA", watched, rising).text
        assertTrue(one, "in since ${"27 Feb"}" in one)
        val all = ScanAnswers.signals(watched, setOf("AAA", "BBB"), mapOf("AAA" to rising))
        assertTrue(all.text, "in on 1 of 1: AAA since 27 Feb" in all.text && "1 of yours have too little history." in all.text)
        assertEquals(listOf("AAA"), all.symbols)
        assertTrue("needs 60" in ScanAnswers.signalsFor("BBB", watched, series.getValue("BBB")).text)
        assertEquals(ScanAnswers.NO_STRATEGY, ScanAnswers.signals(emptyList(), setOf("AAA"), emptyMap()).text)
    }

    @Test
    fun compareRefusesStocks() {
        val records = StrategyRecord.of(watched, listOf(rising), emptyList(), emptyList())
        assertEquals(records, ScanAnswers.comparing("channel", records))
        assertThrows(DeskProblem::class.java) { ScanAnswers.comparing("BEL TCS", records) }
        assertTrue("use the Compare screen" in ScanAnswers.nothingToCompare(stocks = true))
        assertTrue("follow no strategy" in ScanAnswers.nothingToCompare(stocks = false))
        val text = ScanAnswers.compare(records, listOf(rising)).text
        assertTrue(text, "Too early" in text && "Yours is before them" in text)
    }
}

package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovesTest {

    private val day = 24L * 60 * 60 * 1000

    private fun bars(closes: List<Double>) = closes.mapIndexed { i, c -> Candle(i * day, c, c, c, c, 1000.0) }

    /** Quiet for [quiet] bars, a swing of 1% a day, then [tail] as per cent moves. */
    private fun moves(vararg tail: Double, quiet: Int = 80): List<Candle> {
        val closes = MutableList(quiet) { if (it % 2 == 0) 100.0 else 101.0 }
        for (move in tail) closes += closes.last() * (1 + move / 100)
        return bars(closes)
    }

    private fun rule(id: String) = ScanRule.MOVES.single { it.id == "move:$id" }

    private fun passes(id: String, series: List<Candle>, facts: Map<Formula.Fact, Double> = emptyMap()) =
        ScanEngine.run("X", series, listOf(rule(id)), facts = facts).isNotEmpty()

    private fun order(id: String, series: Map<String, List<Candle>>) =
        ScanEngine.ranked(series.flatMap { (s, b) -> ScanEngine.run(s, b, listOf(rule(id))) }).map { it.symbol }

    private fun run(n: Int, move: Double) = DoubleArray(n) { move }

    /** A rise scan and its mirror: a match, a near miss, too little history, the biggest first, and never the other way. */
    private fun check(up: String, down: String, big: DoubleArray, bigger: DoubleArray, near: DoubleArray, short: Int) {
        for ((id, sign) in listOf(up to 1.0, down to -1.0)) {
            fun series(tail: DoubleArray, quiet: Int = 80) = moves(*DoubleArray(tail.size) { tail[it] * sign }, quiet = quiet)
            assertTrue("$id match", passes(id, series(big)))
            assertTrue("$id near miss", !passes(id, series(near)))
            assertTrue("$id short history", !passes(id, series(big).takeLast(short)))
            assertEquals("$id order", listOf("B", "A"), order(id, mapOf("A" to series(big), "B" to series(bigger))))
        }
        assertTrue("$down never holds a rise", !passes(down, moves(*bigger)))
        assertTrue("$up never holds a fall", !passes(up, moves(*DoubleArray(bigger.size) { -bigger[it] })))
    }

    @Test
    fun oneDay() = check("rose-1d", "fell-1d", run(1, 6.0), run(1, 9.0), run(1, 4.9), short = 1)

    @Test
    fun oneWeek() = check("rose-1w", "fell-1w", run(5, 2.5), run(5, 4.0), run(5, 1.5), short = 5)

    @Test
    fun oneMonth() = check("rose-1m", "fell-1m", run(21, 1.2), run(21, 2.0), run(21, 0.7), short = 21)

    @Test
    fun threeMonths() = check("rose-3m", "fell-3m", run(63, 0.6), run(63, 0.9), run(63, 0.3), short = 63)

    @Test
    fun unusualDay() = check("rose-unusual", "fell-unusual", run(1, 4.0), run(1, 6.0), run(1, 2.5), short = 21)

    @Test
    fun fromTheAverage() = check("above-50d", "below-50d", run(10, 3.0), run(10, 4.5), run(10, 1.0), short = 49)

    @Test
    fun daysInARow() {
        for ((id, sign) in listOf("up-days" to 1.0, "down-days" to -1.0)) {
            // The quiet bars alternate, so the first move of the tail must break with the last of them.
            fun series(n: Int) = moves(-sign * 2, *run(n, sign * 2))
            assertTrue(passes(id, series(4)))
            assertTrue(!passes(id, series(3)))
            assertTrue(!passes(id, series(4).takeLast(4)))
            assertEquals(listOf("B", "A"), order(id, mapOf("A" to series(4), "B" to series(6))))
        }
        assertTrue(!passes("down-days", moves(-2.0, *run(6, 2.0))))
        assertTrue(!passes("up-days", moves(2.0, *run(6, -2.0))))
    }

    @Test
    fun farOffTheHigh() {
        fun year(move: Double) = moves(move, quiet = 260)
        assertTrue(passes("off-high", year(-35.0)))
        assertTrue(!passes("off-high", year(-25.0)))
        // Sixty-five sessions are not a year.
        assertTrue(!passes("off-high", moves(-35.0, quiet = 64)))
        assertTrue(!passes("off-high", moves(-35.0, quiet = 200)))
        assertTrue(!passes("off-high", year(50.0)))
        assertEquals(listOf("B", "A"), order("off-high", mapOf("A" to year(-35.0), "B" to year(-50.0))))
    }

    @Test
    fun againstTheNifty() {
        fun lead(v: Double) = mapOf(Formula.Fact.LEAD to v)
        for ((id, sign) in listOf("beat-nifty" to 1.0, "lag-nifty" to -1.0)) {
            assertTrue(passes(id, moves(), lead(20.0 * sign)))
            assertTrue(!passes(id, moves(), lead(14.0 * sign)))
            assertTrue(!passes(id, moves(), lead(-20.0 * sign)))
            // Too little history leaves the lead unknown.
            assertTrue(!passes(id, moves()))
            val hits = listOf("A" to 20.0, "B" to 40.0).flatMap { (s, v) -> ScanEngine.run(s, moves(), listOf(rule(id)), facts = lead(v * sign)) }
            assertEquals(listOf("B", "A"), ScanEngine.ranked(hits).map { it.symbol })
        }
    }

    private fun value(text: String, series: List<Candle>): Double? {
        val query = (Formula.parse("$text > 0") as Formula.Parsed.Ok).query
        return Formula.value(query.conditions.single().left, ScanInput(series), series.size - 1)
    }

    @Test
    fun unusualLeavesTodayOutOfTheUsual() {
        // Three changes of 1%, then a fall of 3%.
        assertEquals(-3.0, value("unusual(3)", bars(listOf(100.0, 101.0, 99.99, 100.9899, 97.960203)))!!, 1e-9)
        assertNull(value("unusual(3)", bars(listOf(100.0, 101.0, 99.99, 97.0))))
        // A stock that never moved has no usual move.
        assertNull(value("unusual(3)", bars(listOf(100.0, 100.0, 100.0, 100.0, 110.0))))
    }

    @Test
    fun fromSmaIsThePercentFromTheAverage() {
        assertEquals(20.0, value("fromsma(3)", bars(listOf(90.0, 90.0, 120.0)))!!, 1e-9)
        assertNull(value("fromsma(3)", bars(listOf(90.0, 120.0))))
    }

    @Test
    fun readyMadeMovesReadBackTheSameAndStayOutOfTheScore() {
        assertEquals(ScanRule.MOVES.size, ScanRule.MOVES.map { it.id }.toSet().size)
        for (r in ScanRule.MOVES) {
            assertEquals(r.formula, (Formula.parse(Formula.format(r.formula!!)) as Formula.Parsed.Ok).query)
            assertTrue(r.note.isNotEmpty() && r.side != ScanSide.NEUTRAL && !r.needsAccounts)
        }
        assertTrue(ScanRule.BUILT_IN.none { it in ScanRule.MOVES })
    }

    @Test
    fun aNiftyScanThatStartedTodayIsOneDayOld() {
        // Level with a flat Nifty for a hundred sessions, then 30% ahead on the last.
        val series = bars(List(100) { 100.0 } + 130.0)
        val nifty = RelativeStrength.closes(series.map { it.openTimeMillis to 100.0 })
        val today = mapOf(Formula.Fact.LEAD to RelativeStrength.of(series, nifty)!!.blend)
        val facts = DatedFacts(today, RelativeStrength.history(series, nifty, Formula.MAX_PERIOD))
        assertEquals(1, ScanEngine.run("X", series, listOf(rule("beat-nifty")), facts = facts).single().streak)
    }

    /** Streak of the Nifty scan on [series], for a check while its last bar forms and only [known] of the bars have a Nifty day. */
    private fun liveStreak(series: List<Candle>, known: (Int) -> Boolean): Int? {
        val nifty = RelativeStrength.closes(series.filterIndexed { i, _ -> known(i) }.map { it.openTimeMillis to 100.0 })
        val facts = DatedFacts(
            mapOf(Formula.Fact.LEAD to RelativeStrength.of(series, nifty)!!.blend),
            RelativeStrength.history(series, nifty, Formula.MAX_PERIOD, asSeenLive = true),
            RelativeStrength.spans(series, nifty, Formula.MAX_PERIOD, asSeenLive = true),
        )
        return ScanEngine.run("X", series, listOf(rule("beat-nifty")), facts = facts).singleOrNull()?.streak
    }

    @Test
    fun aNiftyScanIsNewOnTheFirstLiveCheckThatCanSeeIt() {
        val series = bars(List(100) { 100.0 } + List(4) { 130.0 })
        // Ahead since bar 100. With today's Nifty it is seen that day, without it the day after, once.
        assertEquals(1, liveStreak(series.take(101)) { true })
        assertNull(liveStreak(series.take(101)) { it < 100 })
        assertEquals(1, liveStreak(series.take(102)) { it < 101 })
        assertEquals(2, liveStreak(series.take(103)) { it < 102 })
        // The Nifty's history has stopped: still the same match.
        assertEquals(2, liveStreak(series.take(103)) { it < 101 })
        // One day missing in the middle does not make it new again.
        assertEquals(4, liveStreak(series) { it != 102 })
    }

    @Test
    fun aNiftyScanThatRangOnTodaysNiftyDoesNotRingAgainOnYesterdays() {
        val series = bars(List(100) { 100.0 } + List(2) { 130.0 })
        fun facts(known: Int) = RelativeStrength.closes(series.take(known).map { it.openTimeMillis to 100.0 }).let { nifty ->
            DatedFacts(emptyMap(), emptyMap(), RelativeStrength.spans(series, nifty, Formula.MAX_PERIOD, asSeenLive = true))
        }
        val nifty = rule("beat-nifty")
        val day = java.time.Instant.ofEpochMilli(series[100].openTimeMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
        val rang = setOf(Intraday.scanAlertKey(day, "X", nifty.id))
        assertTrue(Intraday.rangYesterday("X", series, nifty, facts(101), rang))
        assertFalse(Intraday.rangYesterday("X", series, nifty, facts(101), emptySet()))
        assertFalse(Intraday.rangYesterday("X", series, nifty, facts(102), rang))
        assertFalse(Intraday.rangYesterday("X", series, rule("fell-1d"), facts(101), rang))
    }

    private fun results(rules: List<ScanRule>, universe: Int, series: Map<String, List<Candle>>, known: Map<String, Map<Formula.Fact, Double>> = emptyMap()) =
        ScanResults.of((1..universe).map { "S$it" }.toSet(), series, emptyMap(), rules, known, series.values.maxOf { it.last().openTimeMillis })

    @Test
    fun aShortCheckIsNotCalledNothingMatching() {
        val quiet = moves()
        val day = rule("fell-1d")
        assertTrue(results(listOf(day), 50, mapOf("S1" to quiet)).emptyNote(day).startsWith("No match among the 1 of 50 stocks checked."))
        val none = results(listOf(day), 50, mapOf("S1" to quiet.take(1))).emptyNote(day)
        assertTrue(none, none.startsWith("None of the 50 stocks could be checked. Their latest price history has not loaded yet"))
        assertEquals("Nothing matches on ${ScanResults.date(quiet.last().openTimeMillis)}.", results(listOf(day), 1, mapOf("S1" to quiet)).emptyNote(day))
        val nifty = rule("beat-nifty")
        assertTrue(results(listOf(nifty), 1, mapOf("S1" to quiet)).emptyNote(nifty).startsWith("The Nifty's prices could not be read"))
        assertEquals("Reading the bars on the phone…", results(listOf(day), 1, mapOf("S1" to quiet)).emptyNote(nifty))
    }

    @Test
    fun theUncheckedAreSaidToBeWaitingForHistory() {
        val some = mapOf("S1" to moves())
        fun said(id: String) = rule(id).let { results(listOf(it), 50, some).unchecked(it) }
        val waiting = "The rest could not be checked: their latest price history has not loaded yet"
        val later = ". History loads in the background, so check again later."
        assertEquals("$waiting, or they have fewer than the ${rule("fell-1d").minBars} sessions this scan needs$later", said("fell-1d"))
        // The lead over the Nifty needs three months, whatever the formula itself asks for.
        assertEquals("$waiting, or they have fewer than the 64 sessions this scan needs$later", said("beat-nifty"))
    }

    @Test
    fun anOlderLastBarIsNotAMoveToday() {
        val day = rule("fell-1d")
        val found = results(listOf(day), 2, mapOf("S1" to moves(-9.0), "S2" to moves(0.0, -1.0)))
        assertNull(found.hits[day.id])
        assertEquals(1, found.judged(listOf(day)))
    }

    @Test
    fun theFigureSaysWhatTheListIsOrderedBy() {
        fun figure(id: String, series: List<Candle>) = ScanEngine.run("X", series, listOf(rule(id))).single().figure
        assertEquals("+13.1% in 5 sessions", figure("rose-1w", moves(*run(5, 2.5))))
        assertEquals("4 sessions running", figure("up-days", moves(-2.0, *run(4, 2.0))))
        // The row already shows today's change.
        assertNull(figure("rose-1d", moves(6.0)))
    }
}

package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.assist.AskContext
import com.abhinavxt.newsforge.core.desk.ScanAnswers
import com.abhinavxt.newsforge.core.market.RelativeStrength
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.data.newIndicatorAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class EventGapsTest {

    private val first = LocalDate.of(2025, 6, 2)

    /** The weekday [i] sessions after [first]. */
    private fun date(i: Int): LocalDate = first.plusDays(i / 5 * 7L + i % 5)
    private fun millis(i: Int) = date(i).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()

    /** Bars opening at their close, swinging 1% a day around 100, with the price multiplied by [factor] from bar [at] on. */
    private fun bars(n: Int, at: Int = n, factor: Double = 1.0) = List(n) { i ->
        val c = (if (i % 2 == 0) 100.0 else 101.0) * if (i >= at) factor else 1.0
        Candle(millis(i), c, c, c, c, 1000.0)
    }

    /** A list covering everything, with [action] for X on bar [at]'s day. */
    private fun listed(at: Int, action: PriceAction = PriceAction.BONUS, factor: Double? = null): EventLookup = lookup(PriceEvent("X", date(at), action, factor))
    private fun lookup(vararg all: PriceEvent): EventLookup = { symbol, from, to -> all.filter { it.symbol == symbol && it.exDate in from..to } }

    private fun rule(formula: String) = ScanRule(formula, formula, emptyList(), formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)
    private fun run(rule: ScanRule, bars: List<Candle>, events: EventLookup?, facts: Map<Formula.Fact, Double> = emptyMap()) =
        ScanEngine.run("X", bars, listOf(rule), facts = facts, gaps = EventGaps.of("X", bars, events)).singleOrNull()
    private fun leftOut(rule: ScanRule, bars: List<Candle>, events: EventLookup?, facts: Map<Formula.Fact, Double> = emptyMap()) =
        ScanEngine.leftOut("X", bars, listOf(rule), 0, facts, EventGaps.of("X", bars, events))[rule.id]

    /** Passes with the bars taken as they stand, but is unknown, and named, once the event is known. */
    private fun assertHidden(formula: String, bars: List<Candle>, events: EventLookup) {
        assertTrue("$formula unguarded", ScanEngine.run("X", bars, listOf(rule(formula))).isNotEmpty())
        assertNull(formula, run(rule(formula), bars, events))
        assertEquals(formula, "X", leftOut(rule(formula), bars, events)?.symbol)
    }

    @Test
    fun aBonusIsNoFallOverAnyWindow() {
        for (factor in listOf(0.8, 10 / 11.0)) {
            fun ago(sessions: Int) = bars(300, 299 - sessions, factor)
            fun hidden(formula: String, sessions: Int) = assertHidden(formula, ago(sessions), listed(299 - sessions, factor = factor))
            hidden("change < -5", 0)
            hidden("gap < -5", 0)
            hidden("unusual(20) < -3", 0)
            hidden("ret(5) < -5", 4)
            hidden("ret(21) < -5", 20)
            hidden("fromsma(50) < -4", 5)
            hidden("from52h < -5", 200)
            hidden("close < low(20)", 0)
            hidden("close < 0.95 * ago(close, 10)", 9)
            hidden("within(5, change < -5)", 3)
            hidden("bars_since(change < -5) < 5", 3)
            hidden("weekly(ret(2)) < -5", 8)
            // The week that has not ended set beside the one that has.
            hidden("close < weekly(low(2))", 2)
        }
    }

    @Test
    fun oneToOneIsHiddenWhereverTheOldBarsStillStandAsTraded() {
        assertHidden("ret(21) < -20", bars(300, 290, 0.5), listed(290, factor = 0.5))
        // A top-up restated the bars since bar 240 for the bonus of bar 290, and left those before it.
        assertHidden("ret(63) < -30", bars(300, 240, 0.5), listed(290, factor = 0.5))
        // Not the bonus yet to come.
        val fell = bars(300, 299, 0.5)
        assertTrue(run(rule("change < -5"), fell, listed(305, factor = 0.5)) != null)
    }

    @Test
    fun otherEventsAreHiddenToo() {
        assertHidden("ret(5) < -10", bars(300, 297, 0.7), listed(297, PriceAction.DEMERGER))
        assertHidden("ret(5) < -4", bars(300, 297, 0.94), listed(297, PriceAction.RIGHTS))
        assertHidden("change > 5", bars(300, 299, 10.0), listed(299, PriceAction.CONSOLIDATION, 10.0))
        assertHidden("ret(21) > 20", bars(300, 290, 10.0), listed(290, PriceAction.CONSOLIDATION))
    }

    @Test
    fun aHolidayExDateCountsForTheNextSession() {
        val monday = (290 until 300).first { date(it).dayOfWeek == DayOfWeek.MONDAY }
        assertHidden("ret(21) < -5", bars(300, monday, 0.8), lookup(PriceEvent("X", date(monday).minusDays(1), PriceAction.BONUS)))
    }

    @Test
    fun adjustedBarsStayUsable() {
        val adjusted = CorporateActions.scaled(bars(300, 295, 0.8), listOf(millis(295) to 1.25))
        val events = listed(295, factor = 0.8)
        assertEquals(EventGaps.NONE, EventGaps.of("X", adjusted, events))
        val real = adjusted.dropLast(1) + adjusted.last().let { it.copy(open = it.close * 0.88, close = it.close * 0.88) }
        assertFalse(run(rule("ret(21) < -10"), real, events)!!.bonusUnchecked)
    }

    /** [bars] as swinging, but with bar [at] opening and closing at these. */
    private fun day(bars: List<Candle>, at: Int, open: Double, close: Double) = bars.mapIndexed { i, b -> if (i == at) b.copy(open = open, high = maxOf(open, close), low = minOf(open, close), close = close) else b }
    private fun breaks(bars: List<Candle>, events: EventLookup) = EventGaps.of("X", bars, events).known.keys

    @Test
    fun aTopUpThatRestatedTwoSessionsBeforeTheExDateIsSeen() {
        val closes = listOf(100.0, 100.0, 80.0, 80.0, 80.0)
        val bars = closes.mapIndexed { i, c -> Candle(millis(i), c, c, c, c, 1000.0) }
        assertEquals(setOf(2), breaks(bars, listed(4, factor = 0.8)))
        // Zerodha restates a week at most; further back a fall of this size is a real one.
        assertEquals(emptySet<Int>(), breaks(bars(300, 270, 0.8), listed(290, factor = 0.8)))
        // NSE's history, a year of it, only for the large events; a fall that a price band allows is real.
        assertEquals(setOf(60), breaks(bars(300, 60, 0.5), listed(299, factor = 0.5)))
        assertEquals(emptySet<Int>(), breaks(bars(300, 270, 0.81), listed(299, factor = 2 / 3.0)))
    }

    @Test
    fun aKnownRatioIsRecognisedByTheNearnessOfOpenOrClose() {
        val f = 10 / 11.0
        // Opened 6% up on the restated price and gave it all back.
        val up = day(bars(300, 299, f), 299, 100.0 * f * 1.06, 100.0 * f).let { day(it, 298, 100.0, 100.0) }
        assertEquals(setOf(299), breaks(up, listed(299, factor = f)))
        // Restated bars that really rose 8%.
        val rose = day(day(bars(300), 298, 100.0, 100.0), 299, 101.0, 108.0)
        assertEquals(emptySet<Int>(), breaks(rose, listed(299, factor = f)))
        assertEquals(8.0, run(rule("change > 5"), rose, listed(299, factor = f))!!.changePercent!!, 1e-9)
        // A bonus and a split on one day.
        val both = lookup(PriceEvent("X", date(299), PriceAction.BONUS, 0.5), PriceEvent("X", date(299), PriceAction.SPLIT, 0.2))
        assertEquals(setOf(299), breaks(bars(300, 299, 0.1), both))
        // The close alone shows a rights issue too, but nothing upward does.
        assertEquals(setOf(299), breaks(day(day(bars(300), 298, 100.0, 100.0), 299, 99.0, 95.0), listed(299, PriceAction.RIGHTS)))
        assertEquals(emptySet<Int>(), breaks(bars(300, 299, 1.1), listed(299, PriceAction.RIGHTS)))
    }

    @Test
    fun aRealMoveWeeksBeforeAnEventIsKept() {
        assertTrue(run(rule("ret(63) < -30"), bars(300, 260, 0.65), listed(295, PriceAction.RIGHTS)) != null)
        assertTrue(run(rule("ret(63) > 30"), bars(300, 260, 1.5), listed(295, factor = 0.5)) != null)
        assertTrue(run(rule("ret(63) > 30"), bars(300, 293, 1.5), listed(295, factor = 0.5)) != null)
    }

    @Test
    fun realFallsAreKept() {
        val none = lookup()
        for (f in listOf("change < -5", "ret(5) < -10", "fromsma(50) < -10")) assertFalse(run(rule(f), bars(300, 299, 0.88), none)!!.bonusUnchecked)
        // Listed for another stock.
        assertTrue(run(rule("change < -5"), bars(300, 299, 0.88), lookup(PriceEvent("Y", date(299), PriceAction.BONUS))) != null)
        // A bonus a week ago is outside a one-day window, though inside a month's.
        val both = bars(300, 294, 0.8).let { it.dropLast(1) + it.last().let { b -> b.copy(open = b.close * 0.88, close = b.close * 0.88) } }
        assertEquals(-12.0, run(rule("change < -5"), both, listed(294))!!.changePercent!!, 1.2)
        assertNull(run(rule("ret(21) < -5"), both, listed(294)))
    }

    @Test
    fun withoutAListAFallIsKeptAndMarked() {
        val fell = bars(300, 299, 0.8)
        val hit = run(rule("change < -5"), fell, null)!!
        assertTrue(hit.bonusUnchecked)
        assertTrue(EventGaps.UNCHECKED in ScanDigest.lines(listOf(hit)).single())
        // A list that ends the day before says nothing of today.
        val old: EventLookup = { _, _, to -> if (to > date(298)) null else emptyList() }
        assertTrue(run(rule("change < -5"), fell, old)!!.bonusUnchecked)
        // Outside the window there is nothing to doubt, and a small rise is never a bonus.
        assertFalse(run(rule("change > 0.5"), bars(300, 200, 0.8), null)!!.bonusUnchecked)
        assertFalse(run(rule("change > 5"), bars(300, 299, 1.08), null)!!.bonusUnchecked)
    }

    @Test
    fun notDoesNotTurnUnknownIntoAMatch() {
        val fell = bars(300, 299, 0.8)
        for (f in listOf("not change > -5", "not (ret(5) > -5)", "not within(3, change > -5) and close > 0", "not streak(change > 0) >= 400")) {
            assertNull(f, run(rule(f), fell, listed(299)))
        }
    }

    @Test
    fun aStreakCutByABonusIsUnknown() {
        // Up each day since the bonus five sessions back: how much longer it ran is not known.
        val up = List(300) { i -> (100.0 + i * 0.5) * if (i >= 295) 0.8 else 1.0 }.mapIndexed { i, c -> Candle(millis(i), c, c, c, c, 1000.0) }
        assertNull(run(rule("streak(change > 0) >= 4"), up, listed(295)))
        assertEquals(4.0, ScanEngine.run("X", up, listOf(ScanRule.MOVES.single { it.id == "move:up-days" })).single().sortValue!!, 0.0)
        // A down day since then settles it.
        val dipped = up.mapIndexed { i, b -> if (i == 296) b.copy(close = b.close * 0.98) else b }
        assertEquals(1, run(rule("streak(change > 0) >= 3"), dipped, listed(295))!!.streak)
    }

    @Test
    fun averagesAndLevelsStayAsTheyWere() {
        val fell = bars(302, 300, 0.8).dropLast(1)
        for (f in listOf("rsi(14) < 40", "close < sma(50)", "close < 90", "close crosses below ema(20)", "ago(sma(20), 5) > close")) {
            assertTrue(f, run(rule(f), fell, listed(300)) != null)
        }
        // The row does not show the bonus as the day's fall either.
        assertNull(run(rule("close < 90"), fell, listed(300))!!.changePercent)
    }

    @Test
    fun readyMadeScansAndTheLeadAreGuarded() {
        val fell = bars(300, 299, 0.8)
        for (scan in listOf(Scan.GAP_DOWN, Scan.YEAR_LOW)) {
            val rule = ScanRule.single(scan)
            assertTrue(ScanEngine.run("X", fell, listOf(rule)).isNotEmpty())
            assertNull(run(rule, fell, listed(299)))
        }
        val lead = mapOf(Formula.Fact.LEAD to -30.0)
        assertNull(run(rule("lead < -15"), bars(300, 100, 0.8), listed(100), lead))
        assertTrue(leftOut(rule("lead < -15"), bars(300, 100, 0.8), listed(100), lead) != null)
        // Bars without a Nifty day are left out, so the lead reaches ten sessions further back.
        val nifty = RelativeStrength.closes(bars(300).filterIndexed { i, _ -> i !in 200 until 210 }.map { it.openTimeMillis to 100.0 })
        fun dated(series: List<Candle>) = DatedFacts(
            mapOf(Formula.Fact.LEAD to RelativeStrength.of(series, nifty)!!.blend),
            RelativeStrength.history(series, nifty, Formula.MAX_PERIOD), RelativeStrength.spans(series, nifty, Formula.MAX_PERIOD),
        )
        val old = bars(300, 299 - 255, 0.8)
        assertTrue(run(rule("lead < -5"), old, lookup(), dated(old)) != null)
        assertNull(run(rule("lead < -5"), old, listed(299 - 255, factor = 0.8), dated(old)))
        val older = bars(300, 299 - 262, 0.8)
        assertTrue(run(rule("lead < 5"), older, listed(299 - 262, factor = 0.8), dated(older)) != null)
        // Older than the year it is measured across.
        assertTrue(run(rule("lead < -15"), bars(300, 40, 0.8), listed(40), lead) != null)
    }

    private val alert = IndicatorAlert("a", "X", "Fall", "change < -5", lastHeld = false)
    private fun check(alert: IndicatorAlert, bars: List<Candle>, events: EventLookup?) = IndicatorAlerts.check(listOf(alert), mapOf("X" to bars), emptyMap(), bars.last().openTimeMillis, events = events)

    @Test
    fun anAlertOnAFallIsSilentForABonusAndRingsForAFall() {
        val (after, none) = check(alert, bars(300, 299, 0.8), listed(299))
        assertTrue(none.isEmpty())
        val next = bars(301, 299, 0.8).let { it.dropLast(1) + it.last().let { b -> b.copy(close = b.close * 0.9) } }
        assertNull(check(after.single(), next, listed(299)).second.single().note)
        assertTrue(EventGaps.UNCHECKED in IndicatorAlerts.detail(check(alert, bars(300, 299, 0.8), null).second.single()))
    }

    /** Rings of [formula], by bar, as each day from [from] is checked with the bars [seen] on it. */
    private fun rings(formula: String, from: Int, to: Int, events: EventLookup, seen: (Int) -> List<Candle>): List<Int> {
        var stored = alert.copy(formula = formula)
        return (from..to).filter { i -> check(stored, seen(i), events).let { (after, hits) -> stored = after.single(); hits.isNotEmpty() } }
    }

    @Test
    fun aRealFallRingsOnceAcrossABonus() {
        // A real 20% off at bar 280 and a 1:4 bonus at 290, for which the bars are restated at 293.
        val raw = CorporateActions.scaled(bars(300, 280, 0.8), listOf(millis(290) to 1.0)).mapIndexed { i, b -> if (i >= 290) b.copy(open = b.open * 0.8, high = b.high * 0.8, low = b.low * 0.8, close = b.close * 0.8) else b }
        val restated = CorporateActions.scaled(raw, listOf(millis(290) to 1.25))
        for (f in listOf("from52h < -10", "ret(21) < -10", "ret(63) < -10")) {
            assertEquals(f, listOf(280), rings(f, 278, 296, listed(290, factor = 0.8)) { i -> (if (i >= 293) restated else raw).take(i + 1) })
        }
    }

    @Test
    fun anAlertMadeOrSetAgainOnABonusDayRingsForTheNextRealFall() {
        val day = bars(300, 299, 0.8)
        val next = bars(301, 299, 0.8).let { it.dropLast(1) + it.last().let { b -> b.copy(close = b.close * 0.9) } }
        val events = listed(299, factor = 0.8)
        val made = newIndicatorAlert("X", "", "change < -5", true, Timeframe.DAY, day, emptyList(), emptyList(), millis(299), events).getOrThrow()
        assertEquals(false, made.lastHeld)
        assertEquals(1, check(check(made, day, events).first.single(), next, events).second.size)
        val again = check(made.copy(lastHeld = null), day, events).first.single()
        assertEquals(1, check(again, next, events).second.size)
    }

    @Test
    fun anIntradayAlertKeepsItsStateThroughABonus() {
        // Five-minute bars over two sessions, with a fall that holds before the 1:4 bonus and after it.
        fun five(day: Int, n: Int, close: (Int) -> Double) = List(n) { i -> close(i).let { Candle(millis(day) + (555 + 5 * i) * 60_000L, it, it, it, it, 100.0) } }
        val before = five(290, 75) { if (it < 70) 100.0 else 90.0 }
        val after = five(291, 12) { 72.0 - it }
        val at = after.last().openTimeMillis + 60 * 60_000L
        val held = alert.copy(formula = "ret(10) < -5", frame = Timeframe.M5, lastHeld = true, lastBarMillis = before.last().openTimeMillis)
        fun hits(events: EventLookup) = IndicatorAlerts.check(listOf(held), emptyMap(), emptyMap(), at, fiveMinute = mapOf("X" to before + after), events = events)
        assertTrue(hits(listed(291, factor = 0.8)).second.isEmpty())
    }

    @Test
    fun aPriceLevelStillRingsAndNamesTheBonus() {
        val level = alert.copy(formula = "close < 90")
        val hit = check(level, bars(300, 299, 0.8), listed(299)).second.single()
        assertTrue("Today is the ex-date of a bonus." in IndicatorAlerts.detail(hit))
    }

    @Test
    fun theStockPageAndAskSkipABonus() {
        val fell = bars(300, 299, 0.8)
        fun page(gaps: EventGaps?) = SymbolSignalsBuilder.build("X", fell, emptyList(), null, null, ScanRule.BUILT_IN, millis(299), gaps)
        fun names(events: EventLookup?) = page(EventGaps.of("X", fell, events)).hits.map { it.rule.name }
        assertTrue(names(lookup()).containsAll(listOf("52-week low", "Gap down")))
        assertTrue(names(listed(299, factor = 0.8)).none { it == "52-week low" || it == "Gap down" })
        assertTrue(page(EventGaps.of("X", fell, null)).hits.first { it.rule.name == "Gap down" }.bonusUnchecked)
        // Until the list is read there is the rest of the card, and no scan.
        assertTrue(page(null).hits.isEmpty() && page(null).pivots != null)

        fun ask(events: EventLookup?) = AskContext.scans(mapOf("X" to fell), listOf(ScanRule.single(Scan.GAP_DOWN)), emptyMap(), EventGaps.all(mapOf("X" to fell), events), 0)
        assertEquals(listOf("X: Gap down (new)"), ask(lookup()))
        assertEquals(listOf("X: Gap down (new, ${EventGaps.UNCHECKED})"), ask(null))
        assertEquals(listOf("Left out: X, bonus on ${ScanResults.date(millis(299))}."), ask(listed(299, factor = 0.8)))
    }

    private fun results(rule: ScanRule, series: Map<String, List<Candle>>, events: EventLookup?) =
        ScanResults.of(series.keys, series, emptyMap(), listOf(rule), emptyMap(), series.values.maxOf { it.last().openTimeMillis }, EventGaps.all(series, events))

    @Test
    fun theResultNamesWhatWasLeftOut() {
        val day = rule("change < -5")
        val series = mapOf("X" to bars(300, 299, 0.8), "Y" to bars(300, 299, 0.88))
        val got = results(day, series, listed(299))
        assertEquals(listOf("Y"), got.hits.getValue(day.id).map { it.symbol })
        assertEquals(1, got.judged(listOf(day)))
        val said = "Left out: X, bonus on ${ScanResults.date(millis(299))}."
        assertEquals(said, got.unchecked(day))
        assertTrue(said in results(day, series - "Y", listed(299)).emptyNote(day))
        assertTrue(said in ScanAnswers.scan("falls", listOf(day), got).text)
        assertTrue("X ₹80.80, 1 day, ${EventGaps.UNCHECKED}" in ScanAnswers.scan("falls", listOf(rule("close < 90")), results(rule("close < 90"), series, null)).text.replace(Regex(" [−+-][0-9.]+%"), ""))
        val many = (1..7).map { LeftOut("S$it", PriceEvent("S$it", date(0), PriceAction.RIGHTS)) }
        assertTrue(LeftOut.note(many)!!.endsWith("S5, rights issue on 2 Jun and 2 more."))
    }

    @Test
    fun oneStockAheadDoesNotHideTheRest() {
        val day = rule("change < -5")
        val fell = bars(299, 298, 0.88)
        val series = mapOf("A" to fell, "B" to fell, "C" to fell, "AHEAD" to bars(300), "BEHIND" to fell.dropLast(1))
        val got = results(day, series, lookup())
        assertEquals(millis(298), got.sessionMillis)
        assertEquals(listOf("A", "B", "C"), got.hits.getValue(day.id).map { it.symbol }.sorted())
        assertEquals(4, got.judged(listOf(day)))
        assertTrue("not loaded yet" in got.unchecked(day))
        // Once most have the new session, those without it are the ones not loaded.
        val later = results(day, series + ("B" to bars(300)) + ("C" to bars(300)), lookup())
        assertEquals(millis(299), later.sessionMillis)
        assertNull(later.hits[day.id])
    }
}

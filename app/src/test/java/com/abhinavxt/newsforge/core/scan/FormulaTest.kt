package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulaTest {

    private val day = 24L * 60 * 60 * 1000

    private fun bar(i: Int, close: Double, volume: Double = 1000.0) =
        Candle(i * day, close, close + 1, close - 1, close, volume)

    private fun ok(text: String) = (Formula.parse(text) as Formula.Parsed.Ok).query

    @Test
    fun parsesSeriesPeriodsOperatorsAndScaling() {
        val query = ok("RSI(14) < 30 and close crosses above 1.02 * ema(21) AND volratio > 2")
        val c = query.conditions
        assertEquals(3, c.size)
        assertEquals(Formula.Op.LT, c[0].op)
        assertEquals(Formula.Operand.Of(Formula.Series.RSI, 14), c[0].left)
        assertEquals(Formula.Operand.Const(30.0), c[0].right)
        assertEquals(Formula.Op.CROSS_ABOVE, c[1].op)
        assertEquals(Formula.Operand.Of(Formula.Series.EMA, 21, 1.02), c[1].right)
        // A period left out takes the default.
        assertEquals(Formula.Operand.Of(Formula.Series.VOL_RATIO, 20), c[2].left)
    }

    @Test
    fun formatRoundTrips() {
        val text = "rsi(14) < 30 and close crosses above 1.02 * ema(21) and macd > signal"
        assertEquals(text, Formula.format(ok(text)))
        assertEquals(ok(text), ok(Formula.format(ok(text))))
    }

    @Test
    fun orNotAndBracketsNest() {
        val text = "(rsi(2) < 10 or close < bblower(20)) and not (pe > 40 or roe < 10) sort by rs asc top 5"
        val q = ok(text)
        assertEquals(text, Formula.format(q))
        assertEquals(q, ok(Formula.format(q)))
        assertEquals(setOf(Formula.Fact.PE, Formula.Fact.ROE, Formula.Fact.STRENGTH), q.facts)
        assertEquals(5, q.top)
        assertTrue(Formula.parse("(close > 5") is Formula.Parsed.Error)
        assertTrue(Formula.parse("close > 5 or") is Formula.Parsed.Error)
        assertTrue(Formula.parse("weekly(pe) > 5") is Formula.Parsed.Error)
    }

    @Test
    fun anUnknownFactPassesNothing() {
        val bars = (0 until 5).map { bar(it, 100.0) }
        assertFalse(Formula.holds(ok("not pe > 40"), ScanInput(bars), 4))
        assertTrue(Formula.holds(ok("not pe > 40"), ScanInput(bars, mapOf(Formula.Fact.PE to 12.0)), 4))
        assertTrue(Formula.holds(ok("pe > 40 or close > 50"), ScanInput(bars), 4))
    }

    @Test
    fun weeklyReadsTheLastFinishedWeek() {
        // 5 January 1970 is a Monday: two full weeks, then a Monday and Tuesday.
        val bars = listOf(4, 5, 6, 7, 8, 11, 12, 13, 14, 15, 18, 19).mapIndexed { i, d -> bar(d, 100.0 + i) }
        val weekly = Formula.Operand.Of(Formula.Series.CLOSE, null, frame = com.abhinavxt.newsforge.core.ta.Timeframe.WEEK)
        val input = ScanInput(bars)
        assertNull(Formula.value(weekly, input, 4))
        assertEquals(104.0, Formula.value(weekly, input, 9)!!, 0.0)
        assertEquals(109.0, Formula.value(weekly, input, 11)!!, 0.0)
        assertEquals("weekly(rsi(14)) > 55", Formula.format(ok("weekly(rsi) > 55")))
    }

    @Test
    fun sortAndTopOrderTheHits() {
        val rule = ScanRule("custom:1", "Cheap", emptyList(), custom = true, formula = ok("close > 1 sort by pe asc top 2"))
        val hits = mapOf("A" to 30.0, "B" to 10.0, "C" to 20.0).flatMap { (s, pe) -> ScanEngine.run(s, listOf(bar(0, 9.0), bar(1, 9.0)), listOf(rule), facts = mapOf(Formula.Fact.PE to pe)) }
        assertEquals(listOf("B", "C"), ScanEngine.ranked(hits).map { it.symbol })
    }

    @Test
    fun badFormulasSayWhy() {
        val unknown = Formula.parse("foo(3) > 2") as Formula.Parsed.Error
        assertTrue(unknown.message.contains("foo"))
        assertTrue(Formula.parse("") is Formula.Parsed.Error)
        assertTrue(Formula.parse("close") is Formula.Parsed.Error)
        assertTrue(Formula.parse("3 > 2") is Formula.Parsed.Error)
        assertTrue((Formula.parse("macd(3) > 0") as Formula.Parsed.Error).message.contains("no period"))
        assertTrue(Formula.parse("sma(0) > 1") is Formula.Parsed.Error)
    }

    @Test
    fun crossesAboveHoldsOnlyOnTheCrossingBar() {
        val bars = (0 until 30).map { bar(it, 100.0) } + bar(30, 110.0) + bar(31, 113.0)
        val input = ScanInput(bars)
        val c = ok("close crosses above high(20)")
        assertTrue(Formula.holds(c, input, 30))
        assertFalse(Formula.holds(c, input, 31))
        assertTrue(Formula.holds(ok("close > high(20)"), input, 31))
    }

    @Test
    fun valuesMatchTheirDefinitions() {
        val bars = (0 until 10).map { bar(it, 100.0 + it, volume = if (it == 9) 4000.0 else 1000.0) }
        val input = ScanInput(bars)
        assertEquals(4.0, Formula.value(Formula.Operand.Of(Formula.Series.VOL_RATIO, 5), input, 9)!!, 1e-9)
        // ret(5): 109 against 104.
        assertEquals((109.0 - 104.0) / 104.0 * 100, Formula.value(Formula.Operand.Of(Formula.Series.RETURN, 5), input, 9)!!, 1e-9)
        assertEquals(0.0, Formula.value(Formula.Operand.Of(Formula.Series.FROM_HIGH, null), input, 9)!!, 1.0)
        assertNull(Formula.value(Formula.Operand.Of(Formula.Series.SMA, 20), input, 9))
    }

    @Test
    fun formulaRulesRunInTheEngineAndSurviveStorage() {
        val bars = (0 until 30).map { bar(it, 100.0) } + bar(30, 110.0, volume = 5000.0)
        val rule = ScanRule("custom:1", "Mine", emptyList(), custom = true, formula = ok("close crosses above high(20) and volratio(20) > 2"), bias = ScanSide.BULL)
        assertEquals(1, ScanEngine.run("ABC", bars, listOf(rule)).size)
        assertEquals(ScanSide.BULL, rule.side)
        val back = ScanEngine.decodeCustom(ScanEngine.encodeCustom(listOf(rule))).single()
        assertEquals(rule.formula, back.formula)
        assertEquals(ScanSide.BULL, back.bias)
        // Old three-field lines still read.
        val old = ScanEngine.decodeCustom("custom:2|Old|BREAKOUT").single()
        assertEquals(listOf(Scan.BREAKOUT), old.steps)
        assertNull(old.formula)
    }

    @Test
    fun everyExampleAndPresetParses() {
        (Formula.EXAMPLES.map { it.second } + IndicatorAlerts.PRESETS.map { it.second }).forEach {
            assertTrue(it, Formula.parse(it) is Formula.Parsed.Ok)
        }
    }

    @Test
    fun indicatorAlertFiresOnceWhenItTurnsTrue() {
        val flat = (0 until 30).map { bar(it, 100.0) }
        val alert = IndicatorAlert("a", "ABC", "Breakout", "close > high(20)", repeat = true, lastHeld = false)
        val (quiet, none) = IndicatorAlerts.check(listOf(alert), mapOf("ABC" to flat), emptyMap(), 30 * day)
        assertTrue(none.isEmpty())
        assertEquals(false, quiet.single().lastHeld)

        val broke = flat + bar(30, 110.0)
        val (after, hits) = IndicatorAlerts.check(quiet, mapOf("ABC" to broke), emptyMap(), 30 * day)
        assertEquals(1, hits.size)
        assertTrue(hits.single().readings.single().leftValue!! > 100)
        assertEquals(true, after.single().lastHeld)
        // Still true on the next check: no second ring.
        val (_, again) = IndicatorAlerts.check(after, mapOf("ABC" to broke), emptyMap(), 30 * day)
        assertTrue(again.isEmpty())
    }

    @Test
    fun aHeldLevelDoesNotRingAgainAfterANightWithoutTodaysBar() {
        val bars = (0 until 30).map { bar(it, 100.0) }
        val alert = IndicatorAlert("a", "ABC", "Breakout", "close > high(20)", lastHeld = true)
        fun quote(at: Long) = mapOf("ABC" to DeskPayload(symbol = "ABC", kind = "quote", timestampMillis = at, ltp = 120.0))
        // Evening: the quote is hours old and today's bar is not stored yet.
        val (evening, _) = IndicatorAlerts.check(listOf(alert), mapOf("ABC" to bars), quote(30 * day), 30 * day + day / 4)
        assertEquals(true, evening.single().lastHeld)
        val (_, rings) = IndicatorAlerts.check(evening, mapOf("ABC" to bars), quote(31 * day), 31 * day)
        assertTrue(rings.isEmpty())
    }

    @Test
    fun oneShotAlertDisarmsAndUnknownFirstStateDoesNotRing() {
        val bars = (0 until 30).map { bar(it, 100.0) } + bar(30, 110.0)
        val fresh = IndicatorAlert("b", "ABC", "x", "close > high(20)", repeat = false)
        val (first, hits) = IndicatorAlerts.check(listOf(fresh), mapOf("ABC" to bars), emptyMap(), 30 * day)
        assertTrue(hits.isEmpty())
        assertEquals(true, first.single().lastHeld)
        val armed = fresh.copy(lastHeld = false)
        val (after, fired) = IndicatorAlerts.check(listOf(armed), mapOf("ABC" to bars), emptyMap(), 30 * day)
        assertEquals(1, fired.size)
        assertFalse(after.single().armed)
    }

    @Test
    fun liveQuoteBecomesTodaysBar() {
        val bars = (0 until 5).map { bar(it, 100.0) }
        val now = 6 * day
        val quote = DeskPayload(symbol = "ABC", kind = "quote", timestampMillis = now, ltp = 120.0, dayOpen = 101.0)
        val live = IndicatorAlerts.withLive(bars, quote, now)
        assertEquals(6, live.size)
        assertEquals(120.0, live.last().close, 0.0)
        assertEquals(101.0, live.last().open, 0.0)
        // Over today's stored bar it writes in place.
        val again = IndicatorAlerts.withLive(live.dropLast(1) + live.last().copy(close = 119.0), quote.copy(ltp = 121.0), now)
        assertEquals(6, again.size)
        assertEquals(121.0, again.last().close, 0.0)
    }

    @Test
    fun alertsSurviveStorage() {
        val a = IndicatorAlert("x", "BEL", "RSI up", "rsi(14) crosses above 30", repeat = false, armed = true, lastHeld = false, lastFiredMillis = 5L)
        assertEquals(listOf(a), IndicatorAlerts.decode(IndicatorAlerts.encode(listOf(a))))
    }
}

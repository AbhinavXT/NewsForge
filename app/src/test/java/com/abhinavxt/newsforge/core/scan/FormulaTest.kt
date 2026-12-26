package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Timeframe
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
        assertEquals("Condition 1: one side needs a value such as price or rsi(14)", (Formula.parse("3 > 2") as Formula.Parsed.Error).message)
        assertTrue((Formula.parse("macd(3) > 0") as Formula.Parsed.Error).message.contains("no period"))
        assertTrue(Formula.parse("sma(0) > 1") is Formula.Parsed.Error)
        assertTrue(Formula.parse("sma(99999999999) > 1") is Formula.Parsed.Error)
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
    fun readyScreensFindTheCompanyAndStayOutOfTheAlwaysRunList() {
        assertTrue(ScanRule.SCREENS.all { it.needsAccounts && it.onlyToday && it.note.isNotEmpty() })
        assertEquals(ScanRule.SCREENS.size, ScanRule.SCREENS.map { it.id }.toSet().size)
        assertTrue(ScanRule.BUILT_IN.none { it.needsAccounts })
        val rule = ScanRule.SCREENS.single { it.id == "screen:debt-free" }
        val bars = (0 until 30).map { bar(it, 100.0) }
        val good = mapOf(Formula.Fact.DEBT_EQUITY to 0.0, Formula.Fact.SALES_GROWTH to 20.0, Formula.Fact.PROFIT_GROWTH to 25.0, Formula.Fact.ROCE to 22.0)
        assertEquals(1, ScanEngine.run("ABC", bars, listOf(rule), facts = good).size)
        assertEquals(0, ScanEngine.run("ABC", bars, listOf(rule), facts = good + (Formula.Fact.DEBT_EQUITY to 0.6)).size)
        // Its accounts are enough: one bar, the price on the company page, has to do.
        assertEquals(1, ScanEngine.run("ABC", bars.take(1), listOf(rule), facts = good).size)
        assertEquals(listOf("screen:leaders", "screen:dip"), ScanRule.SCREENS.filterNot { it.accountsOnly }.map { it.id })
        // An unknown figure is not a pass.
        assertEquals(0, ScanEngine.run("ABC", bars, listOf(rule), facts = good - Formula.Fact.DEBT_EQUITY).size)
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
        val a = IndicatorAlert("x", "BEL", "RSI up", "rsi(14) crosses above 30", repeat = false, armed = true, lastHeld = false, lastFiredMillis = 5L, frame = Timeframe.H1, lastBarMillis = 7L)
        assertEquals(listOf(a), IndicatorAlerts.decode(IndicatorAlerts.encode(listOf(a))))
        // One saved before alerts had a bar size.
        assertEquals(Timeframe.DAY, IndicatorAlerts.decode("x\tBEL\tRSI\trsi(14) > 70\ttrue\ttrue\tfalse\t").single().frame)
    }

    // 09:15 in India on Monday 5 January 2026.
    private val open = java.time.ZonedDateTime.of(2026, 1, 5, 9, 15, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private val minute = 60_000L

    private fun five(closes: List<Double>) = closes.mapIndexed { i, c -> Candle(open + i * 5 * minute, c, c, c, c, 0.0) }

    @Test
    fun anIntradayBarCountsOnlyOnceItIsFinal() {
        val bars = five(List(6) { 100.0 })
        fun finished(at: Long, from: List<Candle> = bars) = IndicatorAlerts.finishedBars(from, Timeframe.M15, open + at * minute).size
        // 09:45 has struck, but the 09:40 bar may be a copy taken while it formed.
        assertEquals(1, finished(30))
        assertEquals(2, finished(30, five(List(7) { 100.0 })))
        assertEquals(2, finished(40))
        // The day's last hourly bar ends at the close, not at 16:15.
        val last = Candle(open + 360 * minute, 1.0, 1.0, 1.0, 1.0, 0.0)
        assertEquals(open + 375 * minute, ChartBars.endMillis(last, Timeframe.H1))
    }

    @Test
    fun anIntradayCrossBetweenTwoChecksStillRingsOnce() {
        val alert = IndicatorAlert("a", "ABC", "Up", "close crosses above 105", lastHeld = false, frame = Timeframe.M5, lastBarMillis = open)
        // Crosses on the third bar and has moved on by the time anyone looks.
        val bars = mapOf("ABC" to five(listOf(100.0, 100.0, 110.0, 111.0, 112.0, 112.0)))
        val now = open + 26 * minute
        val (after, hits) = IndicatorAlerts.check(listOf(alert), emptyMap(), emptyMap(), now, bars)
        assertEquals(110.0, hits.single().price, 0.0)
        assertTrue(IndicatorAlerts.detail(hits.single()).contains("5m bar to 09:30"))
        assertTrue(IndicatorAlerts.check(after, emptyMap(), emptyMap(), now, bars).second.isEmpty())
        // The same bars read the next day are old news, and a new alert only takes its bearings.
        assertTrue(IndicatorAlerts.check(listOf(alert), emptyMap(), emptyMap(), now + day, bars).second.isEmpty())
        assertTrue(IndicatorAlerts.check(listOf(alert.copy(lastHeld = null, lastBarMillis = null)), emptyMap(), emptyMap(), now, bars).second.isEmpty())
    }

    @Test
    fun theTrailingStopRingsWhenThePriceFallsThroughIt() {
        val rising = (0 until 60).map { bar(it, 100.0 + it) }
        val alert = IndicatorAlert("t", "ABC", "Stop", IndicatorAlerts.TRAIL_FORMULA, lastHeld = false)
        assertEquals(IndicatorAlerts.TRAIL_FORMULA, Formula.format(ok(IndicatorAlerts.TRAIL_FORMULA)))
        val (calm, none) = IndicatorAlerts.check(listOf(alert), mapOf("ABC" to rising), emptyMap(), 59 * day)
        assertTrue(none.isEmpty())
        val fell = rising + bar(60, 140.0)
        val (after, hits) = IndicatorAlerts.check(calm, mapOf("ABC" to fell), emptyMap(), 60 * day)
        assertEquals(1, hits.size)
        assertTrue(IndicatorAlerts.check(after, mapOf("ABC" to fell + bar(61, 139.0)), emptyMap(), 61 * day).second.isEmpty())
    }

    @Test
    fun supertrendTurnsWithThePriceAndAdxKnowsATrend() {
        val up = (0 until 60).map { bar(it, 100.0 + it) }
        assertEquals(true, IndicatorAlerts.holds("adx(14) > 25 and close > supertrend(10)", up))
        assertEquals(true, IndicatorAlerts.holds("close crosses below supertrend(10)", up + bar(60, 120.0)))
        assertNull(IndicatorAlerts.holds("adx(14) > 25", up.take(20)))
    }

    @Test
    fun valuesThatNeedDailyBarsAreRefusedOnShorterOnes() {
        assertNull(IndicatorAlerts.problem(ok("from52h > -2"), Timeframe.DAY))
        assertTrue(IndicatorAlerts.problem(ok("from52h > -2"), Timeframe.M15) != null)
        assertTrue(IndicatorAlerts.problem(ok("weekly(rsi(14)) > 55"), Timeframe.H1) != null)
        assertTrue(IndicatorAlerts.problem(ok("close > sma(200)"), Timeframe.H1) != null)
        assertNull(IndicatorAlerts.problem(ok("close > sma(200)"), Timeframe.M15))
    }

    @Test
    fun rangesAndLookBacksParseAndRoundTrip() {
        for (text in listOf(
            "within(5, rsi(14) crosses above 30) and close > 1.1 * ago(close, 20)",
            "bars_since(close > sma(200)) > 60", "2 * streak(close > open or change > 1) >= 4", "ago(weekly(rsi(14)), 5) < 40",
            "not within(3, close < 5)", "close crosses above avwap(20260105)", "stoch(14) < 20 and cci(20) > -100 and close > kcupper(20)",
        )) assertEquals(text, Formula.format(ok(text)))
        assertEquals("40 < rsi(14) and rsi(14) < 60", Formula.format(ok("40 < rsi < 60")))
        assertEquals(setOf(Formula.Fact.PE), ok("streak(pe > 5) > 1").facts)
        for (bad in listOf("1 < rsi < 5 < 9", "close crosses above ema(9) > 3", "within(close > 5)", "within(0, close > 5)", "ago(close, 0) > 1", "ago(5, 2) < close", "ago(pe, 2) > 1", "avwap > 5", "avwap(20261399) > 5", "weekly(ago(close, 2)) > 1", "streak(close) > 2")) {
            assertTrue(bad, Formula.parse(bad) is Formula.Parsed.Error)
        }
    }

    @Test
    fun lookBacksCountBars() {
        // Up on bars 1, 2, 3; down on 4; up on 5 and 6.
        val input = ScanInput(listOf(10.0, 11.0, 12.0, 13.0, 9.0, 10.0, 11.0).mapIndexed { i, c -> bar(i, c) })
        fun at(text: String, i: Int = 6) = Formula.holds(ok(text), input, i)
        val up = "close > ago(close, 1)"
        assertTrue(at("streak($up) >= 2"))
        assertFalse(at("streak($up) > 2"))
        assertTrue(at("streak($up) >= 3", 3))
        assertTrue(at("bars_since(close < 10) <= 2 and bars_since(close < 10) >= 2"))
        assertFalse("never held is not recent", at("bars_since(close > 50) < 5"))
        assertTrue(at("within(4, close > 12.5)"))
        assertFalse(at("within(3, close > 12.5)"))
        assertTrue(at("9 < close < 12"))
        assertFalse(at("9 < close < 11"))
    }

    @Test
    fun anchoredVwapStartsOnItsDateAndNeedsBarsFromThen() {
        val bars = (0 until 6).map { Candle(open + it * day, 0.0, 10.0 + it, 10.0 + it, 10.0 + it, if (it == 3) 3.0 else 1.0) }
        val avwap = ok("close > avwap(20260107)").conditions.single().right
        assertNull(Formula.value(avwap, ScanInput(bars), 1))
        assertEquals((12.0 + 3 * 13.0) / 4, Formula.value(avwap, ScanInput(bars), 3)!!, 1e-9)
        assertNull(Formula.value(ok("close > avwap(20251001)").conditions.single().right, ScanInput(bars), 5))
        assertEquals(listOf("close crosses below avwap(20260105)", "close crosses above avwap(20260110)"), IndicatorAlerts.anchored(bars).map { it.second })
    }

    @Test
    fun explainNamesTheConditionThatFailed() {
        val input = ScanInput((0 until 30).map { bar(it, 100.0 + it) }, mapOf(Formula.Fact.PE to 50.0))
        val parts = Formula.explain(ok("close > sma(20) and pe < 30 and roe > 15 and close > sma(200)"), input, 29)
        assertEquals(listOf(true, false, null, null), parts.map { it.holds })
        assertEquals("pe is 50.00", parts[1].values)
        assertEquals("roe is not known", parts[2].values)
    }

    @Test
    fun agreementRingsWhenItIsReachedAndNeverBeforeItIsKnown() {
        assertNull(IndicatorAlerts.problem(ok("agree >= 60"), Timeframe.DAY))
        assertTrue(IndicatorAlerts.problem(ok("agree >= 60"), Timeframe.M15) != null)
        assertTrue(IndicatorAlerts.problem(ok("agree >= 60 and pe < 5"), Timeframe.DAY) != null)
        val now = open + 21 * day
        val daily = (0..60).map { Candle(now - (60 - it) * day, 100.0 + it, 101.0 + it, 99.0 + it, 100.0 + it, 1.0) }
        fun rising(up: Boolean) = mapOf("ABC" to five(List(500) { 100.0 + it * (if (up) 0.1 else -0.1) }))
        val alert = IndicatorAlert("g", "ABC", "Up", "agree >= 60", lastHeld = null)
        assertNull(IndicatorAlerts.check(listOf(alert), mapOf("ABC" to daily), emptyMap(), now).first.single().lastHeld)
        val (after, none) = IndicatorAlerts.check(listOf(alert), mapOf("ABC" to daily), emptyMap(), now, rising(false))
        assertTrue(none.isEmpty())
        assertEquals(false, after.single().lastHeld)
        assertEquals(1, IndicatorAlerts.check(after, mapOf("ABC" to daily), emptyMap(), now, rising(true)).second.size)
    }

    @Test
    fun oneMinuteAlertsReadOneMinuteBars() {
        val bars = listOf(100.0, 100.0, 110.0, 110.0).mapIndexed { i, c -> Candle(open + i * minute, c, c, c, c, 0.0) }
        val alert = IndicatorAlert("m", "ABC", "Up", "close > 105", lastHeld = false, frame = Timeframe.M1, lastBarMillis = open)
        fun check(minuteBars: Map<String, List<Candle>>) = IndicatorAlerts.check(listOf(alert), emptyMap(), emptyMap(), open + 4 * minute, minute = minuteBars).second
        assertEquals(1, check(mapOf("ABC" to bars)).size)
        assertTrue(check(emptyMap()).isEmpty())
    }

    @Test
    fun priceIsTheCloseAndAFigureMayCarryRupeesAndCommas() {
        for ((typed, stored) in listOf(
            "price < 699" to "close < 699",
            "PRICE < ₹699" to "close < 699",
            "price < 1,699" to "close < 1699",
            "price < ₹1,23,456.5" to "close < 123456.5",
            "ago(price, 5) > 2 * price" to "ago(close, 5) > 2 * close",
            "weekly(price) > 100" to "weekly(close) > 100",
            "within(3, price < 1,699)" to "within(3, close < 1699)",
        )) assertEquals(typed, stored, Formula.format(ok(typed)))
        assertTrue(Formula.parse("price < 16,99") is Formula.Parsed.Error)
    }

    /** Canonical text is what is saved, so the file holds what each formula printed before maths was added. */
    @Test
    fun formulasFromBeforeMathsPrintAsTheyDid() {
        val lines = javaClass.getResource("/scan/formula_printing.tsv")!!.readText().lines().filter { it.isNotEmpty() }
        assertTrue(lines.size > 150)
        for (line in lines) {
            val (typed, printed) = line.split('\t')
            assertEquals(typed, printed, Formula.format(ok(typed)))
            assertEquals(printed, Formula.format(ok(printed)))
        }
    }

    private fun refusal(text: String) = (Formula.parse(text) as Formula.Parsed.Error).message

    private fun left(text: String, input: ScanInput, i: Int = input.size - 1): Double? =
        Formula.value(ok("$text > 0").conditions.single().left, input, i)

    private val flat = ScanInput((0 until 10).map { Candle(open + it * day, 10.0, 14.0, 8.0, 10.0 + it, 100.0) })

    @Test
    fun mathsFollowsTheUsualOrder() {
        // The last bar: open 10, high 14, low 8, close 19.
        for ((text, value) in listOf(
            "close + open * 2" to 39.0,
            "(close + open) * 2" to 58.0,
            "close - open - 1" to 8.0,
            "close - (open - 1)" to 10.0,
            "volume / open / 2" to 5.0,
            "volume / (open / 2)" to 20.0,
            "(dayhigh - daylow) / close * 100" to 600.0 / 19,
            "-close + 20" to 1.0,
            "-(dayhigh - daylow)" to -6.0,
            "close - -open" to 29.0,
            "2 * 3 * close" to 114.0,
            "close * close" to 361.0,
            "close * 1.0E-4" to 0.0019,
            "close - 1.0e-4" to 18.9999,
            "close+1e+1" to 29.0,
            "((close))" to 19.0,
        )) assertEquals(text, value, left(text, flat)!!, 1e-9)
    }

    @Test
    fun mathsPrintsWithOnlyTheBracketsItNeeds() {
        for ((typed, printed) in listOf(
            "mcap / profitgrowth < 15" to "mcap / profitgrowth < 15",
            "((dayhigh - daylow) / close) * 100 > 3" to "(dayhigh - daylow) / close * 100 > 3",
            "(close + open) + 1 > (2)" to "close + open + 1 > 2",
            "close - (open - 1) > 0" to "close - (open - 1) > 0",
            "close / (2 * open) > 1" to "close / (2 * open) > 1",
            "2 * close / 3 > open" to "2 * close / 3 > open",
            "close * 2 * 3 > 1" to "6 * close > 1",
            "close * 2 > 1" to "2 * close > 1",
            "-close < -5" to "-1 * close < -5",
            "-(close + 1) < 0" to "-1 * (close + 1) < 0",
            "2 * (close * open) > 1" to "2 * (close * open) > 1",
            "close > 1.0E-4 * volume" to "close > 1.0E-4 * volume",
            "close > 100 * 1.05" to "close > 105",
            "close > 100 / 4" to "close > 100 / 4",
            "close-open>dayhigh-daylow" to "close - open > dayhigh - daylow",
            "(close - open) crosses above (high - low) / 2" to "close - open crosses above (high(20) - low(20)) / 2",
            "1 < close / open < 3" to "1 < close / open and close / open < 3",
            "((dayhigh - daylow) / close > 1 or rsi < 30) and (close + 1) * 2 > 3" to "((dayhigh - daylow) / close > 1 or rsi(14) < 30) and (close + 1) * 2 > 3",
            "not (close - open > 0) sort by (dayhigh - daylow) / close asc top 3" to "not close - open > 0 sort by (dayhigh - daylow) / close asc top 3",
            "within(3, close - open > 0) and streak(close > open) * 2 - 1 > 0" to "within(3, close - open > 0) and 2 * streak(close > open) - 1 > 0",
            "volume > 2 * avg(volume, 5)" to "volume > 2 * avg(volume, 5)",
            "avg(2 * ago(price, 1), 5) / close > 1" to "avg(2 * ago(close, 1), 5) / close > 1",
        )) {
            val query = ok(typed)
            assertEquals(typed, printed, Formula.format(query))
            assertEquals(printed, query, ok(printed))
        }
    }

    @Test
    fun anyTreeSurvivesPrinting() {
        val random = java.util.Random(7)
        val words = listOf("close", "2 * open", "pe", "3", "-2", "avg(close, 3)", "ago(high, 1)")
        fun tree(depth: Int): String = if (depth == 0 || random.nextInt(3) == 0) words[random.nextInt(words.size)] else
            "(${tree(depth - 1)}) ${"+-*/"[random.nextInt(4)]} (${tree(depth - 1)})"
        repeat(500) {
            val text = "${tree(4)} > close"
            val query = ok(text)
            assertEquals(text, query, ok(Formula.format(query)))
        }
    }

    @Test
    fun dividingByZeroOrAnUnknownPartIsNeverAMatch() {
        for (text in listOf("close / (open - 10) > 0", "close / 0 < 1", "not close / (open - 10) > 0", "close > pe * 2", "not mcap / profitgrowth < 15", "close * 1e308 * 10 > 0")) {
            assertNull(text, Formula.judge(ok(text), flat, 9))
        }
        val facts = ScanInput(flat.candles, mapOf(Formula.Fact.MARKET_CAP to 100.0, Formula.Fact.PROFIT_GROWTH to 0.0))
        assertFalse(Formula.holds(ok("mcap / profitgrowth < 15"), facts, 9))
        assertFalse(Formula.holds(ok("not mcap / profitgrowth < 15"), facts, 9))
    }

    @Test
    fun whatAFormulaNeedsIsFoundInsideMaths() {
        val query = ok("(mcap + 1) / profitgrowth < 15 and avg(from52h, 1) > 0")
        assertEquals(setOf(Formula.Fact.MARKET_CAP, Formula.Fact.PROFIT_GROWTH), query.facts)
        val rule = ScanRule("custom:1", "n", emptyList(), formula = ok("mcap / profitgrowth < 15"))
        assertTrue(rule.needsAccounts && rule.accountsOnly && rule.onlyToday)
        assertFalse(rule.copy(formula = ok("mcap / close < 15")).accountsOnly)
        assertEquals(20, Formula.minBars(ok("(close - sma(20)) / 2 > 0 or close > sma(200)").root))
        assertEquals(200, Formula.minBars(ok("(close - sma(200)) / 2 > 0").root))
        assertEquals(25, Formula.minBars(ok("avg(sma(20), 6) > 0").root))
        assertTrue(IndicatorAlerts.problem(ok("close - from52h > 0"), Timeframe.M15) != null)
        assertTrue(IndicatorAlerts.problem(ok("avg(from52h, 2) > -5"), Timeframe.M15) != null)
        assertTrue(IndicatorAlerts.problem(ok("mcap / close > 0"), Timeframe.DAY) != null)
    }

    @Test
    fun avgIsTheMeanOfTheLastSessions() {
        assertEquals(18.0, left("avg(close, 3)", flat)!!, 1e-9)
        assertEquals(17.0, left("avg(ago(close, 1), 3)", flat)!!, 1e-9)
        assertEquals(100.0, left("avg(volume, 10)", flat)!!, 1e-9)
        assertNull(left("avg(close, 11)", flat))
        // The first of the five has no change from a day before.
        assertNull(left("avg(change, 3)", flat, 2))
    }

    @Test
    fun aBreakHidesAnExpressionAndTheWholeAvgWindow() {
        val input = ScanInput(flat.candles, breaks = setOf(6))
        assertNull(left("close - ago(close, 5)", input))
        assertNull(left("1 + ret(5) / 2", input))
        assertNull(left("avg(close, 5)", input))
        assertNull(left("2 * avg(close, 5)", input))
        assertEquals(18.0, left("avg(close, 3)", input)!!, 1e-9)
        assertEquals(18.0, left("avg(close, 4)", input, 9)!! + 0.5, 1e-9)
        // change reads the bar before the oldest in the window.
        assertNull(left("avg(change, 4)", input))
        assertTrue(left("avg(volume, 5)", input) != null)
        assertNull(Formula.judge(ok("not avg(close, 5) > 100"), input, 9))
    }

    @Test
    fun mathsThatCannotBeReadSaysWhy() {
        for ((text, message) in listOf(
            "close + > 5" to "something is missing after + in “close +”",
            "close > 5 -" to "something is missing after - in “5 -”",
            "close > * 5" to "something is missing before * in “* 5”",
            "close / > 5" to "something is missing after / in “close /”",
            "close + + 2 > 5" to "“+ 2” needs a value on both sides of +",
            "close > -" to "“-” needs a value after it",
            "(close + 1 > 5" to "A bracket is missing its pair",
            "close > 5 sort by (close + 1" to "Sort: a bracket is missing its pair",
            "close + foo > 5" to "“foo” isn't a value I know",
            "close > 5 open" to "“5 open” isn't a value I know",
            "close > 1 + 2 and 1 + 1 > 1" to "Condition 2: one side needs a value such as price or rsi(14)",
            "close > 5 sort by 1 + 2" to "Sort by a value, not a number",
            "pe * 2 crosses above 5" to "only a price value can cross",
            "ago(close - open, 1) > 0" to "ago() can't hold maths or avg()",
            "ago(avg(close, 2), 1) > 0" to "ago() can't hold maths or avg()",
            "weekly(high - low) > 0" to "weekly() can't hold maths or avg()",
            "monthly(avg(close, 2)) > 0" to "monthly() can't hold maths or avg()",
            "avg(high - low, 5) > 0" to "avg() takes one price value",
            "avg(pe, 5) > 0" to "pe is known for today only, so avg() cannot average it; average a price value, like avg(close, 20), or a yearly figure from the accounts, like avg(roce, 5)",
            "close +" to "something is missing after + in “close +”",
            "avg(weekly(close), 5) > 0" to "avg() needs a daily price value",
            "avg(close) > 0" to "avg() needs a daily price value",
            "avg(close, 251) > 0" to "avg() needs a daily price value",
        )) assertTrue("$text: ${refusal(text)}", message in refusal(text))
    }

    @Test
    fun aLongPastedTextIsRefusedRatherThanCrashing() {
        val n = 20_000
        for (text in listOf(
            "(".repeat(n) + "close" + ")".repeat(n) + " > 1",
            "(".repeat(n) + "close > 1" + ")".repeat(n),
            "not ".repeat(n) + "close > 1",
            "-".repeat(n) + "close > 1",
            "close" + " + close".repeat(n) + " > 1",
            "close" + " * close".repeat(n) + " > 1",
            "streak(".repeat(2_000) + "close > 1" + ") > 1".repeat(2_000),
            "close > 1 sort by " + "-".repeat(n) + "close",
        )) assertTrue("nested too deeply" in refusal(text))
        ok("close > 1" + " and close > 1".repeat(200))
        ok("close" + " + 1".repeat(40) + " > 1")
    }
}

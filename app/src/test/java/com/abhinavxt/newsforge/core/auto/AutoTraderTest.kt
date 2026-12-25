package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTraderTest {
    /** Weekdays from 6 January 2025. */
    private val dates: List<Long> = generateSequence(LocalDate.of(2025, 1, 6)) { it.plusDays(1) }
        .filter(MarketClock::isTradingDay).take(400).map { it.toEpochDay() }.toList()

    /** The rule under most tests: in while the close is above its 5-day average. */
    private val rule = Watched(Strategy.PRICE_SMA, listOf(5.0))
    private val proven = Judged(rule, null, null)
    private val trialPick = Judged(rule, null, "Lost money after charges")

    private fun bar(i: Int, close: Double, open: Double = close, high: Double = maxOf(open, close) + 0.5, low: Double = minOf(open, close) - 0.5, volume: Double = 1000.0) =
        Candle(LocalDate.ofEpochDay(dates[i]).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), open, high, low, close, volume)

    /** 70 flat bars, so the rule is out, then [after] from index 70. Index 70 closing higher turns it in. */
    private fun stock(vararg after: Candle.() -> Candle, volume: Double = 1000.0, price: Double = 100.0): List<Candle> =
        List(70) { bar(it, price, volume = volume) } + after.mapIndexed { i, shape -> bar(70 + i, price, volume = volume).shape() }

    private fun at(close: Double, open: Double = close, high: Double = maxOf(open, close) + 0.5, low: Double = minOf(open, close) - 0.5): Candle.() -> Candle =
        { copy(open = open, high = high, low = low, close = close) }

    private val signal = at(101.0, open = 100.0)

    private fun start(vararg symbols: String, settings: AutoSettings = AutoSettings(), picks: List<Judged> = listOf(proven)) =
        AutoState.start(settings, symbols.toList(), after = dates[68]).copy(picks = picks)

    private fun run(state: AutoState, market: Market, through: Int) = AutoTrader.catchUp(state, market, dates[through])

    private fun invariants(s: AutoState) {
        assertTrue("free cash ${AutoTrader.freeCash(s)}", AutoTrader.freeCash(s) >= -1e-6)
        val closed = s.trades.filter { !it.open }
        val held = s.trades.filter { it.open && !it.pending }
        val cash = s.settings.money - s.trades.filter { !it.pending }.sumOf { it.entry * it.quantity } +
            closed.sumOf { it.exit!! * it.quantity - it.charges }
        val price = { t: PaperTrade -> s.closes[t.symbol]?.last()?.second ?: t.entry }
        assertEquals(closed.sumOf { it.realised!! }, s.realised, 1e-6)
        val holdings = held.sumOf { price(it) * it.quantity }
        val profit = closed.sumOf { it.pnlAt(it.exit!!) } + held.sumOf { it.pnlAt(price(it)) }
        assertEquals(s.settings.money + profit - closed.sumOf { it.charges }, cash + holdings, 1e-4)
        assertEquals(cash + holdings - s.trades.filter { it.open }.sumOf { PaperCosts.toClose(it) }, AutoTrader.value(s), 1e-4)
    }

    @Test
    fun buysAtTheNextOpenWithAStopBelowTheFill() {
        val market = Market(mapOf("A" to stock(signal, at(102.0, open = 101.5))))
        val ordered = run(start("A"), market, 70)
        assertTrue(ordered.trades.single().pending)
        val t = run(ordered, market, 71).trades.single()
        assertEquals(PaperBook.slipped(101.5, buying = true), t.entry, 1e-9)
        assertEquals(t.entry * 0.92, t.stop!!, 1e-9)
        assertEquals(rule.key, t.setup)
    }

    @Test
    fun neverSpendsMoreThanFreeCashEvenAfterAGapUp() {
        val settings = AutoSettings(money = 20_000.0, riskPercent = 10.0)
        val market = Market(mapOf("A" to stock(signal, at(131.0, open = 130.0))))
        val ordered = run(start("A", settings = settings), market, 70)
        val after = run(ordered, market, 71)
        val t = after.trades.single()
        assertTrue(t.quantity < ordered.trades.single().quantity)
        assertTrue(t.cost + PaperCosts.toClose(t) <= settings.money)
        invariants(after)
    }

    @Test
    fun chargesAreReservedForOpenTrades() {
        val market = Market(mapOf("A" to stock(signal, at(102.0))))
        val s = run(start("A"), market, 71)
        val t = s.trades.single()
        assertEquals(s.settings.money - t.cost - PaperCosts.toClose(t), AutoTrader.freeCash(s), 1e-6)
        assertEquals(s.settings.money + t.pnlAt(102.0) - PaperCosts.toClose(t), AutoTrader.value(s), 1e-6)
        assertEquals(AutoTrader.value(s), s.days.last().value, 1e-9)
    }

    private fun randomSeries(seed: Int, stocks: Int = 6, length: Int = 160): Map<String, List<Candle>> {
        val r = Random(seed)
        return (0 until stocks).associate { n ->
            var close = 50.0 + r.nextInt(2000)
            "S$n" to (0 until length).mapNotNull { i ->
                val open = close * (1 + (r.nextDouble() - 0.5) * 0.06 - if (r.nextInt(60) == 0) 0.2 else 0.0)
                close = open * (1 + (r.nextDouble() - 0.48) * 0.08)
                val flat = r.nextInt(50) == 0
                if (flat) close = open
                if (r.nextInt(40) == 0) return@mapNotNull null
                bar(
                    i, close, open, high = if (flat) open else maxOf(open, close) * (1 + r.nextDouble() * 0.02),
                    low = if (flat) open else minOf(open, close) * (1 - r.nextDouble() * 0.02), volume = 100.0 + r.nextInt(10_000),
                )
            }
        }
    }

    private val everyRule = Strategy.entries.map { Judged(Watched(it, it.defaults), null, null) }

    private fun randomStart(series: Map<String, List<Candle>>, picks: List<Judged>, settings: AutoSettings = AutoSettings()) =
        AutoState.start(settings, series.keys.toList(), after = dates[65]).copy(picks = picks)

    @Test
    fun moneyIsConservedOnRandomMarkets() {
        var bought = 0
        for (seed in 0 until 200) {
            val series = randomSeries(seed)
            val market = Market(series)
            val r = Random(seed)
            val settings = AutoSettings(
                money = 20_000.0 + r.nextInt(500_000), maxOpen = 1 + r.nextInt(8), riskPercent = 0.5 + r.nextInt(5), pauseFall = 5.0 + r.nextInt(40),
            )
            var s = randomStart(series, everyRule.shuffled(r).take(3), settings)
            for (day in market.sessions.filter { it > s.lastSession }) {
                s = AutoTrader.step(s, market, day)
                invariants(s)
                if (s.pause != null && r.nextInt(10) == 0) s = AutoTrader.resumed(s)
            }
            bought += s.trades.size
        }
        assertTrue("$bought trades", bought > 1000)
    }

    @Test
    fun changingLaterBarsChangesNothingEarlier() {
        val series = randomSeries(3, length = 220)
        val cut = dates[150]
        val altered = series.mapValues { (_, bars) ->
            bars.map { c ->
                if (Market(mapOf("x" to listOf(c))).sessions.single() <= cut) c
                else c.copy(open = c.open * 3, high = c.high * 4, low = c.low / 5, close = c.close / 2, volume = c.volume * 9)
            }
        }
        // One rule at a time, so none hides behind another's order.
        for (pick in everyRule) {
            val a = AutoTrader.catchUp(randomStart(series, listOf(pick)), Market(series), cut)
            val b = AutoTrader.catchUp(randomStart(series, listOf(pick)), Market(altered), cut)
            assertEquals(pick.rule.key, a.encode(), b.encode())
        }
    }

    @Test
    fun catchingUpFiveDaysEqualsFiveDailyRuns() {
        val series = randomSeries(11)
        val market = Market(series)
        val from = AutoTrader.catchUp(randomStart(series, everyRule), market, dates[100])
        var daily = from
        for (i in 101..105) daily = AutoTrader.catchUp(daily, market, dates[i])
        val once = AutoTrader.catchUp(from, market, dates[105])
        assertTrue(once.log.any { it.second.endsWith("(caught up later)") })
        fun plain(s: AutoState) = s.encode().replace(" (caught up later)", "")
        assertEquals(plain(daily), plain(once))
    }

    @Test
    fun aSecondRunAddsNothing() {
        val series = randomSeries(5)
        val market = Market(series)
        val once = AutoTrader.catchUp(randomStart(series, everyRule), market, dates[120])
        assertEquals(once, AutoTrader.catchUp(once, market, dates[120]))
        assertEquals(once, AutoTrader.step(once, market, dates[100]))
    }

    @Test
    fun aNewTraderStartsAtTheLatestSessionOnly() {
        val market = Market(mapOf("A" to stock(signal, at(102.0))))
        val s = AutoTrader.catchUp(AutoState.start(AutoSettings(), listOf("A")), market, dates[71])
        assertEquals(listOf(dates[71]), s.days.map { it.day })
    }

    @Test
    fun aStopMissedWhileOffFillsOnItsOwnDay() {
        val market = Market(mapOf("A" to stock(signal, at(102.0), at(95.0, low = 90.0, open = 100.0), at(110.0), at(111.0))))
        val t = run(run(start("A"), market, 71), market, 74).trades.first()
        assertEquals("Stop", t.exitReason)
        assertEquals(dates[72], PaperBook.istDay(t.closedAtMillis!!))
        assertEquals(PaperBook.slipped(t.stop!!, buying = false), t.exit!!, 1e-9)
    }

    @Test
    fun aGapThroughTheStopFillsAtTheOpen() {
        // A fall large enough to look like a split must still stop the trade out.
        val market = Market(mapOf("A" to stock(signal, at(102.0), at(62.0, open = 60.0))))
        val t = run(start("A"), market, 72).trades.single()
        assertEquals("Stop", t.exitReason)
        assertEquals(PaperBook.slipped(60.0, buying = false), t.exit!!, 1e-9)
    }

    @Test
    fun anOrderFillsAtTheNextOpenAndAFifthFallSellsAtTheStopThatDay() {
        val market = Market(mapOf("A" to stock(signal, at(102.0, open = 101.5), at(81.6, open = 102.0))))
        val bought = run(start("A"), market, 71)
        assertEquals(PaperBook.slipped(101.5, buying = true), bought.trades.single().entry, 1e-9)
        val t = run(bought, market, 72).trades.single()
        assertEquals("Stop", t.exitReason)
        assertEquals(dates[72], PaperBook.istDay(t.closedAtMillis!!))
        assertEquals(PaperBook.slipped(t.stop!!, buying = false), t.exit!!, 1e-9)
    }

    /** The app knows only recent holidays, so a test of past years meets some it does not. */
    @Test
    fun anOrderFillsAcrossAHolidayTheCalendarDoesNotKnow() {
        val market = Market(mapOf("A" to stock(signal) + bar(72, 102.0, open = 101.5)))
        val t = run(run(start("A"), market, 70), market, 72).trades.single()
        assertEquals(false, t.pending)
        assertEquals(PaperBook.slipped(101.5, buying = true), t.entry, 1e-9)
    }

    @Test
    fun aConsolidationLeavesAWaitingOrderUnbought() {
        val before = stock(signal)
        val ordered = run(start("A"), Market(mapOf("A" to before)), 70)
        // One new share for every 10,000 old: the order is for fewer than that.
        val after = before.map { it.copy(open = it.open * 1e4, high = it.high * 1e4, low = it.low * 1e4, close = it.close * 1e4) } + bar(71, 101e4)
        val s = run(ordered, Market(mapOf("A" to after)), 71)
        assertTrue(s.trades.isEmpty())
        invariants(s)
    }

    @Test
    fun theEntryDaysLowIsCheckedAgainstTheStop() {
        val market = Market(mapOf("A" to stock(signal, at(100.0, open = 101.0, low = 80.0))))
        val s = run(start("A"), market, 71)
        val t = s.trades.single()
        assertEquals("Stop", t.exitReason)
        assertEquals(t.openedAtMillis, t.closedAtMillis)
        assertEquals("Brokerage", PaperCosts.parts(t).first().first)
        assertTrue(PaperCosts.parts(t).first().second > 0)
        invariants(s)
    }

    @Test
    fun theRuleTurningOutSellsAtTheNextOpen() {
        val market = Market(mapOf("A" to stock(signal, at(102.0), at(99.0), at(99.0, open = 98.0))))
        assertNotNull(run(start("A"), market, 72).trades.single().sellAfter)
        val t = run(start("A"), market, 73).trades.single()
        assertEquals("Strategy sold", t.exitReason)
        assertEquals(PaperBook.slipped(98.0, buying = false), t.exit!!, 1e-9)
    }

    @Test
    fun aBonusKeepsValueAndDoesNotHitTheStop() {
        val before = stock(signal, at(102.0))
        for (factor in listOf(2.0, 1.5)) {
            val held = run(start("A"), Market(mapOf("A" to before)), 71)
            // The history comes back restated, and the next day trades at the new price.
            val after = before.map { it.copy(open = it.open / factor, high = it.high / factor, low = it.low / factor, close = it.close / factor) } +
                bar(72, 102.0 / factor)
            val s = run(held, Market(mapOf("A" to after)), 72)
            val t = s.trades.single()
            assertTrue(t.open)
            assertEquals(t.quantity, (held.trades.single().quantity * factor).toInt())
            // A fraction of a share may move to cash, at cost; nothing more may change.
            assertEquals(AutoTrader.value(held), AutoTrader.value(s), 2.0)
            assertEquals(s, AutoTrader.rescale(s, Market(mapOf("A" to after))))
            invariants(s)
        }
    }

    @Test
    fun pausesAtTheFallAndStillSells() {
        val settings = AutoSettings(maxOpen = 1, riskPercent = 8.0, pauseFall = 5.0)
        val falling = stock(signal, at(101.0), at(94.0), at(93.0, open = 93.0), at(99.0))
        val later = stock(at(100.0), at(100.0), at(100.0), at(100.0), at(105.0))
        val market = Market(mapOf("A" to falling, "B" to later))
        val paused = run(start("A", "B", settings = settings), market, 72)
        assertEquals(Pause.FALL, paused.pause)
        assertNotNull(paused.trades.single().sellAfter)
        val s = run(paused, market, 74)
        // Sold as the rule said; B turned in on day 74 and was not bought.
        assertEquals(listOf("A"), s.trades.map { it.symbol })
        assertEquals("Strategy sold", s.trades.single().exitReason)
    }

    @Test
    fun resumeRestartsTheHighMark() {
        val paused = AutoState.start(AutoSettings(), listOf("A")).copy(high = 2_000_000.0, pause = Pause.FALL)
        val on = AutoTrader.resumed(paused)
        assertNull(on.pause)
        assertEquals(AutoTrader.value(paused), on.high, 1e-9)
        val market = Market(mapOf("A" to stock(at(100.0))))
        assertNull(run(on.copy(lastSession = dates[69]), market, 70).pause)
    }

    @Test
    fun anUnfilledOrderIsCancelled() {
        for (next in listOf(null, at(108.0, open = 108.0, high = 108.0, low = 108.0))) {
            // B keeps the session alive when A has no bar.
            val a = if (next == null) stock(signal) else stock(signal, next)
            val market = Market(mapOf("A" to a, "B" to stock(at(100.0), at(100.0))))
            val s = run(start("A", "B"), market, 71)
            assertTrue(s.trades.isEmpty())
            assertTrue(s.log.any { it.second.startsWith("Cancelled the order for A") })
        }
    }

    @Test
    fun aReaderPauseCancelsWaitingOrders() {
        val market = Market(mapOf("A" to stock(signal, at(102.0))))
        val s = AutoTrader.paused(run(start("A"), market, 70))
        assertEquals(Pause.READER, s.pause)
        assertTrue(s.trades.isEmpty())
        assertTrue(run(s, market, 71).trades.isEmpty())
    }

    @Test
    fun aSuspendedStockClosesAfterTwentySessions() {
        val gone = stock(signal, at(102.0))
        val market = Market(mapOf("A" to gone, "B" to List(100) { bar(it, 100.0) }))
        val waiting = run(start("A", "B"), market, 90)
        assertTrue(waiting.trades.single().open)
        val t = run(waiting, market, 91).trades.single()
        assertEquals("Stopped trading", t.exitReason)
        assertEquals(PaperBook.slipped(102.0, buying = false), t.exit!!, 1e-9)
    }

    @Test
    fun aWeakLiveResultDropsTheStrategy() {
        fun marked(n: Int) = losses(60, n).map { it.copy(note = AutoTrader.TRIAL_CODE) }
        val market = Market(mapOf("A" to stock(signal, at(102.0))))
        val base = start("A", picks = listOf(strict))
        // Nine are too few, and trial losses say nothing about a proven pick.
        for (kept in listOf(losses(60, 9), marked(10))) assertEquals(1, run(base.copy(trades = kept), market, 69).picks.size)
        val s = run(base.copy(trades = losses(60)), market, 69)
        assertTrue(s.picks.isEmpty())
        assertEquals(dates[69], s.dropped[Strategy.PRICE_SMA])
        // Put back by a relearn, it is still barred.
        assertTrue(run(s.copy(picks = listOf(proven)), market, 70).trades.none { it.pending })
    }

    @Test
    fun lapsedPicksDoNotBuy() {
        val market = Market(mapOf("A" to stock(signal)))
        fun learned(i: Int) = start("A").copy(report = LearnReport(dates[i], dates[0], emptyList(), 1))
        assertEquals(1, run(learned(0), market, 70).trades.size)
        assertTrue(run(learned(0).let { it.copy(report = it.report!!.copy(learnedThrough = dates[0] - 7)) }, market, 70).trades.isEmpty())
    }

    @Test
    fun aTrialPickWithTheSwitchOffBuysNothing() {
        val market = Market(mapOf("A" to stock(signal, at(102.0), at(99.0), at(99.0))))
        val off = AutoSettings(trial = false)
        assertTrue(run(start("A", settings = off, picks = listOf(trialPick)), market, 70).trades.isEmpty())
        // Switched off with an order waiting: cancelled. With a trade open: it finishes by its rule.
        val ordered = run(start("A", picks = listOf(trialPick)), market, 70)
        assertTrue(AutoTrader.isTrial(ordered.trades.single()))
        assertTrue(run(ordered.copy(settings = off), market, 71).trades.isEmpty())
        val held = run(ordered, market, 71)
        assertEquals("Strategy sold", run(held.copy(settings = off), market, 73).trades.single().exitReason)
    }

    @Test
    fun trialAndProvenResultsAreKeptApart() {
        val dip = Watched(Strategy.PRICE_SMA, listOf(3.0))
        val market = Market(mapOf("A" to stock(signal, at(102.0), at(99.0), at(99.0))))
        val s = run(start("A", picks = listOf(trialPick)), market, 73)
        assertEquals(1, AutoTrader.record(s, trial = true)!!.trades)
        assertNull(AutoTrader.record(s, trial = false))
        assertNull(AutoTrader.record(s, trial = true, strategy = Strategy.MOMENTUM))
        val good = run(start("A", picks = listOf(Judged(dip, null, null))), market, 73)
        assertEquals(1, AutoTrader.record(good, trial = false)!!.trades)
        assertNull(AutoTrader.record(good, trial = true))
    }

    @Test
    fun buysAreRankedAndCutWhenCashIsShort() {
        val settings = AutoSettings(money = 30_000.0, riskPercent = 10.0)
        val market = Market(listOf("THIN" to 1000.0, "BUSY" to 9000.0, "MID" to 5000.0).associate { (s, v) -> s to stock(signal, volume = v) })
        val s = run(start("THIN", "BUSY", "MID", settings = settings), market, 70)
        // The most traded takes nearly all the cash; the next gets what is left, or nothing.
        assertEquals("BUSY", s.trades.first().symbol)
        assertTrue(s.trades.none { it.symbol == "THIN" })
        assertTrue(s.log.any { it.second == "Did not order THIN: not enough cash" })
        invariants(s)
        val one = run(start("THIN", "BUSY", "MID", settings = AutoSettings(maxOpen = 2)), market, 70)
        assertEquals(listOf("BUSY", "MID"), one.trades.map { it.symbol })
    }

    @Test
    fun theLuckierTestIsBoughtLast() {
        val tested = Tested(30.0, 10.0, 8.0, 40, 3.0, 4.0, luckPercent = 9.0)
        val lucky = Judged(Watched(Strategy.PRICE_SMA, listOf(5.0)), tested, null)
        val solid = Judged(Watched(Strategy.PRICE_SMA, listOf(3.0)), tested.copy(luckPercent = 2.0), null)
        val market = Market(mapOf("A" to stock(signal)))
        assertEquals(solid.rule.key, run(start("A", picks = listOf(lucky, solid)), market, 70).trades.single().setup)
    }

    @Test
    fun aMarketCutOffAtTheDayGivesTheSameStep() {
        var trades = 0
        for (seed in 0 until 25) {
            // Stocks of one size with sudden heavy days, so which is most traded changes from day to day.
            val r = Random(seed)
            val series = randomSeries(seed, stocks = 16, length = 130).mapValues { (_, bars) ->
                bars.map { it.copy(volume = (if (r.nextInt(8) == 0) 20e6 else 1e6) * (1 + r.nextDouble()) / it.close) }
            }
            val full = Market(series)
            val picks = everyRule.shuffled(Random(seed)).take(5)
            var s = randomStart(series, picks, AutoSettings(money = 100_000.0, maxOpen = 2 + seed % 3, riskPercent = 4.0))
            for (day in full.sessions.filter { it > s.lastSession }) {
                val cut = Market(series.mapValues { (_, bars) -> bars.filter { ScanDigest.dayOf(it.openTimeMillis) <= day } })
                val next = AutoTrader.step(s, full, day)
                assertEquals("seed $seed day $day", AutoTrader.step(s, cut, day).encode(), next.encode())
                s = next
            }
            trades += s.trades.size
        }
        assertTrue("$trades trades", trades > 100)
    }

    /** A's history without the bars at [gone]; [factor] new shares for each old one from then on. */
    private fun restated(bars: List<Candle>, factor: Double, vararg gone: Int): List<Candle> =
        bars.filterNot { ScanDigest.dayOf(it.openTimeMillis) in gone.map { i -> dates[i] } }
            .map { it.copy(open = it.open / factor, high = it.high / factor, low = it.low / factor, close = it.close / factor) }

    @Test
    fun aSplitIsSeenWhenTheLastSeenBarIsMissing() {
        val before = stock(signal, at(102.0))
        val other = List(90) { bar(it, 100.0) }
        val held = run(start("A", "B"), Market(mapOf("A" to before, "B" to other)), 71)
        val after = restated(before, 2.0, 71) + bar(72, 51.0)
        val s = run(held, Market(mapOf("A" to after, "B" to other)), 72)
        assertTrue(s.trades.single().open)
        assertEquals(held.trades.single().quantity * 2, s.trades.single().quantity)
    }

    @Test
    fun aStockWithNothingToCompareIsLeftAlone() {
        val before = stock(signal, at(102.0))
        val other = List(90) { bar(it, 100.0) }
        val held = run(start("A", "B"), Market(mapOf("A" to before, "B" to other)), 71)
        val blind = restated(before, 2.0, 70, 71) + bar(72, 51.0)
        val s = run(held, Market(mapOf("A" to blind, "B" to other)), 72)
        assertEquals(held.trades, s.trades)
        assertEquals(held.closes, s.closes)
        assertTrue(s.log.last().second.startsWith("Left A alone"))
        // The days come back, and the split is seen then.
        val whole = restated(before, 2.0) + bar(72, 51.0) + bar(73, 51.0)
        val later = run(s, Market(mapOf("A" to whole, "B" to other)), 73)
        assertTrue(later.trades.single().open)
        assertEquals(held.trades.single().quantity * 2, later.trades.single().quantity)
        // A waiting order in the same state is not filled.
        val ordered = run(start("A", "B"), Market(mapOf("A" to before, "B" to other)), 70)
        val cancelled = run(ordered, Market(mapOf("A" to restated(before, 2.0, 70), "B" to other)), 71)
        assertTrue(cancelled.trades.isEmpty())
    }

    @Test
    fun roundedPricesKeepEveryShareAndAnOrdinaryMoveIsNoSplit() {
        val before = stock(signal, at(70_001.0 / 700), price = 100.0).map {
            it.copy(open = it.open * 700, high = it.high * 700, low = it.low * 700, close = it.close * 700)
        }
        val held = run(start("A", settings = AutoSettings(money = 10_000_000.0, maxOpen = 1)), Market(mapOf("A" to before)), 71)
        val one = held.trades.single().copy(quantity = 1)
        for (rounded in listOf(35_000.55, 35_001.0)) {
            val after = before.dropLast(1).map { it.copy(open = it.open / 2, high = it.high / 2, low = it.low / 2, close = it.close / 2) } +
                before.last().copy(open = rounded, high = rounded + 1, low = rounded - 1, close = rounded)
            assertEquals(2, AutoTrader.rescale(held.copy(trades = listOf(one)), Market(mapOf("A" to after))).trades.single().quantity)
        }
        // A real move the next day, and a small correction to a past close, restate nothing.
        for (moved in listOf(before + bar(72, 60_000.0), before.dropLast(1) + before.last().copy(close = 70_001.0 * 1.03))) {
            val market = Market(mapOf("A" to moved))
            assertEquals(held.trades, AutoTrader.rescale(held, market).trades)
        }
    }

    @Test
    fun aRuleWithoutItsHistoryIsUnknownAndNeverSells() {
        val before = stock(signal, at(102.0), at(103.0))
        val held = run(start("A"), Market(mapOf("A" to before)), 71)
        // Cut to fewer bars than the rule needs.
        val short = run(held, Market(mapOf("A" to before.takeLast(20))), 72).trades.single()
        assertTrue(short.open && short.sellAfter == null)
        // A rule that remembers its entry reads "out" once the entry has left the history.
        val latch = Watched(Strategy.DONCHIAN, listOf(20.0, 10.0))
        val flat = List(72) { bar(it, 100.0) }
        val market = Market(mapOf("A" to flat))
        val trade = held.trades.single().copy(setup = latch.key, stop = 1.0)
        val state = held.copy(trades = listOf(trade), picks = emptyList(), lastSession = dates[70], closes = mapOf("A" to listOf(dates[70] to 100.0)))
        assertEquals(false, market.holds(latch, "A", dates[71]))
        assertNull(AutoTrader.step(state, market, dates[71]).trades.single().sellAfter)
        // The day an average first exists is not a turn.
        val long = Watched(Strategy.PRICE_SMA, listOf(100.0))
        val rising = Market(mapOf("A" to List(102) { bar(it, 100.0 + it) }))
        assertNull(rising.holds(long, "A", dates[98]))
        assertEquals(true, rising.holds(long, "A", dates[99]))
        assertNull(rising.turned(long, "A", dates[99]))
    }

    @Test
    fun noRuleSaysInBeforeItIsWarm() {
        // Look-backs long enough that the 60-bar floor does not hide them.
        val long = mapOf(
            Strategy.SMA_CROSS to listOf(70.0, 150.0), Strategy.EMA_CROSS to listOf(70.0, 150.0), Strategy.PRICE_SMA to listOf(150.0),
            Strategy.MOMENTUM to listOf(150.0), Strategy.RSI_REVERT to listOf(150.0, 60.0, 70.0), Strategy.MACD_CROSS to listOf(12.0, 80.0, 30.0),
            Strategy.MACD_ZERO to listOf(20.0, 150.0), Strategy.SUPERTREND to listOf(150.0, 3.0), Strategy.ST_ADX to listOf(10.0, 3.0, 80.0, 0.0),
            Strategy.PULLBACK to listOf(150.0, 2.0, 90.0, 95.0), Strategy.BOLLINGER_REVERT to listOf(150.0, 1.0),
            Strategy.STOCH_REVERT to listOf(100.0, 30.0, 90.0, 95.0), Strategy.CCI_REVERT to listOf(150.0, 0.0, 100.0),
            Strategy.DONCHIAN to listOf(150.0, 10.0), Strategy.KELTNER to listOf(150.0, 0.5, 10.0), Strategy.SQUEEZE to listOf(80.0, 2.0, 150.0),
            Strategy.VOLUME_BREAKOUT to listOf(150.0, 10.0, 1.0, 20.0),
        )
        assertEquals(Strategy.entries.toSet(), long.keys)
        for (seed in 0 until 20) for (bars in randomSeries(seed, stocks = 2, length = 400).values) for ((strategy, params) in long) {
            val first = strategy.positions(bars, params).indexOfFirst { it }
            val warm = Market.warmBars(Watched(strategy, params))
            assertTrue("$strategy said in at $first, before $warm bars", first < 0 || first >= warm - 1)
        }
        assertEquals(60, Market.warmBars(rule))
    }

    private fun losses(from: Int, n: Int = 10): List<PaperTrade> {
        val at = LocalDate.ofEpochDay(dates[from]).atTime(15, 30).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        return (1..n).map { PaperTrade(it.toLong(), "Z$it", true, 10, 100.0, 92.0, null, at, rule.key, exit = 95.0, closedAtMillis = at + 86_400_000L, exitReason = "Stop") }
    }

    private val strict = proven.copy(tested = Tested(30.0, 10.0, 8.0, 40, averagePercent = 3.0, spreadPercent = 4.0, luckPercent = 5.0))

    @Test
    fun tradesFromBeforeADropDoNotDropItAgain() {
        val market = Market(mapOf("A" to stock(at(100.0))))
        val again = start("A", picks = listOf(strict)).copy(dropped = mapOf(Strategy.PRICE_SMA to dates[65]))
        assertEquals(1, run(again.copy(trades = losses(60)), market, 69).picks.size)
        assertTrue(run(again.copy(trades = losses(66)), market, 69).picks.isEmpty())
    }

    @Test
    fun aDroppedStrategyMayBuyAgainAfter250Sessions() {
        fun buysAt(day: Int): Boolean {
            val bars = List(day) { bar(it, 100.0) } + bar(day, 101.0, open = 100.0)
            val s = start("A").copy(lastSession = dates[day - 1], dropped = mapOf(Strategy.PRICE_SMA to dates[70]))
            return run(s, Market(mapOf("A" to bars)), day).trades.isNotEmpty()
        }
        assertTrue(!buysAt(319))
        assertTrue(buysAt(320))
    }

    @Test
    fun aGapUpAtTheOpenIsSizedToTheSameRisk() {
        val market = Market(mapOf("A" to stock(signal, at(121.0, open = 120.0))))
        val ordered = run(start("A"), market, 70)
        val t = run(ordered, market, 71).trades.single()
        assertEquals((AutoTrader.value(ordered) * 0.01 / (t.entry - t.stop!!)).toInt(), t.quantity)
    }

    @Test
    fun aSharedMarketGivesTheSameAnswerOnEveryThread() {
        val series = randomSeries(9)
        val shared = Market(series)
        val alone = AutoTrader.catchUp(randomStart(series, everyRule), Market(series), dates[120])
        val all = (1..8).toList().parallelStream().map { AutoTrader.catchUp(randomStart(series, everyRule), shared, dates[120]) }.toList()
        assertTrue(all.all { it == alone })
    }

    @Test
    fun aDamagedTradeOrNumberDecodesToNull() {
        val s = full()
        val closed = s.trades.first { !it.open }
        val text = s.encode()
        val bad = listOf(
            text.replace("|${closed.exit}|${closed.closedAtMillis}|", "|${closed.exit}x|${closed.closedAtMillis}|"),
            text.replace("|${closed.exit}|${closed.closedAtMillis}|", "||${closed.closedAtMillis}|"),
            text.replace("\nhigh=${s.high}", "\nhigh=NaN"),
            text.replace("\nmaxOpen=${s.settings.maxOpen}", "\nmaxOpen=0"),
            text.replace("\nrisk=${s.settings.riskPercent}", "\nrisk=NaN"),
            text.replace("\npauseFall=${s.settings.pauseFall}", "\npauseFall=-5.0"),
            text.replace("\nrealised=${s.realised}", "\nrealised=0.0"),
            text.replaceFirst("\ntrade=", "\ntrdae="),
        )
        for ((i, b) in bad.withIndex()) {
            assertTrue("case $i changed nothing", b != text)
            assertNull("case $i", AutoState.decode(b))
        }
    }

    private fun full(): AutoState {
        val series = randomSeries(7)
        val judged = Judged(rule, Tested(21.0, 34.0, 12.5, 41, 0.8, 4.2, 38.0), "Made 21%; the Nifty made 34%")
        val s = AutoTrader.catchUp(randomStart(series, everyRule.take(3) + judged, AutoSettings(list = StockList.HELD, trial = false)), Market(series), dates[140])
        return s.copy(
            report = LearnReport(dates[65], dates[0], listOf(judged, proven), 2), dropped = mapOf(Strategy.MOMENTUM to dates[80]),
            pause = Pause.READER, days = s.days + DayValue(dates[141], 1.0, 0.0, 23_000.5),
        )
    }

    @Test
    fun stateRoundTrips() {
        val s = full()
        assertTrue(s.trades.isNotEmpty() && s.log.isNotEmpty())
        assertEquals(s, AutoState.decode(s.encode()))
        val fresh = AutoState.start(AutoSettings(), emptyList())
        assertEquals(fresh, AutoState.decode(fresh.encode()))
    }

    @Test
    fun damagedTextDecodesToNull() {
        val text = full().encode()
        for (bad in listOf(null, "", "rubbish", text.dropLast(1), text.take(text.length / 2), text.replace("money=", "money=x"), text.replace("\ntrade=", "\ntrade=x"), text.replace("\nlast=", "\nlost="))) {
            assertNull(bad?.take(80), AutoState.decode(bad))
        }
    }

    @Test
    fun aLaterVersionsAdditionsAreIgnored() {
        val s = full()
        val later = s.encode().replace("\nlast=", "\nshorting=yes|3\nlast=")
            .lines().joinToString("\n") { if (it.startsWith("pick=") || it.startsWith("day=") || it.startsWith("trade=")) "$it|new" else it }
        assertEquals(s, AutoState.decode(later))
        // A strategy this version has never heard of is not traded.
        val unknown = AutoState.decode(s.encode().replace("pick=SMA_CROSS", "pick=QUANTUM"))!!
        assertEquals(s.picks.size - 1, unknown.picks.size)
    }
}

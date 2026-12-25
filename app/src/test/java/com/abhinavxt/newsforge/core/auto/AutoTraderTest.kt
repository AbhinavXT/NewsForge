package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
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
        val price = { t: PaperTrade -> s.closes[t.symbol]?.second ?: t.entry }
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
        val tested = Tested(30.0, 10.0, 8.0, 40, averagePercent = 3.0, spreadPercent = 4.0, luckPercent = 5.0)
        val opened = Market(mapOf("A" to stock(at(100.0)))).sessions[60]
        val at = LocalDate.ofEpochDay(opened).atTime(15, 30).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        fun losses(n: Int, note: String = "") = (1..n).map {
            PaperTrade(it.toLong(), "Z$it", true, 10, 100.0, 92.0, null, at, rule.key, exit = 95.0, closedAtMillis = at + 86_400_000L, note = note)
        }
        val market = Market(mapOf("A" to stock(signal, at(102.0))))
        val base = start("A", picks = listOf(proven.copy(tested = tested)))
        // Nine are too few, and trial losses say nothing about a proven pick.
        for (kept in listOf(losses(9), losses(10, AutoTrader.TRIAL_NOTE))) assertEquals(1, run(base.copy(trades = kept), market, 69).picks.size)
        val s = run(base.copy(trades = losses(10)), market, 69)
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

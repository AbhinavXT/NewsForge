package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperCosts
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanDigest
import com.abhinavxt.newsforge.core.strategy.Backtester
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLearnerTest {
    /** Weekdays from 4 January 2021. */
    private val dates: List<Long> = generateSequence(LocalDate.of(2021, 1, 4)) { it.plusDays(1) }
        .filter(MarketClock::isTradingDay).take(1300).map { it.toEpochDay() }.toList()
    private val times = dates.map { LocalDate.ofEpochDay(it).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli() }

    private fun gauss(r: Random) = (0 until 12).sumOf { r.nextDouble() } - 6

    /** Random walks with no drift; [trend] adds a drift that flips every [spell] sessions, which a trend rule can ride. */
    private fun market(seed: Int, stocks: Int, length: Int, trend: Double = 0.0, spell: Int = 60): Map<String, List<Candle>> {
        val r = Random(seed)
        return (0 until stocks).associate { n ->
            var close = 100.0 + r.nextInt(900)
            var drift = if (n % 2 == 0) trend else -trend
            "S$n" to List(length) { i ->
                if (i > 0 && (i + n * 7) % spell == 0) drift = -drift
                val open = close * exp(gauss(r) * 0.006)
                close = open * exp(drift + gauss(r) * 0.014)
                Candle(times[i], open, maxOf(open, close) * (1 + r.nextDouble() * 0.008), minOf(open, close) * (1 - r.nextDouble() * 0.008), close, 1000.0 + r.nextInt(9000))
            }
        }
    }

    /** An index that is the list held equally. */
    private fun equalIndex(series: Map<String, List<Candle>>): Map<Long, Double> {
        val length = series.values.first().size
        return (0 until length).associate { i -> dates[i] to series.values.map { it[i].close / it[0].close }.average() * 1000 }
    }

    private fun flatIndex(length: Int) = dates.take(length).associateWith { 1000.0 }

    private val settings = AutoSettings()

    private fun learn(series: Map<String, List<Candle>>, index: Map<Long, Double>, settings: AutoSettings = this.settings): LearnReport {
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val tuned = Strategy.entries.map { AutoLearner.tune(it, series, windows, AutoLearner.exits(settings)) }
        return judged(tuned, market, windows, index, settings)
    }

    private fun judged(tuned: List<Tuned>, market: Market, windows: List<Window>, index: Map<Long, Double>, settings: AutoSettings = this.settings) =
        (AutoLearner.judge(tuned, market, windows, index, settings) as Judgement.Done).report

    private fun passed(report: LearnReport) = report.verdicts.filter { it.failed == null }

    /** Every strategy on its usual settings, which skips tuning where a test is about judging. */
    private fun untuned(market: Market, windows: List<Window>) = AutoLearner.key(market, windows, AutoLearner.exits(settings)).let { key ->
        Strategy.entries.map { s -> Tuned(s, windows.map { s.defaults }, s.defaults, key) }
    }

    @Test
    fun trainingSessionsAreNeverTested() {
        val sessions = dates.take(1250)
        val windows = AutoLearner.windows(sessions)
        assertEquals(13, windows.size)
        assertEquals(sessions.last(), windows.last().testTo)
        assertTrue(sessions.indexOf(windows.first().trainFrom) >= 200)
        windows.forEach {
            assertEquals(250, sessions.indexOf(it.testFrom) - sessions.indexOf(it.trainFrom))
            assertEquals(59, sessions.indexOf(it.testTo) - sessions.indexOf(it.testFrom))
        }
        windows.zipWithNext { a, b -> assertEquals(sessions.indexOf(a.testTo) + 1, sessions.indexOf(b.testFrom)) }
        assertEquals(1, AutoLearner.windows(dates.take(510)).size)
        assertTrue(AutoLearner.windows(dates.take(509)).isEmpty())
    }

    /** Every bar after [cut] turned into something else, on the same dates. */
    private fun alteredAfter(series: Map<String, List<Candle>>, cut: Long) = series.mapValues { (_, bars) ->
        bars.map { c ->
            if (ScanDigest.dayOf(c.openTimeMillis) <= cut) c
            else c.copy(open = c.open * 3, high = c.high * 4, low = c.low / 5, close = c.close / 2, volume = c.volume * 9)
        }
    }

    @Test
    fun settingsDoNotChangeWhenUnseenBarsDo() {
        val strategies = listOf(Strategy.PRICE_SMA, Strategy.SMA_CROSS, Strategy.RSI_REVERT, Strategy.DONCHIAN, Strategy.VOLUME_BREAKOUT)
        var trades = 0
        for (seed in 0 until 4) {
            val series = market(seed, stocks = 5, length = 690)
            val windows = AutoLearner.windows(Market(series).sessions)
            assertEquals(4, windows.size)
            val exits = AutoLearner.exits(settings)
            for (strategy in strategies) {
                val tuned = AutoLearner.tune(strategy, series, windows, exits)
                for (w in windows.indices) {
                    // A window's settings may not see even its own test sessions.
                    val trainEnd = Market(series).sessions.last { it < windows[w].testFrom }
                    val unseen = AutoLearner.tune(strategy, alteredAfter(series, trainEnd), windows, exits)
                    assertEquals("$seed $strategy window $w", tuned.perWindow.take(w + 1), unseen.perWindow.take(w + 1))

                    val altered = alteredAfter(series, windows[w].testTo)
                    val again = AutoLearner.tune(strategy, altered, windows, exits)
                    val upTo = windows.take(w + 1)
                    val a = AutoLearner.replay(Tuned(strategy, tuned.perWindow.take(w + 1), null), Market(series), upTo, settings)
                    val b = AutoLearner.replay(Tuned(strategy, again.perWindow.take(w + 1), null), Market(altered), upTo, settings)
                    assertEquals("$seed $strategy window $w", a.trades, b.trades)
                    assertEquals("$seed $strategy window $w", a.days, b.days)
                    if (w == windows.lastIndex) trades += a.trades.size
                }
            }
        }
        assertTrue("$trades trades", trades > 100)
    }

    @Test
    fun eachWindowsSettingBuysOnlyInsideIt() {
        val series = market(2, stocks = 6, length = 750)
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val lengths = windows.indices.map { listOf(5.0 + it) }
        val book = AutoLearner.replay(Tuned(Strategy.PRICE_SMA, lengths, null), market, windows, settings)
        assertEquals(market.sessions.filter { it >= windows.first().testFrom }, book.days.map { it.day })
        assertTrue(book.trades.size > 30)
        for (t in book.trades) {
            // Ordered at a close, so the window is that of the session it was ordered on or just after.
            val bought = PaperBook.istDay(t.openedAtMillis)
            val w = windows.indexOfLast { it.testFrom <= bought }
            val own = Watched(Strategy.PRICE_SMA, lengths[w]).key
            val ordered = if (bought == windows[w].testFrom && w > 0) listOf(own, Watched(Strategy.PRICE_SMA, lengths[w - 1]).key) else listOf(own)
            assertTrue("${t.setup} bought in window $w", t.setup in ordered)
        }
    }

    @Test
    fun theFallThatWouldPauseTheLiveTraderIsStillMeasured() {
        val series = market(5, stocks = 6, length = 750, trend = -0.001, spell = 10_000)
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val book = AutoLearner.replay(Tuned(Strategy.PRICE_SMA, windows.map { listOf(10.0) }, null), market, windows, settings.copy(pauseFall = 1.0))
        assertNull(book.pause)
        assertTrue(book.days.any { it.value < settings.money * 0.99 })
        assertTrue(book.trades.any { PaperBook.istDay(it.openedAtMillis) >= windows.last().testFrom })
    }

    @Test
    fun randomPricesRarelyPass() {
        val results = (0 until 200).toList().parallelStream().map { seed ->
            val series = market(1000 + seed, stocks = 10, length = 750)
            learn(series, equalIndex(series))
        }.toList()
        val lucky = results.count { passed(it).isNotEmpty() }
        val judged = results.sumOf { r -> r.verdicts.count { it.tested!!.trades >= 30 } }
        println("randomPricesRarelyPass: $lucky of 200 markets passed something; $judged of ${200 * 17} verdicts had 30 trades")
        // Not vacuous: most strategies traded enough to be judged on their results.
        assertTrue("$judged", judged > 200 * 17 / 2)
        assertTrue("$lucky of 200", lucky <= 30)
    }

    @Test
    fun aPlantedEdgePasses() {
        val series = market(11, stocks = 20, length = 870, trend = 0.006)
        val report = learn(series, equalIndex(series))
        assertEquals(Strategy.entries, report.verdicts.map { it.rule.strategy })
        val picks = AutoLearner.picks(report, trial = true)
        assertTrue(report.verdicts.joinToString("\n") { "${it.rule.strategy} ${it.failed}" }, picks.isNotEmpty() && picks.size <= 3)
        assertTrue(picks.none { it.trial })
        picks.forEach { assertTrue(it.tested!!.luckPercent <= 10 && it.tested!!.trades >= 30) }
        assertEquals(picks.map { it.tested!!.luckPercent }.sorted(), picks.map { it.tested!!.luckPercent })
        assertEquals(dates[869], report.learnedThrough)
    }

    @Test
    fun belowTheNiftyIsRefused() {
        val series = market(11, stocks = 20, length = 870, trend = 0.006)
        val soaring = (0 until 870).associate { dates[it] to 1000 * exp(it * 0.01) }
        val report = learn(series, soaring)
        assertTrue(passed(report).isEmpty())
        assertTrue(report.verdicts.any { it.failed!!.startsWith("Made ") && "the Nifty made" in it.failed!! })
    }

    @Test
    fun theNiftyIsComparedOverTheTestedDays() {
        val series = market(1, stocks = 2, length = 570)
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        // 570 sessions: two windows, testing sessions 450 to 569. The close before them is session 449's.
        assertEquals(dates[450], windows.first().testFrom)
        val index = dates.take(570).withIndex().associate { (i, day) -> day to if (i < 449) 5.0 else if (i == 449) 200.0 else if (i == 569) 250.0 else 9.0 }
        val tuned = untuned(market, windows)
        val report = judged(tuned, market, windows, index)
        report.verdicts.forEach { assertEquals(25.0, it.tested!!.indexPercent, 1e-9) }
        assertEquals(dates[450], report.from)
        // A series that stops a day short is waited for, not stood in for by the day before.
        for (short in listOf(index.filterKeys { it < dates[500] }, index.filterKeys { it < dates[569] }, emptyMap())) {
            val waiting = AutoLearner.judge(tuned, market, windows, short, settings) as Judgement.NotYet
            assertTrue(waiting.why, waiting.why.startsWith("Waiting for the Nifty") && waiting.retune.isEmpty())
        }
        val missing = AutoLearner.judge(tuned.drop(1), market, windows, index, settings) as Judgement.NotYet
        assertEquals(setOf(tuned.first().strategy), missing.retune)
    }

    @Test
    fun tooFewTradesIsRefused() {
        val series = market(4, stocks = 1, length = 510)
        val report = learn(series, flatIndex(510))
        assertEquals(17, report.verdicts.size)
        report.verdicts.filter { it.failed != AutoLearner.NO_SETTING }.forEach {
            assertTrue(it.failed!!, it.tested!!.trades < 30 && it.failed!!.endsWith("too few to judge"))
        }
        assertTrue(AutoLearner.picks(report, trial = true).isEmpty())
    }

    @Test
    fun aShortHistoryGivesVerdictsAndNoPicks() {
        val report = learn(market(4, stocks = 3, length = 300), emptyMap())
        assertEquals(17, report.verdicts.size)
        assertTrue(report.verdicts.all { it.failed == AutoLearner.NO_HISTORY && it.tested == null })
        assertTrue(AutoLearner.picks(report, trial = true).isEmpty())
    }

    @Test
    fun nothingPassingHoldsCash() {
        val series = market(8, stocks = 10, length = 750)
        val report = learn(series, (0 until 750).associate { dates[it] to 1000 * exp(it * 0.01) })
        assertEquals(17, report.verdicts.size)
        assertTrue(AutoLearner.picks(report, trial = false).isEmpty())
        val state = AutoState.start(settings.copy(trial = false), series.keys.toList(), after = dates[600])
            .copy(report = report, picks = AutoLearner.picks(report, trial = false))
        val after = AutoTrader.catchUp(state, Market(series), dates[650])
        assertTrue(after.trades.isEmpty())
        assertEquals(settings.money, AutoTrader.value(after), 1e-9)
        // With trials on, one failure is traded and says why it failed.
        val trial = AutoLearner.picks(report, trial = true).single()
        assertTrue(trial.trial)
        assertNotNull(trial.failed)
        // The verdicts survive the state's own text.
        assertEquals(report, AutoState.decode(state.encode())!!.report)
    }

    private fun verdict(strategy: Strategy, luck: Double, trades: Int = 40, failed: String? = "Lost money after charges") =
        Judged(Watched(strategy, strategy.defaults), Tested(-1.0, 5.0, 4.0, trades, -0.1, 2.0, luck), failed)

    @Test
    fun theTrialPickIsTheLeastLikelyLuckWithEnoughTrades() {
        val report = LearnReport(
            0, 0,
            listOf(
                verdict(Strategy.SMA_CROSS, luck = 60.0),
                // Likelier real, but 29 trades are too few.
                verdict(Strategy.EMA_CROSS, luck = 20.0, trades = 29),
                verdict(Strategy.MOMENTUM, luck = 30.0, failed = AutoLearner.NO_SETTING),
                verdict(Strategy.PRICE_SMA, luck = 40.0, trades = 30),
            ),
            1,
        )
        assertEquals(report.verdicts[3], AutoLearner.picks(report, trial = true).single())
        assertTrue(AutoLearner.picks(report, trial = false).isEmpty())
        val passing = listOf(Strategy.DONCHIAN to 9.0, Strategy.KELTNER to 1.0, Strategy.SQUEEZE to 5.0, Strategy.SUPERTREND to 3.0)
            .map { verdict(it.first, it.second, failed = null) }
        assertEquals(
            listOf(Strategy.KELTNER, Strategy.SUPERTREND, Strategy.SQUEEZE),
            AutoLearner.picks(report.copy(verdicts = report.verdicts + passing), trial = true).map { it.rule.strategy },
        )
    }

    @Test
    fun eachCheckGivesItsReason() {
        val good = Tested(40.0, 30.0, 10.0, 30, 1.0, 3.0, 10.0)
        fun why(t: Tested) = AutoLearner.failure(t, settings)
        assertNull(why(good))
        assertEquals("Only 12 trades, too few to judge", why(good.copy(trades = 12)))
        assertEquals("Lost money after charges", why(good.copy(totalPercent = 0.0)))
        assertEquals("Made 21%; the Nifty made 34%", why(good.copy(totalPercent = 21.0, indexPercent = 34.0)))
        assertEquals("Fell 24%, past your 15% limit", why(good.copy(worstFall = 24.0)))
        assertEquals("11% chance this is luck", why(good.copy(luckPercent = 10.2)))
        // Figures that would round to the same are told apart.
        assertEquals("Made 33.6%; the Nifty made 34.4%", why(good.copy(totalPercent = 33.6, indexPercent = 34.4)))
        assertEquals("Made 34.01%; the Nifty made 34.04%", why(good.copy(totalPercent = 34.01, indexPercent = 34.04)))
        assertEquals("Made 34%, no more than the Nifty", why(good.copy(totalPercent = 34.0, indexPercent = 34.0)))
        assertEquals("Fell 15.2%, past your 15.0% limit", why(good.copy(worstFall = 15.2)))
        assertEquals("Fell 15%, as far as your limit", why(good.copy(worstFall = 15.0)))
    }

    /**
     * One series 4, 0, 0, 0: mean 1, standard error 1, t = 1. Centred it is 3, -1, -1, -1. Drawn four
     * times one by one, only three or four 3s reach a t of 1 (t is 0, 0, 0.87, 2, infinite for none
     * to four), with chance (12 + 1) / 256.
     */
    @Test
    fun luckOfATinyCaseIsWhatItWorksOutToByHand() {
        val luck = AutoLearner.luck(mapOf(Strategy.SMA_CROSS to doubleArrayOf(4.0, 0.0, 0.0, 0.0)), runs = 200_000, block = 1)
        assertEquals(13.0 / 256 * 100, luck.getValue(Strategy.SMA_CROSS), 0.2)
    }

    @Test
    fun luckRisesWithMoreTries() {
        val r = Random(5)
        val series = Strategy.entries.associateWith { s -> DoubleArray(500) { gauss(r) * 0.01 + if (s == Strategy.SMA_CROSS) 0.001 else 0.0 } }
        fun luckWith(n: Int) = AutoLearner.luck(Strategy.entries.take(n).associateWith { series.getValue(it) }).getValue(Strategy.SMA_CROSS)
        val alone = luckWith(1)
        assertTrue(luckWith(5) >= alone && luckWith(17) >= luckWith(5))
        assertTrue("$alone ${luckWith(17)}", luckWith(17) > 3 * alone)
        // A series that never did anything is not luck-proof.
        assertEquals(100.0, AutoLearner.luck(mapOf(Strategy.SMA_CROSS to DoubleArray(100))).getValue(Strategy.SMA_CROSS), 0.0)
    }

    @Test
    fun aTunedUnitSurvivesARoundTripAndRefusesDamage() {
        val unit = Tuned(Strategy.BOLLINGER_REVERT, listOf(listOf(14.0, 1.4), null, listOf(20.0, 2.0)), null)
        val text = unit.encode()
        assertEquals(unit, Tuned.decode(text))
        assertNull(Tuned.decode(null))
        assertNull(Tuned.decode(""))
        for (n in text.indices) assertNull("cut at $n", Tuned.decode(text.take(n)))
        assertNull(Tuned.decode(text.replaceFirst("14.0", "15.0")))
        assertNull(Tuned.decode(text + "0"))
        val series = market(6, stocks = 3, length = 570)
        val windows = AutoLearner.windows(Market(series).sessions)
        val tuned = AutoLearner.tune(Strategy.SUPERTREND, series, windows, AutoLearner.exits(settings))
        assertEquals(tuned, Tuned.decode(tuned.encode()))
        assertNotEquals(null, tuned.now)
    }
    @Test
    fun aUnitFitsOnlyWhatItWasTunedOn() {
        val series = market(6, stocks = 3, length = 570)
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val exits = AutoLearner.exits(settings)
        val unit = Tuned.decode(AutoLearner.tune(Strategy.SMA_CROSS, series, windows, exits).encode())!!
        assertTrue(AutoLearner.fits(unit, Market(series), windows, exits))
        val corrected = series + ("S1" to series.getValue("S1").mapIndexed { i, c -> if (i == 100) c.copy(close = c.close + 0.05) else c })
        for (other in listOf(series - "S2", series + ("S9" to series.getValue("S2")), corrected)) {
            assertFalse(AutoLearner.fits(unit, Market(other), windows, exits))
        }
        assertFalse(AutoLearner.fits(unit, market, windows.drop(1), exits))
        assertFalse(AutoLearner.fits(unit, market, windows, AutoLearner.exits(settings.copy(money = 50_000.0))))
        // Judging units from another list or window count asks for them again instead of throwing.
        val stale = untuned(Market(series - "S2"), windows.drop(1))
        assertEquals(Strategy.entries.toSet(), (AutoLearner.judge(stale, market, windows, equalIndex(series), settings) as Judgement.NotYet).retune)
    }

    /**
     * Two stocks and one window, testing sessions 450 to 509, with only "price above its 5-day
     * average" trading. B only ever falls. A is flat at 100 but for: a buy that loses, a buy that
     * gains, and a buy still open at the end.
     */
    @Test
    fun everyTestedFigureOfAHandWorkedCase() {
        val closes = DoubleArray(510) { 100.0 }
        val opens = HashMap<Int, Double>()
        fun from(at: Int, vararg values: Double) = values.forEachIndexed { i, v -> closes[at + i] = v }
        from(451, 101.0, 104.0, 110.0, 99.0)
        opens[452] = 102.0
        opens[455] = 97.0
        for (i in 455..469) closes[i] = 97.0
        from(470, 98.0, 100.0, 106.0, 112.0, 101.0)
        opens[471] = 98.0
        opens[475] = 103.0
        for (i in 475..479) closes[i] = 101.0
        for (i in 480..509) closes[i] = 102.0 + 0.5 * (i - 480)
        opens[481] = 102.0
        fun bar(i: Int, open: Double, close: Double) = Candle(times[i], open, maxOf(open, close) + 0.5, minOf(open, close) - 0.5, close, 1000.0)
        val b = DoubleArray(510) { 200.0 - 0.1 * it }
        val series = mapOf("A" to List(510) { bar(it, opens[it] ?: closes[it], closes[it]) }, "B" to List(510) { bar(it, b[it], b[it]) })
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        assertEquals(dates[450], windows.single().testFrom)
        val key = AutoLearner.key(market, windows, AutoLearner.exits(settings))
        val tuned = Strategy.entries.map { if (it == Strategy.PRICE_SMA) Tuned(it, listOf(listOf(5.0)), listOf(5.0), key) else Tuned(it, listOf(null), it.defaults, key) }
        val index = dates.take(510).withIndex().associate { (i, day) -> day to if (i == 449) 200.0 else if (i == 509) 210.0 else 1.0 }
        val report = judged(tuned, market, windows, index)
        val tested = report.verdicts.single { it.rule.strategy == Strategy.PRICE_SMA }.tested!!

        // 1% of the pot over a stop 8% under the fill: 1224 shares at 102.051, then 1266 at 98.049, then 1223 at 102.051.
        fun trade(shares: Int, buy: Double, sell: Double?, bought: Int, sold: Int) = PaperTrade(
            0, "A", true, shares, buy * 1.0005, null, null, times[bought], exit = sell?.let { it * 0.9995 }, closedAtMillis = sell?.let { times[sold] },
        )
        val lost = trade(1224, 102.0, 97.0, 452, 455)
        val won = trade(1266, 98.0, 103.0, 471, 475)
        val open = trade(1223, 102.0, null, 481, 509)
        fun net(t: PaperTrade) = (t.exit!! - t.entry) * t.quantity - PaperCosts.of(t)
        fun value(i: Int): Double {
            var v = 1_000_000.0
            for ((t, span) in listOf(lost to (452 to 455), won to (471 to 475), open to (481 to 510))) {
                if (i >= span.second) v += net(t) else if (i >= span.first) v += (closes[i] - t.entry) * t.quantity - PaperCosts.toClose(t)
            }
            return v
        }
        val values = listOf(1_000_000.0) + (450..509).map(::value)
        var peak = values[0]
        var fall = 0.0
        for (v in values) {
            peak = maxOf(peak, v)
            fall = maxOf(fall, (1 - v / peak) * 100)
        }
        val percents = listOf(lost, won).map { net(it) / (it.entry * it.quantity) * 100 }
        assertTrue(percents[0] < 0 && percents[1] > 0 && value(509) > value(480))

        assertEquals((values.last() / 1_000_000 - 1) * 100, tested.totalPercent, 1e-9)
        assertEquals(5.0, tested.indexPercent, 1e-9)
        assertTrue(fall > 0.5)
        assertEquals(fall, tested.worstFall, 1e-9)
        assertEquals(2, tested.trades)
        assertEquals(percents.average(), tested.averagePercent, 1e-9)
        assertEquals(abs(percents[0] - percents[1]) / 2, tested.spreadPercent, 1e-9)
        assertEquals(100.0, tested.luckPercent, 0.0)
    }

    @Test
    fun luckIsOfTimingAgainstTheSameMoneyInTheSameStocks() {
        val series = market(11, stocks = 8, length = 750, trend = 0.002)
        val market = Market(series)
        val windows = AutoLearner.windows(market.sessions)
        val tuned = untuned(market, windows)
        val report = judged(tuned, market, windows, equalIndex(series))
        val from = market.sessions.indexOf(windows.first().testFrom)
        val hold = DoubleArray(750 - from) { k -> series.values.map { it[from + k].close / it[from + k - 1].close - 1 }.average() }
        val books = tuned.associate { it.strategy to AutoLearner.replay(it, market, windows, settings) }
        val enough = books.filterValues { book -> book.trades.count { !it.open } >= 30 }
        assertTrue("${enough.size}", enough.size in 2..16)
        val expected = AutoLearner.luck(
            enough.mapValues { (_, book) ->
                val values = listOf(settings.money) + book.days.map { it.value }
                val share = book.days.sumOf { it.invested / it.value } / book.days.size
                DoubleArray(hold.size) { values[it + 1] / values[it] - 1 - share * hold[it] }
            },
        )
        assertTrue(expected.values.any { it > 1 && it < 99 })
        for (verdict in report.verdicts) {
            assertEquals("${verdict.rule.strategy}", expected[verdict.rule.strategy] ?: 100.0, verdict.tested!!.luckPercent, 1e-9)
        }
    }

    @Test
    fun allTheStrategiesAreResampledInTheSameBlocks() {
        val r = Random(9)
        val x = DoubleArray(300) { gauss(r) + 0.05 }
        val alone = AutoLearner.luck(mapOf(Strategy.SMA_CROSS to x)).getValue(Strategy.SMA_CROSS)
        // A copy is no extra try when it is drawn with it.
        val twice = AutoLearner.luck(mapOf(Strategy.SMA_CROSS to x, Strategy.EMA_CROSS to x.copyOf()))
        assertTrue(alone > 1)
        assertEquals(alone, twice.getValue(Strategy.SMA_CROSS), 0.0)
    }

    /** 1.1, -0.9 in turn: every block of ten holds five of each, so centred on zero no resample rises above nothing. */
    @Test
    fun luckIsDrawnInBlocksOfTen() {
        val x = DoubleArray(40) { if (it % 2 == 0) 1.1 else -0.9 }
        assertEquals(0.0, AutoLearner.luck(mapOf(Strategy.SMA_CROSS to x)).getValue(Strategy.SMA_CROSS), 0.0)
    }

    /** The choice of settings worked out the long way: next open, the stop, and the cost of a ₹1,25,000 trade. */
    @Test
    fun settingsAreTheBestSharpeOfTheTrainingYearAfterCosts() {
        val exits = Exits(stopPercent = 8.0, costBps = PaperCosts.sideBps(125_000.0), nextOpen = true)
        for (seed in 0 until 3) {
            val series = market(30 + seed, stocks = 4, length = 750)
            val windows = AutoLearner.windows(Market(series).sessions)
            for (strategy in listOf(Strategy.PRICE_SMA, Strategy.SMA_CROSS, Strategy.RSI_REVERT, Strategy.DONCHIAN)) {
                val runs = WalkForward.tries(strategy, strategy.defaults).map { p ->
                    val each = series.values.map { Backtester.run(it, strategy, p, exits)!!.returns }
                    // returns[i] is what session i + 1 earned.
                    p to DoubleArray(750) { day -> if (day == 0) 0.0 else each.map { it[day - 1] }.average() }
                }
                fun best(from: Int) = runs.mapNotNull { (p, daily) ->
                    val year = daily.copyOfRange(from, from + 250)
                    val mean = year.average()
                    val sd = sqrt(year.sumOf { (it - mean) * (it - mean) } / year.size)
                    if (sd > 1e-12) p to mean / sd else null
                }.maxByOrNull { it.second }?.first
                val tuned = AutoLearner.tune(strategy, series, windows, AutoLearner.exits(settings))
                assertEquals("$seed $strategy", windows.map { best(dates.indexOf(it.trainFrom)) }, tuned.perWindow)
                assertEquals("$seed $strategy now", best(500), tuned.now)
            }
        }
    }

}

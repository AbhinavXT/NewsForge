package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import com.abhinavxt.newsforge.ui.tools.Tool
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPageTest {

    private val learned = LocalDate.of(2026, 3, 2).toEpochDay()
    private val rule = Watched(Strategy.PRICE_SMA, listOf(50.0))
    private val proven = Judged(rule, Tested(34.0, 21.0, 9.5, 40, 1.2, 3.0, 4.0), null)
    private val failed = proven.copy(failed = "38% chance this is luck")

    private fun report(vararg v: Judged) = LearnReport(learned, learned - 1000, v.toList(), 2)

    private fun days(n: Int) = (1..n).map { DayValue(learned + it, 1_000_000.0, 0.0, null) }

    private fun state(pick: Judged? = null, sessions: Int = 0) = AutoState.start(AutoSettings(), listOf("AAA")).copy(
        report = report(pick ?: failed), picks = listOfNotNull(pick), days = days(sessions), lastSession = learned + sessions,
    )

    private fun headline(s: AutoState?, learning: Learning? = null) = AutoPage.status(AutoPageState(s, learning)).headline

    @Test
    fun aSentenceForEveryState() {
        val fresh = AutoState.start(AutoSettings(), listOf("AAA"))
        assertEquals("Not started", headline(null))
        assertEquals("Waiting to learn", headline(fresh))
        assertEquals("Learning: 23 of 50 stocks read", headline(fresh, Learning(23, 50)))
        assertEquals("Learning: 5 of 17 strategies tested", headline(fresh, Learning(50, 50, 5)))
        assertEquals("Holding cash: no strategy passed its test", headline(state()))
        assertEquals("Trading 1 strategy", headline(state(proven)))
        assertEquals("Trial, not proven: trying 1 strategy", headline(state(failed)))
        assertEquals(
            "Holding cash: nothing passed its test and trial trading is off",
            headline(state(failed).copy(settings = AutoSettings(trial = false))),
        )
        assertEquals(
            "Holding cash: what passed has since fallen short in live trading",
            headline(state().copy(report = report(proven))),
        )
        assertEquals("Paused by you", headline(state(proven).copy(pause = Pause.READER)))
        assertEquals("Paused: the pot fell too far from its best", headline(state(proven).copy(pause = Pause.FALL)))
        assertEquals("Trading 1 strategy", headline(state(proven, sessions = 70)))
        assertEquals("Not buying: it has to learn again first", headline(state(proven, sessions = 71)))
    }

    @Test
    fun notesSayWhenItLooksAgainWhatIsWaitingAndWhetherItCanResume() {
        // 60 trading days after 2 March 2026 is near the start of June.
        val cash = AutoPage.status(AutoPageState(state())).notes
        assertTrue(cash.toString(), cash.any { it.startsWith("Looks again around ") && (it.endsWith("May.") || it.endsWith("Jun.")) })
        val waiting = AutoPage.status(AutoPageState(state(proven, sessions = 1), Learning(3, 50), pricesDue = learned + 2)).notes
        assertTrue("Prices for 4 Mar have not arrived. Figures are as of 3 Mar." in waiting)
        assertTrue("Learning: 3 of 50 stocks read" in waiting)
        assertTrue(AutoPage.status(AutoPageState(state(proven).copy(pause = Pause.FALL))).canResume)
    }

    private fun millis(day: Long) = LocalDate.ofEpochDay(day).atTime(5, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun trade(id: Long, symbol: String, note: String, exit: Double? = null) = PaperTrade(
        id = id, symbol = symbol, long = true, quantity = 100, entry = 1000.0, stop = 920.0, target = null,
        openedAtMillis = millis(learned), setup = rule.key, note = note,
        exit = exit, closedAtMillis = exit?.let { millis(learned + 3) }, exitReason = exit?.let { "Rule said out" },
    )

    @Test
    fun figuresAddUpToTheTraderValueWithTrialApart() {
        val trades = listOf(
            trade(1, "AAA", "", exit = 1100.0),
            trade(2, "BBB", AutoTrader.TRIAL_CODE, exit = 950.0),
            trade(3, "CCC", ""),
        )
        val s = AutoState.start(AutoSettings(), listOf("CCC")).copy(
            closes = mapOf("CCC" to listOf(learned to 1050.0)), lastSession = learned + 4,
            trades = trades, realised = trades.sumOf { it.realised ?: 0.0 },
        )

        val proven = AutoPage.results(s, trial = false)!!
        val trial = AutoPage.results(s, trial = true)!!
        // 100 shares bought at 1,000 and sold at 1,100 on a later day.
        // STT 210.00, stamp 15.00, exchange and SEBI 6.657, GST 1.19826, depository 15.34.
        assertEquals(10_000.0, proven.beforeCharges, 1e-6)
        assertEquals(248.19526, proven.charges, 1e-4)
        assertEquals(9_751.80474, proven.afterCharges, 1e-4)
        assertEquals(100.0, proven.winPercent!!, 1e-9)
        assertEquals(-5_000.0, trial.beforeCharges, 1e-6)
        assertEquals(0.0, trial.winPercent!!, 1e-9)
        assertEquals(5_000.0, proven.openResult, 1e-6)
        assertEquals(
            AutoTrader.value(s),
            s.settings.money + proven.afterCharges + trial.afterCharges + proven.openResult - proven.setAside - trial.setAside,
            1e-6,
        )
        assertEquals("No price since 2 Mar", AutoPage.stale(s, trades[2]))
        val pot = AutoPage.pot(s)
        assertEquals(AutoTrader.value(s), pot.value, 1e-9)
        assertEquals(AutoTrader.freeCash(s), pot.cash, 1e-9)
    }

    @Test
    fun noTradesMeansNoResults() {
        assertNull(AutoPage.results(state(), trial = false))
    }

    @Test
    fun worstFallAndTheNiftyComeFromTheDays() {
        val s = AutoState.start(AutoSettings(money = 100_000.0), emptyList()).copy(
            days = listOf(
                DayValue(1, 100_000.0, 0.0, 20_000.0), DayValue(2, 120_000.0, 0.0, null),
                DayValue(3, 90_000.0, 0.0, 21_000.0),
            ),
        )
        assertEquals(25.0, AutoPage.pot(s).worstFall, 1e-9)
        assertEquals(5.0, AutoPage.pot(s).indexPercent!!, 1e-9)
        assertEquals(listOf(1.0, 0.9), AutoPage.lines(s).pot)
    }

    @Test
    fun whyEachStrategyIsOrIsNotTraded() {
        assertEquals("Chosen: it passed every check", AutoPage.chosen(state(proven), Strategy.PRICE_SMA))
        assertTrue(AutoPage.chosen(state(failed), Strategy.PRICE_SMA).startsWith("Trial, not proven"))
        assertEquals("38% chance this is luck", AutoPage.chosen(state(), Strategy.PRICE_SMA))
        assertEquals("Not tested", AutoPage.chosen(state(), Strategy.MOMENTUM))
    }

    @Test
    fun commasAndOtherScriptsAreNotReadAsNumbers() {
        val form = AutoPage.Form.of(AutoSettings())
        val comma = "Use a point for decimals, not a comma"
        assertEquals(comma, form.copy(risk = "0,5").riskTyped.error)
        assertEquals(comma, form.copy(pauseFall = "7,5").pauseFallTyped.error)
        assertEquals(comma, form.copy(maxOpen = "1,0").maxOpenTyped.error)
        assertEquals(0.5, form.copy(risk = " 0.5 ").riskTyped.value!!, 0.0)
        assertEquals("Use numbers only", form.copy(pauseFall = "7 5").pauseFallTyped.error)
        // Arabic-Indic, Devanagari and full-width digits.
        listOf("\u0665\u0660\u0660\u0660\u0660", "\u0967\u0966\u0966\u0966\u0966", "\uFF15").forEach {
            assertEquals("Use numbers only", form.copy(money = it).moneyTyped.error)
            assertEquals("Use numbers only", form.copy(risk = it).riskTyped.error)
        }
        assertNotNull(form.copy(money = "9".repeat(400)).moneyTyped.error)
    }

    @Test
    fun theNiftyIsComparedOnlyOverTheSameDays() {
        fun pot(vararg index: Double?) = AutoPage.pot(
            AutoState.start(AutoSettings(money = 100_000.0), listOf("AAA")).copy(
                days = index.mapIndexed { i, v -> DayValue(learned + i, 100_000.0, 0.0, v) },
            ),
        )
        assertEquals(10.0, pot(20_000.0, null, 22_000.0).indexPercent!!, 1e-9)
        assertNull(pot(20_000.0, null, 22_000.0).noIndex)
        assertNull(pot(null, 20_000.0, 22_000.0).indexPercent)
        assertEquals("Not compared: no Nifty figure for 2 Mar", pot(null, 20_000.0, 22_000.0).noIndex)
        assertNull(pot(20_000.0, 22_000.0, null).indexPercent)
        assertEquals("Not compared: no Nifty figure for 4 Mar", pot(20_000.0, 22_000.0, null).noIndex)
        assertEquals("Needs two days of trading", pot(20_000.0).noIndex)
    }

    @Test
    fun anEmptyStockListSaysSoAndWhatToDo() {
        val empty = AutoState.start(AutoSettings(list = StockList.FOLLOWED), emptyList())
        val status = AutoPage.status(AutoPageState(empty, Learning(0, 0)))
        assertEquals("No stocks to trade", status.headline)
        assertEquals(listOf("The Followed list is empty. Follow some stocks, or choose another list in Settings."), status.notes)
        assertEquals("No stocks to trade", headline(state(proven).copy(symbols = emptyList())))
    }

    @Test
    fun noNextDateWhileLearning() {
        val notes = AutoPage.status(AutoPageState(state(), Learning(3, 50))).notes
        assertTrue(notes.toString(), notes.none { it.startsWith("Looks again") })
    }

    @Test
    fun trialWordingPromisesNothing() {
        assertEquals(
            "A trial pick turns up almost every time, even when prices are pure chance. Treat it as practice, not a reason to use real money.",
            AutoPage.TRIAL_WARNING,
        )
        assertTrue(AutoPage.TRIAL_WARNING in AutoPage.status(AutoPageState(state(failed))).notes)
        assertTrue(AutoPage.TRIAL_WARNING !in AutoPage.status(AutoPageState(state(proven))).notes)
        assertEquals("Passed their test", AutoPage.PASSED)
        assertTrue("as a trial the best that did not" in Tool.AUTO_TRADER.blurb)
    }

    @Test
    fun badNumbersAreRefusedWithAReason() {
        fun money(text: String) = AutoPage.Form.of(AutoSettings()).copy(money = text).moneyTyped
        listOf("", "  ", "-5000", "abc", "1e9", "NaN", "Infinity", "500", "99999999999999").forEach {
            assertNull(it, money(it).value)
            assertNotNull(it, money(it).error)
        }
        assertEquals("It cannot be negative", money("-5000").error)
        assertEquals("It must be at least 10,000", money("500").error)
        assertEquals(250_000.0, money("₹2,50,000").value!!, 0.0)
        val form = AutoPage.Form.of(AutoSettings())
        assertEquals(AutoSettings(), form.settings(StockList.NIFTY_50, true))
        assertNull(form.copy(maxOpen = "2.5").settings(StockList.NIFTY_50, true))
        assertNull(form.copy(risk = "0").settings(StockList.NIFTY_50, true))
        assertNull(form.copy(pauseFall = "101").settings(StockList.NIFTY_50, true))
    }
    @Test
    fun aTrialPickSaysHowLikelyItIsToBeLuck() {
        val tested = Tested(-2.0, 5.0, 8.0, 40, -0.1, 2.0, 82.4)
        val trial = proven.copy(tested = tested, failed = "Lost money after charges")
        val label = trial.rule.strategy.label
        assertTrue("$label: 83% chance this is luck." in AutoPage.status(AutoPageState(state(trial))).notes)
        assertEquals("Trial, not proven. It failed because: Lost money after charges. 83% chance this is luck", AutoPage.chosen(state(trial), Strategy.PRICE_SMA))
        // Said once when it is itself the reason.
        val lucky = trial.copy(failed = "83% chance this is luck")
        assertEquals("Trial, not proven. It failed because: 83% chance this is luck", AutoPage.chosen(state(lucky), Strategy.PRICE_SMA))
        assertEquals("Too few trades to say", AutoPage.testedFacts(tested.copy(trades = 29, luckPercent = 100.0)).last().second)
    }

}

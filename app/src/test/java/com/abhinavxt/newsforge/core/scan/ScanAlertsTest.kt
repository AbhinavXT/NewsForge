package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanAlertsTest {

    private fun formula(text: String, name: String = "Mine") =
        ScanRule("custom:1", name, emptyList(), formula = (Formula.parse(text) as Formula.Parsed.Ok).query)

    private val rule = formula("close > 100")

    // Monday to Friday of weeks without a holiday.
    private val days = generateSequence(LocalDate.of(2026, 1, 5)) { it.plusDays(1) }.filter(MarketClock::isTradingDay).take(400).toList()
    private val mon = days[0]
    private val tue = days[1]
    private val wed = days[2]

    private fun key(day: LocalDate, symbol: String) = Intraday.scanAlertKey(day, symbol, rule.id)

    private fun check(state: AlertState?, day: LocalDate, finished: Boolean = true, rung: Set<String> = emptySet(), vararg said: Pair<String, Boolean?>) =
        ScanAlerts.step(rule, state, mapOf(*said), day, finished, rung)

    private fun baseline(vararg said: Pair<String, Boolean?>) = check(null, mon, said = said).state!!

    @Test
    fun firstRunRingsNothingAndALiveOneWaitsForIt() {
        val first = check(null, mon, said = arrayOf("A" to true, "B" to false))
        assertTrue(first.ring.isEmpty())
        assertEquals(setOf("B"), first.state!!.out.keys)
        val live = check(null, tue, finished = false, said = arrayOf("A" to true))
        assertTrue(live.ring.isEmpty())
        assertNull(live.state)
    }

    @Test
    fun aStockThatStopsMatchingAndEntersRings() {
        val state = baseline("A" to false, "B" to true)
        val step = check(state, tue, said = arrayOf("A" to true, "B" to true))
        assertEquals(listOf("A"), step.ring)
        assertEquals(listOf(key(tue, "A")), step.keys)
        assertNull(step.since)
        assertTrue(check(step.state, tue, said = arrayOf("A" to true)).ring.isEmpty())
    }

    @Test
    fun lateDataNeverRings() {
        val state = baseline("A" to true, "B" to false)
        val none = check(state, tue, said = arrayOf("A" to null, "B" to false))
        assertTrue(check(none.state, wed, said = arrayOf("A" to true, "B" to false)).ring.isEmpty())
        // Never checked at all: not new either.
        val never = baseline("A" to null, "B" to false)
        assertTrue(check(never, tue, said = arrayOf("A" to true, "B" to false)).ring.isEmpty())
    }

    @Test
    fun leavingAndReturningOnOneDayDoesNotRingAgainButALaterCloseDoes() {
        val state = baseline("A" to false)
        val morning = check(state, tue, finished = false, said = arrayOf("A" to true))
        assertEquals(listOf("A"), morning.ring)
        // A live check leaves the baseline alone, so only the key keeps it quiet.
        assertEquals(state, morning.state)
        val rung = morning.keys.toSet()
        assertTrue(check(state, tue, finished = false, rung = rung, said = arrayOf("A" to true)).ring.isEmpty())
        val close = check(state, tue, rung = rung, said = arrayOf("A" to false))
        assertEquals(listOf("A"), check(close.state, wed, finished = false, rung = rung, said = arrayOf("A" to true)).ring)
    }

    @Test
    fun aLiveCheckOfAFinishedSessionOrAnOlderOneDoesNothing() {
        val state = baseline("A" to false)
        assertTrue(check(state, mon, finished = false, said = arrayOf("A" to true)).ring.isEmpty())
        val later = check(state, wed, said = arrayOf("A" to false)).state
        assertEquals(later, check(later, tue, said = arrayOf("A" to true)).state)
    }

    @Test
    fun anEditedScanStartsAgainAndARenamedOneDoesNot() {
        val state = baseline("A" to false)
        val said = mapOf("A" to true)
        assertEquals(listOf("A"), ScanAlerts.step(formula("close > 100", "Other name"), state, said, tue, true, emptySet()).ring)
        val edited = ScanAlerts.step(formula("close > 99"), state, said, tue, true, emptySet())
        assertTrue(edited.ring.isEmpty())
        assertTrue(ScanAlerts.needsBaseline(state, formula("close > 99")))
        assertTrue(edited.state!!.out.isEmpty())
        assertEquals(ScanAlerts.fingerprint(rule), ScanAlerts.fingerprint(formula("close > 100 sort by volume")))
        assertTrue(ScanAlerts.fingerprint(formula("close > 100 sort by volume top 5")) != ScanAlerts.fingerprint(formula("close > 100 top 5")))
    }

    @Test
    fun afterAGapItSaysSinceWhen() {
        val step = check(baseline("A" to false), days[5], said = arrayOf("A" to true))
        assertEquals(mon, step.since)
        // Friday to Monday is no gap.
        val friday = check(null, days[4], said = arrayOf("A" to false)).state
        assertNull(check(friday, days[5], said = arrayOf("A" to true)).since)
    }

    @Test
    fun aChangedListDoesNotRingByItself() {
        var state = baseline("A" to false, "B" to false)
        // B leaves the index and C joins, already matching.
        val changed = check(state, tue, said = arrayOf("A" to false, "C" to true))
        assertTrue(changed.ring.isEmpty())
        state = changed.state!!
        assertTrue(check(state, wed, said = arrayOf("A" to false, "B" to true, "C" to true)).ring.isEmpty())
        // A list that did not load forgets nothing.
        assertEquals(state, check(state, wed).state)
    }

    @Test
    fun aMutedStockIsNotRung() {
        val step = ScanAlerts.step(rule, baseline("A" to false, "B" to false), mapOf("A" to true, "B" to true), tue, true, emptySet()) { it == "A" }
        assertEquals(listOf("B"), step.ring)
    }

    @Test
    fun stateReadsBackAndAnythingElseIsNoState() {
        val state = baseline("M&M" to false, "BAJAJ-AUTO" to false)
        assertEquals(state, AlertState.decode(state.encode()))
        val empty = baseline("A" to true)
        assertEquals(empty, AlertState.decode(empty.encode()))
        val text = state.encode()
        listOf(null, "", "nonsense", text.dropLast(12), text.replace("scanalert 1", "scanalert 2"), text + "x\n").forEach {
            assertNull(AlertState.decode(it))
        }
    }

    private fun bar(day: LocalDate, close: Double, volume: Double = 1000.0, open: Double = close) =
        Candle(day.atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli(), open, maxOf(open, close) + 1, minOf(open, close) - 1, close, volume)

    private fun flat(close: Double, n: Int = 30) = (0 until n).map { bar(days[it], close) }

    private val last = days[29]

    @Test
    fun unknownIsNotNo() {
        assertEquals(true, ScanEngine.answer(rule, flat(101.0), last))
        assertEquals(false, ScanEngine.answer(rule, flat(99.0), last))
        assertNull(ScanEngine.answer(rule, flat(101.0), days[30]))
        assertNull(ScanEngine.answer(formula("close > sma(50)"), flat(101.0), last))
        assertNull(ScanEngine.answer(ScanRule.single(Scan.UPTREND), flat(101.0), last))
        assertNull(ScanEngine.answer(formula("not pe > 40"), flat(101.0), last))
        assertNull(ScanEngine.answer(rule, emptyList(), last))
    }

    @Test
    fun aMoveThatMayBeABonusIsUnknownWhereItDecides() {
        val bars = flat(200.0, 29) + bar(last, 101.0)
        val doubtful = EventGaps.of("A", bars) { _, _, _ -> null }
        assertTrue(29 in doubtful.doubtful)
        assertNull(ScanEngine.answer(rule, bars, last, gaps = doubtful))
        val bonus = EventGaps.of("A", bars) { _, _, _ -> listOf(PriceEvent("A", last, PriceAction.BONUS, 0.5)) }
        assertNull(ScanEngine.answer(formula("change < -5"), bars, last, gaps = bonus))
        assertEquals(true, ScanEngine.answer(rule, bars, last, gaps = bonus))
    }

    @Test
    fun deliveryAndTheLeadOfAnotherSessionAreUnknown() {
        val bars = flat(101.0)
        val published = days.take(29).toSet()
        val facts = DatedFacts(emptyMap(), emptyMap(), data = StockData(delivery = published.map { DeliveryDay(it, 100.0, 60.0, 101.0, 101.0) }, published = published, loading = false))
        assertNull(ScanEngine.answer(formula("delivery(5) > 50"), bars, last, facts))
        val at = bars.last().openTimeMillis
        val lead = mapOf(Formula.Fact.LEAD to 5.0)
        assertEquals(true, ScanEngine.answer(formula("lead > 1"), bars, last, DatedFacts(lead, emptyMap(), mapOf(at to 0L..at))))
        assertNull(ScanEngine.answer(formula("lead > 1"), bars, last, DatedFacts(lead, emptyMap(), mapOf(at to 0L..at - 1))))
    }

    @Test
    fun topIsCutBeforeAStockCountsAsIn() {
        val top = formula("close > 100 sort by close top 1")
        fun at(a: Double, b: Double, day: Int) = ScanAlerts.answers(top, setOf("A", "B", "C"), mapOf("A" to flat(a), "B" to flat(b), "X" to flat(500.0)), days[day])
        val first = at(120.0, 110.0, 29)
        assertEquals(mapOf("A" to true, "B" to false, "C" to null), first)
        val state = ScanAlerts.step(top, null, first, last, true, emptySet()).state
        val next = ScanAlerts.answers(top, setOf("A", "B"), mapOf("A" to flat(120.0, 31), "B" to flat(130.0, 31)), days[30])
        assertEquals(listOf("B"), ScanAlerts.step(top, state, next, days[30], true, emptySet()).ring)
    }

    @Test
    fun whenAScanCanBeChecked() {
        fun at(text: String, list: AlertList = AlertList.INDEX) = ScanAlerts.timing(formula(text), list)
        // At 10:00 almost every stock is still under its full day's volume.
        listOf(
            "volume < 100000", "not volume > 100000", "100000 > volume", "volratio(20) < 1", "turnover crosses below 5", "mfi(14) < 30",
            "volume > turnover", "volume > 3 * avg(volume, 2)", "volume / close > 5", "volavg(20) - volume > 0", "rangepct > 3", "within(3, volume < 5)", "bars_since(volume > 5) > 2",
        ).forEach { assertEquals(it, AlertTiming.AFTER_CLOSE, at(it)) }
        listOf(
            "volume > 100000", "100000 < volume", "volume > 2 * avg(volume, 50)", "volume > volavg(20)", "volume - avg(volume, 50) > 0", "volume / 100000 > 2", "avg(turnover, 21) > 50",
            "volratio(20) > 2 and close > sma(20)", "mfi(14) > 60", "ago(volume, 1) < 5", "not volume < 5", "rsi(14) < 30",
        ).forEach { assertEquals(it, AlertTiming.LIVE, at(it)) }
        assertEquals(AlertTiming.AFTER_CLOSE, ScanAlerts.timing(ScanRule.single(Scan.NR7), AlertList.FOLLOWED))
        assertEquals(AlertTiming.LIVE, ScanAlerts.timing(ScanRule.single(Scan.BREAKOUT), AlertList.FOLLOWED))
        assertEquals(AlertTiming.DAILY_FILE, ScanAlerts.timing(ScanRule.single(Scan.NR7), AlertList.ALL))
        assertEquals(AlertTiming.DAILY_FILE, at("delivery(5) > 50"))
        assertEquals(AlertTiming.AFTER_CLOSE, at("pe < 10", AlertList.FOLLOWED))
        assertNull(at("pe < 10"))
        assertNull(at("pe < 10", AlertList.ALL))
        // Companies' own words and figures: followed stocks, after the close.
        for (text in listOf("sector(it)", "not industry(it) and close > 5", "change(quarterly(fii), 4) > 1")) {
            assertEquals(text, AlertTiming.AFTER_CLOSE, at(text, AlertList.FOLLOWED))
            assertNull(text, at(text))
            assertNull(text, at(text, AlertList.ALL))
        }
        // Results dates move by the day, so once a day on every list.
        for (text in listOf("resultsin <= 7", "close > 5 and not resultsago > 3", "close > 5 sort by resultsin top 5")) {
            assertEquals(text, AlertTiming.AFTER_CLOSE, at(text))
            assertEquals(text, AlertTiming.AFTER_CLOSE, at(text, AlertList.FOLLOWED))
            assertEquals(text, AlertTiming.DAILY_FILE, at(text, AlertList.ALL))
        }
        assertEquals(AlertTiming.LIVE, at("close > 5 sort by resultsin"))
    }

    @Test
    fun withoutAResultsDateAStockIsOutOnlyWhenNothingElseIsMissing() {
        val bar = listOf(Candle(MarketClock.closeMillis(mon), 100.0, 100.0, 100.0, 100.0, 1.0))
        fun said(text: String, loaded: Boolean = true, facts: Map<Formula.Fact, Double> = emptyMap()) =
            ScanEngine.answer(formula(text), bar, mon, facts, undatedOut = loaded)
        val ago = mapOf(Formula.Fact.RESULTS_AGO to 5.0)
        for (text in listOf("resultsin <= 7", "not resultsin <= 7", "resultsago < 3", "resultsin <= 7 and close > 5", "resultsin <= 7 or close < 5", "resultsin - resultsago > 1", "resultsin >= 3 and resultsin <= 5")) {
            assertEquals(text, false, said(text))
            assertNull(text, said(text, loaded = false))
        }
        assertEquals(true, said("resultsin <= 7 or close > 5"))
        assertEquals(false, said("resultsin <= 7 or resultsago > 9", facts = ago))
        assertEquals(true, said("resultsin <= 7 or resultsago < 9", facts = ago))
        // The P/E is missing too.
        for (text in listOf("resultsin <= 7 and pe < 10", "resultsin >= 3 and resultsin <= 5 and pe < 10", "resultsin <= 7 or pe < 10", "resultsin < pe")) assertNull(text, said(text))
        assertEquals(false, said("resultsin <= 7 and pe < 10", facts = mapOf(Formula.Fact.PE to 5.0)))
    }

    @Test
    fun theNotification() {
        val names = (1..14).map { "S$it" }
        assertEquals(
            "Volume breakout: 14 new in Nifty 500" to names.joinToString(", "),
            ScanAlerts.notice("Volume breakout", "Nifty 500", names, null, live = false),
        )
        assertEquals(
            "Mine: 1 new in Followed since 5 Jan" to "So far today; it can drop out before the close. TCS",
            ScanAlerts.notice("Mine", "Followed", listOf("TCS"), mon, live = true),
        )
    }

    @Test
    fun aLaterNotificationSaysTheDaysEarlierNamesAgain() {
        assertEquals(
            "Mine: 2 new, 4 today, in Followed" to "So far today; it can drop out before the close. A, B. Earlier today: C, D",
            ScanAlerts.notice("Mine", "Followed", listOf("A", "B"), null, live = true, earlier = listOf("C", "D")),
        )
        assertEquals(
            "Mine: 1 new, 2 on 5 Jan, in Followed" to "A. Earlier on 5 Jan: C",
            ScanAlerts.notice("Mine", "Followed", listOf("A"), null, live = false, earlier = listOf("C"), day = "on 5 Jan"),
        )
    }

    @Test
    fun atMostTwentyStocksAreNamedAndItFitsWhatAndroidKeeps() {
        fun names(n: Int, of: String) = (1..n).map { "$of$it" }
        fun text(ring: Int, earlier: Int) = ScanAlerts.notice("Mine", "All NSE stocks", names(ring, "LONGSYMBOL"), null, live = true, earlier = names(earlier, "E")).second
        assertTrue(text(300, 0).endsWith("LONGSYMBOL20 and 280 more"))
        assertTrue(text(18, 5).endsWith("LONGSYMBOL18. Earlier today: E1, E2 and 3 more"))
        assertTrue(text(20, 5).endsWith("LONGSYMBOL20. Earlier today: 5 more"))
        assertTrue(text(300, 300).length < 1024)
    }

    @Test
    fun anUnknownStockHoldsItsPlaceForAWeekAndNoLonger() {
        val top = formula("close > 100 sort by close top 2")
        fun at(day: Int, state: AlertState?, vararg closes: Pair<String, Double>): Map<String, Boolean?> =
            ScanAlerts.answers(top, setOf("A", "B", "C"), closes.associate { (s, c) -> s to flat(c, day + 1) }, days[day], inside = ScanAlerts.places(state, days[day]))
        val state = ScanAlerts.step(top, null, at(30, null, "A" to 130.0, "B" to 120.0, "C" to 110.0), days[30], true, emptySet()).state!!
        assertEquals(setOf("A", "B"), state.inside.keys)
        assertEquals(state, AlertState.decode(state.encode()))
        // A is not known: B is still second at worst, C cannot be told.
        val gone = at(31, state, "B" to 120.0, "C" to 110.0)
        assertEquals(mapOf("B" to true, "A" to null, "C" to null), gone)
        var next = ScanAlerts.step(top, state, gone, days[31], true, emptySet()).state!!
        assertEquals(days[30], next.inside["A"])
        assertEquals(days[31], next.inside["B"])
        // Suspended for good, it does not keep the place.
        for (day in 32..35) next = ScanAlerts.step(top, next, at(day, next, "B" to 120.0, "C" to 110.0), days[day], true, emptySet()).state!!
        assertEquals(listOf("C"), ScanAlerts.step(top, next, at(36, next, "B" to 120.0, "C" to 110.0), days[36], true, emptySet()).ring)
    }

    @Test
    fun randomChecksAgreeWithAPlainModel() {
        val random = Random(7)
        val symbols = listOf("A", "B", "C", "D", "E")
        // The model: each stock's last known answer at a finished session, since the scan was last changed.
        val was = HashMap<String, Boolean>()
        var baselined: ScanRule? = null
        var finishedDay: LocalDate? = null
        var state: AlertState? = null
        val rung = HashSet<String>()
        var day = 0
        var scan = rule
        var rings = 0
        repeat(5000) {
            if (random.nextInt(4) == 0) day = minOf(day + if (random.nextInt(10) == 0) 3 else 1, days.lastIndex)
            if (random.nextInt(200) == 0) scan = formula("close > ${random.nextInt(3)}")
            // Now and then a late check of a session gone by.
            val session = days[if (random.nextInt(20) == 0) maxOf(day - 1, 0) else day]
            val finished = random.nextBoolean()
            val answers = symbols.filter { random.nextInt(8) != 0 }.associateWith { listOf(true, false, null)[random.nextInt(3)] }
            val muted = symbols[random.nextInt(symbols.size)].takeIf { random.nextInt(6) == 0 }
            val step = ScanAlerts.step(scan, state, answers, session, finished, rung) { it == muted }

            val judged = answers.values.any { it != null }
            val fresh = baselined?.let { ScanAlerts.fingerprint(it) != ScanAlerts.fingerprint(scan) } ?: true
            val late = !fresh && (session < finishedDay!! || !finished && session == finishedDay)
            val expected = if (!judged || fresh || late) emptyList() else answers.keys.filter {
                answers[it] == true && was[it] == false && it != muted && Intraday.scanAlertKey(session, it, scan.id) !in rung
            }
            assertEquals(expected, step.ring)
            assertTrue(step.ring.all { answers[it] == true })
            step.keys.forEach { assertTrue("twice in a day", rung.add(it)) }
            rings += step.ring.size
            if (judged && finished && !late) {
                if (fresh) was.clear()
                was.keys.retainAll(answers.keys)
                answers.forEach { (symbol, said) -> if (said != null) was[symbol] = said }
                baselined = scan
                finishedDay = session
            }
            state = step.state?.let { AlertState.decode(it.encode())!! }
        }
        assertTrue(rings > 100)
    }
}

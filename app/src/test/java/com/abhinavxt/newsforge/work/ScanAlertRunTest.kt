package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.market.SessionRow
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.Intraday
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.DayFile
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.ScanAlert
import com.abhinavxt.newsforge.data.ScanAlertStore
import com.abhinavxt.newsforge.data.ScanFiles
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.SessionFileRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** Scan alerts through whole days, with the clock, the prices and the phone faked. No request can be made from here. */
class ScanAlertRunTest {

    @get:Rule val folder = TemporaryFolder()

    // March 2026: the 10th is a Tuesday.
    private fun march(day: Int) = LocalDate.of(2026, 3, day)
    private val history = generateSequence(march(9)) { it.minusDays(1) }.filter(MarketClock::isTradingDay).take(30).toList().reversed()

    private var holidays = emptySet<LocalDate>()
    @Before fun keep() { holidays = MarketClock.holidays }
    @After fun restore() { MarketClock.holidays = holidays }

    private var now = 0L
    private fun at(day: Int, hour: Int, minute: Int = 0) {
        now = march(day).atTime(LocalTime.of(hour, minute)).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    }

    private val names = listOf("A", "B", "C")
    /** Closes other than 100. */
    private val closes = HashMap<Pair<String, LocalDate>, Double>()
    private fun close(symbol: String, day: LocalDate) = closes[symbol to day] ?: 100.0
    /** Today's last prices; a stock without one has 100. */
    private val prices = HashMap<String, Double>()

    private val saved = FakePreferences()
    private fun preferences() = ScanPreferences(saved, store)
    private val store by lazy { ScanAlertStore(File(folder.root, "alerts")) }
    private val sessions by lazy { SessionFileRepository(File(folder.root, "s"), File(folder.root, "o"), { DayFile.Failed }, { now }, {}) }
    private fun file(day: LocalDate) = assertTrue(
        sessions.write(SessionFile(day, names.map { SessionRow(it, "EQ", close(it, day), close(it, day), close(it, day), close(it, day), 1000.0, 1.0, 1.0, 100.0) })),
    )

    private val told = ArrayList<Pair<String, String>>()
    private val keys = HashSet<String>()
    private val logged = ArrayList<DeskNotice>()
    private val failures = ArrayList<Exception>()
    private var shown = true
    private var allowed = true
    private var muted = emptySet<String>()
    private var memory = Long.MAX_VALUE
    private var meanwhile: suspend () -> Unit = {}
    private var onMark: (List<String>) -> Unit = { keys += it }
    private var runner = ScanAlertRunner()

    private fun rule(id: String = "custom:1", formula: String = "close > 105") =
        ScanRule(id, "Over 105", emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)

    private fun turnOn(list: ScanUniverse = ScanUniverse.NIFTY_50, rule: ScanRule = rule()) {
        preferences().addCustom(rule)
        assertNull(preferences().setAlert(rule.id, list))
    }

    private fun steps(): ScanAlertSteps {
        val preferences = preferences()
        return ScanAlertSteps(
            preferences, store, ScanFiles(sessions, memory) { names.toSet() }, facts = null,
            followed = { setOf("A") },
            members = { names },
            stored = { symbols ->
                meanwhile()
                val final = MarketClock.lastFinal(now).first
                val days = history + generateSequence(march(10)) { it.plusDays(1) }.takeWhile { it <= final }.filter(MarketClock::isTradingDay)
                symbols.associateWith { s -> days.map { d -> close(s, d).let { Candle(SessionFile.openTime(d), it, it, it, it, 1000.0) } } }
            },
            today = {
                val quotes = names.associateWith { s ->
                    val p = prices[s] ?: 100.0
                    DeskPayload(s, DeskPayload.KIND_EXCHANGE, now, ltp = p, dayOpen = p, dayHigh = p, dayLow = p, volume = 900)
                }
                ScanAlerts.today(quotes, now, now)
            },
            events = { null },
            rung = { keys.toSet() },
            mark = { onMark(it) },
            forget = { id -> keys.removeAll { it.endsWith(":$id") } },
            mayRing = { allowed },
            hears = { { symbol, _ -> symbol !in muted } },
            notify = { _, _, title, text -> if (shown) told += title to text; shown },
            log = { logged += it },
            failed = { failures += it },
            clock = { now },
        )
    }

    private fun run(day: Int, hour: Int, minute: Int = 0, limit: Long = 30_000) {
        at(day, hour, minute)
        runBlocking { runner.run(steps(), limit) }
    }

    private fun state(id: String = "custom:1", list: ScanUniverse = ScanUniverse.NIFTY_50) = store.read(ScanAlert(id, list))
    private fun rang() = told.map { it.second.substringBefore('.') }

    @Test fun `silent at first, rings on entry once a day, and again only if it was out at a close`() {
        closes += names.filter { it == "C" }.flatMap { c -> history.map { (c to it) to 120.0 } }
        prices["C"] = 120.0
        closes["C" to march(10)] = 120.0
        closes["C" to march(11)] = 120.0
        turnOn()
        run(10, 10)
        assertEquals(march(9), state()!!.session)
        assertTrue(told.isEmpty())
        prices["A"] = 110.0
        run(10, 11)
        assertEquals("Over 105: 1 new in Nifty 50" to "A. So far today; it can drop out before the close.", told.single())
        prices["A"] = 100.0
        run(10, 12)
        prices["A"] = 110.0
        run(10, 14)
        // At the close it is out again.
        run(10, 16, 15)
        assertEquals(march(10), state()!!.session)
        assertEquals(1, told.size)
        run(11, 11)
        assertEquals(listOf("A", "A"), rang())
        // This time it holds: nothing more, at the close or the day after.
        closes["A" to march(11)] = 110.0
        closes["A" to march(12)] = 110.0
        run(11, 16, 15)
        run(12, 11)
        assertEquals(2, told.size)
        assertTrue("$failures", failures.isEmpty())
    }

    @Test fun `a later ring of the day keeps the earlier names, newest first`() {
        turnOn()
        run(10, 10)
        prices["A"] = 110.0
        run(10, 11)
        prices["B"] = 110.0
        run(10, 12)
        prices["C"] = 110.0
        run(10, 13)
        assertEquals("Over 105: 1 new, 3 today, in Nifty 50", told.last().first)
        assertTrue(told.last().second, told.last().second.startsWith("C. So far") && told.last().second.endsWith("Earlier today: B, A"))
        // The next day starts over, and so does turning it off and on.
        prices.clear()
        prices["A"] = 110.0
        run(11, 11)
        assertEquals("Over 105: 1 new in Nifty 50", told.last().first)
        assertEquals(listOf("A"), preferences().rang(ScanAlert("custom:1", ScanUniverse.NIFTY_50), march(11)))
        preferences().removeAlert("custom:1")
        assertTrue(preferences().rang(ScanAlert("custom:1", ScanUniverse.NIFTY_50), march(11)).isEmpty())
    }

    @Test fun `live checks are ten minutes apart, only in the session`() {
        turnOn()
        run(10, 8)
        prices["A"] = 110.0
        run(10, 9)
        assertTrue(told.isEmpty())
        run(10, 11)
        prices["B"] = 110.0
        run(10, 11, 5)
        assertEquals(listOf("A"), rang())
        run(10, 11, 10)
        assertEquals(listOf("A", "B"), rang())
    }

    @Test fun `after three days off it rings at the close's word and names the day`() {
        turnOn()
        run(10, 10)
        for (d in 11..13) closes["B" to march(d)] = 110.0
        closes["B" to march(16)] = 110.0
        run(16, 8)
        assertEquals("Over 105: 1 new in Nifty 50 since 9 Mar" to "B", told.single())
        run(16, 8, 1)
        assertEquals(1, told.size)
    }

    @Test fun `a holiday brings nothing and is not a session`() {
        MarketClock.holidays = setOf(march(11))
        turnOn()
        run(10, 10)
        run(10, 16, 15)
        prices["A"] = 110.0
        run(11, 11)
        assertTrue(told.isEmpty())
        assertEquals(march(10), state()!!.session)
        run(12, 11)
        assertEquals("Over 105: 1 new in Nifty 50", told.single().first)
    }

    @Test fun `the whole market waits for the file, into the next morning`() {
        closes["B" to march(10)] = 110.0
        history.forEach(::file)
        turnOn(ScanUniverse.ALL)
        run(10, 10)
        prices["B"] = 110.0
        run(10, 11)
        run(10, 18)
        run(11, 11)
        assertTrue(told.isEmpty())
        assertEquals(march(9), state(list = ScanUniverse.ALL)!!.session)
        file(march(10))
        run(11, 11, 30)
        assertEquals("Over 105: 1 new in All NSE stocks" to "B", told.single())
    }

    @Test fun `the index's last trade is not the close - it waits for the file, or the next open`() {
        turnOn()
        run(10, 10)
        // Bars made from the index's quotes say 106.
        closes["A" to march(10)] = 106.0
        preferences().lastBarsDay = march(10).toEpochDay()
        run(10, 16, 15)
        assertTrue(told.isEmpty())
        assertEquals(march(9), state()!!.session)
        // The file says 104: that is the close.
        history.forEach(::file)
        closes["A" to march(10)] = 104.0
        file(march(10))
        closes["A" to march(10)] = 106.0
        run(10, 19)
        assertTrue(told.isEmpty())
        assertEquals(march(10), state()!!.session)
        // No file the next day: closed with what is known once the session after opens.
        closes["A" to march(11)] = 106.0
        preferences().lastBarsDay = march(11).toEpochDay()
        run(11, 16, 15)
        run(12, 9)
        assertTrue(told.isEmpty())
        prices["A"] = 100.0
        run(12, 9, 15)
        assertEquals("A", told.single().second)
    }

    @Test fun `two checks at once ring once`() {
        turnOn()
        run(10, 10)
        prices["A"] = 110.0
        at(10, 11)
        meanwhile = { delay(20) }
        runBlocking { List(2) { async { runner.run(steps()) } }.awaitAll() }
        assertEquals(1, told.size)
    }

    @Test fun `a refused post is not counted as rung`() {
        turnOn()
        run(10, 10)
        closes["A" to march(10)] = 110.0
        shown = false
        run(10, 16, 15)
        assertTrue(keys.isEmpty())
        assertEquals(march(9), state()!!.session)
        shown = true
        run(10, 16, 30)
        assertEquals(listOf("A"), rang())
        assertEquals(march(10), state()!!.session)
    }

    @Test fun `stopped after the post it rings twice at worst, stopped after the mark once`() {
        turnOn()
        run(10, 10)
        closes["A" to march(10)] = 110.0
        onMark = { error("killed") }
        run(10, 16, 15)
        onMark = { keys += it }
        runner = ScanAlertRunner()
        run(10, 16, 16)
        run(10, 16, 17)
        assertEquals(listOf("A", "A"), rang())

        closes["B" to march(11)] = 110.0
        onMark = { keys += it; error("killed") }
        run(11, 16, 15)
        assertEquals(march(10), state()!!.session)
        onMark = { keys += it }
        run(11, 16, 16)
        assertEquals(listOf("A", "A", "B"), rang())
        assertEquals(march(11), state()!!.session)
    }

    @Test fun `quiet or off uses nothing up`() {
        turnOn()
        run(10, 10)
        allowed = false
        prices["A"] = 110.0
        run(10, 11)
        closes["A" to march(10)] = 110.0
        run(10, 16, 15)
        assertEquals(march(9), state()!!.session)
        assertTrue(keys.isEmpty())
        allowed = true
        run(11, 7)
        assertEquals(listOf("A"), rang())
    }

    @Test fun `muted names are left out`() {
        turnOn()
        run(10, 10)
        muted = setOf("A")
        prices["A"] = 110.0
        prices["B"] = 110.0
        run(10, 11)
        assertEquals(listOf("B"), rang())
    }

    @Test fun `switched off, edited or deleted during a check, nothing is posted or stored`() {
        val changes: List<ScanPreferences.() -> Unit> = listOf(
            { removeAlert("custom:1") }, { replaceCustom(rule(formula = "close > 106")) }, { removeCustom("custom:1") },
        )
        for (change in changes) {
            preferences().removeCustom("custom:1")
            turnOn()
            at(10, 10)
            val steps = steps()
            meanwhile = { steps.preferences.change() }
            runBlocking { runner.run(steps) }
            assertNull(state())
            assertTrue(told.isEmpty() && keys.isEmpty())
            meanwhile = {}
        }
    }

    @Test fun `it shares the live scan alerts' keys, both ways`() {
        turnOn()
        run(10, 10)
        // Today's live scan alert got there first.
        keys += Intraday.scanAlertKey(march(10), "A", "custom:1")
        prices["A"] = 110.0
        prices["B"] = 110.0
        run(10, 11)
        assertEquals(listOf("B"), rang())
        // And what this rang is what the live scan alerts look up before posting.
        assertTrue(Intraday.scanAlertKey(march(10), "B", "custom:1") in keys)
    }

    @Test fun `with ten alerts and little time the last is reached in turn`() {
        repeat(10) { turnOn(rule = rule("custom:$it")) }
        meanwhile = { delay(100) }
        var runs = 0
        while ((0 until 10).any { state("custom:$it") == null }) {
            assertTrue("starved", ++runs <= 10)
            run(10, 8, runs, limit = 350)
        }
        assertTrue("$runs", runs > 1)
    }

    @Test fun `too little memory is noted once and the worker goes on`() {
        history.forEach(::file)
        turnOn(ScanUniverse.ALL)
        memory = 100
        run(10, 10)
        run(10, 10, 20)
        assertEquals(1, logged.size)
        assertTrue("$failures", failures.isEmpty())
    }
}

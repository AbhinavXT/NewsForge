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
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.scan.AlertState
import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.ResearchRepository
import com.abhinavxt.newsforge.data.alertCoverage
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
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

    private var names = listOf("A", "B", "C")
    private var followed = setOf("A")
    /** Traded in the SME series, which the files are read without. */
    private var small = emptySet<String>()
    private var members: List<String>? = null
    /** Days a stock was not traded, or its bar did not come: neither a price nor a row of a file. */
    private val missing = HashSet<Pair<String, LocalDate>>()
    /** How often the bars were read. */
    private var reads = 0
    /** NSE's file of a session is there once its bars are final. */
    private var filesCome = true
    /** Closes other than 100. */
    private val closes = HashMap<Pair<String, LocalDate>, Double>()
    private fun close(symbol: String, day: LocalDate) = closes[symbol to day] ?: 100.0
    /** Today's last prices; a stock without one has 100. */
    private val prices = HashMap<String, Double>()

    private val saved = FakePreferences()
    private fun preferences() = ScanPreferences(saved, store)
    private val store by lazy { ScanAlertStore(File(folder.root, "alerts")) }
    private val sessions by lazy { SessionFileRepository(File(folder.root, "s"), File(folder.root, "o"), { fetch(it) }, { now }, {}) }
    private fun file(day: LocalDate) = assertTrue(
        sessions.write(SessionFile(day, names.filter { (it to day) !in missing && it !in small }.map { SessionRow(it, "EQ", close(it, day), close(it, day), close(it, day), close(it, day), 1000.0, 1.0, 1.0, 100.0) })),
    )

    /** NSE, where a test lets the app ask it: each session's file is out at seven in the evening. */
    private val asked = ArrayList<LocalDate>()
    private var sent = 0
    private var fetch: (LocalDate) -> DayFile = { DayFile.Failed }
    private fun openNse() {
        filesCome = false
        fetch = { day ->
            asked += day
            if (now < day.atTime(19, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()) DayFile.Absent
            else DayFile.Csv(csv(day)).also { sent++ }
        }
    }
    private fun csv(day: LocalDate) =
        "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, CLOSE_PRICE, TTL_TRD_QNTY, DELIV_QTY, DELIV_PER\n" +
            names.filter { (it to day) !in missing }.joinToString("") { s ->
                val c = close(s, day)
                "$s, ${if (s in small) "SM" else "EQ"}, ${DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH).format(day)}, $c, $c, $c, $c, $c, 1000, 10, 40\n"
            }

    private var zerodha = false
    private var turn = DayFileTurn()
    /** Stocks with a history of their own on the phone, and its closes where they are not the official ones. */
    private var own: (String) -> Boolean = { true }
    private val lastTrades = HashMap<Pair<String, LocalDate>, Double>()
    private var facts: FactsRepository? = null

    /** A sync every quarter of an hour of the day, as the worker makes it. Prices of the session are its closes. */
    private fun day(day: Int, before: () -> Unit = {}) {
        for (hour in 8..23) for (minute in 0..45 step 15) {
            names.forEach { prices[it] = close(it, march(day)) }
            at(day, hour, minute)
            before()
            runBlocking { loadDailyFiles(sessions, PriceLoad.FIRST, { preferences().current() }, { zerodha }, { false }, turn, now) }
            run(day, hour, minute)
        }
    }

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
            preferences, store, ScanFiles(sessions, memory) { names.toSet() }, facts = facts,
            followed = { followed },
            members = { members ?: names },
            stored = { symbols ->
                reads++
                meanwhile()
                val final = MarketClock.lastFinal(now).first
                val days = history + generateSequence(march(10)) { it.plusDays(1) }.takeWhile { it <= final }.filter(MarketClock::isTradingDay)
                symbols.filter(own).associateWith { s -> days.filter { (s to it) !in missing }.map { d -> (lastTrades[s to d] ?: close(s, d)).let { Candle(SessionFile.openTime(d), it, it, it, it, 1000.0) } } }
            },
            today = {
                val quotes = names.filter { (it to at(now)) !in missing }.associateWith { s ->
                    val p = prices[s] ?: 100.0
                    DeskPayload(s, DeskPayload.KIND_EXCHANGE, now, ltp = p, dayOpen = p, dayHigh = p, dayLow = p, volume = 900)
                }
                ScanAlerts.today(quotes, now)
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

    private fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun run(day: Int, hour: Int, minute: Int = 0, limit: Long = 30_000) {
        at(day, hour, minute)
        if (filesCome) MarketClock.lastFinal(now).first.takeIf { it > march(9) && !sessions.has(it) }?.let(::file)
        runBlocking { runner.run(steps(), limit) }
    }

    private fun state(id: String = "custom:1", list: ScanUniverse = ScanUniverse.NIFTY_50) = store.read(ScanAlert(id, list))
    private fun rang() = told.map { it.second.removePrefix("So far today; it can drop out before the close. ").substringBefore('.') }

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
        assertEquals("Over 105: 1 new in Nifty 50" to "So far today; it can drop out before the close. A", told.single())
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
        assertTrue(told.last().second, told.last().second.endsWith(" C. Earlier today: B, A"))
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
        filesCome = false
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
        filesCome = false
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

    @Test fun `after a repair a stock that had matched all along does not ring, and a real entry does`() {
        turnOn()
        run(10, 10)
        // The history is put right: A was over the line at the last finished session all along.
        closes["A" to march(9)] = 110.0
        runBlocking { runner.rebase(steps(), "A"); runner.rebase(steps(), "B") }
        prices["A"] = 110.0
        prices["B"] = 110.0
        run(10, 11)
        assertEquals(listOf("B"), rang())
    }

    @Test fun `a repair that puts a stock out lets today's entry ring`() {
        closes["A" to march(9)] = 110.0
        turnOn()
        run(10, 10)
        closes.remove("A" to march(9))
        runBlocking { runner.rebase(steps(), "A") }
        prices["A"] = 110.0
        run(10, 11)
        assertEquals(listOf("A"), rang())
    }

    @Test fun `where the past cannot be judged again the stock is skipped once and the reader told`() {
        turnOn(rule = rule(formula = "close > 105 sort by close top 2"))
        run(10, 10)
        runBlocking { runner.rebase(steps(), "A") }
        val alert = ScanAlert("custom:1", ScanUniverse.NIFTY_50)
        assertEquals(listOf("A"), preferences().skipped(alert, at(now)))
        val status = com.abhinavxt.newsforge.ui.scan.alertStatus(
            rule(), alert, null, 0, ownHistory = true, loads = false, trouble = null, skipped = preferences().skipped(alert, at(now)),
        )
        assertTrue(status.lines.any { "history of A was corrected" in it })
        prices["A"] = 110.0
        run(10, 11)
        assertTrue(told.isEmpty())
        // Out at a close and in again, it rings as ever.
        prices["A"] = 100.0
        run(10, 16, 15)
        prices["A"] = 110.0
        run(11, 11)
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

    @Test fun `the official closes are waited for until half past eight, whoever has prices sooner`() {
        filesCome = false
        followed = setOf("A", "B", "C")
        missing += (history + march(10) + march(11)).map { "C" to it }
        turnOn(ScanUniverse.FOLLOWED)
        run(10, 10)
        // The last trade says 106 and the close 104.
        closes["A" to march(10)] = 106.0
        run(10, 16, 15)
        run(10, 18)
        assertTrue("$told", told.isEmpty())
        closes["A" to march(10)] = 104.0
        file(march(10))
        run(10, 19)
        assertTrue("$told", told.isEmpty())
        assertEquals(march(10), state(list = ScanUniverse.FOLLOWED)!!.session)
        // No file: the closes held will do in the evening, and a stock without one holds up no other.
        closes["A" to march(11)] = 106.0
        run(11, 20, 15)
        assertTrue(told.isEmpty())
        run(11, 20, 30)
        assertEquals("A", told.single().second)
    }

    @Test fun `a stock with a bar but no row in the day's file is not known`() {
        turnOn()
        run(10, 10)
        filesCome = false
        missing += "B" to march(10)
        file(march(10))
        missing.clear()
        closes["B" to march(10)] = 110.0
        run(10, 19)
        assertTrue("$told", told.isEmpty())
        assertEquals(march(9), state()!!.out["B"])
    }

    @Test fun `a better stock without a price keeps its place in the top`() {
        history.forEach { closes["A" to it] = 120.0 }
        closes["A" to march(10)] = 120.0
        turnOn(rule = rule(formula = "close > 105 sort by close top 1"))
        run(10, 10)
        missing += "A" to march(10)
        prices["B"] = 110.0
        run(10, 11)
        assertTrue("$told", told.isEmpty())
        closes["B" to march(10)] = 110.0
        run(10, 19)
        assertTrue("$told", told.isEmpty())
        // Known again and out, once no session is missing before it, it gives the place up.
        prices["A"] = 100.0
        for (day in 11..12) { closes["B" to march(day)] = 110.0; closes["A" to march(day)] = 100.0 }
        run(11, 11)
        run(11, 19)
        assertTrue("$told", told.isEmpty())
        run(12, 11)
        assertEquals(1, told.size)
    }

    @Test fun `a long list is cut in the notification and whole in the Desk log`() {
        names = (10..39).map { "STOCK$it" }
        followed = emptySet()
        turnOn()
        run(10, 10)
        names.forEach { prices[it] = 110.0 }
        run(10, 11)
        val (title, text) = told.single()
        assertEquals("Over 105: 30 new in Nifty 50", title)
        assertTrue(text, text.startsWith("So far today; it can drop out before the close. ") && text.endsWith(" and 10 more"))
        assertEquals(20, names.count { it in text })
        assertTrue("$logged", names.all { it in logged.single().body })
    }

    @Test fun `over a missing session two small rises are not one large`() {
        filesCome = false
        missing += "B" to march(10)
        closes["B" to march(11)] = 106.0
        turnOn(rule = rule(formula = "change > 5"))
        run(10, 10)
        file(march(10))
        run(10, 19)
        file(march(11))
        run(11, 19)
        assertTrue("$told", told.isEmpty())
        assertEquals(march(11), state()!!.session)
    }

    @Test fun `a followed stock outside the index does not ring for it`() {
        names = listOf("A", "B", "C", "Z")
        members = listOf("A", "B", "C")
        followed = setOf("A", "Z")
        turnOn()
        run(10, 10)
        prices["Z"] = 110.0
        run(10, 11)
        assertTrue("$told", told.isEmpty())
    }

    @Test fun `an alert that waits for the close reads no bars meanwhile`() {
        filesCome = false
        turnOn(rule = rule(formula = "close > 105 and volume < 5000"))
        run(10, 10)
        reads = 0
        for (minute in 0..59) run(10, 11, minute)
        for (hour in 16..19) for (minute in 0..45 step 15) run(10, hour, minute)
        assertEquals(0, reads)
        file(march(10))
        run(10, 20)
        assertEquals(1, reads)
        assertEquals(march(10), state()!!.session)
    }

    @Test fun `a week on mobile data alone, one stock never traded`() {
        openNse()
        own = { false }
        missing += (history + (10..16).map(::march)).map { "B" to it }
        // A enters on Wednesday and stays; C on Thursday, is out on Friday and enters again on Monday.
        for (d in 11..16) closes["A" to march(d)] = 106.0
        closes["C" to march(12)] = 106.0
        closes["C" to march(13)] = 104.0
        closes["C" to march(16)] = 106.0
        turnOn()
        day(10)
        assertEquals(PriceLoad.FIRST + 1, sent)
        assertEquals(march(10), state()!!.session)
        for (d in listOf(11, 12, 13, 16)) {
            asked.clear()
            sent = 0
            day(d)
            assertEquals("one file a day", 1, sent)
            assertTrue("$asked", asked.size <= 5)
            assertEquals(march(d), state()!!.session)
        }
        assertEquals("$told", listOf("A", "C", "C"), rang())
        assertTrue("$failures", failures.isEmpty())
        val seen = runBlocking { alertCoverage(rule(), names.toSet(), emptyMap(), ScanFiles(sessions, memory) { names.toSet() }, null, null, now) }!!
        assertEquals(Triple(2, 3, march(16)), Triple(seen.judged, seen.total, seen.session))
        assertEquals(0, runBlocking { alertCoverage(rule(formula = "close > sma(200)"), names.toSet(), emptyMap(), ScanFiles(sessions, memory) { names.toSet() }, null, null, now) }!!.judged)
    }

    @Test fun `a week with Zerodha is judged on the official closes, one file a day`() {
        openNse()
        zerodha = true
        preferences().setUniverse(ScanUniverse.NIFTY_50)
        missing += (history + (10..16).map(::march)).map { "B" to it }
        // The last trades cross the line on Wednesday, the official close only on Friday.
        lastTrades["A" to march(11)] = 106.0
        for (d in 13..16) closes["A" to march(d)] = 106.0
        turnOn(rule = rule(formula = "close > 105 and volume < 5000"))
        day(10)
        sent = 0
        for (d in 11..12) day(d)
        assertTrue("$told", told.isEmpty())
        assertEquals(march(12), state()!!.session)
        day(13)
        assertEquals(listOf("A"), rang())
        day(16)
        assertEquals(1, told.size)
        assertEquals(4, sent)
    }

    @Test fun `a week with a stored bar missing rings for no two small days`() {
        openNse()
        followed = setOf("A", "C")
        // C goes up 3% on Wednesday and again on Thursday; no bar of Wednesday came. A does 6% in one day.
        missing += "C" to march(11)
        for (d in 12..16) { closes["C" to march(d)] = 106.0; closes["A" to march(d)] = 106.0 }
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "change > 5 and volume < 5000"))
        for (d in listOf(10, 11, 12, 13, 16)) day(d)
        assertEquals(listOf("A"), rang())
        assertEquals(march(16), state(list = ScanUniverse.FOLLOWED)!!.session)
    }

    @Test fun `if NSE never answers, stored closes are judged at half past eight every day of the week`() {
        filesCome = false
        followed = setOf("A", "B")
        missing += (history + (10..16).map(::march)).map { "B" to it }
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "close > 105 and volume < 5000"))
        for (d in listOf(10, 11, 12, 13, 16)) {
            closes["A" to march(d)] = if (d % 2 == 0) 104.0 else 106.0
            day(d) { if (now <= march(d).atTime(20, 30).atZone(MarketClock.ZONE).toInstant().toEpochMilli()) assertTrue(state(list = ScanUniverse.FOLLOWED)?.session != march(d)) }
            assertEquals(march(d), state(list = ScanUniverse.FOLLOWED)!!.session)
        }
        assertEquals(listOf("A", "A"), rang())
    }

    /** The results calendar, and when it was last loaded. */
    private var meetings = emptyMap<String, List<ResultsMeeting>>()
    private var calendarAt: () -> Long? = { now }
    private fun meeting(on: Int, seen: Int = 1) = listOf(ResultsMeeting(millis(march(on), 0), millis(march(seen), 12)))
    private fun millis(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private var requests = 0

    /** Screener, answering each request two seconds later. The day's time is up after 40 of them. */
    private fun company(): ResearchRepository {
        val fetcher = FeedFetcher(
            OkHttpClient.Builder().addInterceptor { chain ->
                now += 2_000
                requests++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(html.toResponseBody("text/html".toMediaType())).build()
            }.build(),
        )
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val research = ResearchRepository(fetcher, directory, folder.root) { if (requests >= 40) throw CancellationException("time is up") else now }
        facts = FactsRepository(research, MarketDataRepository(fetcher, preferences()) { now }, meetings = flow { emit(meetings) }, calendarAt = { calendarAt() }) { now }
        return research
    }

    private val html by lazy { requireNotNull(javaClass.getResourceAsStream("/research/screener-tcs.html")).readBytes() }

    private fun page(symbol: String, at: Long) = File(folder.root, "screener/$symbol.html.gz").apply {
        parentFile!!.mkdirs()
        GZIPOutputStream(outputStream()).use { it.write(html) }
        setLastModified(at)
    }

    @Test fun `every session of a week is judged on company pages up to seven days old`() {
        company()
        followed = setOf("A", "B", "C")
        at(9, 17)
        page("A", now)
        page("B", now - 6L * 24 * 3_600_000)
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "pe > 1000 or close > 105"))
        run(10, 10)
        // C has no page. B's is over a week old by the evening.
        assertEquals(setOf("A", "B"), state(list = ScanUniverse.FOLLOWED)!!.out.keys)
        for (d in listOf(10, 11, 12, 13)) {
            preferences().lastAlertPagesDay = march(d).toEpochDay()
            closes["A" to march(d)] = if (d % 2 == 0) 104.0 else 106.0
            run(d, 19)
            assertEquals(march(d), state(list = ScanUniverse.FOLLOWED)!!.session)
        }
        assertEquals(listOf("A", "A"), rang())
        assertEquals(march(9), state(list = ScanUniverse.FOLLOWED)!!.out["B"])
        // Nobody else gets the old page.
        assertNull(company().cachedFundamentals("A"))
    }

    private val dated = ScanAlert("custom:1", ScanUniverse.FOLLOWED)

    @Test fun `a results date announced within the range rings in the evening, once, on every list`() {
        company()
        history.forEach(::file)
        followed = setOf("A", "B", "C")
        meetings = mapOf("C" to meeting(12))
        val lists = listOf(ScanUniverse.FOLLOWED, ScanUniverse.NIFTY_50, ScanUniverse.ALL)
        // No price changes on any day.
        lists.forEachIndexed { i, list -> turnOn(list, rule("custom:$i", "resultsin <= 7")) }
        day(10)
        assertTrue("$told", told.isEmpty())
        lists.forEachIndexed { i, list -> assertEquals("$list", setOf("A", "B"), state("custom:$i", list)!!.out.keys) }
        meetings = meetings + ("A" to meeting(16, seen = 11))
        day(11) { if (now < millis(march(11), 16)) assertTrue("$told", told.isEmpty()) }
        val rung = lists.map { "Over 105: 1 new in ${it.label}" to "A" }
        assertEquals(rung.toSet(), told.toSet())
        for (d in listOf(12, 13, 16)) day(d)
        assertEquals(3, told.size)
    }

    @Test fun `with a price condition too it waits for the close`() {
        company()
        meetings = mapOf("A" to meeting(16))
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "resultsin <= 7 and close > 105"))
        day(10)
        closes["A" to march(11)] = 110.0
        day(11) { if (now < millis(march(11), 16)) assertTrue("$told", told.isEmpty()) }
        assertEquals("A", told.single().second)
    }

    @Test fun `days since results count from none known`() {
        company()
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "resultsago <= 3"))
        meetings = mapOf("Z" to meeting(20))
        day(10)
        meetings = meetings + ("A" to meeting(11, seen = 11))
        for (d in 11..13) day(d)
        assertEquals("A", told.single().second)
    }

    @Test fun `without the calendar no stock is out, and its first load rings for nobody`() {
        company()
        followed = setOf("A", "B")
        val all = mapOf("A" to meeting(16), "Z" to meeting(20))
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "resultsin <= 7"))
        // Never loaded, empty though loaded, and loaded two days ago.
        calendarAt = { null }
        meetings = mapOf("Z" to meeting(20))
        day(10)
        assertNull(store.read(dated))
        calendarAt = { now }
        meetings = emptyMap()
        day(11)
        assertNull(store.read(dated))
        calendarAt = { now - 48 * 3_600_000 }
        meetings = mapOf("Z" to meeting(20))
        day(12)
        assertNull(store.read(dated))
        calendarAt = { now }
        meetings = all
        for (d in listOf(13, 16)) day(d)
        assertTrue("$told", told.isEmpty())
        assertEquals(setOf("B"), store.read(dated)!!.out.keys)
    }

    @Test fun `an emptied calendar that comes back rings for nobody, nor does a state from before`() {
        company()
        followed = setOf("A", "B", "C")
        val all = mapOf("A" to meeting(16), "B" to meeting(17))
        meetings = all
        val rule = rule(formula = "resultsin <= 7")
        turnOn(ScanUniverse.FOLLOWED, rule)
        // As an earlier version left it: those without a date were not known.
        store.write(dated, AlertState(ScanAlerts.fingerprint(rule), march(9), emptyMap()))
        day(10)
        meetings = emptyMap()
        day(11)
        meetings = all
        for (d in listOf(12, 13)) day(d)
        assertTrue("$told", told.isEmpty())
        assertEquals(march(13), store.read(dated)!!.session)
        assertEquals(setOf("C"), store.read(dated)!!.out.keys)
    }

    @Test fun `a date that comes within range on a weekend rings after Monday's close, once`() {
        MarketClock.holidays = setOf(march(17))
        company()
        followed = setOf("A", "B")
        // Eight days off on Friday; B's comes within range on Tuesday, a holiday.
        meetings = mapOf("A" to meeting(21), "B" to meeting(24))
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "resultsin <= 7"))
        for (d in 12..15) day(d)
        assertTrue("$told", told.isEmpty())
        day(16) { if (now < millis(march(16), 16)) assertTrue("$told", told.isEmpty()) }
        assertEquals(listOf("A"), rang())
        day(17)
        assertEquals(1, told.size)
        for (d in 18..20) day(d)
        assertEquals(listOf("A", "B"), rang())
    }

    @Test fun `a followed SME stock is judged on its stored close, one of an index is not`() {
        openNse()
        small = setOf("B")
        followed = setOf("A", "B")
        turnOn(ScanUniverse.FOLLOWED)
        turnOn(rule = rule("custom:2"))
        // Without live prices only the finished check can ring.
        day(10)
        closes["B" to march(11)] = 110.0
        missing += "B" to march(11)
        at(11, 12)
        run(11, 12)
        missing.clear()
        run(11, 20)
        runBlocking { loadDailyFiles(sessions, PriceLoad.FIRST, { preferences().current() }, { false }, { false }, turn, now) }
        assertTrue(sessions.has(march(11)))
        run(11, 20, 15)
        assertEquals(listOf("Over 105: 1 new in ${ScanUniverse.FOLLOWED.label}" to "B"), told)
    }

    @Test fun `scans on the sector, the industry and FII holdings ring for followed stocks after the close`() {
        company()
        at(9, 17)
        page("A", now)
        val scans = listOf("sector(it - software)", "industry(computers - software & consulting)", "change(quarterly(fii), 4) < 1000")
        scans.forEachIndexed { i, text -> turnOn(ScanUniverse.FOLLOWED, rule("custom:$i", "$text and close > 105")) }
        run(10, 10)
        scans.indices.forEach { assertEquals(scans[it], setOf("A"), state("custom:$it", ScanUniverse.FOLLOWED)!!.out.keys) }
        prices["A"] = 110.0
        run(10, 11)
        assertTrue("$told", told.isEmpty())
        closes["A" to march(10)] = 110.0
        preferences().lastAlertPagesDay = march(10).toEpochDay()
        run(10, 19)
        assertEquals(listOf("A", "A", "A"), told.map { it.second })
    }

    @Test fun `a company alert turned on at a weekend has its baseline then and first rings on Monday`() {
        filesCome = false
        company()
        val pages = ArrayList<Int>()
        fun sync(d: Int, hour: Int) {
            at(d, hour)
            runBlocking { loadAlertPages(preferences(), store, { followed }, { _, all -> pages += d; all.forEach { page(it, now) } }, now) }
            run(d, hour)
        }
        for (d in 10..13) file(march(d))
        turnOn(ScanUniverse.FOLLOWED, rule(formula = "pe > 0 and close > 105"))
        // Saturday morning, and again: once a day.
        sync(14, 10)
        assertEquals(march(13), store.read(dated)!!.session)
        assertEquals(setOf("A"), store.read(dated)!!.out.keys)
        sync(14, 18)
        // The last session has its check, so neither Sunday nor Monday's session loads any.
        sync(15, 11)
        sync(16, 11)
        assertEquals(listOf(14), pages)
        assertTrue("$told", told.isEmpty())
        closes["A" to march(16)] = 110.0
        file(march(16))
        sync(16, 19)
        assertEquals("A", told.single().second)
        assertEquals(listOf(14, 16), pages)
    }

    @Test fun `of more than forty followed stocks the oldest pages come first, and all have their turn in the week`() {
        val research = company()
        val all = (1..100).map { "S$it" }.toSet()
        val asked = ArrayList<Int>()
        for (d in 10..13) {
            at(d, 17)
            requests = 0
            runBlocking { runCatching { facts!!.refreshPages(all) } }
            asked += requests
            requests = 0
            // Written now, by the real clock.
            File(folder.root, "screener").listFiles()!!.filter { it.lastModified() > now }.forEach { it.setLastModified(now) }
            val held = all.count { research.pageAt(it) > 0 }
            assertEquals(minOf(100, (d - 9) * 40).toDouble(), held.toDouble(), 3.0)
        }
        // Once all are held, the first ones are the oldest and are asked for again.
        assertEquals(march(12), at(research.pageAt("S1")))
        assertTrue(all.all { at(research.pageAt(it)) >= march(11) })
        assertTrue("$asked", asked.all { it <= 40 })
    }

    @Test fun `an alert too slow for a session is checked after the close, all week`() {
        openNse()
        runner = ScanAlertRunner(closedMillis = 2_000)
        turnOn()
        turnOn(ScanUniverse.FOLLOWED, rule("custom:2"))
        val slow = ScanAlert("custom:1", ScanUniverse.NIFTY_50)
        var read = 0
        meanwhile = { read++; delay(150) }
        fun session(d: Int) {
            at(d, 10)
            names.forEach { prices[it] = close(it, march(d)) }
            run(d, 10, limit = 100)
            run(d, 10, 30, limit = 100)
        }
        fun evening(d: Int) {
            file(march(d))
            run(d, 19, limit = 2_000)
        }
        history.takeLast(3).forEach(::file)
        run(10, 8, limit = 2_000)
        assertEquals(march(9), state()!!.session)
        for (d in 10..13) {
            closes["B" to march(d)] = if (d == 12) 106.0 else 100.0
            read = 0
            session(d)
            // Each of the two was begun once and not again.
            assertTrue("$read", read <= 2)
            assertEquals(AlertTrouble.SESSION, preferences().trouble(slow)!!.kind)
            evening(d)
            assertEquals(march(d), state()!!.session)
        }
        assertEquals("B", told.single().second)
    }

    @Test fun `an alert this phone cannot finish says so, gives the others their time and is tried again next session`() {
        runner = ScanAlertRunner(closedMillis = 100)
        turnOn()
        val alert = ScanAlert("custom:1", ScanUniverse.NIFTY_50)
        meanwhile = { delay(300) }
        run(10, 17, limit = 100)
        assertEquals(AlertTrouble.SLOW, preferences().trouble(alert)!!.kind)
        run(10, 17, 15, limit = 100)
        reads = 0
        run(10, 17, 30, limit = 100)
        assertEquals(0, reads)
        // Less time than a full pass proves nothing.
        run(11, 17, limit = 50)
        assertEquals(march(10), preferences().trouble(alert)!!.session)
        meanwhile = {}
        run(11, 17, 15, limit = 100)
        assertEquals(march(11), state()!!.session)
        assertNull(preferences().trouble(alert))
    }

    @Test fun `without an alert on, nothing is waited for, loaded or read`() = runBlocking {
        val busy = Mutex(locked = true)
        var ran = false
        busy.withAlerts(preferences()) { ran = true }
        assertTrue(!ran)
        openNse()
        at(10, 20)
        loadDailyFiles(sessions, PriceLoad.ALL, { preferences().current() }, { false }, { false }, turn, now)
        // A deleted scan's alert, kept for Undo, counts as none.
        turnOn()
        val same = preferences()
        same.removeCustom("custom:1")
        busy.withAlerts(same) { ran = true }
        loadDailyFiles(sessions, PriceLoad.ALL, { same.current() }, { false }, { false }, turn, now)
        assertTrue(!ran && asked.isEmpty())
    }
}
